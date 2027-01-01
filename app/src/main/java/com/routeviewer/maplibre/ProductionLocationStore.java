package com.routeviewer.maplibre;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Environment;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;

/** Office-only coordinate correction. No legacy file, geocoding, insertion, or database replacement. */
final class ProductionLocationStore {
    static final String MODE="office_builder_production_v1";
    private static final File ROOT=new File(Environment.getExternalStorageDirectory(),"Oil address/Address_Redesign");
    private static final File LIVE=new File(ROOT,"Oil_Route_Production.sqlite");
    private static final List<String> CORE=Arrays.asList("locations","aliases","delivery_details","metadata","recognition_rules",
            "community_mapping","normalization_rules","property_lookup_scope","location_massgis_links","manual_resolutions",
            "production_verification_evidence","migration_evidence","pending","office_review_history","office_review_progress",
            "office_location_history","property_recognition");
    private static final List<String> TEST_TABLES=Arrays.asList("native_editor_fixture","native_editor_candidates","manual_integration_fixture",
            "legacy_migration_fixture","legacy_migration_candidates","legacy_migration_progress");
    static final class Entry {
        final long id;
        final String address,key,by,date;
        final double lat,lon;
        final List<String> aliases;
        final List<Long> massgis;
        final String park;
        Entry(long id,String address,String key,double lat,double lon,String by,String date,List<String> aliases,List<Long> massgis,String park){
            this.id=id;this.address=address;this.key=key;this.lat=lat;this.lon=lon;this.by=by;this.date=date;
            this.aliases=Collections.unmodifiableList(aliases);this.massgis=Collections.unmodifiableList(massgis);this.park=park;
        }
        JSONObject json() throws Exception {
            return new JSONObject().put("id",id).put("address",address).put("lookup_key",key).put("lat",lat).put("lon",lon)
                    .put("verified_by",by).put("verified_date",date).put("aliases",new JSONArray(aliases))
                    .put("massgis_links",new JSONArray(massgis)).put("park_override",park==null?JSONObject.NULL:park);
        }
        boolean same(Entry other) throws Exception {return other!=null&&json().toString().equals(other.json().toString());}
    }
    static final class Match {
        final Entry entry;
        final String reason;
        Match(Entry entry,String reason){this.entry=entry;this.reason=reason;}
    }
    static final class Saved {
        final long id;
        final File report;
        final boolean changed;
        Saved(long id,File report,boolean changed){this.id=id;this.report=report;this.changed=changed;}
    }
    private static void require(boolean ok,String reason) throws Exception {if(!ok)throw new Exception(reason);}
    static void validateCoordinates(double lat,double lon) throws Exception {
        require(Double.isFinite(lat)&&Double.isFinite(lon)&&lat>=-90&&lat<=90&&lon>=-180&&lon<=180,
                "Invalid geographic coordinates");
    }
    static boolean outsideServiceRegion(double lat,double lon){return lat<41||lat>43||lon< -74||lon> -69;}
    private static String now(String pattern){return new SimpleDateFormat(pattern,Locale.US).format(new Date());}
    private static String ident(String s){return "\""+s.replace("\"","\"\"")+"\"";}
    private static String scalar(SQLiteDatabase db,String q,String... args) throws Exception {
        try(Cursor c=db.rawQuery(q,args)){require(c.moveToFirst(),"Missing database result");return c.getString(0);}
    }
    private static List<String> tableNames(SQLiteDatabase db) {
        ArrayList<String> names=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND substr(name,1,7)<>'sqlite_' ORDER BY name",null)){
            while(c.moveToNext())names.add(c.getString(0));
        }
        return names;
    }
    private static void requireProduction(SQLiteDatabase db) throws Exception {
        List<String> names=tableNames(db);
        require(Collections.disjoint(names,TEST_TABLES),"Marked test database rejected");
        require(names.containsAll(CORE)&&names.contains("massgis")&&names.contains("massgis_normalized"),"Unexpected production database schema");
        require("0".equals(scalar(db,"SELECT count(*) FROM sqlite_master WHERE type='trigger'")),"Unexpected database triggers; stop for review");
        require(Long.parseLong(scalar(db,"SELECT count(*) FROM locations"))>0,"No production locations");
    }
    private static SQLiteDatabase open(File f,boolean write) throws Exception {
        require(f.isFile()&&f.getCanonicalFile().equals(f.getAbsoluteFile()),"Production database missing or redirected: "+f);
        require(!write||f.equals(LIVE),"Cannot write a database snapshot");
        int ro=SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        String journal;
        try(SQLiteDatabase d=SQLiteDatabase.openDatabase(f.getPath(),null,ro)){requireProduction(d);journal=scalar(d,"PRAGMA journal_mode");}
        int flags=(write?SQLiteDatabase.OPEN_READWRITE:SQLiteDatabase.OPEN_READONLY)|SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        if(write&&"wal".equalsIgnoreCase(journal))flags|=SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING;
        SQLiteDatabase db=SQLiteDatabase.openDatabase(f.getPath(),null,flags);
        try{requireProduction(db);if(write)db.setForeignKeyConstraintsEnabled(true);return db;}
        catch(Exception e){db.close();throw e;}
    }
    private static void verify(SQLiteDatabase db) throws Exception {
        try(Cursor c=db.rawQuery("PRAGMA integrity_check",null)){require(c.moveToFirst()&&"ok".equals(c.getString(0))&&!c.moveToNext(),"Database integrity check failed");}
        try(Cursor c=db.rawQuery("PRAGMA foreign_key_check",null)){require(!c.moveToFirst(),"Database foreign key check failed");}
    }
    private static OfficeKnownGoodIdentity identity(SQLiteDatabase db){
        Map<String,List<String>> mapping=new HashMap<>();
        Set<String> towns=new HashSet<>();
        try(Cursor c=db.rawQuery("SELECT community,municipality FROM community_mapping",null)){
            while(c.moveToNext()){String a=c.getString(0),b=c.getString(1);mapping.computeIfAbsent(a,k->new ArrayList<>()).add(b);towns.add(a);towns.add(b);}
        }
        try(Cursor c=db.rawQuery("SELECT DISTINCT lower(town) FROM massgis WHERE town IS NOT NULL",null)){while(c.moveToNext())towns.add(c.getString(0));}
        ArrayList<String> ts=new ArrayList<>(towns);ts.sort(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
        return new OfficeKnownGoodIdentity(mapping,ts);
    }
    private static Entry readEntry(SQLiteDatabase db,long id) throws Exception {
        String arg=Long.toString(id);
        ArrayList<String> aliases=new ArrayList<>();
        ArrayList<Long> massgis=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT alias FROM aliases WHERE location_id=? ORDER BY alias",new String[]{arg})){while(c.moveToNext())aliases.add(c.getString(0));}
        try(Cursor c=db.rawQuery("SELECT massgis_id FROM location_massgis_links WHERE location_id=? ORDER BY massgis_id",new String[]{arg})){while(c.moveToNext())massgis.add(c.getLong(0));}
        String park=null;
        try(Cursor c=db.rawQuery("SELECT value FROM metadata WHERE key=?",new String[]{"native_editor.park."+id})){if(c.moveToFirst())park=c.getString(0);}
        try(Cursor c=db.rawQuery("SELECT id,address,lookup_key,lat,lon,verified_by,verified_date FROM locations WHERE id=?",new String[]{arg})){
            require(c.moveToFirst()&&!c.isNull(3)&&!c.isNull(4),"Known-good location no longer exists or has missing coordinates");
            return new Entry(id,c.getString(1),c.getString(2),c.getDouble(3),c.getDouble(4),c.isNull(5)?"":c.getString(5),c.isNull(6)?"":c.getString(6),aliases,massgis,park);
        }
    }
    // Mirror full delivery keys, not geographic/base-address keys. Never use coordinate proximity as identity.
    private static Match resolve(SQLiteDatabase db,String address) throws Exception {
        OfficeKnownGoodIdentity normalizer=identity(db);
        Set<Long> ids=new LinkedHashSet<>();
        try(Cursor c=db.rawQuery("SELECT address,id FROM locations UNION ALL SELECT alias,location_id FROM aliases",null)){
            OfficeKnownGoodIdentity.MatcherForAddress matcher=new OfficeKnownGoodIdentity.MatcherForAddress(normalizer,address);
            if(!matcher.valid)return new Match(null,"Address is missing a recognizable town or has an ambiguous community.");
            while(c.moveToNext())if(!c.isNull(0)&&matcher.matches(c.getString(0)))ids.add(c.getLong(1));
        }
        if(ids.isEmpty())return new Match(null,"No exact known-good address or alias match.");
        if(ids.size()!=1)return new Match(null,"Multiple known-good records match this delivery ("+ids+"). Resolve them in the database editor before making a permanent correction.");
        Entry e=readEntry(db,ids.iterator().next());
        validateCoordinates(e.lat,e.lon);
        return new Match(e,"");
    }
    static Match find(String address) throws Exception {
        try(SQLiteDatabase db=open(LIVE,false)){return resolve(db,address);}
    }
    private static String digestHex(MessageDigest md){StringBuilder s=new StringBuilder();for(byte b:md.digest())s.append(String.format(Locale.US,"%02x",b&255));return s.toString();}
    private static String sha(File f) throws Exception {
        MessageDigest md=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)md.update(b,0,n);}
        return digestHex(md);
    }
    private static void add(MessageDigest md,String s){md.update(s.getBytes(StandardCharsets.UTF_8));}
    // Same deterministic type/length/value fingerprint format as the live Known-good editor.
    private static String fingerprint(SQLiteDatabase db,List<String> tables) throws Exception {
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        for(String table:tables){
            ArrayList<String> cols=new ArrayList<>();
            try(Cursor c=db.rawQuery("PRAGMA table_info("+ident(table)+")",null)){while(c.moveToNext())cols.add(ident(c.getString(1)));}
            require(!cols.isEmpty(),"Missing columns: "+table);add(md,table+"\n");
            try(Cursor c=db.rawQuery("SELECT * FROM "+ident(table)+" ORDER BY "+String.join(",",cols),null)){
                while(c.moveToNext()){
                    for(int j=0;j<c.getColumnCount();j++){
                        int type=c.getType(j);md.update((byte)type);
                        byte[] b;
                        if(type==Cursor.FIELD_TYPE_NULL)b=new byte[0];
                        else if(type==Cursor.FIELD_TYPE_BLOB)b=c.getBlob(j);
                        else if(type==Cursor.FIELD_TYPE_FLOAT)b=Long.toString(Double.doubleToLongBits(c.getDouble(j))).getBytes(StandardCharsets.UTF_8);
                        else b=c.getString(j).getBytes(StandardCharsets.UTF_8);
                        add(md,b.length+":");md.update(b);
                    }md.update((byte)10);
                }
            }
        }return digestHex(md);
    }
    private static List<String> schema(SQLiteDatabase db){
        List<String> result=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT type,name,sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY type,name",null)){
            while(c.moveToNext())result.add(c.getString(0)+":"+c.getString(1)+":"+c.getString(2));
        }return result;
    }
    private static Map<String,Long> counts(SQLiteDatabase db) throws Exception {
        Map<String,Long> counts=new LinkedHashMap<>();for(String t:tableNames(db))counts.put(t,Long.parseLong(scalar(db,"SELECT count(*) FROM "+ident(t))));return counts;
    }
    private static boolean noSidecars(File f){for(String suffix:new String[]{"-wal","-shm","-journal"})if(new File(f.getPath()+suffix).exists())return false;return true;}
    private static final class Backup {
        final File file,report;final String sha,full;final List<String> schema;final Map<String,Long> counts;
        Backup(File f,File r,String h,String full,List<String> s,Map<String,Long> c){file=f;report=r;sha=h;this.full=full;schema=s;counts=c;}
        void checkLive(SQLiteDatabase db) throws Exception {
            require(sha.equals(ProductionLocationStore.sha(file))&&noSidecars(file),"Verified backup changed; database unchanged");
            require(schema.equals(ProductionLocationStore.schema(db))&&counts.equals(ProductionLocationStore.counts(db))
                    &&full.equals(fingerprint(db,tableNames(db))),"Production changed since backup; retry after other tasks finish");
        }
    }
    private static Backup backup(SQLiteDatabase db) throws Exception {
        requireProduction(db);verify(db);
        List<String> tables=tableNames(db),schema=schema(db);
        Map<String,Long> counts=counts(db);
        String full=fingerprint(db,tables),journal=scalar(db,"PRAGMA journal_mode");
        String token=now("yyyy-MM-dd_HH-mm-ss")+"_"+UUID.randomUUID();
        File folder=new File(ROOT,"Database_Backups/Permanent");
        require((folder.isDirectory()||folder.mkdirs())&&folder.getCanonicalFile().equals(folder.getAbsoluteFile()),"Cannot create permanent backup folder");
        File pending=new File(folder,"pending_"+token),finished=new File(folder,token);
        require(pending.mkdir()&&!finished.exists(),"Cannot stage backup");
        String name="Oil_Route_Production_permanent_"+token+".sqlite";
        File copy=new File(pending,name);
        // VACUUM INTO produces a consistent snapshot including committed WAL contents.
        db.execSQL("VACUUM INTO ?",new Object[]{copy.getAbsolutePath()});
        String core;
        try(SQLiteDatabase snapshot=open(copy,false)){
            verify(snapshot);
            require(schema.equals(schema(snapshot))&&counts.equals(counts(snapshot))&&full.equals(fingerprint(snapshot,tables)),"Backup differs from live database");
            core=fingerprint(snapshot,CORE);
        }
        require(schema.equals(schema(db))&&counts.equals(counts(db))&&full.equals(fingerprint(db,tables)),"Production changed during backup; retry");
        require(noSidecars(copy),"Backup contains SQLite sidecars");
        try(RandomAccessFile f=new RandomAccessFile(copy,"rw")){f.getFD().sync();}
        String digest=sha(copy);
        JSONObject report=new JSONObject().put("backup_version","1.0-office-builder").put("verified",true).put("kind","permanent")
                .put("backup_day",now("yyyy-MM-dd")).put("created_local",now("yyyy-MM-dd_HH-mm-ss")).put("source_database",LIVE.getPath())
                .put("source_journal_mode",journal).put("backup_filename",name).put("known_good_locations",counts.get("locations"))
                .put("tables",new JSONObject(counts)).put("schema_matched",true).put("integrity_check","ok").put("foreign_key_check","ok")
                .put("bytes",copy.length()).put("sha256",digest).put("core_fingerprint",core).put("full_fingerprint",full);
        try(FileOutputStream out=new FileOutputStream(new File(pending,"Backup_Report.json"))){
            out.write(report.toString(2).getBytes(StandardCharsets.UTF_8));out.flush();out.getFD().sync();
        }
        require(pending.renameTo(finished),"Cannot publish verified backup");
        File result=new File(finished,name),manifest=new File(finished,"Backup_Report.json");
        require(result.isFile()&&manifest.isFile()&&noSidecars(result)&&digest.equals(sha(result)),"Permanent backup verification failed");
        return new Backup(result,manifest,digest,full,schema,counts);
    }
    static synchronized Saved relocate(String address,Entry confirmed,double lat,double lon,String routeName,int stopIndex,boolean operatorAuthorized) throws Exception {
        validateCoordinates(lat,lon);
        require(!outsideServiceRegion(lat,lon)||operatorAuthorized,"Outside service region — explicit operator authorization required");
        try(SQLiteDatabase db=open(LIVE,true)){
            Match match=resolve(db,address);
            require(confirmed.same(match.entry),"Known-good identity, aliases or coordinates changed; reopen delivery options");
            if(confirmed.lat==lat&&confirmed.lon==lon)return new Saved(confirmed.id,null,false);
            Backup backup=backup(db);
            db.beginTransaction();
            try{
                requireProduction(db);verify(db);backup.checkLive(db);
                match=resolve(db,address);
                require(confirmed.same(match.entry),"Known-good location changed; reopen delivery options");
                try(android.database.sqlite.SQLiteStatement st=db.compileStatement("UPDATE locations SET lat=?,lon=?,verified_by=?,verified_date=? WHERE id=?")){
                    st.bindDouble(1,lat);st.bindDouble(2,lon);st.bindString(3,MODE);st.bindString(4,now("yyyy-MM-dd HH:mm:ss"));st.bindLong(5,confirmed.id);
                    require(st.executeUpdateDelete()==1,"Expected exactly one known-good row");
                }
                Entry after=readEntry(db,confirmed.id);
                require(after.lat==lat&&after.lon==lon&&after.address.equals(confirmed.address)&&after.key.equals(confirmed.key)&&after.aliases.equals(confirmed.aliases)&&after.massgis.equals(confirmed.massgis)&&Objects.equals(after.park,confirmed.park),"Coordinate update verification failed");
                JSONObject record=new JSONObject().put("mode",MODE).put("action","move #"+confirmed.id+" from "+confirmed.lat+","+confirmed.lon+" to "+lat+","+lon)
                        .put("location_id",confirmed.id).put("date",now("yyyy-MM-dd HH:mm:ss")).put("timestamp_ms",System.currentTimeMillis())
                        .put("route",routeName).put("stop_index",stopIndex).put("ticket_address",address)
                        .put("backup",backup.file.getName()).put("backup_kind","permanent").put("backup_report",backup.report.getPath())
                        .put("backup_sha256",backup.sha).put("permanent_backup_report",backup.report.getPath()).put("permanent_backup_sha256",backup.sha)
                        .put("before",new JSONArray().put(confirmed.json())).put("after",new JSONArray().put(after.json()));
                if(outsideServiceRegion(lat,lon))record.put("operator_authorizations",new JSONArray().put("Outside service region: operator confirmed "+lat+", "+lon));
                db.execSQL("INSERT INTO office_location_history(record) VALUES(?)",new Object[]{record.toString()});
                verify(db);db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            return new Saved(confirmed.id,backup.report,true);
        }
    }
}
