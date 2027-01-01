package com.routeviewer.maplibre;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Toast;
import org.maplibre.android.style.sources.VectorSource;
import org.maplibre.android.style.expressions.Expression;
import org.maplibre.android.geometry.LatLng;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import org.json.JSONArray;
import org.json.JSONObject;
import org.maplibre.android.MapLibre;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.Style;
import org.maplibre.android.module.http.HttpRequestUtil;
import org.maplibre.android.offline.OfflineManager;
import org.maplibre.android.offline.OfflineRegion;
import org.maplibre.android.offline.OfflineRegionError;
import org.maplibre.android.offline.OfflineRegionStatus;
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition;
import org.maplibre.android.style.layers.Layer;
import org.maplibre.android.style.layers.FillExtrusionLayer;
import org.maplibre.android.style.layers.FillLayer;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.SymbolLayer;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.LineString;
import org.maplibre.geojson.Point;

/** v0.9: adds optional house-number labels to existing offline vector tiles. */
public class MainActivity extends Activity {
    private MapView mapView;
    private static final int GPS_PERMISSION=712;
    private android.location.LocationManager gpsManager;
    private android.location.Location truckFix;
    private boolean gpsListening, gpsForeground, followTruck;
    private Button truckButton;
    private final android.os.Handler gpsHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable gpsExpiry=new Runnable(){public void run(){renderTruck();if(gpsForeground)gpsHandler.postDelayed(this,5000);}};
    private final android.location.LocationListener gpsListener=new android.location.LocationListener(){
        public void onLocationChanged(android.location.Location fix){if(!gpsForeground||!truckGpsEnabled())return;truckFix=new android.location.Location(fix);renderTruck();if(followTruck&&freshTruckFix())centerTruck();}
        public void onProviderEnabled(String provider){renderTruck();}
        public void onProviderDisabled(String provider){truckFix=null;renderTruck();}
        public void onStatusChanged(String provider,int status,Bundle extras){}
    };
    private boolean freshTruckFix(){
        return truckFix!=null&&android.os.SystemClock.elapsedRealtimeNanos()-truckFix.getElapsedRealtimeNanos()<15000000000L;
    }
    private boolean truckGpsEnabled(){return false;}
    private void applyTruckGpsSetting(boolean enabled){
        prefs().edit().putBoolean("truck_gps_enabled",enabled).apply();
        if(!enabled){
            followTruck=false;
            boolean foreground=gpsForeground;
            stopTruckGps();
            gpsForeground=foreground;
        }else if(gpsForeground){
            startTruckGps(true);
            prefs().edit().putBoolean("gps_asked",true).apply();
            gpsHandler.removeCallbacks(gpsExpiry);
            gpsHandler.post(gpsExpiry);
        }
        renderTruck();
    }
    private void startTruckGps(boolean ask){
        if(!gpsForeground||!truckGpsEnabled())return;
        if(checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            if(ask)requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION},GPS_PERMISSION);
            renderTruck();return;
        }
        if(gpsListening)return;
        try{
            gpsManager=(android.location.LocationManager)getSystemService(Context.LOCATION_SERVICE);
            if(gpsManager==null)return;
            gpsManager.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER,1000L,0f,gpsListener,android.os.Looper.getMainLooper());
            gpsListening=true;
            truckFix=gpsManager.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER);
            renderTruck();if(followTruck&&freshTruckFix())centerTruck();
        }catch(Exception e){logDebug("GPS start "+e);renderTruck();}
    }
    private void stopTruckGps(){
        gpsForeground=false;gpsHandler.removeCallbacks(gpsExpiry);
        if(gpsManager!=null)try{gpsManager.removeUpdates(gpsListener);}catch(Exception e){logDebug("GPS stop "+e);}
        gpsListening=false;truckFix=null;
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==ACCESS_BACKUP_PERMISSION){if(accessStorageGranted()){initializeAccessBackup();if(deliveryRoute!=null)showSavedRoute(deliveryRoute.optString("route"));}else Toast.makeText(this,"Road access backup requires storage permission",Toast.LENGTH_LONG).show();}
        if(request==GPS_PERMISSION)startTruckGps(false);
        if(request==EXPORT_PERMISSION){if(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED)finishOfficeRoute();else if(deliveryRoute!=null)officeFinishError(deliveryRoute,null,new Exception("Storage permission denied"));}
    }
    private void setFollowTruck(boolean follow){
        followTruck=follow&&truckGpsEnabled();
        if(followTruck){lockNorth();startTruckGps(true);if(freshTruckFix())centerTruck();}
        renderTruck();
    }
    private void centerTruck(){
        if(readyMap==null||!freshTruckFix())return;
        readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(new org.maplibre.android.camera.CameraPosition.Builder(readyMap.getCameraPosition()).target(new LatLng(truckFix.getLatitude(),truckFix.getLongitude())).bearing(0).build()));
    }
    private Bitmap truckIcon(boolean arrow){
        Bitmap b=Bitmap.createBitmap(dp(44),dp(44),Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(b);canvas.scale(b.getWidth()/44f,b.getHeight()/44f);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setColor(Color.WHITE);
        if(arrow){
            android.graphics.Path path=new android.graphics.Path();path.moveTo(22,3);path.lineTo(39,39);path.lineTo(22,30);path.lineTo(5,39);path.close();
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(5);paint.setStrokeJoin(Paint.Join.ROUND);canvas.drawPath(path,paint);paint.setStyle(Paint.Style.FILL);paint.setColor(0xFF008B38);canvas.drawPath(path,paint);
        }else{canvas.drawCircle(22,22,13,paint);paint.setColor(0xFF008B38);canvas.drawCircle(22,22,10,paint);}
        return b;
    }
    private void renderTruck(){
        boolean enabled=truckGpsEnabled();
        boolean fresh=enabled&&freshTruckFix();
        if(truckButton!=null){
            truckButton.setVisibility(enabled?android.view.View.VISIBLE:android.view.View.GONE);
            truckButton.setText(followTruck?(fresh?"Following":"GPS waiting"):(fresh?"Truck":"GPS / Truck"));
            truckButton.setContentDescription(followTruck?"Stop following truck":"Follow truck location");
        }
        if(readyStyle==null)return;
        try{
            GeoJsonSource source=(GeoJsonSource)readyStyle.getSource("truck-location-source");
            if(source==null){
                if(!enabled)return;
                readyStyle.addImage("truck-arrow",truckIcon(true));readyStyle.addImage("truck-dot",truckIcon(false));
                source=new GeoJsonSource("truck-location-source",FeatureCollection.fromFeatures(new Feature[0]));readyStyle.addSource(source);
                SymbolLayer layer=new SymbolLayer("truck-location-layer","truck-location-source");
                layer.withProperties(PropertyFactory.iconImage(Expression.get("icon")),PropertyFactory.iconRotate(Expression.get("bearing")),PropertyFactory.iconRotationAlignment("map"),PropertyFactory.iconAllowOverlap(true),PropertyFactory.iconIgnorePlacement(true));
                readyStyle.addLayer(layer);
            }
            if(!fresh){source.setGeoJson(FeatureCollection.fromFeatures(new Feature[0]));return;}
            boolean moving=truckFix.hasBearing()&&truckFix.hasSpeed()&&truckFix.getSpeed()>=1.5f;
            Feature f=Feature.fromGeometry(Point.fromLngLat(truckFix.getLongitude(),truckFix.getLatitude()));
            f.addStringProperty("icon",moving?"truck-arrow":"truck-dot");f.addNumberProperty("bearing",moving?truckFix.getBearing():0);
            source.setGeoJson(FeatureCollection.fromFeatures(new Feature[]{f}));
        }catch(Exception e){logDebug("GPS render "+e);}
    }
    private void raiseTruckLayer(){
        if(readyStyle==null)return;
        Layer layer=readyStyle.getLayer("truck-location-layer");
        if(layer!=null){readyStyle.removeLayer("truck-location-layer");}
        if(layer!=null){SymbolLayer replacement=new SymbolLayer("truck-location-layer","truck-location-source");replacement.withProperties(PropertyFactory.iconImage(Expression.get("icon")),PropertyFactory.iconRotate(Expression.get("bearing")),PropertyFactory.iconRotationAlignment("map"),PropertyFactory.iconAllowOverlap(true),PropertyFactory.iconIgnorePlacement(true));readyStyle.addLayer(replacement);}
        renderTruck();
    }
    private FrameLayout rootFrame;
    private LinearLayout deliveryPanel, deliveryRows;
    private android.widget.ScrollView deliveryScroll;
    private TextView deliveryGrab;
    private JSONObject deliveryRoute;
    private String deliveryKey="";
    private int nextStop=0, rowDp=56, fontSp=18, panelDp=0;
    private boolean panelCollapsed=false, restoringView=false;
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private android.content.SharedPreferences prefs(){return getPreferences(MODE_PRIVATE);}
    private void saveView(){
        if(readyMap==null || restoringView || readyStyle==null)return;
        org.maplibre.android.camera.CameraPosition p=readyMap.getCameraPosition();
        if(p.target==null)return;
        prefs().edit().putString("view_slot",pendingSlot==null?"":pendingSlot)
            .putString("view_lat",Double.toString(p.target.getLatitude()))
            .putString("view_lon",Double.toString(p.target.getLongitude()))
            .putString("view_zoom",Double.toString(p.zoom))
            .putString("view_bearing",Double.toString(p.bearing))
            .putBoolean("view_rotate",rotationUnlocked).apply();
    }
    private void restoreView(){
        try{
            if(!prefs().contains("view_lat"))return;
            rotationUnlocked=prefs().getBoolean("view_rotate",false);
            readyMap.getUiSettings().setRotateGesturesEnabled(rotationUnlocked);
            readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(
                new org.maplibre.android.camera.CameraPosition.Builder()
                .target(new LatLng(Double.parseDouble(prefs().getString("view_lat","40.6")),Double.parseDouble(prefs().getString("view_lon","-67.5"))))
                .zoom(Double.parseDouble(prefs().getString("view_zoom","7")))
                .bearing(Double.parseDouble(prefs().getString("view_bearing","0"))).tilt(0).build()));
            updateCompass();
        }catch(Exception e){logDebug("Restore view "+e);}
    }
    private void createDeliveryPanel(FrameLayout frame){
        rootFrame=frame;
        rowDp=prefs().getInt("row_dp",56);fontSp=prefs().getInt("font_sp",18);
        panelDp=prefs().getInt("panel_dp",0);panelCollapsed=prefs().getBoolean("panel_collapsed",false);
        deliveryPanel=new LinearLayout(this);deliveryPanel.setOrientation(LinearLayout.VERTICAL);
        deliveryPanel.setBackgroundColor(Color.WHITE);
        deliveryScroll=new android.widget.ScrollView(this);
        deliveryRows=new LinearLayout(this);deliveryRows.setOrientation(LinearLayout.VERTICAL);
        deliveryScroll.addView(deliveryRows);deliveryPanel.addView(deliveryScroll,new LinearLayout.LayoutParams(-1,0,1));
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(200),-1,Gravity.RIGHT|Gravity.TOP);
        lp.topMargin=0;lp.bottomMargin=0;
        frame.addView(deliveryPanel,lp);
        deliveryGrab=new TextView(this);deliveryGrab.setText("⋮");deliveryGrab.setTextSize(28);deliveryGrab.setGravity(Gravity.CENTER);
        deliveryGrab.setTextColor(Color.WHITE);deliveryGrab.setBackgroundColor(0xFF34434F);
        FrameLayout.LayoutParams gp=new FrameLayout.LayoutParams(dp(36),dp(100),Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        frame.addView(deliveryGrab,gp);wireGrab(deliveryGrab);
        createMoveBar(frame);
        deliveryPanel.setVisibility(android.view.View.GONE);deliveryGrab.setVisibility(android.view.View.GONE);
        frame.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,orr,ob)->{if(r-l!=orr-ol || b-t!=ob-ot)layoutDeliveryPanel();});
    }
    private void layoutDeliveryPanel(){
        if(rootFrame==null || deliveryPanel==null)return;
        int w=rootFrame.getWidth();if(w<=0)return;
        int width=Math.min(Math.max(dp(140),panelDp==0?(int)(w*.22):dp(panelDp)),Math.max(dp(140),w-dp(245)));
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)deliveryPanel.getLayoutParams();lp.width=width;deliveryPanel.setLayoutParams(lp);
        FrameLayout.LayoutParams gp=(FrameLayout.LayoutParams)deliveryGrab.getLayoutParams();gp.rightMargin=panelCollapsed?0:width;deliveryGrab.setLayoutParams(gp);
        deliveryPanel.setVisibility(deliveryRoute!=null&&!panelCollapsed?android.view.View.VISIBLE:android.view.View.GONE);
        deliveryGrab.setVisibility(deliveryRoute!=null?android.view.View.VISIBLE:android.view.View.GONE);
        if(moveBar!=null){FrameLayout.LayoutParams bp=(FrameLayout.LayoutParams)moveBar.getLayoutParams();bp.rightMargin=panelCollapsed?0:width;moveBar.setLayoutParams(bp);moveBar.setVisibility(deliveryRoute==null?android.view.View.GONE:android.view.View.VISIBLE);updateMoveButtons();}
    }
    private void wireGrab(android.view.View v){
        v.setOnTouchListener(new android.view.View.OnTouchListener(){
            float x,y;int start;boolean moved,wasCollapsed;
            public boolean onTouch(android.view.View view,android.view.MotionEvent e){
                switch(e.getActionMasked()){
                case android.view.MotionEvent.ACTION_DOWN:
                    x=e.getRawX();y=e.getRawY();start=deliveryPanel.getWidth();moved=false;wasCollapsed=panelCollapsed;return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    float delta=e.getRawX()-x;
                    if(!moved && Math.abs(e.getRawY()-y)>dp(12) && Math.abs(delta)<dp(10))return false;
                    if(Math.abs(delta)>dp(8))moved=true;
                    if(moved){int width=(wasCollapsed?dp(36):start)-(int)delta;
                        panelCollapsed=width<dp(100);
                        if(!panelCollapsed)panelDp=Math.round(Math.max(dp(140),width)/getResources().getDisplayMetrics().density);
                        layoutDeliveryPanel();}
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    if(!moved && view==deliveryGrab)panelCollapsed=!panelCollapsed;
                    prefs().edit().putInt("panel_dp",panelDp).putBoolean("panel_collapsed",panelCollapsed).apply();layoutDeliveryPanel();return true;
                case android.view.MotionEvent.ACTION_CANCEL:return true;
                }return true;
            }
        });
    }
    private void populateDelivery(JSONObject route,String slot){
        String key=slot+"_"+route.optString("date","")+"_"+Integer.toHexString(route.optJSONArray("stops").toString().hashCode());
        boolean same=key.equals(deliveryKey);
        deliveryRoute=route;deliveryKey=key;
        nextStop=skipDeleted(route.optJSONArray("stops"),prefs().getInt("next_"+key,0));
        renderDeliveryRows(same?deliveryScroll.getScrollY():prefs().getInt("scroll_"+key,0));
        layoutDeliveryPanel();
    }
    private String displayAddress(String full){
        String[] parts=full.split(",");
        if(parts.length<2)return full;
        String street=parts[0].trim();
        String town=parts[1].trim().replaceFirst("(?i)\\s+MA(?:\\s+\\d{5}(?:-\\d{4})?)?$","").replaceFirst("\\s+\\d{5}(?:-\\d{4})?$","");
        return street+"\n"+town;
    }
    private void renderDeliveryRows(int scroll){
        if(deliveryRoute==null)return;
        JSONArray stops=moveOriginal!=null?moveStops:deliveryRoute.optJSONArray("stops");
        deliveryRows.removeAllViews();
        for(int i=0;i<stops.length();i++){
            final int index=i;JSONObject stop=stops.optJSONObject(i);
            LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
            TextView number=new TextView(this);number.setText(String.valueOf(i+1));number.setTextColor(Color.WHITE);number.setBackgroundColor(moveOriginal!=null&&i==moveIndex?0xFF8545B5:stopColor(stop,0xFF34434F));number.setGravity(Gravity.CENTER);
            row.addView(number,new LinearLayout.LayoutParams(dp(36),-1));wireGrab(number);
            TextView address=new TextView(this);address.setText(displayAddress(stop.optString("address")));address.setTextColor(Color.BLACK);
            address.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);address.setTextSize(fontSp);
            address.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);address.setPadding(dp(6),dp(6),dp(8),dp(6));address.setMinHeight(dp(rowDp));
            address.setBackgroundColor(moveOriginal!=null&&i==moveIndex?0xFFE0C8F5:stop.optBoolean("deleted")?0xFFFCE1E1:Color.WHITE);
            if(stop.optBoolean("deleted")){address.setTextColor(0xFFBC2222);address.setPaintFlags(address.getPaintFlags()|Paint.STRIKE_THRU_TEXT_FLAG);}
            row.addView(address,new LinearLayout.LayoutParams(0,-2,1));
            address.setOnClickListener(v->selectDelivery(index,false));
            address.setOnLongClickListener(v->{deliveryOptions(index);return true;});
            deliveryRows.addView(row,new LinearLayout.LayoutParams(-1,-2));
            android.view.View line=new android.view.View(this);line.setBackgroundColor(0xFFCCCCCC);deliveryRows.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
        }
        android.view.View end=new android.view.View(this);end.setBackgroundColor(0xFFC52C2C);deliveryRows.addView(end,new LinearLayout.LayoutParams(-1,dp(7)));
        deliveryScroll.post(()->deliveryScroll.scrollTo(0,scroll));
    }

    private final android.os.Handler navHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.ArrayList<android.view.View> floatingViews=new java.util.ArrayList<>();
    private String navAddress="";
    private boolean navActive=false, mapsPrepared=false, showingGoogle=false;
    private boolean viewingOsmLocation=false;
    private void clearOsmLocation(){
        try{
            android.content.Intent i=new android.content.Intent("net.osmand.osmandapidemo.CLEAR_LOCATION_SILENT");
            i.setPackage("net.osmand.osmandapidemo");
            sendBroadcast(i);
        }catch(Exception e){logDebug("OsmAnd marker clear "+e);}
        viewingOsmLocation=false;
    }
    private void viewInOsmAnd(JSONObject stop){
        try{
            JSONObject payload=new JSONObject();
            payload.put("address",stop.getString("address"));
            payload.put("lat",stop.getDouble("lat"));
            payload.put("lon",stop.getDouble("lon"));
            payload.put("zoom",20);
            android.content.Intent i=new android.content.Intent("net.osmand.osmandapidemo.SHOW_ROUTE");
            i.setClassName("net.osmand.osmandapidemo","main.java.net.osmand.osmandapidemo.MainActivity");
            i.putExtra("command","show_location");
            i.putExtra("location_json",payload.toString());
            viewingOsmLocation=true;
            startActivity(i);
        }catch(Exception e){viewingOsmLocation=false;logDebug("OsmAnd location "+e);Toast.makeText(this,"Unable to open OsmAnd Location Manager",Toast.LENGTH_LONG).show();}
    }
    private void launchDestination(JSONObject stop) throws Exception {
        clearOsmLocation();
        navHandler.removeCallbacksAndMessages(null);
        navAddress=stop.getString("address").replaceFirst("\\s+\\d{5}(?:-\\d{4})?\\s*$","").trim();
        String lat=String.valueOf(stop.getDouble("lat")),lon=String.valueOf(stop.getDouble("lon"));
        android.content.Intent osm=new android.content.Intent(android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse("osmand.api://navigate?dest_lat="+lat+"&dest_lon="+lon+"&dest_name="+android.net.Uri.encode(navAddress)+"&profile=car&force=1"));
        osm.setPackage("net.osmand");
        navActive=true;mapsPrepared=false;showingGoogle=false;
        if(android.provider.Settings.canDrawOverlays(this))showFloating();
        else Toast.makeText(this,"Enable floating controls in Navigation settings",Toast.LENGTH_LONG).show();
        if(prefs().getBoolean("prepare_google",true)){
            try{
                android.content.Intent g=new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse("https://maps.google.com/maps?daddr="+lat+","+lon+"&dirflg=d"));
                g.setPackage("com.google.android.apps.maps");startActivity(g);mapsPrepared=true;showingGoogle=true;
            }catch(Exception e){logDebug("Google launch "+e);}
        }
        Runnable go=()->{try{startActivity(osm);showingGoogle=false;navHandler.postDelayed(()->{if(!navActive)return;try{android.content.Intent center=new android.content.Intent("net.osmand.osmandapidemo.CENTER_MY_POSITION");center.setPackage("net.osmand.osmandapidemo");sendBroadcast(center);}catch(Exception e){logDebug("OsmAnd center "+e);}},700);}catch(Exception e){logDebug("OsmAnd launch "+e);Toast.makeText(this,"OsmAnd launch failed",Toast.LENGTH_LONG).show();}};
        if(mapsPrepared)navHandler.postDelayed(go,prefs().getInt("nav_delay",250));else go.run();
    }
    private void hideFloating(){
        android.view.WindowManager wm=(android.view.WindowManager)getSystemService(WINDOW_SERVICE);
        for(android.view.View v:floatingViews)try{wm.removeViewImmediate(v);}catch(Exception ignored){}
        floatingViews.clear();
    }
    private void showFloating(){
        hideFloating();
        if((!navActive&&!viewingOsmLocation)||!android.provider.Settings.canDrawOverlays(this))return;
        if(prefs().getBoolean("float_list",true))addFloating("list","LIST",()->{
            android.content.Intent i=new android.content.Intent(this,MainActivity.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        });
        if(navActive&&prefs().getBoolean("float_address",true))addFloating("address",navAddress,()->{
            if(!mapsPrepared)return;
            String pkg=showingGoogle?"net.osmand":"com.google.android.apps.maps";
            android.content.Intent i=getPackageManager().getLaunchIntentForPackage(pkg);
            if(i!=null)try{i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);showingGoogle=!showingGoogle;}catch(Exception e){logDebug("FOB toggle "+e);}
        });
    }
    private void cancelNavigation(){
        navHandler.removeCallbacksAndMessages(null);navActive=false;mapsPrepared=false;hideFloating();
        String result=NavigationStopListener.stopNavigation();logDebug("NAV STOP "+result);
        Toast.makeText(this,result,Toast.LENGTH_LONG).show();
    }
    private void addFloating(String key,String value,Runnable click){
        android.view.WindowManager wm=(android.view.WindowManager)getSystemService(WINDOW_SERVICE);
        TextView t=new TextView(this);t.setText(value);t.setTextColor(0xFFFF0000);t.setTypeface(null,android.graphics.Typeface.BOLD);
        t.setTextSize(prefs().getInt("float_size_"+key,20));t.setPadding(dp(8),dp(8),dp(8),dp(8));t.setMaxWidth(getResources().getDisplayMetrics().widthPixels-dp(16));
        android.view.WindowManager.LayoutParams p=new android.view.WindowManager.LayoutParams(-2,-2,android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,android.graphics.PixelFormat.TRANSLUCENT);
        t.measure(android.view.View.MeasureSpec.makeMeasureSpec(t.getMaxWidth(),android.view.View.MeasureSpec.AT_MOST),android.view.View.MeasureSpec.makeMeasureSpec(0,android.view.View.MeasureSpec.UNSPECIFIED));
        int width=getResources().getDisplayMetrics().widthPixels,height=getResources().getDisplayMetrics().heightPixels;
        int defaultX=Math.max(0,width-t.getMeasuredWidth()- (key.equals("list")?Math.round(width*0.055f):0));
        p.gravity=Gravity.TOP|Gravity.LEFT;p.x=prefs().getInt("float_x_"+key,defaultX);p.y=prefs().getInt("float_y_"+key,key.equals("list")?Math.round(height*0.19f):dp(4));
        t.setOnTouchListener(new android.view.View.OnTouchListener(){
            float x,y;int ox,oy;boolean moved,held;
            final Runnable hold=()->{if(!moved){held=true;cancelNavigation();}};
            public boolean onTouch(android.view.View v,android.view.MotionEvent e){
                switch(e.getActionMasked()){
                    case android.view.MotionEvent.ACTION_DOWN:x=e.getRawX();y=e.getRawY();ox=p.x;oy=p.y;moved=false;held=false;navHandler.postDelayed(hold,android.view.ViewConfiguration.getLongPressTimeout());return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if(held)return true;
                        if(Math.abs(e.getRawX()-x)+Math.abs(e.getRawY()-y)>dp(8)){moved=true;navHandler.removeCallbacks(hold);}
                        if(moved){p.x=Math.max(0,Math.min(getResources().getDisplayMetrics().widthPixels-t.getWidth(),ox+(int)(e.getRawX()-x)));p.y=Math.max(0,Math.min(getResources().getDisplayMetrics().heightPixels-t.getHeight(),oy+(int)(e.getRawY()-y)));wm.updateViewLayout(t,p);}return true;
                    case android.view.MotionEvent.ACTION_UP:
                        navHandler.removeCallbacks(hold);if(held)return true;
                        if(moved)prefs().edit().putInt("float_x_"+key,p.x).putInt("float_y_"+key,p.y).apply();else click.run();return true;
                    case android.view.MotionEvent.ACTION_CANCEL:navHandler.removeCallbacks(hold);return true;
                }return false;
            }
        });
        try{wm.addView(t,p);floatingViews.add(t);}catch(Exception e){logDebug("FOB "+e);}
    }
    private void showNavigationSettings(){
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(16),dp(8),dp(16),dp(8));
        String[] keys={"native_nav","prepare_google","float_list","float_address"};
        String[] names={"Native navigation (off = Tasker)","Prepare Google Maps","Floating LIST","Floating address"};
        for(int n=0;n<keys.length;n++){String key=keys[n];android.widget.CheckBox b=new android.widget.CheckBox(this);b.setText(names[n]);b.setChecked(prefs().getBoolean(key,true));b.setOnCheckedChangeListener((v,on)->prefs().edit().putBoolean(key,on).apply());panel.addView(b);}
        TextView delay=new TextView(this);delay.setText("Google launch delay: "+prefs().getInt("nav_delay",250)+" ms");panel.addView(delay);
        android.widget.SeekBar bar=new android.widget.SeekBar(this);bar.setMax(40);bar.setProgress(prefs().getInt("nav_delay",250)/50);panel.addView(bar);
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(android.widget.SeekBar b,int p,boolean u){prefs().edit().putInt("nav_delay",p*50).apply();delay.setText("Google launch delay: "+p*50+" ms");}public void onStartTrackingTouch(android.widget.SeekBar b){}public void onStopTrackingTouch(android.widget.SeekBar b){}});
        for(String key:new String[]{"list","address"}){
            TextView label=new TextView(this);label.setText(key+" text size: "+prefs().getInt("float_size_"+key,20));panel.addView(label);
            android.widget.SeekBar size=new android.widget.SeekBar(this);size.setMax(36);size.setProgress(prefs().getInt("float_size_"+key,20)-12);panel.addView(size);
            size.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(android.widget.SeekBar b,int p,boolean u){prefs().edit().putInt("float_size_"+key,p+12).apply();label.setText(key+" text size: "+(p+12));}public void onStartTrackingTouch(android.widget.SeekBar b){}public void onStopTrackingTouch(android.widget.SeekBar b){}});
        }
        Button permission=new Button(this);permission.setText("Allow display over other apps");panel.addView(permission);permission.setOnClickListener(v->startActivity(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,android.net.Uri.parse("package:"+getPackageName()))));
        Button access=new Button(this);access.setText("Allow notification access (stop navigation)");panel.addView(access);access.setOnClickListener(v->startActivity(new android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);scroll.addView(panel);
        new android.app.AlertDialog.Builder(this).setTitle("Navigation settings").setView(scroll).setPositiveButton("Done",null).show();
    }

    private JSONObject relocatingRoute;
    private int relocatingIndex=-1;
    private boolean selectingAccess=false, selectingKnownAddress=false;
    private int stopColor(JSONObject s,int normal){
        return s.optBoolean("deleted")?0xFFC52C2C:s.optBoolean("added")?0xFFE88A19:s.optBoolean("edited")?0xFF8545B5:normal;
    }
    private int skipDeleted(JSONArray stops,int n){
        while(n<stops.length()&&stops.optJSONObject(n).optBoolean("deleted"))n++;
        return n;
    }
    private void editError(Exception e){Toast.makeText(this,e.getMessage(),Toast.LENGTH_LONG).show();}
    private JSONObject currentForEdit(JSONObject expected)throws Exception{
        JSONObject route=RouteInstaller.validate(new String(RouteInstaller.file(this,expected.getString("route")).readFully(),StandardCharsets.UTF_8));
        if(!route.toString().equals(expected.toString()))throw new Exception("Route changed; reopen delivery options");
        return route;
    }
    private void rememberEdit(JSONObject route)throws Exception{
        JSONArray stops=route.getJSONArray("stops");
        if(!route.has("office_stops")){
            JSONArray base=new JSONArray();
            for(int i=0;i<stops.length();i++)if(!stops.getJSONObject(i).optBoolean("added"))base.put(new JSONObject(stops.getJSONObject(i).toString()));
            route.put("office_stops",base);
        }
        JSONArray history=route.optJSONArray("edit_history");if(history==null)history=new JSONArray();
        JSONArray bounded=new JSONArray();
        for(int i=Math.max(0,history.length()-19);i<history.length();i++)bounded.put(history.get(i));
        bounded.put(new JSONObject().put("stops",new JSONArray(stops.toString())).put("next",nextStop).put("legs",route.getJSONArray("legs")).put("shaping_points",shapes(route)).put("provider",route.getString("provider")));if(!route.has("original_provider"))route.put("original_provider",route.getString("provider"));
        route.put("edit_history",bounded).put("original_legs",originalLegs(route));
    }
    private JSONObject officeLeg(JSONObject route,JSONObject a,JSONObject b)throws Exception{
        JSONArray base=route.optJSONArray("office_stops");
        if(base!=null){
            List<JSONObject> nodes=new ArrayList<>();JSONObject shop=route.optJSONObject("shop");if(shop!=null)nodes.add(shop);
            for(int i=0;i<base.length();i++)nodes.add(base.getJSONObject(i));if(shop!=null)nodes.add(shop);
            JSONArray legs=originalLegs(route);
            for(int i=0;i+1<nodes.size()&&i<legs.length();i++)if(sameOfficePoint(a,nodes.get(i))&&sameOfficePoint(b,nodes.get(i+1)))return legs.getJSONObject(i);
        }
        return draftLeg(a,b);
    }
    private boolean sameOfficePoint(JSONObject a,JSONObject b){return a.optDouble("lat")==b.optDouble("lat")&&a.optDouble("lon")==b.optDouble("lon");}
    private void saveEdited(JSONObject route,JSONArray stops,int next)throws Exception{saveEdited(route,stops,next,null,null);}
    private void saveEdited(JSONObject route,JSONArray stops,int next,JSONArray restored,String provider)throws Exception{
        cancelRouting();
        if(stops.length()==0)throw new Exception("Keep at least one delivery; mark the last delivery deleted instead");
        JSONArray legs=new JSONArray();List<JSONObject> nodes=new ArrayList<>();
        JSONObject shop=route.optJSONObject("shop");if(shop!=null)nodes.add(shop);
        for(int i=0;i<stops.length();i++)nodes.add(stops.getJSONObject(i));if(shop!=null)nodes.add(shop);
        for(int i=0;i<nodes.size()-1;i++)legs.put(officeLeg(route,nodes.get(i),nodes.get(i+1)));
        route.put("shaping_points",keepShapes(route,stops));
        if(restored==null){for(int i=0;i<legs.length();i++)if(!orderedShapes(route,i).isEmpty())legs.put(i,draftLeg(nodes.get(i),nodes.get(i+1)));}
        if(restored==null&&hasDeleted(stops))legs=activeDraftLegs(route,stops);
        route.put("stops",stops).put("legs",restored==null?legs:restored);if(hasDeleted(stops)){route.put("legs",activeDraftLegs(route,stops));route.put("deleted_routing_version",1);}if(provider!=null)route.put("provider",provider);updateRouteSummary(route);
        String raw=route.toString();RouteInstaller.validate(raw);
        String slot=route.getString("route");android.util.AtomicFile file=RouteInstaller.file(this,slot);
        java.io.FileOutputStream out=file.startWrite();
        try{out.write(raw.getBytes(StandardCharsets.UTF_8));file.finishWrite(out);}catch(Exception e){file.failWrite(out);throw e;}
        String key=slot+"_"+route.optString("date","")+"_"+Integer.toHexString(stops.toString().hashCode());
        prefs().edit().putInt("next_"+key,skipDeleted(stops,Math.max(0,Math.min(next,stops.length())))).putInt("scroll_"+key,deliveryScroll.getScrollY()).apply();
        org.maplibre.android.camera.CameraPosition camera=readyMap.getCameraPosition();boolean rotate=rotationUnlocked;
        showSavedRoute(slot);rotationUnlocked=rotate;readyMap.getUiSettings().setRotateGesturesEnabled(rotate);
        readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(camera));updateCompass();saveView();
        if(prefs().getBoolean("routing_auto",true)&&(restored==null||!completeGeometry(restored)))requestRouting();
    }
    private android.content.SharedPreferences roadAccessDb(){return getSharedPreferences("known_good_road_access",MODE_PRIVATE);}
    private static final int ACCESS_BACKUP_PERMISSION=7822;
    private boolean accessBackupReady=false;
    private boolean accessBackupAsked=false;
    private android.util.AtomicFile roadAccessBackup(){
        return new android.util.AtomicFile(new java.io.File(new java.io.File(Environment.getExternalStorageDirectory(),"OO Map App"),"known_good_road_access.json"));
    }
    private boolean accessStorageGranted(){return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED;}
    private void initializeAccessBackup(){
        if(accessBackupReady)return;
        if(!accessStorageGranted()){
            if(!accessBackupAsked){accessBackupAsked=true;requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},ACCESS_BACKUP_PERMISSION);}
            return;
        }
        try{
            android.content.SharedPreferences db=roadAccessDb();
            if(!db.getBoolean("_initialized",false)){
                android.content.SharedPreferences.Editor edit=db.edit();
                if(db.getAll().isEmpty()){
                    byte[] bytes=null;
                    try{bytes=roadAccessBackup().readFully();}catch(java.io.FileNotFoundException e){
                        java.io.File base=roadAccessBackup().getBaseFile();
                        if(base.exists()||new java.io.File(base.getPath()+".bak").exists())throw e;
                    }
                    if(bytes!=null){
                        JSONObject root=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
                        if(root.getInt("version")!=1)throw new Exception("Unsupported road access backup version");
                        JSONObject entries=root.getJSONObject("entries");
                        java.util.Iterator<String> keys=entries.keys();
                        while(keys.hasNext()){
                            String key=keys.next();String[] pair=key.split(",",-1);
                            if(pair.length!=2||!validRoadAccess(Double.parseDouble(pair[0]),Double.parseDouble(pair[1])))throw new Exception("Invalid delivery key");
                            JSONObject entry=entries.getJSONObject(key);
                            if(!validRoadAccess(entry.getDouble("lat"),entry.getDouble("lon")))throw new Exception("Invalid access point");
                            edit.putString(key,entry.toString());
                        }
                        if(!edit.putBoolean("_initialized",true).commit())throw new Exception("Restore write failed");
                        Toast.makeText(this,"Restored "+entries.length()+" saved road access points",Toast.LENGTH_LONG).show();
                    }
                }
                if(!db.getBoolean("_initialized",false)&&!edit.putBoolean("_initialized",true).commit())throw new Exception("Database initialization failed");
            }
            accessBackupReady=true;
            backupRoadAccess();
        }catch(Exception e){logDebug("ROAD ACCESS RESTORE FAILED "+e);Toast.makeText(this,"Road access backup could not be restored; existing backup preserved",Toast.LENGTH_LONG).show();}
    }
    private void backupRoadAccess(){
        if(!accessBackupReady||!accessStorageGranted()){
            Toast.makeText(this,"Road access backup unavailable; saved internally",Toast.LENGTH_LONG).show();return;
        }
        android.util.AtomicFile file=roadAccessBackup();java.io.FileOutputStream out=null;
        try{
            JSONObject entries=new JSONObject();
            for(java.util.Map.Entry<String,?> e:roadAccessDb().getAll().entrySet()){
                if(e.getValue() instanceof String)entries.put(e.getKey(),new JSONObject((String)e.getValue()));
            }
            JSONObject root=new JSONObject().put("version",1).put("entries",entries);
            java.io.File parent=file.getBaseFile().getParentFile();
            if(!parent.isDirectory()&&!parent.mkdirs())throw new Exception("Cannot create backup directory");
            out=file.startWrite();out.write(root.toString(2).getBytes(StandardCharsets.UTF_8));file.finishWrite(out);out=null;
            logDebug("ROAD ACCESS BACKUP "+entries.length());
        }catch(Exception e){if(out!=null)file.failWrite(out);logDebug("ROAD ACCESS BACKUP FAILED "+e);Toast.makeText(this,"Road access backup failed; saved internally",Toast.LENGTH_LONG).show();}
    }
    private String roadAccessKey(JSONObject stop)throws Exception{
        return String.format(Locale.US,"%.5f,%.5f",stop.getDouble("lat"),stop.getDouble("lon"));
    }
    private boolean validRoadAccess(double lat,double lon){return Double.isFinite(lat)&&Double.isFinite(lon)&&Math.abs(lat)<=90&&Math.abs(lon)<=180;}
    private int applyKnownRoadAccess(JSONObject route)throws Exception{
        JSONArray stops=route.getJSONArray("stops");int count=0;boolean[] affected=new boolean[route.getJSONArray("legs").length()];
        int offset=route.optJSONObject("shop")==null?0:1;
        for(int i=0;i<stops.length();i++){
            JSONObject stop=stops.getJSONObject(i);
            if(stop.has("access_lat")&&stop.has("access_lon"))continue;
            String raw=roadAccessDb().getString(roadAccessKey(stop),null);if(raw==null)continue;
            JSONObject entry;try{entry=new JSONObject(raw);}catch(Exception e){continue;}
            double lat=entry.optDouble("lat"),lon=entry.optDouble("lon");if(!validRoadAccess(lat,lon))continue;
            stop.put("access_lat",lat).put("access_lon",lon);count++;
            int node=i+offset;if(node>0)affected[node-1]=true;if(node<affected.length)affected[node]=true;
            logDebug("KNOWN ROAD ACCESS "+stop.optString("address")+" "+lat+","+lon);
        }
        if(count>0){
            JSONArray legs=route.getJSONArray("legs"),kept=new JSONArray(),old=shapes(route);
            List<JSONObject> nodes=shapeNodes(route,stops);
            if(hasDeleted(stops))route.put("legs",activeDraftLegs(route,stops));else for(int i=0;i<affected.length;i++)if(affected[i])legs.put(i,draftLeg(nodes.get(i),nodes.get(i+1)));
            for(int i=0;i<old.length();i++){JSONObject shape=old.getJSONObject(i);int leg=shape.optInt("leg",-1);if(leg<0||leg>=affected.length||!affected[leg])kept.put(shape);}
            route.put("shaping_points",kept);updateRouteSummary(route);
        }
        return count;
    }
    // Keep the original map selection and optional current-route move, but update only the live SQLite store.
    private String knownAddressText(String raw){
        int bullet=raw.indexOf("•");
        return (bullet>=0?raw.substring(0,bullet):raw).trim();
    }
    private String locationText(double lat,double lon){return String.format(Locale.US,"%.7f, %.7f",lat,lon);}
    private void routeOnlyKnownAddress(JSONObject expected,int index,String address,LatLng point,String reason){
        new android.app.AlertDialog.Builder(this).setTitle("Current route only")
            .setMessage(address+"\n\n"+reason+"\n\nNo production database changes will be made. Move the current marker only?\n"+locationText(point.getLatitude(),point.getLongitude()))
            .setNegativeButton("Cancel",null).setPositiveButton("Move marker",(d,w)->modifyStop(expected,index,"location",null,point,0)).show();
    }
    private void confirmKnownAddress(JSONObject expected,int index,LatLng point){
        try{
            JSONObject stop=currentForEdit(expected).getJSONArray("stops").getJSONObject(index);
            ProductionLocationStore.validateCoordinates(point.getLatitude(),point.getLongitude());
            String address=knownAddressText(stop.getString("address"));
            if(stop.optBoolean("added")||address.isEmpty()){
                routeOnlyKnownAddress(expected,index,address,point,"This stop was added to the route or has no ticket address.");return;
            }
            if(!accessStorageGranted())throw new Exception("Storage permission required to access the live production database. Grant Files permission and retry.");
            android.app.ProgressDialog wait=android.app.ProgressDialog.show(this,"Known-good database","Finding the exact production address…",true,false);
            new Thread(()->{
                try{
                    ProductionLocationStore.Match match=ProductionLocationStore.find(address);
                    runOnUiThread(()->{
                        wait.dismiss();if(isFinishing()||isDestroyed())return;
                        if(expected!=deliveryRoute){editError(new Exception("Route changed; reopen delivery options"));return;}
                        try{
                            currentForEdit(expected);
                            if(match.entry==null){routeOnlyKnownAddress(expected,index,address,point,match.reason);return;}
                            ProductionLocationStore.Entry e=match.entry;
                            android.widget.CheckBox move=new android.widget.CheckBox(this);move.setText("Update current delivery marker");move.setChecked(true);
                            String message="Ticket: "+address+"\nKnown good #"+e.id+": "+e.address+"\nAliases: "+e.aliases.stream().filter(a->!a.equals(e.address)).count()
                                +"\n\nSaved: "+locationText(e.lat,e.lon)+"\nNew: "+locationText(point.getLatitude(),point.getLongitude())
                                +"\n\nThis updates that record and its aliases for future deliveries. Other records, even at the same coordinates, are unchanged."
                                +"\nA verified permanent backup will be made before the edit. Route undo does not undo this database change.";
                            if(Math.abs(stop.getDouble("lat")-e.lat)>0.00001||Math.abs(stop.getDouble("lon")-e.lon)>0.00001)
                                message+="\n\nNote: the current route marker differs from the saved database location.";
                            boolean outside=ProductionLocationStore.outsideServiceRegion(point.getLatitude(),point.getLongitude());
                            if(outside)message+="\n\nAUTHORIZATION REQUIRED: the selected coordinates are outside the ordinary service region. Confirm this exact delivery point.";
                            new android.app.AlertDialog.Builder(this).setTitle(outside?"Authorization required — known good":"Update Known Good — LIVE PRODUCTION")
                                .setMessage(message).setView(move).setNegativeButton("Cancel",null)
                                .setPositiveButton(outside?"Override and save":"Save",(d,w)->saveKnownAddress(expected,index,address,e,point,move.isChecked(),outside)).show();
                        }catch(Exception ex){editError(ex);}
                    });
                }catch(Exception ex){runOnUiThread(()->{wait.dismiss();if(!isFinishing()&&!isDestroyed())showKnownAddressError("Cannot read the production database",ex);});}
            },"known-good-lookup").start();
        }catch(Exception e){showKnownAddressError("Cannot prepare the database update",e);}
    }
    private void showKnownAddressError(String title,Exception e){
        logDebug("KNOWN GOOD ERROR "+e);
        new android.app.AlertDialog.Builder(this).setTitle(title).setMessage((e.getMessage()==null?e.toString():e.getMessage())
            +"\n\nUse Change marker location for a route-only correction. Check the live database before retrying a failed permanent save.")
            .setPositiveButton("OK",null).show();
    }
    private void saveKnownAddress(JSONObject expected,int index,String address,ProductionLocationStore.Entry entry,LatLng point,boolean move,boolean operatorAuthorized){
        try{
            if(expected!=deliveryRoute)throw new Exception("Route changed; reopen delivery options");
            currentForEdit(expected);
            String routeName=expected.optString("list_name",expected.optString("route"));
            android.app.ProgressDialog wait=android.app.ProgressDialog.show(this,"Saving known-good location","Verifying permanent backup and saving one record…",true,false);
            new Thread(()->{
                try{
                    // Re-read the saved route before the database write; the DB transaction independently rechecks identity.
                    currentForEdit(expected);
                    ProductionLocationStore.Saved saved=ProductionLocationStore.relocate(address,entry,point.getLatitude(),point.getLongitude(),routeName,index+1,operatorAuthorized);
                    runOnUiThread(()->{
                        wait.dismiss();
                        logDebug("PRODUCTION KNOWN GOOD #"+saved.id+" "+(saved.changed?"UPDATED":"ALREADY SAVED")+" "+locationText(point.getLatitude(),point.getLongitude()));
                        if(isFinishing()||isDestroyed())return;
                        boolean moved=false;
                        if(move&&expected==deliveryRoute)moved=modifyStop(expected,index,"location",null,point,0);
                        String message=saved.changed?"Production database updated: #"+saved.id+"\n"+entry.address+"\nVerified backup and edit history saved.":"Coordinates already match known-good #"+saved.id+". No database write was needed.";
                        if(move)message+=moved?"\n\nCurrent delivery marker updated.":"\n\nDatabase result retained, but the current route marker was not updated. Reopen the route and use Change marker location.";
                        else message+="\n\nCurrent route marker left unchanged.";
                        new android.app.AlertDialog.Builder(this).setTitle(saved.changed?"Known-good location saved":"Known-good location unchanged")
                            .setMessage(message).setPositiveButton("OK",null).show();
                    });
                }catch(Exception ex){runOnUiThread(()->{wait.dismiss();if(!isFinishing()&&!isDestroyed())showKnownAddressError("Production save not confirmed",ex);});}
            },"known-good-save").start();
        }catch(Exception e){showKnownAddressError("Cannot save the production correction",e);}
    }
    private boolean modifyStop(JSONObject expected,int index,String action,String address,LatLng point,int target){
        try{
            JSONObject route=currentForEdit(expected);rememberEdit(route);
            JSONArray old=route.getJSONArray("stops"),stops=new JSONArray();JSONObject s=old.getJSONObject(index);
            int next=nextStop;
            if(action.equals("delete"))s.put("deleted",true);
            if(action.equals("restore"))s.remove("deleted");
            if(action.equals("address"))s.put("address",address).put("edited",true);
            if(action.equals("location"))s.put("lat",point.getLatitude()).put("lon",point.getLongitude()).put("edited",true).put("relocated",true);
            if(action.equals("access")){
                if(!validRoadAccess(point.getLatitude(),point.getLongitude()))throw new Exception("Invalid road access coordinates");
                s.put("access_lat",point.getLatitude()).put("access_lon",point.getLongitude());
                JSONObject entry=new JSONObject().put("lat",point.getLatitude()).put("lon",point.getLongitude()).put("address",s.optString("address")).put("updated",System.currentTimeMillis());
                if(!roadAccessDb().edit().putString(roadAccessKey(s),entry.toString()).putBoolean("_initialized",true).commit())throw new Exception("Could not save known road access");
                backupRoadAccess();
            }
            if(action.equals("turn"))s.put("turn_at_delivery",!s.optBoolean("turn_at_delivery"));
            if(action.equals("reset_routing")){
                if(!roadAccessDb().edit().remove(roadAccessKey(s)).putBoolean("_initialized",true).commit())throw new Exception("Could not remove known road access");
                backupRoadAccess();
                s.remove("access_lat");s.remove("access_lon");s.remove("turn_at_delivery");
            }
            if(action.equals("access")||action.equals("turn")||action.equals("reset_routing")){
                JSONArray kept=new JSONArray(),oldShapes=shapes(route);int node=index+(route.optJSONObject("shop")==null?0:1);
                for(int k=0;k<oldShapes.length();k++){JSONObject shape=oldShapes.getJSONObject(k);int leg=shape.optInt("leg",-1);if(leg!=node-1&&leg!=node)kept.put(shape);}
                route.put("shaping_points",kept);
            }
            if(action.equals("move"))s.put("edited",true);
            for(int i=0;i<old.length();i++)if(i!=index||(!action.equals("remove")&&!action.equals("move")))stops.put(old.get(i));
            if(action.equals("remove")&&index<next)next--;
            if(action.equals("move")){
                JSONArray moved=new JSONArray();for(int i=0;i<=stops.length();i++){if(i==target)moved.put(s);if(i<stops.length())moved.put(stops.get(i));}
                if(next==index)next=target;else{if(index<next)next--;if(target<=next)next++;}
                stops=moved;
            }
            if(action.equals("access")||action.equals("turn")||action.equals("reset_routing")||action.equals("delete")||action.equals("restore")){
                JSONArray legs=activeDraftLegs(route,stops);
                saveEdited(route,stops,next,legs,null);
            }else saveEdited(route,stops,next);
            return true;
        }catch(Exception e){editError(e);return false;}
    }
    private JSONObject moveOriginal;
    private JSONArray moveStops;
    private int moveFrom=-1,moveIndex=-1,moveScroll;
    private LinearLayout moveBar;
    private Button moveUp,moveDown,moveUndo;
    private final android.os.Handler moveHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final OkHttpClient routingClient=new OkHttpClient.Builder().connectTimeout(5,java.util.concurrent.TimeUnit.SECONDS).readTimeout(12,java.util.concurrent.TimeUnit.SECONDS).callTimeout(18,java.util.concurrent.TimeUnit.SECONDS).build();
    private final android.os.Handler routingHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile long routingGeneration=0;
    private okhttp3.Call routingCall;
    private boolean routingDestroyed=false;
    private static class FailedLeg extends Exception {
        final int leg;
        FailedLeg(int leg,String message){super(message);this.leg=leg;}
    }
    private JSONObject explicitShapeRoute;
    private int explicitShapeLeg=-1;
    private Button explicitShapeCancel;
    private void clearExplicitShape(){
        explicitShapeRoute=null;explicitShapeLeg=-1;
        if(explicitShapeCancel!=null){rootFrame.removeView(explicitShapeCancel);explicitShapeCancel=null;}
    }
    private void clearFailedHighlight(){
        if(readyStyle!=null){if(readyStyle.getLayer("failed-leg-line")!=null)readyStyle.removeLayer("failed-leg-line");if(readyStyle.getSource("failed-leg-source")!=null)readyStyle.removeSource("failed-leg-source");}
        if(status!=null)status.setOnClickListener(null);
    }
    private void cancelRouting(){
        clearFailedHighlight();clearExplicitShape();
        routingGeneration++;routingHandler.removeCallbacksAndMessages(null);
        synchronized(routingClient){if(routingCall!=null)routingCall.cancel();routingCall=null;}
    }
    private boolean completeGeometry(JSONArray legs){
        if(legs==null)return false;for(int i=0;i<legs.length();i++){JSONObject l=legs.optJSONObject(i);if(l==null||l.optBoolean("unrouted"))return false;}return true;
    }
    private void requestRouting(){
        if(deliveryRoute==null||routingDestroyed)return;
        cancelRouting();final long generation=routingGeneration;final JSONObject expected=deliveryRoute;
        final int mode=routingMode();final String tt,here; final JSONObject ttOptions=officeOptions("tomtom"),hereOptions=officeOptions("here");
        try{tt=decryptRoutingKey(prefs().getString("tomtom_key",""));here=decryptRoutingKey(prefs().getString("here_key",""));}catch(Exception e){status.setText("Routing keys unavailable");return;}
        status.setText("Calculating route • "+ROUTING_MODES[mode]);
        new Thread(()->{
            String[] providers=mode==0?new String[]{"tomtom"}:mode==1?new String[]{"here"}:mode==2?new String[]{"tomtom","here"}:new String[]{"here","tomtom"};
            String error="No routing provider available";int failed=-1;
            for(String provider:providers){
                try{
                    JSONObject result=calculateOfficeRoute(expected,provider,provider.equals("tomtom")?tt:here,generation,provider.equals("tomtom")?ttOptions:hereOptions);
                    routingHandler.post(()->applyRouting(expected,result,generation));return;
                }catch(Exception e){failed=e instanceof FailedLeg?((FailedLeg)e).leg:-1;error=provider+": "+(e instanceof java.io.IOException?"Network request failed":e.getMessage());}
            }
            final String message=error;final int leg=failed;routingHandler.post(()->{if(generation==routingGeneration&&deliveryRoute==expected)showFailedLeg(expected,leg,message);});
        },"office-routing").start();
    }
    private JSONObject calculateOfficeRoute(JSONObject route,String provider,String key,long generation,JSONObject options)throws Exception{
        if(key.isEmpty())throw new Exception("API key missing");
        options=new JSONObject(options.toString()).put("_restrictions",enabledRestrictions());
        List<JSONObject> nodes=new ArrayList<>();JSONObject shop=route.optJSONObject("shop");if(shop!=null)nodes.add(shop);
        JSONArray stops=route.getJSONArray("stops");for(int i=0;i<stops.length();i++)nodes.add(stops.getJSONObject(i));if(shop!=null)nodes.add(shop);
        if(nodes.size()<2)throw new Exception("At least two route points required");
        List<JSONObject> routingNodes=new ArrayList<>();List<Integer> indexes=new ArrayList<>();
        for(int i=0;i<nodes.size();i++){JSONObject n=nodes.get(i);if(!activeNode(n))continue;JSONObject copy=new JSONObject(n.toString());if(n.has("access_lat")&&n.has("access_lon"))copy.put("lat",n.getDouble("access_lat")).put("lon",n.getDouble("access_lon"));routingNodes.add(copy);indexes.add(i);}
        JSONArray legs=new JSONArray();for(int i=0;i<nodes.size()-1;i++)legs.put(skippedLeg());
        JSONObject routingRoute=new JSONObject(route.toString());JSONArray activeShapes=new JSONArray();
        for(int i=0;i+1<indexes.size();i++)for(JSONObject shape:orderedShapes(route,indexes.get(i)))activeShapes.put(new JSONObject(shape.toString()).put("leg",i));
        routingRoute.put("shaping_points",activeShapes);
        JSONArray activeStops=new JSONArray();for(int i=0;i<stops.length();i++)if(activeNode(stops.getJSONObject(i)))activeStops.put(stops.getJSONObject(i));routingRoute.put("stops",activeStops);
        int start=0;
        for(int i=1;i<routingNodes.size()&&! (activeStops.length()==0);i++){
            if(i==routingNodes.size()-1||routingNodes.get(i).optBoolean("turn_at_delivery")){
                List<JSONObject> segment=new ArrayList<>(routingNodes.subList(start,i+1));
                JSONArray part;try{part=calculateOfficeSegment(routingRoute,segment,provider,key,generation,options,start);}catch(FailedLeg e){throw new FailedLeg(indexes.get(e.leg),e.getMessage());}
                for(int j=0;j<part.length();j++)legs.put(indexes.get(start+j),part.get(j));start=i;
            }
        }
        JSONObject result=new JSONObject(route.toString());
        if(!result.has("original_legs"))result.put("original_legs",route.getJSONArray("legs")).put("office_stops",route.getJSONArray("stops"));
        if(!result.has("original_provider"))result.put("original_provider",route.getString("provider"));
        result.put("provider",provider).put("legs",legs).put("deleted_routing_version",1);updateRouteSummary(result);return RouteInstaller.validate(result.toString());
    }
    private android.util.AtomicFile restrictionBackup(){return new android.util.AtomicFile(new java.io.File(Environment.getExternalStorageDirectory(),"OO Map App/road_restrictions.json"));}
    private synchronized JSONArray roadRestrictions()throws Exception{
        String saved=prefs().getString("road_restrictions",null);
        if(saved!=null)return new JSONArray(saved);
        if(!accessStorageGranted())throw new Exception("Storage permission required to initialize road restrictions");
        android.util.AtomicFile f=restrictionBackup();JSONArray a;
        if(f.getBaseFile().exists()||new java.io.File(f.getBaseFile().getPath()+".bak").exists()){
            JSONObject root=new JSONObject(new String(f.readFully(),StandardCharsets.UTF_8));if(root.getInt("version")!=1)throw new Exception("Unsupported restrictions backup");a=root.getJSONArray("entries");
        }else a=new JSONArray();
        if(!prefs().edit().putString("road_restrictions",a.toString()).commit())throw new Exception("Cannot initialize restrictions");
        return a;
    }
    private JSONArray enabledRestrictions()throws Exception{
        JSONArray a=roadRestrictions(),b=new JSONArray();for(int i=0;i<a.length();i++){JSONObject x=a.getJSONObject(i);if(x.optBoolean("enabled",true))b.put(x);}return b;
    }
    private void saveRestrictions(JSONArray a)throws Exception{
        if(!prefs().edit().putString("road_restrictions",a.toString()).commit())throw new Exception("Cannot save restrictions");
        android.util.AtomicFile f=restrictionBackup();java.io.FileOutputStream out=null;
        try{java.io.File dir=f.getBaseFile().getParentFile();if(!dir.isDirectory()&&!dir.mkdirs())throw new Exception("Cannot create backup folder");out=f.startWrite();out.write(new JSONObject().put("version",1).put("entries",a).toString().getBytes(StandardCharsets.UTF_8));f.finishWrite(out);}
        catch(Exception e){if(out!=null)f.failWrite(out);Toast.makeText(this,"Restrictions saved internally; backup failed",Toast.LENGTH_LONG).show();}
        renderRestrictions(null);requestRouting();
    }
    private boolean sectionSelecting=false;
    private LatLng sectionStart;
    private void startSection(){
        if(readyStyle==null||moveOriginal!=null||relocatingRoute!=null||draftOriginal!=null||shapeDragRoute!=null){Toast.makeText(this,"Complete current edit and open map first",Toast.LENGTH_LONG).show();return;}
        new android.app.AlertDialog.Builder(this).setTitle("Add road section").setMessage("Long press the beginning and then the end of the road section. Both directions will be restricted.").setNegativeButton("Cancel",null).setPositiveButton("Select",(d,w)->{sectionSelecting=true;sectionStart=null;Toast.makeText(this,"Long press beginning of section",Toast.LENGTH_LONG).show();}).show();
    }
    private void selectSectionPoint(LatLng p){
        if(sectionStart==null){sectionStart=p;Toast.makeText(this,"Long press end of section",Toast.LENGTH_LONG).show();return;}
        LatLng a=sectionStart;sectionSelecting=false;sectionStart=null;
        final String key;try{key=decryptRoutingKey(prefs().getString("here_key",""));if(key.isEmpty())throw new Exception("HERE key required to identify section");}catch(Exception e){editError(e);return;}
        Toast.makeText(this,"Retrieving road section",Toast.LENGTH_SHORT).show();
        new Thread(()->{try{
            okhttp3.HttpUrl url=new okhttp3.HttpUrl.Builder().scheme("https").host("router.hereapi.com").addPathSegment("v8").addPathSegment("routes").addQueryParameter("apiKey",key).addQueryParameter("transportMode","car").addQueryParameter("routingMode","short").addQueryParameter("origin",a.getLatitude()+","+a.getLongitude()).addQueryParameter("destination",p.getLatitude()+","+p.getLongitude()).addQueryParameter("return","polyline,summary").addQueryParameter("spans","segmentRef,names").build();
            JSONObject raw;try(okhttp3.Response res=routingClient.newCall(new okhttp3.Request.Builder().url(url).build()).execute()){if(!res.isSuccessful()||res.body()==null)throw new Exception("Section lookup HTTP "+res.code());raw=new JSONObject(res.body().string()).getJSONArray("routes").getJSONObject(0);}
            JSONArray pts=new JSONArray(),ids=new JSONArray();java.util.Set<String> unique=new java.util.LinkedHashSet<>();JSONArray sections=raw.getJSONArray("sections");
            for(int i=0;i<sections.length();i++){JSONObject sec=sections.getJSONObject(i);JSONArray pp=decodeHerePolyline(sec.getString("polyline"));for(int j=0;j<pp.length();j++)pts.put(pp.get(j));JSONArray spans=sec.getJSONArray("spans");for(int j=0;j<spans.length();j++)unique.add(hereAvoidanceId(spans.getJSONObject(j).getString("segmentRef"),sec.optJSONObject("refReplacements")));}
            for(String id:unique)ids.put(id);if(pts.length()<2||ids.length()==0)throw new Exception("No road geometry or segment IDs");
            JSONObject rule=new JSONObject().put("type","section").put("enabled",true).put("value","Road section").put("points",pts).put("segments",ids);
            runOnUiThread(()->confirmSection(rule));
        }catch(Exception e){runOnUiThread(()->editError(new Exception("Road section lookup failed; check connection and selected points")));}},"section-lookup").start();
    }
    private void confirmSection(JSONObject rule){
        renderRestrictions(rule);android.widget.EditText name=new android.widget.EditText(this);name.setHint("Road name / reason");name.setText("Road section");
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle("Confirm highlighted road section").setMessage("Check the red line follows the intended road. HERE may restrict full topology segments beyond the selected endpoints.").setView(name).setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->{try{rule.put("value",name.getText().toString().trim().isEmpty()?"Road section":name.getText().toString().trim());JSONArray a=roadRestrictions();a.put(rule);saveRestrictions(a);}catch(Exception e){editError(e);}}).create();dialog.setOnDismissListener(d->renderRestrictions(null));dialog.show();
    }
    private void renameSection(JSONArray a,int i){
        android.widget.EditText name=new android.widget.EditText(this);name.setText(a.optJSONObject(i).optString("value"));new android.app.AlertDialog.Builder(this).setTitle("Edit section description").setView(name).setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->{try{a.getJSONObject(i).put("value",name.getText().toString().trim());saveRestrictions(a);showRestrictions();}catch(Exception e){editError(e);}}).show();
    }
    private void renderRestrictions(JSONObject preview){
        if(readyStyle==null)return;
        try{if(readyStyle.getLayer("restricted-sections")!=null)readyStyle.removeLayer("restricted-sections");if(readyStyle.getSource("restricted-sections-source")!=null)readyStyle.removeSource("restricted-sections-source");
            JSONArray rules=enabledRestrictions();if(preview!=null)rules.put(preview);List<Feature> features=new ArrayList<>();
            for(int i=0;i<rules.length();i++){JSONArray pts=rules.getJSONObject(i).optJSONArray("points");if(pts==null)continue;List<Point> line=new ArrayList<>();for(int j=0;j<pts.length();j++){JSONObject p=pts.getJSONObject(j);line.add(checkedPoint(p.getDouble("latitude"),p.getDouble("longitude")));}if(line.size()>1)features.add(Feature.fromGeometry(LineString.fromLngLats(line)));}
            readyStyle.addSource(new GeoJsonSource("restricted-sections-source",FeatureCollection.fromFeatures(features)));LineLayer layer=new LineLayer("restricted-sections","restricted-sections-source");layer.withProperties(PropertyFactory.lineColor(0xFFD02020),PropertyFactory.lineWidth(6f));readyStyle.addLayer(layer);
        }catch(Exception e){logDebug("SECTION DISPLAY "+e.getMessage());}
    }
    private java.util.Set<String> sectionIds(JSONArray rules)throws Exception{
        java.util.Set<String> ids=new java.util.LinkedHashSet<>();if(rules!=null)for(int i=0;i<rules.length();i++){JSONArray a=rules.getJSONObject(i).optJSONArray("segments");if(a!=null)for(int j=0;j<a.length();j++)ids.add(a.getString(j));}return ids;
    }
    private org.locationtech.jts.geom.Geometry sectionLine(JSONArray pts)throws Exception{
        org.locationtech.jts.geom.Coordinate[] c=new org.locationtech.jts.geom.Coordinate[pts.length()];for(int i=0;i<c.length;i++){JSONObject p=pts.getJSONObject(i);c[i]=new org.locationtech.jts.geom.Coordinate(p.getDouble("longitude")*82000,p.getDouble("latitude")*111195);}
        return new org.locationtech.jts.geom.GeometryFactory().createLineString(c);
    }
    private String hereSectionAreas(JSONArray rules,int radius)throws Exception{
        List<String> areas=new ArrayList<>();if(rules==null)return "";
        for(int i=0;i<rules.length();i++){JSONArray pts=rules.getJSONObject(i).optJSONArray("points");if(pts==null||pts.length()<2)continue;
            StringBuilder area=new StringBuilder("corridor:");
            for(int j=0;j<pts.length();j++){JSONObject p=pts.getJSONObject(j);if(j>0)area.append(';');area.append(p.getDouble("latitude")).append(',').append(p.getDouble("longitude"));}
            area.append(";r=").append(radius);areas.add(area.toString());
        }return android.text.TextUtils.join("|",areas);
    }
    private boolean ttDiagnosticRunning;
    private String diagnosticPoint(JSONObject n)throws Exception{
        return n.has("access_lat")&&n.has("access_lon")?n.getDouble("access_lat")+","+n.getDouble("access_lon"):n.getDouble("lat")+","+n.getDouble("lon");
    }
    private void startTomTomDiagnostics(){
        if(ttDiagnosticRunning){Toast.makeText(this,"Diagnostics already running",Toast.LENGTH_SHORT).show();return;}
        try{
            if(deliveryRoute==null)throw new Exception("Load the West Street test route first");
            JSONObject a=null,b=null;JSONArray stops=deliveryRoute.getJSONArray("stops");
            for(int i=0;i<stops.length();i++){JSONObject n=stops.getJSONObject(i);String name=n.optString("address").toLowerCase(Locale.US);if(name.startsWith("257 west street"))a=n;if(name.startsWith("114 west street"))b=n;}
            if(a==null||b==null)throw new Exception("Both 257 and 114 West Street must be in the loaded route");
            JSONArray rules=enabledRestrictions(),selected=new JSONArray();
            for(int i=0;i<rules.length();i++){JSONObject rule=rules.getJSONObject(i);if(rule.optString("type").equals("section")&&rule.optString("value").toLowerCase(Locale.US).contains("west street"))selected.put(rule);}
            if(selected.length()!=1)throw new Exception("Enable exactly one West Street section");
            final String origin=diagnosticPoint(a),destination=diagnosticPoint(b),key=decryptRoutingKey(prefs().getString("tomtom_key",""));
            if(key.isEmpty())throw new Exception("TomTom API key required");
            final JSONObject options=officeOptions("tomtom");
            android.widget.LinearLayout panel=new android.widget.LinearLayout(this);panel.setOrientation(1);
            android.widget.EditText north=new android.widget.EditText(this),via=new android.widget.EditText(this);
            north.setHint("Test 6: farther north latitude,longitude");via.setHint("Test 7: detour latitude,longitude");
            panel.addView(north);panel.addView(via);
            new android.app.AlertDialog.Builder(this).setTitle("TomTom seven-test diagnostics").setMessage("Enter a road point north of 257 West Street and a detour point on the alternate road toward 114 West Street. Seven API requests; no route changes.").setView(panel).setNegativeButton("Cancel",null).setPositiveButton("Run",(d,w)->{
                try{String n=diagnosticCoordinate(north.getText().toString()),v=diagnosticCoordinate(via.getText().toString());runTomTomDiagnostics(origin,destination,n,v,key,options,rules,selected);}catch(Exception e){editError(e);}
            }).show();
        }catch(Exception e){editError(e);}
    }
    private String diagnosticCoordinate(String value)throws Exception{
        String[] p=value.trim().split("[,\\s]+");if(p.length!=2)throw new Exception("Enter both test coordinates");
        double lat=Double.parseDouble(p[0]),lon=Double.parseDouble(p[1]);if(!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(lat)>90||Math.abs(lon)>180)throw new Exception("Invalid coordinates");return lat+","+lon;
    }
    private void runTomTomDiagnostics(String a,String b,String north,String via,String key,JSONObject options,JSONArray rules,JSONArray selected){
        ttDiagnosticRunning=true;Toast.makeText(this,"Running seven TomTom tests",Toast.LENGTH_LONG).show();
        new Thread(()->{
            try{
                org.locationtech.jts.geom.Envelope e=sectionLine(selected.getJSONObject(0).getJSONArray("points")).getEnvelopeInternal();e.expandBy(25);
                JSONArray boxes=new JSONArray().put(new JSONObject().put("southWestCorner",new JSONObject().put("latitude",e.getMinY()/111195).put("longitude",e.getMinX()/82000)).put("northEastCorner",new JSONObject().put("latitude",e.getMaxY()/111195).put("longitude",e.getMaxX()/82000)));
                String body=new JSONObject().put("avoidAreas",new JSONObject().put("rectangles",boxes)).toString();
                String[] names={"baseline","single rectangle","alternatives","rectangle and alternatives","reverse with rectangle","north origin with rectangle","detour waypoint"};
                String[] paths={a+":"+b,a+":"+b,a+":"+b,a+":"+b,b+":"+a,north+":"+b,a+":"+via+":"+b};
                JSONArray results=new JSONArray();
                okhttp3.OkHttpClient client=new okhttp3.OkHttpClient.Builder().callTimeout(45,java.util.concurrent.TimeUnit.SECONDS).build();
                for(int i=0;i<7;i++){
                    JSONObject test=new JSONObject().put("test",i+1).put("name",names[i]).put("path",paths[i]);results.put(test);
                    try{
                        okhttp3.HttpUrl.Builder u=new okhttp3.HttpUrl.Builder().scheme("https").host("api.tomtom.com").addPathSegment("routing").addPathSegment("1").addPathSegment("calculateRoute").addPathSegment(paths[i]).addPathSegment("json").addQueryParameter("key",key).addQueryParameter("computeBestOrder","false").addQueryParameter("instructionsType","coded").addQueryParameter("sectionType","motorway").addQueryParameter("sectionType","importantRoadStretch").addQueryParameter("sectionType","roadShields");
                        applyOfficeOptions(u,"tomtom",options);
                        if(i==2||i==3)u.addQueryParameter("maxAlternatives","5");
                        okhttp3.Request.Builder req=new okhttp3.Request.Builder().url(u.build());
                        if(i==1||i==3||i==4||i==5){req.post(okhttp3.RequestBody.create(body,okhttp3.MediaType.parse("application/json")));test.put("body",new JSONObject(body));}
                        test.put("url",u.build().newBuilder().removeAllQueryParameters("key").build().toString());
                        try(okhttp3.Response http=client.newCall(req.build()).execute()){
                            String raw=http.body()==null?"":http.body().string();raw=raw.replace(key,"[redacted]");test.put("http",http.code());
                            if(!http.isSuccessful()){test.put("error",raw);continue;}
                            JSONObject response=new JSONObject(raw);test.put("response",response);JSONArray routes=response.getJSONArray("routes"),checks=new JSONArray();test.put("checks",checks);
                            for(int j=0;j<routes.length();j++){
                                JSONObject route=routes.getJSONObject(j);JSONArray legs=route.getJSONArray("legs"),pts=new JSONArray();
                                for(int k=0;k<legs.length();k++){JSONArray pp=legs.getJSONObject(k).getJSONArray("points");for(int m=0;m<pp.length();m++)pts.put(pp.get(m));}
                                boolean violation=sectionBoxes(rules,pts,25).length()>0;
                                checks.put(new JSONObject().put("route",j).put("section_violation",violation).put("summary",route.getJSONObject("summary")));
                            }
                        }
                    }catch(Exception ex){test.put("error",String.valueOf(ex.getMessage()).replace(key,"[redacted]"));}
                }
                JSONObject report=new JSONObject().put("restrictions",rules).put("options",options).put("tests",results);
                ContentValues values=new ContentValues();values.put(MediaStore.Downloads.DISPLAY_NAME,"tomtom_seven_tests_"+System.currentTimeMillis()+".json");values.put(MediaStore.Downloads.MIME_TYPE,"application/json");values.put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);
                android.net.Uri uri=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);if(uri==null)throw new Exception("Cannot create report");
                try(java.io.OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new Exception("Cannot open report");out.write(report.toString(2).getBytes(StandardCharsets.UTF_8));}
                runOnUiThread(()->Toast.makeText(this,"Seven-test report saved to Downloads",Toast.LENGTH_LONG).show());
            }catch(Exception ex){runOnUiThread(()->Toast.makeText(this,"Diagnostics failed: "+String.valueOf(ex.getMessage()).replace(key,"[redacted]"),Toast.LENGTH_LONG).show());}
            finally{runOnUiThread(()->ttDiagnosticRunning=false);}
        },"tomtom-seven-tests").start();
    }
    private JSONArray sectionBoxes(JSONArray rules,JSONArray points,int radius)throws Exception{
        JSONArray boxes=new JSONArray();if(rules==null||points.length()<2)return boxes;org.locationtech.jts.geom.Geometry route=sectionLine(points);
        for(int i=0;i<rules.length();i++){JSONArray p=rules.getJSONObject(i).optJSONArray("points");if(p==null)continue;org.locationtech.jts.geom.Geometry line=sectionLine(p);if(route.intersection(line.buffer(12)).getLength()<20)continue;
            int n=Math.min(10,Math.max(1,(int)Math.ceil(line.getLength()/45)));org.locationtech.jts.linearref.LengthIndexedLine indexed=new org.locationtech.jts.linearref.LengthIndexedLine(line);
            for(int j=0;j<n;j++){org.locationtech.jts.geom.Envelope e=indexed.extractLine(line.getLength()*j/n,line.getLength()*(j+1)/n).getEnvelopeInternal();e.expandBy(radius);boxes.put(new JSONObject().put("southWestCorner",new JSONObject().put("latitude",e.getMinY()/111195).put("longitude",e.getMinX()/82000)).put("northEastCorner",new JSONObject().put("latitude",e.getMaxY()/111195).put("longitude",e.getMaxX()/82000)));}
        }if(boxes.length()>10)throw new Exception("Too many restricted areas on one delivery leg");return boxes;
    }
    private void showRestrictions(){
        try{JSONArray a=roadRestrictions();String[] labels=new String[a.length()+2];for(int i=0;i<a.length();i++){JSONObject x=a.getJSONObject(i);labels[i]=(x.optBoolean("enabled",true)?"✓ ":"Disabled: ")+x.getString("value");}labels[a.length()]="+ Add road restriction";labels[a.length()+1]="+ Add road section";
            new android.app.AlertDialog.Builder(this).setTitle("Permanent Road Restrictions").setItems(labels,(d,w)->{if(w==a.length()+1)startSection();else if(w==a.length())editRestriction(a,-1);else new android.app.AlertDialog.Builder(this).setTitle(labels[w]).setItems(new String[]{"Enable / Disable","Edit","Delete"},(dd,ww)->{try{if(ww==1){if(a.getJSONObject(w).optString("type").equals("section"))renameSection(a,w);else editRestriction(a,w);return;}if(ww==0){JSONObject x=a.getJSONObject(w);x.put("enabled",!x.optBoolean("enabled",true));}else a.remove(w);saveRestrictions(a);showRestrictions();}catch(Exception e){editError(e);}}).show();}).setNegativeButton("Close",null).show();
        }catch(Exception e){editError(e);}
    }
    private void editRestriction(JSONArray a,int index){
        android.widget.EditText input=new android.widget.EditText(this);input.setSingleLine(true);input.setHint("I-91 or exact road name");if(index>=0)input.setText(a.optJSONObject(index).optString("value"));
        new android.app.AlertDialog.Builder(this).setTitle("Road name or number (both directions)").setView(input).setMessage("Use I-91 for an interstate, US-5 or RT-2 for numbered roads, or the exact road name. Names apply everywhere they match.").setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->{try{String value=input.getText().toString().trim();if(value.isEmpty())throw new Exception("Road name required");for(int i=0;i<a.length();i++)if(i!=index&&roadKey(value).equals(roadKey(a.getJSONObject(i).getString("value"))))throw new Exception("Restriction already exists");JSONObject x=new JSONObject().put("type","road").put("value",value).put("enabled",index<0||a.getJSONObject(index).optBoolean("enabled",true));if(index<0)a.put(x);else a.put(index,x);saveRestrictions(a);showRestrictions();}catch(Exception e){editError(e);}}).show();
    }
    private String roadKey(String v){return v.toLowerCase(Locale.US).trim().replaceAll("\\s+"," ").replaceAll("\\s+(north|south|east|west|n|s|e|w)$","").replaceAll("^(interstate|i)[ -]*(\\d+)$","i-$2").replaceAll("^(us|u\\.s\\.)[ -]*(\\d+)$","us-$2").replaceAll("^(rt|route|ma)[ -]*(\\d+)$","rt-$2");}
    private boolean restricted(JSONArray rules,String value)throws Exception{String k=roadKey(value);if(k.isEmpty())return false;for(int i=0;i<rules.length();i++)if(!rules.getJSONObject(i).optString("type").equals("section")&&k.equals(roadKey(rules.getJSONObject(i).getString("value"))))return true;return false;}
    private boolean restrictedValues(JSONArray rules,JSONArray values)throws Exception{if(values==null)return false;for(int i=0;i<values.length();i++){Object x=values.get(i);if(restricted(rules,x instanceof JSONObject?((JSONObject)x).optString("value"):String.valueOf(x)))return true;}return false;}
    private String hereAvoidanceId(String ref,JSONObject replacements)throws Exception{
        String base=ref.split("#",2)[0];
        String[] parts=base.split(":",-1);
        StringBuilder expanded=new StringBuilder();
        for(int i=0;i<parts.length;i++){
            String part=parts[i];
            if(part.matches("\\$\\d+")){
                if(replacements==null||!replacements.has(part.substring(1)))throw new Exception("Missing HERE reference replacement "+part);
                part=replacements.getString(part.substring(1));
            }
            if(i>0)expanded.append(':');
            expanded.append(part);
        }
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?:^|:)(here:[A-Za-z0-9]+:segment:[0-9]+)$").matcher(expanded.toString());
        if(!m.find())throw new Exception("Unsupported HERE segment reference "+ref);
        return m.group(1);
    }
    private java.util.Set<String> hereRestrictedSegments(JSONObject raw,JSONArray rules)throws Exception{
        java.util.Set<String> hits=new java.util.LinkedHashSet<>();JSONArray sections=raw.getJSONArray("sections");
        for(int i=0;i<sections.length();i++){JSONArray spans=sections.getJSONObject(i).getJSONArray("spans");if(spans.length()==0)throw new Exception("HERE road metadata missing");for(int j=0;j<spans.length();j++){JSONObject x=spans.getJSONObject(j);if(restrictedValues(rules,x.optJSONArray("names"))||restrictedValues(rules,x.optJSONArray("routeNumbers"))){String ref=x.getString("segmentRef");String id=hereAvoidanceId(ref,sections.getJSONObject(i).optJSONObject("refReplacements"));if(hits.add(id))logDebug("ROAD RESTRICTIONS HERE segment "+ref+" -> "+id);}}}return hits;
    }
    private java.util.Set<Integer> tomtomRestrictedLegs(JSONObject raw,JSONArray rules,List<JSONObject> nodes,JSONObject route,int offset)throws Exception{
        java.util.Set<Integer> hits=new java.util.LinkedHashSet<>();JSONArray sections=raw.getJSONArray("sections"),all=raw.getJSONArray("legs");int[] starts=new int[nodes.size()-1],ends=new int[starts.length];int cursor=0,point=0;
        for(int i=0;i<starts.length;i++){starts[i]=point;int count=1+orderedShapes(route,offset+i).size();for(int j=0;j<count;j++)point+=Math.max(0,all.getJSONObject(cursor++).getJSONArray("points").length()-1);ends[i]=point;}
        for(int i=0;i<sections.length();i++){JSONObject x=sections.getJSONObject(i);JSONArray shields=x.optJSONArray("roadShieldReferences");if(shields==null)continue;for(int j=0;j<shields.length();j++){JSONObject sh=shields.getJSONObject(j);String ref=sh.optString("reference"),prefix=ref.equals("usa-interstate")?"I-":ref.equals("usa-us-highway")?"US-":ref.equals("usa-ma-state-route")?"RT-":"";if(!prefix.isEmpty()&&restricted(rules,prefix+sh.optString("shieldContent"))){int a=x.getInt("startPointIndex"),b=x.getInt("endPointIndex");for(int k=0;k<starts.length;k++)if(a<ends[k]&&b>starts[k])hits.add(k);}}}
        JSONArray instructions=raw.getJSONObject("guidance").getJSONArray("instructions");for(int i=0;i<instructions.length();i++){JSONObject x=instructions.getJSONObject(i);if(restricted(rules,x.optString("street"))||restrictedValues(rules,x.optJSONArray("roadNumbers"))){int p=x.getInt("pointIndex");for(int k=0;k<starts.length;k++)if(p>=starts[k]&&p<ends[k])hits.add(k);}}
        return hits;
    }
    private JSONArray calculateOfficeSegment(JSONObject route,List<JSONObject> nodes,String provider,String key,long generation,JSONObject options,int offset)throws Exception{
        JSONObject shop=route.optJSONObject("shop");
        okhttp3.HttpUrl.Builder url;
        if(provider.equals("tomtom")){
            StringBuilder path=new StringBuilder();for(int i=0;i<nodes.size();i++){JSONObject n=nodes.get(i);if(path.length()>0)path.append(":");path.append(n.getDouble("lat")).append(",").append(n.getDouble("lon"));if(i+1<nodes.size())for(JSONObject s:orderedShapes(route,i+offset))path.append(":").append(s.getDouble("lat")).append(",").append(s.getDouble("lon"));}
            url=new okhttp3.HttpUrl.Builder().scheme("https").host("api.tomtom.com").addPathSegment("routing").addPathSegment("1").addPathSegment("calculateRoute").addPathSegment(path.toString()).addPathSegment("json").addQueryParameter("key",key).addQueryParameter("routeType","fastest").addQueryParameter("travelMode","car").addQueryParameter("computeBestOrder","false").addQueryParameter("traffic","false");
        }else{
            url=new okhttp3.HttpUrl.Builder().scheme("https").host("router.hereapi.com").addPathSegment("v8").addPathSegment("routes").addQueryParameter("apiKey",key).addQueryParameter("transportMode","car").addQueryParameter("routingMode","fast").addQueryParameter("return","polyline,summary");
            for(int i=0;i<nodes.size();i++){JSONObject n=nodes.get(i);String point=n.getDouble("lat")+","+n.getDouble("lon");boolean delivery=shop==null||i+offset>0&&i+offset<route.getJSONArray("stops").length()+1;if(delivery&&i>0&&options.optBoolean("curb"))point+=";sideOfStreetHint="+point+";matchSideOfStreet=always";if(i>0&&i<nodes.size()-1&&options.optBoolean("forward"))point+=";uTurnPermission=avoid";url.addQueryParameter(i==0?"origin":i==nodes.size()-1?"destination":"via",point);if(i+1<nodes.size())for(JSONObject s:orderedShapes(route,i+offset))url.addQueryParameter("via",s.getDouble("lat")+","+s.getDouble("lon")+"!passThrough=true");}
        }
        applyOfficeOptions(url,provider,options);
        JSONArray rules=options.optJSONArray("_restrictions");boolean restrictedMode=rules!=null&&rules.length()>0;
        if(prefs().getBoolean("road_diagnostics",false)||restrictedMode){
            if(provider.equals("tomtom"))url.addQueryParameter("instructionsType","coded").addQueryParameter("sectionType","motorway").addQueryParameter("sectionType","importantRoadStretch").addQueryParameter("sectionType","roadShields");
            else url.addQueryParameter("spans","segmentRef,names,routeNumbers");
        }
        java.util.Set<String> blocked=new java.util.LinkedHashSet<>();
        if(options.has("_avoid_segments"))blocked.addAll(java.util.Arrays.asList(options.getString("_avoid_segments").split(",")));
        if(provider.equals("here")&&!blocked.isEmpty())url.addQueryParameter("avoid[segments]",android.text.TextUtils.join(",",blocked));
        if(provider.equals("here")){
            String areas=hereSectionAreas(rules,options.optInt("_section_radius",25));
            if(!areas.isEmpty()){url.addQueryParameter("avoid[areas]",areas);logDebug("ROAD SECTION HERE avoid[areas]="+areas);}
        }
        okhttp3.Request.Builder request=new okhttp3.Request.Builder().url(url.build());
        if(provider.equals("tomtom")&&options.has("_section_boxes")){
            String body=new JSONObject().put("avoidAreas",new JSONObject().put("rectangles",options.getJSONArray("_section_boxes"))).toString();
            logDebug("ROAD SECTION TomTom POST "+body);
            request.post(okhttp3.RequestBody.create(body,okhttp3.MediaType.parse("application/json")));
        }
        okhttp3.Call call=routingClient.newCall(request.build());
        synchronized(routingClient){if(generation!=routingGeneration)throw new Exception("Cancelled");routingCall=call;}
        JSONObject response;
        try(okhttp3.Response http=call.execute()){if(!http.isSuccessful()){String detail=http.body()==null?"":http.body().string();detail=detail.replace(key,"[redacted]");logDebug("Routing "+provider+" HTTP "+http.code()+" "+detail.substring(0,Math.min(1500,detail.length())));throw new Exception("HTTP "+http.code());}if(http.body()==null)throw new Exception("Empty response");response=new JSONObject(http.body().string());}
        JSONArray legs=new JSONArray();JSONObject raw=response.getJSONArray("routes").getJSONObject(0);
        if(prefs().getBoolean("road_diagnostics",false))captureRoadDiagnostics(provider,route,nodes,offset,raw);
        if(provider.equals("tomtom")){JSONArray all=raw.getJSONArray("legs");int cursor=0;for(int i=0;i+1<nodes.size();i++){int count=1+orderedShapes(route,i+offset).size();JSONArray pts=new JSONArray();long meters=0,seconds=0;for(int j=0;j<count;j++){JSONObject l=all.getJSONObject(cursor++),sum=l.getJSONObject("summary");meters+=sum.getLong("lengthInMeters");seconds+=sum.getLong("travelTimeInSeconds");JSONArray pp=l.getJSONArray("points");for(int k=0;k<pp.length();k++)pts.put(pp.get(k));}legs.put(new JSONObject().put("points",pts).put("summary",new JSONObject().put("lengthInMeters",meters).put("travelTimeInSeconds",seconds)));}if(cursor!=all.length())throw new Exception("Unexpected TomTom leg count");}
        else{
            JSONArray sections=raw.getJSONArray("sections");
            for(int i=0;i<sections.length();i++){JSONObject s=sections.getJSONObject(i),sum=s.getJSONObject("summary");legs.put(new JSONObject().put("points",decodeHerePolyline(s.getString("polyline"))).put("summary",new JSONObject().put("lengthInMeters",sum.getLong("length")).put("travelTimeInSeconds",sum.getLong("duration"))));}
        }
        if(legs.length()!=nodes.size()-1)throw new Exception("Unexpected leg count "+legs.length());
        if(restrictedMode){
            if(provider.equals("here")){
                java.util.Set<String> hits=hereRestrictedSegments(raw,rules);
                if(!hits.isEmpty()){
                    int attempt=options.optInt("_attempt",0);if(attempt>=4)throw new Exception("Restricted road remains in HERE route");
                    String prior=options.optString("_avoid_segments");if(!prior.isEmpty())hits.addAll(java.util.Arrays.asList(prior.split(",")));
                    JSONObject retry=new JSONObject(options.toString()).put("_attempt",attempt+1).put("_avoid_segments",android.text.TextUtils.join(",",hits));
                    logDebug("ROAD RESTRICTIONS HERE retry "+(attempt+1)+" segments="+hits.size());return calculateOfficeSegment(route,nodes,provider,key,generation,retry,offset);
                }
            }else{
                java.util.Set<Integer> hits=tomtomRestrictedLegs(raw,rules,nodes,route,offset);
                if(!hits.isEmpty()){
                    if(options.optBoolean("_retry",false))throw new FailedLeg(offset+hits.iterator().next(),"Restricted road remains in TomTom route");
                    for(int i:hits){JSONObject retry=new JSONObject(options.toString()).put("_retry",true).put("highway",true);logDebug("ROAD RESTRICTIONS TomTom retry leg "+(offset+i));JSONArray part=calculateOfficeSegment(route,new ArrayList<>(nodes.subList(i,i+2)),provider,key,generation,retry,offset+i);legs.put(i,part.getJSONObject(0));}
                }
            }
            if(provider.equals("here")&&!sectionIds(rules).isEmpty()){
                JSONArray secs=raw.getJSONArray("sections");
                for(int i=0;i<secs.length();i++){JSONArray notices=secs.getJSONObject(i).optJSONArray("notices");if(notices!=null)logDebug("ROAD SECTION HERE notices "+notices);}
                for(int i=0;i<legs.length();i++){
                    if(sectionBoxes(rules,legs.getJSONObject(i).getJSONArray("points"),25).length()==0)continue;
                    int radius=options.optInt("_section_radius",25);
                    if(radius>=50)throw new FailedLeg(offset+i,"HERE returned restricted road section");
                    JSONObject retry=new JSONObject(options.toString()).put("_section_radius",50);
                    logDebug("ROAD SECTION HERE retry leg "+(offset+i)+" radius=50");
                    JSONArray part=calculateOfficeSegment(route,new ArrayList<>(nodes.subList(i,i+2)),provider,key,generation,retry,offset+i);legs.put(i,part.getJSONObject(0));
                }
            }
            if(provider.equals("tomtom")&&!sectionIds(rules).isEmpty()){
                for(int i=0;i<legs.length();i++){
                    if(sectionBoxes(rules,legs.getJSONObject(i).getJSONArray("points"),25).length()==0)continue;
                    logDebug("ROAD SECTION TomTom alternatives leg "+(offset+i));
                    List<JSONObject> pair=new ArrayList<>(nodes.subList(i,i+2));
                    // Alternatives require two endpoints; preserve explicit shaping points by splitting at them.
                    List<JSONObject> waypoints=new ArrayList<>();waypoints.add(pair.get(0));waypoints.addAll(orderedShapes(route,offset+i));waypoints.add(pair.get(1));
                    JSONArray points=new JSONArray();long meters=0,seconds=0;
                    JSONObject cleanRoute=new JSONObject(route.toString()).put("shaping_points",new JSONArray());
                    for(int j=0;j+1<waypoints.size();j++){
                        JSONObject part=tomtomSectionAlternative(cleanRoute,new ArrayList<>(waypoints.subList(j,j+2)),key,generation,options,offset+i);
                        JSONArray pp=part.getJSONArray("points");for(int k=0;k<pp.length();k++)points.put(pp.get(k));
                        JSONObject sum=part.getJSONObject("summary");meters+=sum.getLong("lengthInMeters");seconds+=sum.getLong("travelTimeInSeconds");
                    }
                    if(sectionBoxes(rules,points,25).length()>0)throw new FailedLeg(offset+i,"TomTom returned restricted road section");
                    legs.put(i,new JSONObject().put("points",points).put("summary",new JSONObject().put("lengthInMeters",meters).put("travelTimeInSeconds",seconds)));
                }
            }
            logDebug("ROAD RESTRICTIONS no detected violation "+provider+" offset="+offset);
        }
        return legs;
    }
    private JSONObject tomtomSectionAlternative(JSONObject route,List<JSONObject> nodes,String key,long generation,JSONObject options,int offset)throws Exception{
        JSONObject a=nodes.get(0),b=nodes.get(1);
        String path=a.getDouble("lat")+","+a.getDouble("lon")+":"+b.getDouble("lat")+","+b.getDouble("lon");
        okhttp3.HttpUrl.Builder url=new okhttp3.HttpUrl.Builder().scheme("https").host("api.tomtom.com").addPathSegment("routing").addPathSegment("1").addPathSegment("calculateRoute").addPathSegment(path).addPathSegment("json").addQueryParameter("key",key).addQueryParameter("computeBestOrder","false").addQueryParameter("instructionsType","coded").addQueryParameter("sectionType","motorway").addQueryParameter("sectionType","importantRoadStretch").addQueryParameter("sectionType","roadShields");
        applyOfficeOptions(url,"tomtom",options);url.addQueryParameter("maxAlternatives","5");
        okhttp3.Call call=routingClient.newCall(new okhttp3.Request.Builder().url(url.build()).build());
        synchronized(routingClient){if(generation!=routingGeneration)throw new Exception("Cancelled");routingCall=call;}
        JSONArray candidates;
        try(okhttp3.Response http=call.execute()){
            if(!http.isSuccessful()||http.body()==null)throw new Exception("TomTom alternatives HTTP "+http.code());
            candidates=new JSONObject(http.body().string()).getJSONArray("routes");
        }
        JSONArray rules=options.getJSONArray("_restrictions");JSONObject best=null;long bestTime=Long.MAX_VALUE,bestDistance=Long.MAX_VALUE;
        boolean shortest="shortest".equals(options.optString("type"));
        for(int i=0;i<candidates.length();i++){
            if(generation!=routingGeneration)throw new Exception("Cancelled");
            JSONObject raw=candidates.getJSONObject(i);JSONArray legs=raw.getJSONArray("legs");if(legs.length()!=1)continue;
            JSONObject leg=legs.getJSONObject(0);JSONArray points=leg.getJSONArray("points");JSONObject sum=leg.getJSONObject("summary");
            boolean violation=points.length()<2||sectionBoxes(rules,points,25).length()>0||!tomtomRestrictedLegs(raw,rules,nodes,route,offset).isEmpty();
            long time=sum.getLong("travelTimeInSeconds"),distance=sum.getLong("lengthInMeters");
            logDebug("ROAD SECTION TomTom candidate "+i+" leg="+offset+" violation="+violation+" meters="+distance+" seconds="+time);
            if(violation)continue;
            if(best==null||(shortest?(distance<bestDistance||distance==bestDistance&&time<bestTime):(time<bestTime||time==bestTime&&distance<bestDistance))){
                best=leg;bestTime=time;bestDistance=distance;
            }
        }
        if(best==null)throw new FailedLeg(offset,"TomTom: no valid alternative");
        logDebug("ROAD SECTION TomTom selected leg="+offset+" meters="+bestDistance+" seconds="+bestTime);
        return best;
    }
    private synchronized void captureRoadDiagnostics(String provider,JSONObject route,List<JSONObject> nodes,int offset,JSONObject raw){
        try{
            JSONArray waypoints=new JSONArray(),shaping=new JSONArray();
            for(int i=0;i<nodes.size();i++){waypoints.put(nodes.get(i));if(i+1<nodes.size())shaping.put(new JSONObject().put("leg",offset+i).put("points",new JSONArray(orderedShapes(route,offset+i))));}
            JSONObject record=new JSONObject().put("provider",provider).put("time",System.currentTimeMillis()).put("route",route.optString("route")).put("list_name",route.optString("list_name")).put("segment_offset",offset).put("waypoints",waypoints).put("shaping",shaping).put("response_route",raw);
            java.io.File file=new java.io.File(getFilesDir(),"road_diagnostics_"+provider+".jsonl");
            if(offset==0&&file.exists()&&!file.delete())throw new Exception("Cannot reset diagnostic file");
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(file,true)){out.write((record.toString()+"\n").getBytes(StandardCharsets.UTF_8));}
            logDebug("ROAD DIAGNOSTICS "+provider+" offset="+offset+" bytes="+file.length());
        }catch(Exception e){logDebug("ROAD DIAGNOSTICS FAILED "+e);}
    }
    private synchronized void exportRoadDiagnostics(){
        int count=0;
        try{
            for(String provider:new String[]{"here","tomtom"}){
                java.io.File file=new java.io.File(getFilesDir(),"road_diagnostics_"+provider+".jsonl");if(!file.isFile())continue;
                ContentValues values=new ContentValues();values.put(MediaStore.Downloads.DISPLAY_NAME,"road_diagnostics_"+provider+"_"+System.currentTimeMillis()+".jsonl");values.put(MediaStore.Downloads.MIME_TYPE,"application/octet-stream");values.put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);
                android.net.Uri uri=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);if(uri==null)throw new Exception("Cannot create diagnostic export");
                try(java.io.InputStream in=new java.io.FileInputStream(file);java.io.OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new Exception("Cannot open diagnostic export");byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);}
                count++;
            }
            Toast.makeText(this,count==0?"No road diagnostics yet":count+" road diagnostic files saved to Downloads",Toast.LENGTH_LONG).show();
        }catch(Exception e){editError(e);}
    }
    private long hereValue(String s,int[] pos)throws Exception{
        String alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";long value=0;int shift=0;
        while(pos[0]<s.length()&&shift<60){int v=alphabet.indexOf(s.charAt(pos[0]++));if(v<0)throw new Exception("Invalid polyline");value|=(long)(v&31)<<shift;if((v&32)==0)return value;shift+=5;}throw new Exception("Invalid polyline");
    }
    private long hereSigned(String s,int[] pos)throws Exception{long v=hereValue(s,pos);return (v&1)==0?v>>>1:~(v>>>1);}
    private JSONArray decodeHerePolyline(String s)throws Exception{
        int[] pos={0};if(hereValue(s,pos)!=1)throw new Exception("Unsupported polyline version");long header=hereValue(s,pos);double scale=Math.pow(10,header&15);boolean third=((header>>4)&7)!=0;long lat=0,lon=0;JSONArray points=new JSONArray();
        while(pos[0]<s.length()){lat+=hereSigned(s,pos);lon+=hereSigned(s,pos);if(third)hereSigned(s,pos);points.put(new JSONObject().put("latitude",lat/scale).put("longitude",lon/scale));}return points;
    }
    private void updateRouteSummary(JSONObject route)throws Exception{
        JSONArray legs=route.getJSONArray("legs");long meters=0,seconds=0;boolean known=true;
        for(int i=0;i<legs.length();i++){JSONObject s=legs.getJSONObject(i).getJSONObject("summary");meters+=s.getLong("lengthInMeters");if(!s.has("travelTimeInSeconds"))known=false;else seconds+=s.getLong("travelTimeInSeconds");}
        JSONObject sum=new JSONObject().put("lengthInMeters",meters);if(known)sum.put("travelTimeInSeconds",seconds);route.put("summary",sum);
    }
    private void applyRouting(JSONObject expected,JSONObject result,long generation){
        if(routingDestroyed||generation!=routingGeneration||deliveryRoute!=expected)return;
        if(shapeDragRoute!=null||moveOriginal!=null||relocatingRoute!=null||draftOriginal!=null){routingHandler.postDelayed(()->applyRouting(expected,result,generation),250);return;}
        try{
            synchronized(RouteInstaller.class){currentForEdit(expected);writeOfficeRoute(result);}
            refreshOfficeRoute(result.getString("route"));
        }catch(Exception e){status.setText("Routing result not saved • route changed");}
    }
    private static final int EXPORT_PERMISSION=7821;
    private void finishOfficeRoute(){
        if(deliveryRoute==null){Toast.makeText(this,"No route loaded",Toast.LENGTH_SHORT).show();return;}
        if(shapeDragRoute!=null||moveOriginal!=null||relocatingRoute!=null||draftOriginal!=null){Toast.makeText(this,"Complete the current edit first",Toast.LENGTH_SHORT).show();return;}
        if(checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},EXPORT_PERMISSION);return;
        }
        final JSONObject expected=deliveryRoute;
        try{
            final JSONObject route=currentForEdit(expected);
            String name=route.getString("list_name").trim();
            if(name.isEmpty()||name.equals(".")||name.equals("..")||name.contains("/")||name.contains("\\")||name.indexOf(0)>=0)throw new Exception("Invalid list name");
            final java.io.File destination=new java.io.File(new java.io.File(Environment.getExternalStorageDirectory(),"OO Map App"),name.endsWith(".json")?name:name+".json");
            JSONArray old=route.getJSONArray("stops");
            int count=route.optInt("original_stop_count",-1);
            if(count<1||count>old.length())throw new Exception("Original ticket count unavailable or changed; load original route again");
            boolean[] seen=new boolean[count+1];
            StringBuilder order=new StringBuilder(),addresses=new StringBuilder();
            int ticketCount=0;
            for(int i=0;i<old.length();i++){
                JSONObject stop=old.getJSONObject(i);
                if(stop.optBoolean("added"))continue;
                int index=stop.optInt("original_index",-1);
                if(index<1||index>count||seen[index])throw new Exception("Invalid original ticket indexes; load original route again");
                seen[index]=true;
                String address=stop.getString("address");
                if(address.trim().isEmpty()||address.contains("\n")||address.contains("\r"))throw new Exception("Invalid address at stop "+(i+1));
                OfficeExportCoordinates.Stop exported=OfficeExportCoordinates.forStop(address,stop.getDouble("lat"),stop.getDouble("lon"));
                if(ticketCount>0){order.append(',');addresses.append('\n');}
                order.append(index);addresses.append(exported.address);ticketCount++;
            }
            if(ticketCount!=count)throw new Exception("Original ticket count changed; load original route again");
            final int addedCount=old.length()-ticketCount;
            final boolean skipPictures=route.optBoolean("ticket_sync_disabled");
            final String newOrder=order.toString(),addressList=addresses.toString();
            if(addressList.getBytes(StandardCharsets.UTF_8).length>128*1024)throw new Exception("Address list too large");
            final boolean recalculate=enabledRestrictions().length()>0||!completeGeometry(route.getJSONArray("legs"))||status.getText().toString().startsWith("Calculating route")||status.getText().toString().startsWith("Routing failed");
            cancelRouting();final long generation=routingGeneration;
            final int mode=routingMode();
            final String tt=recalculate?decryptRoutingKey(prefs().getString("tomtom_key","")):"",here=recalculate?decryptRoutingKey(prefs().getString("here_key","")):"";
            final JSONObject ttOptions=officeOptions("tomtom"),hereOptions=officeOptions("here");
            status.setText("Finishing route…");
            new Thread(()->{
                try{
                    JSONObject result=route;
                    if(recalculate){
                        String[] providers=mode==0?new String[]{"tomtom"}:mode==1?new String[]{"here"}:mode==2?new String[]{"tomtom","here"}:new String[]{"here","tomtom"};
                        Exception last=null;boolean ok=false;
                        for(String provider:providers){
                            if(generation!=routingGeneration)return;
                            try{result=calculateOfficeRoute(route,provider,provider.equals("tomtom")?tt:here,generation,provider.equals("tomtom")?ttOptions:hereOptions);ok=true;break;}catch(Exception e){last=e;}
                        }
                        if(!ok)throw new Exception("Final route calculation failed: "+(last==null?"unknown":last.getMessage()),last);
                    }
                    for(String key:new String[]{"edit_history","office_stops","original_legs","original_provider","original_stop_count"})result.remove(key);
                    JSONArray stops=result.getJSONArray("stops");
                    // Only the final export copy is rounded; routing and the live route retain full precision.
                    StringBuilder exportedAddresses=new StringBuilder();
                    for(int i=0;i<stops.length();i++){
                        JSONObject stop=stops.getJSONObject(i);
                        OfficeExportCoordinates.Stop exported=OfficeExportCoordinates.forStop(stop.getString("address"),stop.getDouble("lat"),stop.getDouble("lon"));
                        if(!stop.optBoolean("added")){
                            if(exportedAddresses.length()>0)exportedAddresses.append('\n');
                            exportedAddresses.append(exported.address);
                        }
                        stop.put("address",exported.address).put("lat",exported.lat).put("lon",exported.lon);
                        for(String key:new String[]{"added","edited","relocated","original_index"})stop.remove(key);
                    }
                    if(!addressList.equals(exportedAddresses.toString()))throw new Exception("Final ticket address sequence changed during export");
                    updateRouteSummary(result);
                    if(!completeGeometry(result.getJSONArray("legs")))throw new Exception("Incomplete route geometry");
                    final String raw=result.toString();final JSONObject finished=RouteInstaller.validate(raw);
                    if(raw.getBytes(StandardCharsets.UTF_8).length>8*1024*1024)throw new Exception("Export exceeds 8 MB");
                    routingHandler.post(()->{
                        if(generation!=routingGeneration||deliveryRoute!=expected)return;
                        try{
                            synchronized(RouteInstaller.class){
                                currentForEdit(expected);
                                java.io.File dir=destination.getParentFile();
                                if(!dir.isDirectory()&&!dir.mkdirs())throw new Exception("Cannot create export folder");
                                java.io.File temp=java.io.File.createTempFile(".route-", ".tmp",dir);
                                try{
                                    try(java.io.FileOutputStream out=new java.io.FileOutputStream(temp)){out.write(raw.getBytes(StandardCharsets.UTF_8));out.getFD().sync();}
                                    android.system.Os.rename(temp.getAbsolutePath(),destination.getAbsolutePath());
                                }finally{if(temp.exists())temp.delete();}
                            }
                            boolean pictureSync=true;
                            {try{pictureSync=prefs().edit().putBoolean("ticket_exported_"+name,true).putString("ticket_pending_"+name,newOrder).putString("ticket_pending_addresses_"+name,addressList).commit();}catch(Exception ignored){pictureSync=false;}}
                            if(!pictureSync){expected.put("ticket_sync_disabled",true);finished.put("ticket_sync_disabled",true);}
                            notifyOfficeFinished(finished,destination,true,"none",pictureSync?newOrder:"",addressList,addedCount);
                            status.setText("Route saved • "+destination.getName());
                            Toast.makeText(this,"Finished route saved",Toast.LENGTH_LONG).show();
                        }catch(Exception e){officeFinishError(expected,destination,e);}
                    });
                }catch(Exception e){routingHandler.post(()->{if(generation==routingGeneration&&deliveryRoute==expected)officeFinishError(expected,destination,e);});}
            },"office-export").start();
        }catch(Exception e){officeFinishError(expected,null,e);}
    }
    private void officeFinishError(JSONObject route,java.io.File file,Exception e){
        String error=e.getMessage()==null?"Export failed":e.getMessage();
        status.setText("Finish failed • "+error);
        notifyOfficeFinished(route,file,false,error,"","",0);
        Toast.makeText(this,error,Toast.LENGTH_LONG).show();
    }
    private void notifyOfficeFinished(JSONObject route,java.io.File file,boolean success,String error,String newOrder,String addressList,int addedCount){
        android.content.Intent intent=new android.content.Intent("com.routebuilder.office.ROUTE_FINISHED").setPackage("net.dinglisch.android.taskerm");
        intent.putExtra("success",Boolean.toString(success));intent.putExtra("error",error);
        intent.putExtra("route_file",file==null?"":file.getAbsolutePath());
        intent.putExtra("skip_picture_sort",Boolean.toString(route.optBoolean("ticket_sync_disabled")));
        intent.putExtra("recover_picture_sort",Boolean.toString(success&&route.optBoolean("ticket_sync_disabled")&&!newOrder.isEmpty()));
        intent.putExtra("new_order",newOrder);intent.putExtra("address_list",addressList);
        if(success&&addedCount>0)intent.putExtra("added",Integer.toString(addedCount));
        for(String key:new String[]{"list_name","route","date","provider"})intent.putExtra(key,route.optString(key,""));
        sendBroadcast(intent);
    }
    private void writeOfficeRoute(JSONObject route)throws Exception{
        android.util.AtomicFile file=RouteInstaller.file(this,route.getString("route"));java.io.FileOutputStream out=file.startWrite();
        try{out.write(route.toString().getBytes(StandardCharsets.UTF_8));file.finishWrite(out);}catch(Exception e){file.failWrite(out);throw e;}
    }
    private void refreshOfficeRoute(String slot){
        org.maplibre.android.camera.CameraPosition camera=readyMap.getCameraPosition();boolean rotate=rotationUnlocked;
        showSavedRoute(slot);rotationUnlocked=rotate;readyMap.getUiSettings().setRotateGesturesEnabled(rotate);readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(camera));updateCompass();saveView();
    }
    private static final String[] ROUTING_MODES={"TomTom only","HERE only","TomTom → HERE","HERE → TomTom"};
    private int routingMode(){return Math.max(0,Math.min(3,prefs().getInt("routing_mode",0)));}
    private void chooseRoutingMode(){
        new android.app.AlertDialog.Builder(this).setTitle("Routing provider").setSingleChoiceItems(ROUTING_MODES,routingMode(),(d,w)->{prefs().edit().putInt("routing_mode",w).apply();d.dismiss();requestRouting();}).setNegativeButton("Cancel",null).show();
    }
    private JSONObject officeOptions(String provider){
        try{return new JSONObject(prefs().getString("office_options_"+provider,"{}"));}catch(Exception e){return new JSONObject();}
    }
    private void applyOfficeOptions(okhttp3.HttpUrl.Builder url,String provider,JSONObject o){
        boolean tt=provider.equals("tomtom"),truck=o.optBoolean("truck");
        url.setQueryParameter(tt?"travelMode":"transportMode",truck?"truck":"car");
        url.setQueryParameter(tt?"routeType":"routingMode",o.optString("type",tt?"fastest":"fast"));
        if(tt){url.setQueryParameter("traffic",String.valueOf(o.optBoolean("traffic")));if(o.optBoolean("curb"))url.addQueryParameter("arrivalSidePreference","curbSide");}
        else if(o.has("traffic")&&!o.optBoolean("traffic"))url.addQueryParameter("traffic[mode]","disabled");
        String depart=o.optString("departure","");if(!depart.isEmpty())url.addQueryParameter(tt?"departAt":"departureTime",depart);
        String[] keys={"highway","toll","unpaved","ferry","tunnel","cartrain","hov","border","lez","repeat","uturn"};
        String[] tom={"motorways","tollRoads","unpavedRoads","ferries","tunnels","carTrains","carpools","borderCrossings","lowEmissionZones","alreadyUsedRoads",""};
        String[] her={"controlledAccessHighway","tollRoad","dirtRoad","ferry","tunnel","carShuttleTrain","","","", "", "uTurns"};
        List<String> avoids=new ArrayList<>();for(int i=0;i<keys.length;i++)if(o.optBoolean(keys[i])){String v=tt?tom[i]:her[i];if(!v.isEmpty()){if(tt)url.addQueryParameter("avoid",v);else avoids.add(v);}}
        if(!tt&&!avoids.isEmpty())url.addQueryParameter("avoid[features]",android.text.TextUtils.join(",",avoids));
        String[] nums={"weight","height","width","length","speed","axleweight","axles"};
        String[] tn={"vehicleWeight","vehicleHeight","vehicleWidth","vehicleLength","vehicleMaxSpeed","vehicleAxleWeight","vehicleNumberOfAxles"};
        String[] hn={"vehicle[grossWeight]","vehicle[height]","vehicle[width]","vehicle[length]","vehicle[speedCap]","vehicle[weightPerAxle]",""};
        double[] tf={0.45359237,0.3048,0.3048,0.3048,1.609344,0.45359237,1};
        double[] hf={0.45359237,30.48,30.48,30.48,0.44704,0.45359237,1};
        for(int i=0;i<nums.length;i++){double v=o.optDouble(nums[i],0);if(v<=0||(!truck&&i!=4))continue;String name=tt?tn[i]:hn[i];if(name.isEmpty())continue;double converted=v*(tt?tf[i]:hf[i]);boolean integer=tt?(i==0||i>=4):i!=4;url.addQueryParameter(name,integer?Long.toString(Math.round(converted)):String.format(Locale.US,"%.3f",converted));}
    }
    private void officeLabel(LinearLayout panel,String value){TextView t=new TextView(this);t.setText(value);t.setPadding(0,dp(12),0,dp(3));t.setTypeface(null,android.graphics.Typeface.BOLD);panel.addView(t);}
    private void showProviderOptions(String provider){
        boolean tt=provider.equals("tomtom");JSONObject old=officeOptions(provider);
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(20),dp(8),dp(20),dp(12));
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);scroll.addView(panel);
        String[] types=tt?new String[]{"fastest","shortest","short","eco"}:new String[]{"fast","short"};
        String[] labels=tt?new String[]{"Fastest","Shortest","Balanced","Eco"}:new String[]{"Fastest","Shortest"};
        officeLabel(panel,"Route type");Spinner type=new Spinner(this);type.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,labels));type.setSelection(Math.max(0,java.util.Arrays.asList(types).indexOf(old.optString("type",types[0]))));panel.addView(type);
        java.util.LinkedHashMap<String,android.widget.CheckBox> checks=new java.util.LinkedHashMap<>();
        String[] keys={"traffic","curb","forward","uturn","highway","toll","unpaved","ferry","tunnel","cartrain","hov","border","lez","repeat","truck"};
        String[] names={"Use live traffic","Prefer curbside delivery","Continue forward at deliveries","Avoid U-turns globally","Avoid highways","Avoid toll roads","Avoid unpaved roads","Avoid ferries","Avoid tunnels","Avoid car trains","Avoid HOV lanes","Avoid border crossings","Avoid low emission zones","Avoid previously used roads","Truck routing"};
        for(int i=0;i<keys.length;i++){if(tt&&(i==2||i==3)||!tt&&i>=10&&i<=13)continue;if(i==1)officeLabel(panel,"Delivery approach");if(i==4)officeLabel(panel,"Road avoidance");if(i==14)officeLabel(panel,"Vehicle profile");android.widget.CheckBox b=new android.widget.CheckBox(this);b.setText(names[i]);b.setChecked(old.optBoolean(keys[i],i==0&&!tt));panel.addView(b);checks.put(keys[i],b);}
        officeLabel(panel,"Scheduled departure (optional ISO date/time)");android.widget.EditText departure=new android.widget.EditText(this);departure.setSingleLine(true);departure.setHint("2026-12-01T06:00:00");departure.setText(old.optString("departure",""));panel.addView(departure);
        String[] nk={"weight","height","width","length","speed","axleweight","axles"};String[] nl={"Gross weight (lb)","Height (ft)","Width (ft)","Length (ft)","Maximum speed (mph)","Axle weight (lb)","Number of axles"};
        java.util.LinkedHashMap<String,android.widget.EditText> fields=new java.util.LinkedHashMap<>();
        for(int i=0;i<nk.length;i++){if(!tt&&i==6)continue;officeLabel(panel,nl[i]);android.widget.EditText e=new android.widget.EditText(this);e.setSingleLine(true);e.setInputType(8194);e.setHint("Optional");e.setText(old.optString(nk[i],""));panel.addView(e);fields.put(nk[i],e);}
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle((tt?"TomTom":"HERE")+" routing preferences").setView(scroll).setNegativeButton("Cancel",null).setNeutralButton("Defaults",null).setPositiveButton("Save",null).create();
        dialog.setOnShowListener(v->{dialog.getButton(-3).setOnClickListener(b->{prefs().edit().remove("office_options_"+provider).apply();dialog.dismiss();requestRouting();});dialog.getButton(-1).setOnClickListener(b->{try{JSONObject o=new JSONObject();o.put("type",types[type.getSelectedItemPosition()]);for(String k:checks.keySet())o.put(k,checks.get(k).isChecked());String d=departure.getText().toString().trim();if(!d.isEmpty()){try{java.time.OffsetDateTime.parse(d);}catch(Exception ex){java.time.LocalDateTime.parse(d);}o.put("departure",d);}for(String k:fields.keySet()){String s=fields.get(k).getText().toString().trim();if(!s.isEmpty()){double n=Double.parseDouble(s);if(!Double.isFinite(n)||n<=0||k.equals("speed")&&n>155||k.equals("axles")&&n!=Math.rint(n))throw new Exception("Invalid vehicle value");o.put(k,s);}}prefs().edit().putString("office_options_"+provider,o.toString()).apply();dialog.dismiss();requestRouting();}catch(Exception ex){Toast.makeText(this,"Check departure time and vehicle values",Toast.LENGTH_LONG).show();}});});dialog.show();
    }
    private void showRoutingSettings(){
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(20),dp(8),dp(20),dp(8));
        Spinner mode=new Spinner(this);mode.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,ROUTING_MODES));mode.setSelection(routingMode());panel.addView(mode);
        TextView note=new TextView(this);note.setText("Keys are stored encrypted on this device. Use Recalculate Route to test the selected provider.");panel.addView(note);
        android.widget.EditText tt=routingKeyField(panel,"TomTom API key","tomtom_key");
        android.widget.EditText here=routingKeyField(panel,"HERE API key","here_key");
        android.widget.Switch auto=new android.widget.Switch(this);auto.setText("Automatic recalculation");auto.setChecked(prefs().getBoolean("routing_auto",true));panel.addView(auto);
        new android.app.AlertDialog.Builder(this).setTitle("Routing Settings").setView(panel).setNeutralButton("Provider options",(d,w)->new android.app.AlertDialog.Builder(this).setTitle("Choose provider").setItems(new String[]{"HERE","TomTom"},(x,i)->showProviderOptions(i==0?"here":"tomtom")).show()).setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->{try{String t=encryptRoutingKey(tt.getText().toString().trim()),h=encryptRoutingKey(here.getText().toString().trim());prefs().edit().putString("tomtom_key",t).putString("here_key",h).putInt("routing_mode",mode.getSelectedItemPosition()).putBoolean("routing_auto",auto.isChecked()).apply();}catch(Exception ex){Toast.makeText(this,"Unable to save routing keys",Toast.LENGTH_LONG).show();}}).show();
    }
    private android.widget.EditText routingKeyField(LinearLayout panel,String label,String name){
        TextView title=new TextView(this);title.setText(label);panel.addView(title);
        android.widget.EditText field=new android.widget.EditText(this);field.setSingleLine(true);field.setInputType(129);try{field.setText(decryptRoutingKey(prefs().getString(name,"")));}catch(Exception e){Toast.makeText(this,"Saved key unavailable",Toast.LENGTH_SHORT).show();}panel.addView(field);return field;
    }
    private javax.crypto.SecretKey routingSecret()throws Exception{
        java.security.KeyStore ks=java.security.KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        String alias="office_routing_keys";if(!ks.containsAlias(alias)){javax.crypto.KeyGenerator gen=javax.crypto.KeyGenerator.getInstance("AES","AndroidKeyStore");gen.init(new android.security.keystore.KeyGenParameterSpec.Builder(alias,3).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());gen.generateKey();}
        return (javax.crypto.SecretKey)ks.getKey(alias,null);
    }
    private String encryptRoutingKey(String value)throws Exception{
        if(value.isEmpty())return "";javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,routingSecret());return android.util.Base64.encodeToString(cipher.getIV(),2)+":"+android.util.Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)),2);
    }
    private String decryptRoutingKey(String value)throws Exception{
        if(value.isEmpty())return "";String[] parts=value.split(":",2);javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");cipher.init(javax.crypto.Cipher.DECRYPT_MODE,routingSecret(),new javax.crypto.spec.GCMParameterSpec(128,android.util.Base64.decode(parts[0],2)));return new String(cipher.doFinal(android.util.Base64.decode(parts[1],2)),StandardCharsets.UTF_8);
    }
    private void createMoveBar(FrameLayout frame){
        moveBar=new LinearLayout(this);moveBar.setBackgroundColor(0xFF34434F);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.RIGHT);lp.bottomMargin=dp(56);
        frame.addView(moveBar,lp);
        toolbarButton("Start Over",90).setOnClickListener(v->{if(deliveryRoute==null)return;new android.app.AlertDialog.Builder(this).setMessage("Restore original imported order?").setNegativeButton("Cancel",null).setPositiveButton("Restore",(d,w)->{finishMove(false);restoreEdit(deliveryRoute,true);}).show();});
        moveUp=toolbarButton("↑",44);moveDown=toolbarButton("↓",44);wireMoveArrow(moveUp,-1);wireMoveArrow(moveDown,1);
        moveUndo=toolbarButton("Undo",65);moveUndo.setOnClickListener(v->{finishMove(false);if(deliveryRoute!=null)restoreEdit(deliveryRoute,false);});
        moveBar.setVisibility(android.view.View.GONE);updateMoveButtons();
    }
    private Button toolbarButton(String label,int width){
        Button b=new Button(this);b.setText(label);b.setTextSize(12);b.setTextColor(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{0xFFB0B8C0,0xFF111111}));b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(0,0,0,0);moveBar.addView(b,new LinearLayout.LayoutParams(dp(width),dp(48)));return b;
    }
    private void updateMoveButtons(){
        if(moveUp==null)return;
        moveUp.setEnabled(moveOriginal!=null&&moveIndex>0);
        moveDown.setEnabled(moveOriginal!=null&&moveStops!=null&&moveIndex<moveStops.length()-1);
        JSONArray history=deliveryRoute==null?null:deliveryRoute.optJSONArray("edit_history");
        moveUndo.setEnabled(history!=null&&history.length()>0);
    }
    private void beginMove(int index){
        if(moveOriginal!=null||relocatingRoute!=null||draftOriginal!=null)return;
        try{
            moveOriginal=deliveryRoute;moveStops=new JSONArray(deliveryRoute.getJSONArray("stops").toString());
            for(int i=0;i<moveStops.length();i++){JSONObject s=moveStops.getJSONObject(i);if(!s.has("original_index"))s.put("original_index",i+1);}
            moveFrom=moveIndex=index;moveScroll=deliveryScroll.getScrollY();
            hideControls();
            previewMove();
        }catch(Exception e){clearMove();editError(e);}
    }
    private void wireMoveArrow(Button b,int direction){
        b.setOnClickListener(v->stepMove(direction));
        b.setOnTouchListener(new android.view.View.OnTouchListener(){
            boolean repeated;
            final Runnable repeat=new Runnable(){public void run(){if(moveOriginal==null)return;repeated=true;stepMove(direction);if(moveOriginal!=null&&moveIndex+direction>=0&&moveIndex+direction<moveStops.length())moveHandler.postDelayed(this,160);}};
            public boolean onTouch(android.view.View v,android.view.MotionEvent e){
                switch(e.getActionMasked()){
                case android.view.MotionEvent.ACTION_DOWN:repeated=false;moveHandler.postDelayed(repeat,450);return false;
                case android.view.MotionEvent.ACTION_UP:moveHandler.removeCallbacks(repeat);return repeated;
                case android.view.MotionEvent.ACTION_CANCEL:moveHandler.removeCallbacks(repeat);return false;
                }return false;
            }
        });
    }
    private void stepMove(int direction){
        if(moveOriginal==null)return;
        int target=moveIndex+direction;if(target<0||target>=moveStops.length())return;
        try{Object a=moveStops.get(moveIndex),b=moveStops.get(target);moveStops.put(moveIndex,b);moveStops.put(target,a);moveIndex=target;finishMove(true);}catch(Exception e){editError(e);}
    }
    private void previewMove()throws Exception{
        renderDeliveryRows(deliveryScroll.getScrollY());
        final int selected=moveIndex;
        deliveryScroll.post(()->{if(moveOriginal==null||moveIndex!=selected)return;android.view.View row=deliveryRows.getChildAt(selected*2);if(row!=null){int y=deliveryScroll.getScrollY();if(row.getTop()<y)deliveryScroll.scrollTo(0,row.getTop());else if(row.getBottom()>y+deliveryScroll.getHeight())deliveryScroll.scrollTo(0,row.getBottom()-deliveryScroll.getHeight());}});
        updateMoveMarkers(moveStops,moveIndex);
        moveUp.setEnabled(moveIndex>0);moveDown.setEnabled(moveIndex<moveStops.length()-1);
        status.setText("Editing delivery "+(moveIndex+1)+" of "+moveStops.length()+" • tap destination position");
    }
    private void updateMoveMarkers(JSONArray stops,int selected)throws Exception{
        if(readyStyle==null)return;
        GeoJsonSource source=readyStyle.getSourceAs("stops-source");if(source==null)return;
        List<Feature> markers=new ArrayList<>();
        for(int i=0;i<stops.length();i++){
            JSONObject s=stops.getJSONObject(i);double lat=s.getDouble("lat"),lon=s.getDouble("lon");
            int count=1;boolean later=false,highlight=i==selected;
            for(int j=0;j<stops.length();j++){if(j==i)continue;JSONObject other=stops.getJSONObject(j);if(lat==other.getDouble("lat")&&lon==other.getDouble("lon")){if(j<i)later=true;else count++;if(j==selected)highlight=true;}}
            if(later)continue;
            int color=highlight?0xFF8545B5:stopColor(s,0xFF1A6DB3);
            String icon="move_stop_"+(i+1)+"_"+count+"_"+color;
            readyStyle.addImage(icon,numberIcon(i+1,count,color));
            Feature f=Feature.fromGeometry(checkedPoint(lat,lon));f.addStringProperty("icon",icon);f.addStringProperty("address",s.getString("address"));f.addNumberProperty("number",i+1);markers.add(f);
        }
        JSONObject shop=deliveryRoute.optJSONObject("shop");if(shop!=null){Feature f=Feature.fromGeometry(checkedPoint(shop.getDouble("lat"),shop.getDouble("lon")));f.addStringProperty("icon","shop_marker");markers.add(f);}
        source.setGeoJson(FeatureCollection.fromFeatures(markers));
    }
    private void clearMove(){
        moveHandler.removeCallbacksAndMessages(null);
        moveOriginal=null;moveStops=null;moveFrom=moveIndex=-1;
        updateMoveButtons();
    }
    private void finishMove(boolean save){
        if(moveOriginal==null)return;
        JSONObject expected=moveOriginal;JSONArray edited=moveStops;int scroll=moveScroll;
        clearMove();
        try{updateMoveMarkers(expected.getJSONArray("stops"),-1);renderDeliveryRows(scroll);}catch(Exception e){editError(e);}
        if(!save)status.setText("Editing cancelled • saved order unchanged");
        if(save)try{JSONObject route=currentForEdit(expected);rememberEdit(route);saveEdited(route,edited,0);if(!prefs().getBoolean("routing_auto",true))status.setText("Order saved • dashed links need road routing");}catch(Exception e){editError(e);}
    }

    private static final int TICKET_FOLDER=7819;
    private void pickTicketFolder(){
        android.content.Intent i=new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION|android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i,TICKET_FOLDER);
    }
    private android.net.Uri ticketChild(android.net.Uri tree,String parent,String name,boolean directory)throws Exception{
        android.net.Uri children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);
        String[] cols={"document_id","_display_name","mime_type"};
        android.net.Uri match=null;
        java.util.regex.Pattern picture=java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(name)+"(?:_.*)?\\.(jpg|jpeg|png|webp)",java.util.regex.Pattern.CASE_INSENSITIVE);
        try(android.database.Cursor c=getContentResolver().query(children,cols,null,null,null)){
            if(c!=null)while(c.moveToNext()){
                String n=c.getString(1),mime=c.getString(2);
                boolean dir="vnd.android.document/directory".equals(mime);
                if(n!=null&&dir==directory&&(directory?n.equals(name):n.equalsIgnoreCase(name)||picture.matcher(n).matches())){
                    if(match!=null)throw new Exception("Multiple matches for "+name);
                    match=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0));
                }
            }
        }
        if(match!=null)return match;
        throw new Exception("Not found: "+name);
    }
    private static String ticketAddressKey(String value){
        String v=value.toLowerCase(java.util.Locale.US).replaceAll("[^a-z0-9 ]"," ").replaceAll("\\s+"," ").trim();
        v=v.replaceFirst(" (?:ma|massachusetts)(?: \\d{5}(?: \\d{4})?)?$","").replaceFirst(" \\d{5}(?: \\d{4})?$","");
        String[][] words={{"st","street"},{"rd","road"},{"ave","avenue"},{"ln","lane"},{"dr","drive"},{"ct","court"},{"hwy","highway"},{"pl","place"},{"ter","terrace"},{"blvd","boulevard"}};
        for(String[] w:words)v=v.replaceAll("\\b"+w[0]+"\\b",w[1]);
        return v.trim();
    }
    private static class TicketCandidate{
        final android.net.Uri uri;final String name,key;final int number;
        TicketCandidate(android.net.Uri u,String n){uri=u;name=n;
            java.util.regex.Matcher m=java.util.regex.Pattern.compile("^(\\d+)(?:_(.*))?\\.(?:jpg|jpeg|png|webp)$",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(n);
            int num=-1;String k="";if(m.matches()){try{num=Integer.parseInt(m.group(1));}catch(Exception ignored){}if(m.group(2)!=null)k=ticketAddressKey(m.group(2));}number=num;key=k;
        }
    }
    private void viewTicket(JSONObject route,JSONObject stop){
        String name=route.optString("list_name").trim();
        final String folder=name.endsWith(".json")?name.substring(0,name.length()-5):name;
        String saved=prefs().getString("ticket_tree","");
        if(saved.isEmpty()){new android.app.AlertDialog.Builder(this).setMessage("Select the OO Pics root folder first.").setPositiveButton("Choose folder",(d,w)->pickTicketFolder()).setNegativeButton("Cancel",null).show();return;}
        int index=stop.optInt("original_index",-1);
        boolean trusted=!route.optBoolean("ticket_sync_disabled")&&!prefs().getBoolean("ticket_exported_"+name,false)&&!stop.optBoolean("added")&&index>0;
        String mapped=prefs().getString("ticket_order_"+name,"");
        if(trusted&&!mapped.isEmpty()){
            String[] entries=mapped.split(",",-1);int position=-1;
            for(int j=0;j<entries.length;j++)if(entries[j].equals(Integer.toString(index)))position=j+1;
            if(position<1)trusted=false;else index=position;
        }
        final int preferred=index;final boolean confirmed=trusted;
        final String key=ticketAddressKey(stop.optString("address"));
        new Thread(()->{try{
            android.net.Uri tree=android.net.Uri.parse(saved);
            android.net.Uri dir=ticketChild(tree,android.provider.DocumentsContract.getTreeDocumentId(tree),folder,true);
            android.net.Uri children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,android.provider.DocumentsContract.getDocumentId(dir));
            java.util.ArrayList<TicketCandidate> files=new java.util.ArrayList<>();
            try(android.database.Cursor c=getContentResolver().query(children,new String[]{"document_id","_display_name","mime_type"},null,null,null)){
                if(c!=null)while(c.moveToNext()){
                    String n=c.getString(1);if(n!=null&&n.matches("(?i).*\\.(jpg|jpeg|png|webp)$")&&!"vnd.android.document/directory".equals(c.getString(2)))files.add(new TicketCandidate(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0)),n));
                }
            }
            files.sort((a,b)->{int cmp=Integer.compare(a.number,b.number);return cmp!=0?cmp:a.name.compareToIgnoreCase(b.name);});
            if(files.isEmpty())throw new Exception("No ticket pictures found");
            int byNumber=-1,byAddress=-1,numberCount=0,addressCount=0,routeCount=0;
            for(int i=0;i<files.size();i++){TicketCandidate f=files.get(i);if(preferred>0&&f.number==preferred){byNumber=i;numberCount++;}if(!key.isEmpty()&&key.equals(f.key)){byAddress=i;addressCount++;}}
            JSONArray stops=route.getJSONArray("stops");for(int i=0;i<stops.length();i++)if(key.equals(ticketAddressKey(stops.getJSONObject(i).optString("address"))))routeCount++;
            final boolean unique=addressCount==1&&routeCount==1;
            boolean verified=confirmed&&numberCount==1;
            int selected=verified?byNumber:unique?byAddress:numberCount==1?byNumber:0;
            if(!verified&&unique)verified=true;
            final int initial=selected;final boolean initialVerified=verified;
            runOnUiThread(()->{if(!isFinishing()&&deliveryRoute==route)openTicketCandidate(route,stop,files,initial,initialVerified);});
        }catch(Exception e){runOnUiThread(()->{if(!isFinishing()&&deliveryRoute==route)new android.app.AlertDialog.Builder(this).setTitle("Ticket unavailable").setMessage(folder+"\n"+e.getMessage()).setPositiveButton("OK",null).show();});}},"ticket-scan").start();
    }
    private void openTicketCandidate(JSONObject route,JSONObject stop,java.util.ArrayList<TicketCandidate> files,int position,boolean verified){
        TicketCandidate candidate=files.get(position);
        new Thread(()->{try{
            Bitmap bitmap;
            android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();opts.inJustDecodeBounds=true;
            try(InputStream in=getContentResolver().openInputStream(candidate.uri)){android.graphics.BitmapFactory.decodeStream(in,null,opts);}
            opts.inSampleSize=1;while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>4096)opts.inSampleSize*=2;
            opts.inJustDecodeBounds=false;
            try(InputStream in=getContentResolver().openInputStream(candidate.uri)){bitmap=android.graphics.BitmapFactory.decodeStream(in,null,opts);}
            if(bitmap==null)throw new Exception("Cannot decode ticket");
            runOnUiThread(()->{if(!isFinishing()&&deliveryRoute==route)showTicketBitmap(bitmap,stop.optString("address"),candidate.name,verified,position>0?()->openTicketCandidate(route,stop,files,position-1,false):null,position+1<files.size()?()->openTicketCandidate(route,stop,files,position+1,false):null);else bitmap.recycle();});
        }catch(Exception e){runOnUiThread(()->{if(!isFinishing()&&deliveryRoute==route)new android.app.AlertDialog.Builder(this).setTitle("Ticket unavailable").setMessage(candidate.name+"\n"+e.getMessage()).setPositiveButton("OK",null).show();});}},"ticket-read").start();
    }
    private void showTicketBitmap(Bitmap bitmap,String address,String filename,boolean verified,Runnable previous,Runnable next){
        android.app.Dialog dialog=new android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar);
        android.widget.LinearLayout panel=new android.widget.LinearLayout(this);panel.setOrientation(1);panel.setBackgroundColor(Color.BLACK);
        Button close=new Button(this);close.setText("Close — "+address);panel.addView(close);close.setOnClickListener(v->dialog.dismiss());
        if(!verified){
            android.widget.TextView warning=new android.widget.TextView(this);warning.setText("WARNING — UNVERIFIED TICKET\nThis picture may belong to another delivery. Verify the address on the ticket.");warning.setTextColor(Color.BLACK);warning.setBackgroundColor(0xffffd166);warning.setPadding(dp(12),dp(8),dp(12),dp(8));panel.addView(warning);
            android.widget.TextView fileLabel=new android.widget.TextView(this);fileLabel.setText(filename);fileLabel.setTextColor(Color.WHITE);panel.addView(fileLabel);
            android.widget.LinearLayout controls=new android.widget.LinearLayout(this);
            Button prev=new Button(this);prev.setText("Previous picture");prev.setEnabled(previous!=null);prev.setOnClickListener(v->{dialog.dismiss();if(previous!=null)previous.run();});controls.addView(prev,new android.widget.LinearLayout.LayoutParams(0,-2,1));
            Button nxt=new Button(this);nxt.setText("Next picture");nxt.setEnabled(next!=null);nxt.setOnClickListener(v->{dialog.dismiss();if(next!=null)next.run();});controls.addView(nxt,new android.widget.LinearLayout.LayoutParams(0,-2,1));panel.addView(controls);
        }
        android.widget.ImageView image=new android.widget.ImageView(this);image.setImageBitmap(bitmap);image.setScaleType(android.widget.ImageView.ScaleType.MATRIX);
        panel.addView(image,new android.widget.LinearLayout.LayoutParams(-1,0,1));
        android.graphics.Matrix matrix=new android.graphics.Matrix();
        float[] fit={1},last={0,0};
        Runnable reset=()->{fit[0]=Math.min((float)image.getWidth()/bitmap.getWidth(),(float)image.getHeight()/bitmap.getHeight());matrix.reset();matrix.postScale(fit[0],fit[0]);matrix.postTranslate((image.getWidth()-bitmap.getWidth()*fit[0])/2,(image.getHeight()-bitmap.getHeight()*fit[0])/2);image.setImageMatrix(matrix);};
        android.view.ScaleGestureDetector scale=new android.view.ScaleGestureDetector(this,new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener(){public boolean onScale(android.view.ScaleGestureDetector d){float[] values=new float[9];matrix.getValues(values);float current=values[0];float target=Math.max(fit[0],Math.min(fit[0]*8,current*d.getScaleFactor()));matrix.postScale(target/current,target/current,d.getFocusX(),d.getFocusY());image.setImageMatrix(matrix);return true;}});
        android.view.GestureDetector gestures=new android.view.GestureDetector(this,new android.view.GestureDetector.SimpleOnGestureListener(){public boolean onDown(android.view.MotionEvent e){return true;}public boolean onDoubleTap(android.view.MotionEvent e){float[] values=new float[9];matrix.getValues(values);if(values[0]>fit[0]*1.1f)reset.run();else{matrix.postScale(2.5f,2.5f,e.getX(),e.getY());image.setImageMatrix(matrix);}return true;}});
        image.setOnTouchListener((v,e)->{scale.onTouchEvent(e);gestures.onTouchEvent(e);int action=e.getActionMasked();if(action==android.view.MotionEvent.ACTION_MOVE&&e.getPointerCount()==1&&!scale.isInProgress()){matrix.postTranslate(e.getX()-last[0],e.getY()-last[1]);image.setImageMatrix(matrix);}if(action==android.view.MotionEvent.ACTION_POINTER_UP){int p=e.getActionIndex()==0?1:0;last[0]=e.getX(p);last[1]=e.getY(p);}else{last[0]=e.getX();last[1]=e.getY();}return true;});
        dialog.setContentView(panel);dialog.setOnDismissListener(d->{image.setImageDrawable(null);bitmap.recycle();});dialog.show();image.post(reset);
    }
    private void deliveryOptions(int index){
        if(moveOriginal!=null)return;
        JSONObject expected=deliveryRoute;if(expected==null)return;
        JSONObject s=expected.optJSONArray("stops").optJSONObject(index);if(s==null)return;
        String[] options={"View Ticket","Select delivery","Edit address","Change marker location","Move delivery in list",s.optBoolean("deleted")?"Restore delivery":"Remove delivery","📍 Location View","View in OsmAnd","Tasker options","Set road access point",s.optBoolean("turn_at_delivery")?"Disable turnaround at delivery":"Turn around at delivery","Reset routing options","Update Known Good Address","Add shaping point before this delivery","Add shaping point after this delivery"};
        new android.app.AlertDialog.Builder(this).setTitle((index+1)+" — "+s.optString("address")).setItems(options,(d,w)->{
            if(expected!=deliveryRoute)return;
            if(w==0){viewTicket(expected,s);return;} w--;
            if(w==6){viewInOsmAnd(s);return;}
            if(w>6)w--;
            if(w==0){selectDelivery(index,false);return;}
            if(w==1){
                android.widget.EditText input=new android.widget.EditText(this);input.setText(s.optString("address"));
                new android.app.AlertDialog.Builder(this).setTitle("Edit address").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",(a,b)->{String name=input.getText().toString().trim();if(!name.isEmpty())modifyStop(expected,index,"address",name,null,0);}).show();
            }else if(w==2){
                cancelDraft();selectingKnownAddress=false;selectingAccess=false;relocatingRoute=expected;relocatingIndex=index;
                draftResume=new Button(this);draftResume.setText("Cancel marker move");FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT);lp.bottomMargin=dp(65);rootFrame.addView(draftResume,lp);
                draftResume.setOnClickListener(v->{relocatingRoute=null;relocatingIndex=-1;cancelDraft();});
                Toast.makeText(this,"Long press the new marker location",Toast.LENGTH_LONG).show();
            }else if(w==3){
                beginMove(index);
            }else if(w==4){
                if(s.optBoolean("deleted"))modifyStop(expected,index,"restore",null,null,0);
                else new android.app.AlertDialog.Builder(this).setTitle("Remove delivery?").setItems(new String[]{"Permanently Remove","Leave and Mark Deleted"},(a,b)->{
                    if(b==0)new android.app.AlertDialog.Builder(this).setMessage("Permanently remove this stop from the list?").setNegativeButton("Cancel",null).setPositiveButton("Remove",(x,y)->modifyStop(expected,index,"remove",null,null,0)).show();
                    else modifyStop(expected,index,"delete",null,null,0);
                }).setNegativeButton("Cancel",null).show();
            }else if(w==5){
                try{LocationViewService.open(this,s.optDouble("lat"),s.optDouble("lon"));}catch(Exception e){editError(e);}
            }else if(w==7){
                cancelDraft();selectingKnownAddress=false;selectingAccess=true;relocatingRoute=expected;relocatingIndex=index;
                draftResume=new Button(this);draftResume.setText("Cancel access selection");FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT);lp.bottomMargin=dp(65);rootFrame.addView(draftResume,lp);
                draftResume.setOnClickListener(v->{relocatingRoute=null;relocatingIndex=-1;selectingAccess=false;cancelDraft();});
                Toast.makeText(this,"Long press the actual road access point",Toast.LENGTH_LONG).show();
            }else if(w==8)modifyStop(expected,index,"turn",null,null,0);
            else if(w==9)modifyStop(expected,index,"reset_routing",null,null,0);
            else if(w==10){
                cancelDraft();selectingAccess=false;selectingKnownAddress=true;relocatingRoute=expected;relocatingIndex=index;
                draftResume=new Button(this);draftResume.setText("Cancel address correction");FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT);lp.bottomMargin=dp(65);rootFrame.addView(draftResume,lp);
                draftResume.setOnClickListener(v->{relocatingRoute=null;relocatingIndex=-1;selectingKnownAddress=false;cancelDraft();});
                Toast.makeText(this,"Long press the correct delivery location",Toast.LENGTH_LONG).show();
            }
            else if(w==11||w==12){
                try{List<JSONObject> nodes=shapeNodes(expected,expected.getJSONArray("stops"));int node=index+(expected.optJSONObject("shop")==null?0:1),leg=node;
                    if(w==11){leg=node-1;while(leg>=0&&!activeNode(nodes.get(leg)))leg--;}
                    if(!activeNode(nodes.get(node)))throw new Exception("Delivery is deleted");
                    beginExplicitShape(expected,leg);
                }catch(Exception e){editError(e);}
            }
            else selectDelivery(index,true);
        }).setNegativeButton("Cancel",null).show();
    }
    private void routeEditMenu(){
        if(moveOriginal!=null)return;
        if(deliveryRoute==null)return;JSONObject expected=deliveryRoute;
        new android.app.AlertDialog.Builder(this).setTitle("Route changes").setItems(new String[]{"Undo last change","Restore original office route"},(d,w)->{
            if(w==0)restoreEdit(expected,false);
            else new android.app.AlertDialog.Builder(this).setMessage("Discard all driver changes to this route?").setNegativeButton("Cancel",null).setPositiveButton("Restore",(a,b)->restoreEdit(expected,true)).show();
        }).setNegativeButton("Cancel",null).show();
    }
    private void restoreEdit(JSONObject expected,boolean all){
        try{
            JSONObject route=currentForEdit(expected);JSONArray history=route.optJSONArray("edit_history");
            if(all){
                JSONArray base=route.optJSONArray("office_stops");if(base==null){if(!route.has("original_legs"))throw new Exception("Already original");rememberEdit(route);base=route.getJSONArray("office_stops");}else rememberEdit(route);
                route.remove("shaping_points");saveEdited(route,new JSONArray(base.toString()),0,originalLegs(route),route.optString("original_provider",route.getString("provider")));
            }else{
                if(history==null||history.length()==0)throw new Exception("No saved undo history");
                JSONObject last=history.getJSONObject(history.length()-1);history.remove(history.length()-1);
                route.put("shaping_points",last.optJSONArray("shaping_points")==null?new JSONArray():last.getJSONArray("shaping_points"));saveEdited(route,last.getJSONArray("stops"),last.optInt("next",0),last.optJSONArray("legs"),last.optString("provider",route.getString("provider")));
            }
        }catch(Exception e){editError(e);}
    }
    private boolean handleMapTap(LatLng point){
        if(relocatingRoute!=null||draftOriginal!=null||deliveryRoute==null||readyMap==null||readyStyle==null||readyStyle.getLayer("numbered-stops")==null)return false;
        android.graphics.PointF p=readyMap.getProjection().toScreenLocation(point);
        List<Feature> hits=readyMap.queryRenderedFeatures(p,"numbered-stops");
        JSONObject expected=deliveryRoute;
        int shape=shapeHit(point);if(moveOriginal==null&&shape>=0){new android.app.AlertDialog.Builder(this).setTitle("Shaping point").setItems(new String[]{"Remove shaping point"},(d,w)->{try{JSONObject route=currentForEdit(expected);rememberEdit(route);JSONArray a=shapes(route);int leg=a.getJSONObject(shape).getInt("leg");a.remove(shape);route.put("shaping_points",a);saveShapeEdit(route,leg);}catch(Exception e){editError(e);}}).setNegativeButton("Cancel",null).show();return true;}
        JSONArray stops=moveOriginal!=null?moveStops:expected.optJSONArray("stops");
        if(stops==null)return false;
        for(Feature f:hits)if(f.hasProperty("number")){
            int index=f.getNumberProperty("number").intValue()-1;
            JSONObject s=stops.optJSONObject(index);if(s==null)continue;
            List<Integer> ids=new ArrayList<>();List<String> names=new ArrayList<>();
            for(int i=0;i<stops.length();i++){
                JSONObject other=stops.optJSONObject(i);
                if(other!=null&&other.optDouble("lat")==s.optDouble("lat")&&other.optDouble("lon")==s.optDouble("lon")){
                    ids.add(i);names.add((i+1)+" — "+other.optString("address"));
                }
            }
            if(ids.size()==1)selectDelivery(index,false);
            else if(ids.size()>1)new android.app.AlertDialog.Builder(this).setTitle("Select delivery").setItems(names.toArray(new String[0]),(d,w)->{if(expected==deliveryRoute&&relocatingRoute==null&&draftOriginal==null)selectDelivery(ids.get(w),false);}).setNegativeButton("Cancel",null).show();
            return true;
        }
        return false;
    }

    private JSONObject shapeDragRoute;
    private int shapeDragLeg=-1,shapeDragIndex=-1;
    private LatLng shapeDragStart,shapeDragPoint;
    private float shapeDownX,shapeDownY;
    private boolean shapeMoved;
    private JSONArray shapes(JSONObject route){JSONArray a=route.optJSONArray("shaping_points");return a==null?new JSONArray():a;}
    private List<JSONObject> shapeNodes(JSONObject route,JSONArray stops)throws Exception{
        List<JSONObject> n=new ArrayList<>();JSONObject shop=route.optJSONObject("shop");if(shop!=null)n.add(shop);for(int i=0;i<stops.length();i++)n.add(stops.getJSONObject(i));if(shop!=null)n.add(shop);return n;
    }
    private String shapeNodeKey(JSONObject n){return n.optString("address","")+"|"+n.optDouble("lat")+"|"+n.optDouble("lon");}
    private boolean activeNode(JSONObject n){return !n.optBoolean("deleted");}
    private int nextActiveNode(List<JSONObject> n,int i){for(int j=i+1;j<n.size();j++)if(activeNode(n.get(j)))return j;return -1;}
    private String shapeLegKey(List<JSONObject> n,int i){int j=nextActiveNode(n,i);return !activeNode(n.get(i))||j<0?"":shapeNodeKey(n.get(i))+"→"+shapeNodeKey(n.get(j));}
    private JSONObject skippedLeg()throws Exception{return new JSONObject().put("points",new JSONArray()).put("summary",new JSONObject().put("lengthInMeters",0).put("travelTimeInSeconds",0));}
    private JSONArray activeDraftLegs(JSONObject route,JSONArray stops)throws Exception{
        List<JSONObject> nodes=shapeNodes(route,stops);JSONArray legs=new JSONArray();
        for(int i=0;i+1<nodes.size();i++){
            int j=nextActiveNode(nodes,i);
            legs.put(!activeNode(nodes.get(i))||j<0?skippedLeg():draftLeg(nodes.get(i),nodes.get(j)));
        }
        return legs;
    }
    private boolean hasDeleted(JSONArray stops){for(int i=0;i<stops.length();i++)if(stops.optJSONObject(i).optBoolean("deleted"))return true;return false;}
    private JSONArray keepShapes(JSONObject route,JSONArray stops)throws Exception{
        List<JSONObject> nodes=shapeNodes(route,stops);JSONArray result=new JSONArray(),old=shapes(route);
        for(int i=0;i<old.length();i++){JSONObject s=old.getJSONObject(i);for(int j=0;j+1<nodes.size();j++)if(!shapeLegKey(nodes,j).isEmpty()&&shapeLegKey(nodes,j).equals(s.optString("connection"))){result.put(new JSONObject(s.toString()).put("leg",j));break;}}
        return result;
    }
    private void renderShapes(JSONArray points,LatLng preview){
        if(readyStyle==null)return;
        List<Feature> fs=new ArrayList<>();
        for(int i=0;i<points.length();i++){if(preview!=null&&i==shapeDragIndex)continue;JSONObject s=points.optJSONObject(i);Feature f=Feature.fromGeometry(Point.fromLngLat(s.optDouble("lon"),s.optDouble("lat")));f.addNumberProperty("shape",i);fs.add(f);}
        if(preview!=null)fs.add(Feature.fromGeometry(Point.fromLngLat(preview.getLongitude(),preview.getLatitude())));
        GeoJsonSource source=(GeoJsonSource)readyStyle.getSource("office-shapes-source");
        if(source!=null){source.setGeoJson(FeatureCollection.fromFeatures(fs));return;}
        readyStyle.addSource(new GeoJsonSource("office-shapes-source",FeatureCollection.fromFeatures(fs)));
        org.maplibre.android.style.layers.CircleLayer layer=new org.maplibre.android.style.layers.CircleLayer("office-shapes","office-shapes-source");
        layer.withProperties(PropertyFactory.circleRadius(7f),PropertyFactory.circleColor(Color.WHITE),PropertyFactory.circleStrokeColor(0xFF2375DB),PropertyFactory.circleStrokeWidth(3f));readyStyle.addLayer(layer);
    }
    private int shapeHit(LatLng point){
        if(deliveryRoute==null||readyMap==null)return -1;
        android.graphics.PointF p=readyMap.getProjection().toScreenLocation(point);JSONArray a=shapes(deliveryRoute);
        for(int i=0;i<a.length();i++){JSONObject s=a.optJSONObject(i);android.graphics.PointF q=readyMap.getProjection().toScreenLocation(new LatLng(s.optDouble("lat"),s.optDouble("lon")));if(Math.hypot(p.x-q.x,p.y-q.y)<=dp(14))return i;}return -1;
    }
    private double shapeFraction(JSONObject leg,LatLng point)throws Exception{
        JSONArray pts=leg.getJSONArray("points");double total=0,best=Double.MAX_VALUE,along=0;
        for(int j=1;j<pts.length();j++){JSONObject a=pts.getJSONObject(j-1),b=pts.getJSONObject(j);double x=a.getDouble("longitude")-point.getLongitude(),y=a.getDouble("latitude")-point.getLatitude(),dx=b.getDouble("longitude")-a.getDouble("longitude"),dy=b.getDouble("latitude")-a.getDouble("latitude");double len=Math.hypot(dx,dy),t=len==0?0:Math.max(0,Math.min(1,-(x*dx+y*dy)/(len*len)));double dist=Math.hypot(x+t*dx,y+t*dy);if(dist<best){best=dist;along=total+t*len;}total+=len;}return total==0?0.5:along/total;
    }
    private boolean beginShapeDrag(LatLng point){
        if(deliveryRoute==null||readyMap==null||readyStyle==null||draftOriginal!=null||relocatingRoute!=null||moveOriginal!=null)return false;
        try{
            int index=shapeHit(point);int leg;LatLng start=point;
            if(index>=0){JSONObject s=shapes(deliveryRoute).getJSONObject(index);leg=s.getInt("leg");start=new LatLng(s.getDouble("lat"),s.getDouble("lon"));}
            else{double[] hit=nearestLeg(deliveryRoute.getJSONArray("legs"),point.getLatitude(),point.getLongitude(),true);leg=(int)hit[0];if(leg<0)return false;start=new LatLng(hit[2],hit[3]);android.graphics.PointF a=readyMap.getProjection().toScreenLocation(point),b=readyMap.getProjection().toScreenLocation(start);if(Math.hypot(a.x-b.x,a.y-b.y)>dp(18))return false;}
            shapeDragRoute=deliveryRoute;shapeDragLeg=leg;shapeDragIndex=index;shapeDragStart=start;shapeDragPoint=start;shapeMoved=false;renderShapes(shapes(deliveryRoute),start);return true;
        }catch(Exception e){return false;}
    }
    private void finishShapeDrag(boolean commit){
        JSONObject expected=shapeDragRoute;int leg=shapeDragLeg,index=shapeDragIndex;LatLng start=shapeDragStart,end=shapeDragPoint;boolean moved=shapeMoved;
        shapeDragRoute=null;shapeDragIndex=-1;shapeDragLeg=-1;
        if(expected==null||expected!=deliveryRoute)return;
        renderShapes(shapes(expected),null);
        if(!commit||!moved)return;
        try{
            List<JSONObject> nodes=shapeNodes(expected,expected.getJSONArray("stops"));int to=nextActiveNode(nodes,leg);
            if(to<0||!activeNode(nodes.get(leg)))throw new Exception("No active route leg");
            if(index<0&&expected.getJSONArray("legs").getJSONObject(leg).optBoolean("unrouted")){
                new android.app.AlertDialog.Builder(this).setTitle("Shape uncalculated leg").setMessage(nodes.get(leg).optString("address","Shop")+" → "+nodes.get(to).optString("address","Shop")).setNegativeButton("Cancel",null).setPositiveButton("Apply",(d,w)->commitShapeDrag(expected,leg,index,start,end)).show();
            }else commitShapeDrag(expected,leg,index,start,end);
        }catch(Exception e){editError(e);}
    }
    private void commitShapeDrag(JSONObject expected,int leg,int index,LatLng start,LatLng end){
        if(expected!=deliveryRoute)return;
        try{JSONObject route=currentForEdit(expected);rememberEdit(route);JSONArray old=shapes(route),next=new JSONArray();List<JSONObject> nodes=shapeNodes(route,route.getJSONArray("stops"));
            logDebug("SHAPE EDIT leg="+leg+" connection="+shapeLegKey(nodes,leg)+" target="+end.getLatitude()+","+end.getLongitude());
            JSONObject s=index>=0?new JSONObject(old.getJSONObject(index).toString()):new JSONObject().put("leg",leg).put("connection",shapeLegKey(nodes,leg)).put("fraction",shapeFraction(route.getJSONArray("legs").getJSONObject(leg),start));
            s.put("lat",end.getLatitude()).put("lon",end.getLongitude());
            for(int i=0;i<old.length();i++)if(i!=index)next.put(old.get(i));next.put(s);route.put("shaping_points",next);saveShapeEdit(route,leg);
        }catch(Exception e){editError(e);}
    }
    private void saveShapeEdit(JSONObject route,int leg)throws Exception{
        cancelRouting();JSONArray legs=route.getJSONArray("legs");List<JSONObject> nodes=shapeNodes(route,route.getJSONArray("stops"));int end=nextActiveNode(nodes,leg);if(!activeNode(nodes.get(leg))||end<0)throw new Exception("No active route leg");JSONObject draft=draftLeg(nodes.get(leg),nodes.get(end));JSONArray pts=new JSONArray();pts.put(draft.getJSONArray("points").get(0));for(JSONObject s:orderedShapes(route,leg))pts.put(new JSONObject().put("latitude",s.getDouble("lat")).put("longitude",s.getDouble("lon")));pts.put(draft.getJSONArray("points").get(1));draft.put("points",pts);legs.put(leg,draft);updateRouteSummary(route);RouteInstaller.validate(route.toString());writeOfficeRoute(route);refreshOfficeRoute(route.getString("route"));requestRouting();
    }
    private List<JSONObject> orderedShapes(JSONObject route,int leg)throws Exception{
        List<JSONObject> list=new ArrayList<>();JSONArray a=shapes(route);for(int i=0;i<a.length();i++){JSONObject s=a.getJSONObject(i);if(s.optInt("leg",-1)==leg)list.add(s);}list.sort((x,y)->Double.compare(x.optDouble("fraction"),y.optDouble("fraction")));return list;
    }
    private String nodeLabel(JSONObject route,List<JSONObject> nodes,int i){
        boolean shop=route.optJSONObject("shop")!=null;
        return shop&&(i==0||i==nodes.size()-1)?"Shop":"#"+(i+(shop?0:1))+" "+nodes.get(i).optString("address");
    }
    private String legLabel(JSONObject route,int leg)throws Exception{
        List<JSONObject> nodes=shapeNodes(route,route.getJSONArray("stops"));
        if(leg<0||leg>=nodes.size()-1||!activeNode(nodes.get(leg)))throw new Exception("No active connection");
        int to=nextActiveNode(nodes,leg);if(to<0)throw new Exception("No active connection");
        return nodeLabel(route,nodes,leg)+" → "+nodeLabel(route,nodes,to);
    }
    private void showFailedLeg(JSONObject expected,int leg,String message){
        clearFailedHighlight();status.setText("Routing failed • "+message);
        if(leg<0)return;
        try{
            String label=legLabel(expected,leg);
            status.setText("Routing failed • "+message+"\n"+label+"\nTap to add shaping point");
            status.setOnClickListener(v->{if(expected==deliveryRoute)new android.app.AlertDialog.Builder(this).setTitle("Routing failed").setMessage(message+"\n"+label).setNegativeButton("Cancel",null).setPositiveButton("Add shaping point",(d,w)->beginExplicitShape(expected,leg)).show();});
            if(readyStyle!=null){
                List<JSONObject> nodes=shapeNodes(expected,expected.getJSONArray("stops"));int to=nextActiveNode(nodes,leg);
                List<Point> pts=new ArrayList<>();pts.add(checkedPoint(nodes.get(leg).getDouble("lat"),nodes.get(leg).getDouble("lon")));
                for(JSONObject sh:orderedShapes(expected,leg))pts.add(checkedPoint(sh.getDouble("lat"),sh.getDouble("lon")));
                pts.add(checkedPoint(nodes.get(to).getDouble("lat"),nodes.get(to).getDouble("lon")));
                readyStyle.addSource(new GeoJsonSource("failed-leg-source",FeatureCollection.fromFeatures(java.util.Arrays.asList(Feature.fromGeometry(LineString.fromLngLats(pts))))));
                LineLayer line=new LineLayer("failed-leg-line","failed-leg-source");line.withProperties(PropertyFactory.lineColor(0xFFAA22CC),PropertyFactory.lineWidth(5f),PropertyFactory.lineDasharray(new Float[]{2f,2f}));readyStyle.addLayerBelow(line,"numbered-stops");
            }
        }catch(Exception e){logDebug("Failed leg display "+e.getMessage());}
    }
    private void beginExplicitShape(JSONObject expected,int leg){
        if(expected!=deliveryRoute||readyStyle==null||moveOriginal!=null||relocatingRoute!=null||draftOriginal!=null||sectionSelecting||shapeDragRoute!=null)return;
        try{
            String label=legLabel(expected,leg);clearExplicitShape();
            explicitShapeRoute=expected;explicitShapeLeg=leg;
            explicitShapeCancel=new Button(this);explicitShapeCancel.setText("Cancel shaping point");
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT);lp.bottomMargin=dp(65);rootFrame.addView(explicitShapeCancel,lp);
            explicitShapeCancel.setOnClickListener(v->clearExplicitShape());
            Toast.makeText(this,"Long press road for "+label,Toast.LENGTH_LONG).show();
        }catch(Exception e){editError(e);}
    }
    private void selectExplicitShape(LatLng point){
        JSONObject expected=explicitShapeRoute;int leg=explicitShapeLeg;clearExplicitShape();if(expected!=deliveryRoute)return;
        try{
            List<JSONObject> existing=orderedShapes(expected,leg);String label=legLabel(expected,leg);
            String[] positions=new String[existing.size()+1];for(int i=0;i<positions.length;i++)positions[i]=i==0?"Before existing shaping points":i==existing.size()?"After existing shaping points":"After shaping point "+i;
            if(existing.isEmpty())positions[0]="Add shaping point";
            new android.app.AlertDialog.Builder(this).setTitle(label).setItems(positions,(d,w)->{
                if(expected!=deliveryRoute)return;
                try{JSONObject route=currentForEdit(expected);rememberEdit(route);List<JSONObject> ordered=orderedShapes(route,leg);List<JSONObject> nodes=shapeNodes(route,route.getJSONArray("stops"));
                    ordered.add(w,new JSONObject().put("leg",leg).put("connection",shapeLegKey(nodes,leg)).put("lat",point.getLatitude()).put("lon",point.getLongitude()));
                    JSONArray next=new JSONArray(),old=shapes(route);for(int i=0;i<old.length();i++)if(old.getJSONObject(i).optInt("leg",-1)!=leg)next.put(old.get(i));
                    for(int i=0;i<ordered.size();i++)next.put(ordered.get(i).put("fraction",(i+1.0)/(ordered.size()+1.0)));
                    route.put("shaping_points",next);saveShapeEdit(route,leg);
                }catch(Exception e){editError(e);}
            }).setNegativeButton("Cancel",null).show();
        }catch(Exception e){editError(e);}
    }
    private boolean handleMapLongPress(LatLng point){
        if(explicitShapeRoute!=null){selectExplicitShape(point);return true;}
        if(sectionSelecting){selectSectionPoint(point);return true;}
        if(moveOriginal!=null)return true;
        if(relocatingRoute!=null){
            JSONObject expected=relocatingRoute;int index=relocatingIndex;boolean access=selectingAccess,known=selectingKnownAddress;selectingAccess=false;selectingKnownAddress=false;relocatingRoute=null;relocatingIndex=-1;cancelDraft();
            if(known){if(expected==deliveryRoute)confirmKnownAddress(expected,index,point);return true;}
            if(expected==deliveryRoute)new android.app.AlertDialog.Builder(this).setMessage(access?"Use selected road access point?":"Move marker to selected location?").setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->modifyStop(expected,index,access?"access":"location",null,point,0)).show();
            return true;
        }
        if(draftOriginal==null&&deliveryRoute!=null&&readyStyle!=null&&readyStyle.getLayer("numbered-stops")!=null){
            android.graphics.PointF p=readyMap.getProjection().toScreenLocation(point);
            List<Feature> hits=readyMap.queryRenderedFeatures(p,"numbered-stops");
            for(Feature f:hits)if(f.hasProperty("number")){
                int index=f.getNumberProperty("number").intValue()-1;JSONArray stops=deliveryRoute.optJSONArray("stops");JSONObject s=stops.optJSONObject(index);if(s==null)continue;
                List<Integer> ids=new ArrayList<>();List<String> names=new ArrayList<>();
                for(int i=0;i<stops.length();i++){JSONObject other=stops.optJSONObject(i);if(other.optDouble("lat")==s.optDouble("lat")&&other.optDouble("lon")==s.optDouble("lon")){ids.add(i);names.add((i+1)+" — "+other.optString("address"));}}
                if(ids.size()==1)deliveryOptions(index);else new android.app.AlertDialog.Builder(this).setTitle("Select delivery").setItems(names.toArray(new String[0]),(d,w)->deliveryOptions(ids.get(w))).show();
                return true;
            }
        }
        if(beginShapeDrag(point))return true;
        beginAddDelivery(point);return true;
    }

    private void selectDelivery(int index,boolean longPress){
        if(deliveryRoute==null)return;
        if(moveOriginal==null){beginMove(index);return;}
        if(index<0||index>=moveStops.length())return;
        if(index==moveIndex){finishMove(false);return;}
        try{Object selected=moveStops.get(moveIndex);JSONArray reordered=new JSONArray();for(int i=0;i<moveStops.length();i++)if(i!=moveIndex)reordered.put(moveStops.get(i));JSONArray result=new JSONArray();int j=0;for(int i=0;i<moveStops.length();i++)result.put(i==index?selected:reordered.get(j++));moveStops=result;finishMove(true);}catch(Exception e){editError(e);}
    }

    private TextView status, offlineStatus, mileage;
    private Button compass;
    private boolean rotationUnlocked=false;
    private Button downloadButton, showRouteButton, showRegionButton, diagnosticButton;
    private Spinner regionPicker;
    private final java.util.HashMap<String, OfflineRegion> savedRegions = new java.util.HashMap<>();
    private int activeRegionIndex = -1;
    private OfflineRegion offlineRegion;
    private boolean downloading;
    private int markerPercent=75, retryCount=0;
    private long retryProgress=-1;
    private boolean retryPending=false;
    private final android.os.Handler retryHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean downloadAll;
    private boolean regionsReady;
    private Button allButton;
    private static final int FIRST_STATE_REGION = 7;
    private long batchBytes;
    private long batchTiles;
    private long downloadStart;
    private long initialBytes = -1;
    private OfflineRegionStatus lastDownloadStatus;
    private MapLibreMap readyMap;
    private Style readyStyle;
    private boolean demoRouteShown;
    private static final int IMPORT_ROUTE = 1401;
    private String pendingSlot;
    private LinearLayout controls, maintenance;
    private Button menuButton;
    private Runnable menuButtonReset;
    private TextView menuDate;
    private Button deleteExButton;
    private boolean dismissMenuGesture;
    private final StringBuilder debugLog = new StringBuilder();
    private boolean reloading;
    private org.maplibre.android.camera.CameraPosition reloadCamera;
    private LatLngBounds routeBounds;
    private final java.util.Map<String,Button> slotButtons=new java.util.HashMap<>();
    private final String[] routeSlots = {"AM","PM","EX"};

    private static final String STYLE_URL = "https://tiles.openfreemap.org/styles/liberty";
    private static final String[] REGION_NAMES = {
        "Athol high-detail test (z9-16)", "Greenfield detail test (z9-16)", "Western MA pilot", "Central MA pilot",
        "Eastern MA pilot", "Cape & Islands pilot", "North Quabbin measurement (z9-16)",
        "Massachusetts West (z9-16)", "Massachusetts Central (z9-16)",
        "Massachusetts Northeast (z9-16)", "Massachusetts Southeast & Islands (z9-16)"
    };
    private static final String[] REGION_IDS = {
        "athol-detail-test-v05", "greenfield-detail-test-v07", "western-ma-pilot-v04", "central-ma-pilot-v04",
        "eastern-ma-pilot-v04", "cape-islands-pilot-v04", "north-quabbin-measurement-v12",
        "ma-west-v13", "ma-central-v13", "ma-northeast-v13", "ma-southeast-v13"
    };
    // Pilot rectangles, NOT verified complete Massachusetts coverage.
    // Coordinates: south, north, west, east.
    private static final double[][] AREAS = {
        {42.58, 42.62, -72.30, -72.25},
        {42.56, 42.60, -72.62, -72.57},
        {42.00, 42.80, -73.50, -72.45},
        {42.00, 42.80, -72.45, -71.55},
        {42.00, 42.80, -71.55, -70.55},
        {41.20, 42.05, -71.30, -69.90},
        {42.48, 42.63, -72.45, -72.30},
        {42.00, 42.90, -73.55, -72.40},
        {42.00, 42.90, -72.40, -71.50},
        {42.00, 42.90, -71.50, -69.80},
        {41.15, 42.00, -71.55, -69.80}
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        logDebug("ACTIVITY_CREATE saved=" + (saved != null));
        android.util.Log.i("RouteLifecycle", "ACTIVITY_CREATE saved=" + (saved != null));
        receiveSharedLocation(getIntent());
        markerPercent=Math.max(20,Math.min(200,getPreferences(MODE_PRIVATE).getInt("marker_percent",75)));
        registerReceiver(routeChanged,new android.content.IntentFilter("com.routebuilder.office.ROUTE_CHANGED"));
        MapLibre.getInstance(this);
        org.maplibre.android.log.Logger.setVerbosity(android.util.Log.VERBOSE);
        logDebug("START v0.1.2 "+networkState());

        // Limit this application's concurrent HTTP requests and identify the client.
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(4);
        dispatcher.setMaxRequestsPerHost(4);
        OkHttpClient mapClient = new OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .addInterceptor(chain -> {
                String url=chain.request().url().toString();
                try {
                    okhttp3.Response response=chain.proceed(chain.request().newBuilder()
                        .header("User-Agent","RichMapLibreRouteViewer/1.3 (Android)").build());
                    logDebug("HTTP "+response.code()+" "+url);
                    return response;
                } catch(java.io.IOException e){logDebug("HTTP failure "+url+" "+e); throw e;}
            })
            .build();
        HttpRequestUtil.setOkHttpClient(mapClient);
        OfflineManager.getInstance(this).setOfflineMapboxTileCountLimit(100000L);

        FrameLayout frame = new FrameLayout(this);
        mapView = new MapView(this);
        frame.addView(mapView);
        status = new TextView(this);
        status.setText("MapLibre Office Builder v0.1.6");
        status.setTextColor(Color.RED);
        status.setBackgroundColor(0xBB182A36);
        status.setPadding(18, 12, 18, 12);
        LinearLayout header=new LinearLayout(this);
        header.setBackgroundColor(0xBB182A36);
        header.setGravity(Gravity.CENTER_VERTICAL);
        status.setBackgroundColor(Color.TRANSPARENT);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.LEFT);
        header.addView(status,new LinearLayout.LayoutParams(-2,-2));
        mileage=new TextView(this); mileage.setTextColor(Color.WHITE); mileage.setGravity(Gravity.LEFT); mileage.setPadding(12,12,18,12);
        header.addView(mileage,new LinearLayout.LayoutParams(-2,-2));
        mileage.setOnClickListener(v->chooseRoutingMode());
        frame.addView(header,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));
        compass=new Button(this);
        compass.setAllCaps(false);
        compass.setText("↑ N");
        compass.setContentDescription("North up locked. Long press to unlock rotation.");
        FrameLayout.LayoutParams cp=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT);
        frame.addView(compass,cp);
        header.addOnLayoutChangeListener((v,l,t,rr,b,ol,ot,orr,ob)->{if(cp.topMargin!=b-t){cp.topMargin=b-t;compass.setLayoutParams(cp);}});
        compass.setOnClickListener(v->lockNorth());
        compass.setOnLongClickListener(v->{if(readyMap==null)return true;rotationUnlocked=true;readyMap.getUiSettings().setRotateGesturesEnabled(true);updateCompass();Toast.makeText(this,"Rotation unlocked. Tap compass to lock north up.",Toast.LENGTH_SHORT).show();return true;});

        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackgroundColor(0xDD182A36);
        regionPicker = new Spinner(this);
        ArrayAdapter<String> regionAdapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_dropdown_item, REGION_NAMES);
        regionPicker.setAdapter(regionAdapter);
        maintenance = new LinearLayout(this);
        maintenance.setOrientation(LinearLayout.VERTICAL);
        maintenance.setVisibility(android.view.View.GONE);
        maintenance.addView(regionPicker);
        showRouteButton = new Button(this);
        showRouteButton.setText("Show demo route (use AFTER disconnecting)");
        showRouteButton.setEnabled(false);
        // Demo route is no longer exposed in the UI.
        LinearLayout slots = new LinearLayout(this);
        slots.setOrientation(LinearLayout.VERTICAL);
        menuDate=new TextView(this);menuDate.setTextColor(Color.WHITE);menuDate.setGravity(Gravity.CENTER);menuDate.setTextSize(18);menuDate.setTypeface(null,android.graphics.Typeface.BOLD);menuDate.setPadding(0,dp(8),0,dp(8));menuDate.setText("Office Route Builder");slots.addView(menuDate);
        for (String slot : routeSlots) {
            Button b = new Button(this);
            slotButtons.put(slot,b);
            b.setText(RouteInstaller.label(this,slot));
            styleMenuButton(b);
            // Office: truck slot buttons hidden; storage format retained.
            b.setOnClickListener(v -> {hideControls();showSavedRoute(slot);});
        }
        Button getRoute=new Button(this);getRoute.setText("Get New Route");slots.addView(getRoute);getRoute.setOnClickListener(v->{hideControls();android.content.Intent request=new android.content.Intent("com.routebuilder.office.REQUEST_ROUTE");request.setPackage("net.dinglisch.android.taskerm");sendBroadcast(request);status.setText("Route requested from Tasker");});
        Button importButton = new Button(this);
        importButton.setText("Import Route");
        slots.addView(importButton);
        importButton.setOnClickListener(v -> {
            android.content.Intent pick = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            startActivityForResult(pick, IMPORT_ROUTE);
        });
        controls.addView(slots);
        Button recalc=new Button(this);recalc.setText("Recalculate Route");recalc.setOnClickListener(v->{hideControls();requestRouting();});slots.addView(recalc);
        Button finish=new Button(this);finish.setText("Finish Editing");finish.setOnClickListener(v->{hideControls();finishOfficeRoute();});slots.addView(finish);
        showRegionButton = new Button(this);
        showRegionButton.setText("Show selected region (AFTER disconnecting)");
        showRegionButton.setEnabled(false);
        maintenance.addView(showRegionButton);
        diagnosticButton = new Button(this);
        diagnosticButton.setText("HOUSE NUMBER DIAGNOSTICS (CURRENT VIEW)");
        diagnosticButton.setEnabled(false);
        maintenance.addView(diagnosticButton);
        diagnosticButton.setOnClickListener(v -> runHouseNumberDiagnostics());
        showRegionButton.setOnClickListener(v -> {
            if (readyMap == null || downloading) return;
            int i = regionPicker.getSelectedItemPosition();
            if (i < 0 || i >= AREAS.length) return;
            double[] a = AREAS[i];
            readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory
                .newLatLngZoom(i == 10 ? new LatLng(41.6525,-70.2881) : new LatLng((a[0]+a[1])/2, (a[2]+a[3])/2), 15.0));
            hideControls();
        });
        showRouteButton.setOnClickListener(v -> {
            if (readyMap == null || readyStyle == null) return;
            try {
                loadRoute(readyStyle, readyMap);
                demoRouteShown = true;
                pendingSlot=null;
                hideControls();
                showRouteButton.setEnabled(true);
            } catch (Exception e) {
                status.setText("Route load error: " + e.getMessage());
            }
        });
        downloadButton = new Button(this);
        downloadButton.setText("Download selected region");
        offlineStatus = new TextView(this);
        offlineStatus.setTextColor(Color.WHITE);
        offlineStatus.setPadding(18, 4, 18, 12);
        offlineStatus.setText("Checking offline maps...");
        maintenance.addView(downloadButton);
        allButton = new Button(this);
        allButton.setText("Download all Massachusetts");
        allButton.setEnabled(false);
        maintenance.addView(allButton);
        allButton.setOnClickListener(v -> {
            if (!regionsReady || downloading || downloadAll) return;
            downloadAll = true;
            batchBytes = 0; batchTiles = 0;
            allButton.setEnabled(false);
            regionPicker.setSelection(FIRST_STATE_REGION);
            startOfflineDownload();
        });
        Button reload=new Button(this);reload.setText("Reload Map");maintenance.addView(reload);reload.setOnClickListener(v->reloadMap());
        android.widget.Switch gpsSwitch=new android.widget.Switch(this);
        gpsSwitch.setText("Live truck location");gpsSwitch.setTextColor(Color.WHITE);gpsSwitch.setPadding(dp(12),dp(8),dp(12),dp(8));gpsSwitch.setMinHeight(dp(48));gpsSwitch.setChecked(truckGpsEnabled());
        // Office: GPS control omitted.
        gpsSwitch.setOnCheckedChangeListener((button,checked)->applyTruckGpsSetting(checked));
        Button tickets=new Button(this);tickets.setText("Ticket picture folder");maintenance.addView(tickets);tickets.setOnClickListener(v->pickTicketFolder());
        Button routing=new Button(this);routing.setText("Routing Settings");maintenance.addView(routing);routing.setOnClickListener(v->showRoutingSettings());
        Button display=new Button(this);display.setText("Display settings");maintenance.addView(display);display.setOnClickListener(v->showMarkerSettings());
        Button appearance=new Button(this);appearance.setText("Map Appearance");maintenance.addView(appearance);appearance.setOnClickListener(v->showMapAppearance());
        Button settings=new Button(this); settings.setText("Settings");styleMenuButton(settings);
        settings.setOnClickListener(v -> {slots.setVisibility(android.view.View.GONE);settings.setVisibility(android.view.View.GONE);maintenance.setVisibility(android.view.View.VISIBLE);}); controls.addView(settings);
        Button back=new Button(this);back.setText("Back to routes");maintenance.addView(back,0);back.setOnClickListener(v->{maintenance.setVisibility(android.view.View.GONE);slots.setVisibility(android.view.View.VISIBLE);settings.setVisibility(android.view.View.VISIBLE);});
        menuButtonReset = () -> {maintenance.setVisibility(android.view.View.GONE);slots.setVisibility(android.view.View.VISIBLE);settings.setVisibility(android.view.View.VISIBLE);};
        deleteExButton=new Button(this);deleteExButton.setText("Delete EX Route");// Office: EX deletion hidden.
        deleteExButton.setOnClickListener(v->new android.app.AlertDialog.Builder(this).setTitle("Delete EX route?").setMessage("This removes the saved EX route from this tablet.").setNegativeButton("Cancel",null).setPositiveButton("Delete",(d,w)->{deleteEx(false);refreshSlotLabels();}).show());
        Button exportButton=new Button(this); exportButton.setText("Export Debug Log / Database Diagnostics");
        exportButton.setOnClickListener(v -> exportDebug()); maintenance.addView(exportButton);
        Button roadDiagnosticButton=new Button(this);roadDiagnosticButton.setText("Road Routing Diagnostics");
        roadDiagnosticButton.setOnClickListener(v->new android.app.AlertDialog.Builder(this).setTitle("Road Routing Diagnostics").setMessage("Enable additional road metadata on routing requests. Select each provider and recalculate the route, then export the diagnostic files. No road avoidance is applied.").setPositiveButton("Enable",(d,w)->{prefs().edit().putBoolean("road_diagnostics",true).apply();requestRouting();}).setNeutralButton("Export",(d,w)->exportRoadDiagnostics()).setNegativeButton("Disable",(d,w)->prefs().edit().putBoolean("road_diagnostics",false).apply()).show());
        maintenance.addView(roadDiagnosticButton);
        Button sevenTests=new Button(this);sevenTests.setText("TomTom Seven-Test Diagnostics");sevenTests.setOnClickListener(v->startTomTomDiagnostics());maintenance.addView(sevenTests);
        Button restrictionButton=new Button(this);restrictionButton.setText("Permanent Road Restrictions");restrictionButton.setOnClickListener(v->showRestrictions());maintenance.addView(restrictionButton);
        controls.addView(maintenance);
        maintenance.addView(offlineStatus);
        regionPicker.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent,
                    android.view.View view, int position, long id) {
                if (!downloading) refreshSelectedRegion();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        frame.addView(controls, new FrameLayout.LayoutParams(Math.min(dp(440),getResources().getDisplayMetrics().widthPixels), -2, Gravity.BOTTOM|Gravity.LEFT));
        LinearLayout floating=new LinearLayout(this);
        menuButton=new Button(this); menuButton.setText("Menu");
        menuButton.setOnClickListener(v -> {if(moveOriginal!=null)return;refreshSlotLabels();if(menuButtonReset!=null)menuButtonReset.run();controls.setVisibility(android.view.View.VISIBLE); floating.setVisibility(android.view.View.GONE);});
        floating.addView(menuButton);
        Button fit=new Button(this); fit.setText("Fit Route");
        fit.setOnClickListener(v -> {setFollowTruck(false);if(readyMap!=null && routeBounds!=null) try {lockNorth();readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngBounds(routeBounds,90));} catch(Exception e){logDebug("Fit error "+e);}});
        floating.addView(fit);
        Button paste=new Button(this);paste.setText("Paste Location");floating.addView(paste);paste.setOnClickListener(v->pasteLocation());
        truckButton=new Button(this);truckButton.setText("GPS / Truck");truckButton.setOnClickListener(v->setFollowTruck(!followTruck));floating.addView(truckButton);
        frame.addView(floating,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT));
        floating.setVisibility(android.view.View.GONE);
        menuButton.setTag(floating);
        createDeliveryPanel(frame);
        controls.bringToFront();floating.bringToFront();
        restoringView=prefs().contains("view_lat");
        String savedSlot=prefs().getString("view_slot","");
        if(java.util.Arrays.asList(routeSlots).contains(savedSlot))pendingSlot=savedSlot;
        setContentView(frame);
        refreshSlotLabels();
        downloadButton.setOnClickListener(v -> startOfflineDownload());

        mapView.onCreate(saved);
        mapView.getMapAsync(map -> {
            // Keep the camera well away from Massachusetts until the user
            // explicitly chooses to view the route AFTER disabling internet.
            map.moveCamera(org.maplibre.android.camera.CameraUpdateFactory
                .newLatLngZoom(new LatLng(40.6, -67.5), 7.0));
            // Keep the map flat even if the user accidentally performs a tilt gesture.
            map.getUiSettings().setTiltGesturesEnabled(false);
            map.getUiSettings().setRotateGesturesEnabled(false);
            map.getUiSettings().setCompassEnabled(false);
            map.addOnCameraMoveListener(() -> updateCompass());
            map.addOnCameraMoveStartedListener(reason->{if(reason==1&&followTruck)setFollowTruck(false);});
            map.addOnCameraIdleListener(() -> {updateHouseDensity();saveView();});
            map.setMaxPitchPreference(0.0);
            readyMap=map;
            map.addOnMapClickListener(point -> handleMapTap(point));
            map.addOnMapLongClickListener(point -> handleMapLongPress(point));
            mapView.addOnDidFailLoadingMapListener(error -> logDebug("MAP LOAD FAILURE "+error));
            mapView.addOnDidFinishLoadingMapListener(() -> logDebug("MAP LOAD FINISHED"));
            mapView.addOnDidFinishRenderingMapListener(full -> logDebug("MAP RENDER full="+full));
            loadMapStyle(map);
        });
        checkOfflineRegions();
    }

    private void loadMapStyle(MapLibreMap map) {
        logDebug("STYLE requested "+networkState());
        String pinned = offlineStyleJson();
        Style.Builder builder = pinned == null ? new Style.Builder().fromUri(STYLE_URL) : new Style.Builder().fromJson(pinned);
        map.setStyle(builder, style -> {
                // Replace extrusion rendering with a flat footprint layer using
                // the same source, source-layer, and feature filter.
                // Hiding extrusions alone removed buildings in Greenfield.
                for (Layer layer : style.getLayers()) {
                    if (layer instanceof FillExtrusionLayer) {
                        FillExtrusionLayer extrusion = (FillExtrusionLayer) layer;
                        FillLayer flat = new FillLayer(
                            "flat-" + extrusion.getId(), extrusion.getSourceId());
                        if (extrusion.getSourceLayer() != null) {
                            flat.setSourceLayer(extrusion.getSourceLayer());
                        }
                        if (extrusion.getFilter() != null) {
                            flat.setFilter(extrusion.getFilter());
                        }
                        flat.setProperties(
                            PropertyFactory.fillColor("#D6D5D2"),
                            PropertyFactory.fillOpacity(0.9f)
                        );
                        style.addLayerBelow(flat, extrusion.getId());
                        extrusion.setProperties(PropertyFactory.visibility("none"));
                    }
                }
                // OpenMapTiles address labels share the vector source used by
                // Liberty's building layer. Reuse that source; no new tiles,
                // offline regions, or network requests are needed.
                String addressSource = null;
                for (Layer layer : style.getLayers()) {
                    if (layer instanceof FillExtrusionLayer) {
                        addressSource = ((FillExtrusionLayer) layer).getSourceId();
                        break;
                    }
                }
                if (addressSource != null) {
                    SymbolLayer houseNumbers = new SymbolLayer(
                        "delivery-house-numbers", addressSource);
                    houseNumbers.setSourceLayer("housenumber");
                    houseNumbers.setMinZoom(15.0f);
                    houseNumbers.withProperties(
                        PropertyFactory.textField(Expression.get("housenumber")),
                        PropertyFactory.textFont(new String[]{"Noto Sans Regular"}),
                        PropertyFactory.textSize(13f),
                        PropertyFactory.textColor("#333333"),
                        PropertyFactory.textHaloColor("#FFFFFF"),
                        PropertyFactory.textHaloWidth(1.2f),
                        PropertyFactory.textAllowOverlap(true),
                        PropertyFactory.textIgnorePlacement(true)
                    );
                    style.addLayer(houseNumbers);
                }
                readyMap = map;
                originalRoadFilters.clear();
                originalStreetSizes.clear();
                readyStyle = style;
                renderRestrictions(null);
                mapWidths.clear();mapColors.clear();applyMapAppearance();
                renderTruck();
                updateHouseDensity();
                showRouteButton.setEnabled(true);
                showRegionButton.setEnabled(true);
                diagnosticButton.setEnabled(true);
                status.setText("v0.1.6 • Import route JSON to begin editing");
                logDebug("STYLE ready sources="+style.getSources().size());
                if (pendingSlot != null) showSavedRoute(pendingSlot);
                else if(demoRouteShown) try {loadRoute(style,map);} catch(Exception e){logDebug("Demo restore "+e);}
                if(reloadCamera!=null) map.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(reloadCamera));
                reloadCamera=null; reloading=false;
                if(restoringView){restoreView();restoringView=false;hideControls();saveView();}
                mapView.postDelayed(() -> snapshotDebug("style + 5 seconds"),5000);
                processSharedLocation();
            });
    }

    // Source queries inspect loaded vector tiles, including features that are
    // not drawn by a style layer. Pan/zoom and wait for tiles before running.
    private void runHouseNumberDiagnostics() {
        if (readyMap == null || readyStyle == null) return;
        StringBuilder report = new StringBuilder();
        int houseTotal = 0;
        int buildingTotal = 0;
        int addressProperties = 0;
        try {
            LatLng center = readyMap.getCameraPosition().target;
            report.append("MAPLIBRE HOUSE NUMBER DIAGNOSTICS v1.3\\n");
            report.append("Center: ").append(center.getLatitude()).append(", ")
                .append(center.getLongitude()).append("\\n");
            report.append("Zoom: ").append(readyMap.getCameraPosition().zoom).append("\\n");
            report.append("Region selection: ").append(regionPicker.getSelectedItem()).append("\\n");
            report.append("Network: run once offline and once online for comparison\\n\\n");

            SymbolLayer houseLayer = (SymbolLayer) readyStyle.getLayer("delivery-house-numbers");
            report.append("House label layer present: ").append(houseLayer != null).append("\\n");
            if (houseLayer != null) {
                report.append("House label source: ").append(houseLayer.getSourceId()).append("\\n");
                report.append("House label source layer: ")
                    .append(houseLayer.getSourceLayer()).append("\\n");
                report.append("House label minimum zoom: ").append(houseLayer.getMinZoom()).append("\\n");
            }

            try {
                List<Feature> rendered = readyMap.queryRenderedFeatures(
                    new android.graphics.RectF(0, 0, mapView.getWidth(), mapView.getHeight()),
                    "delivery-house-numbers");
                report.append("Rendered house-number features: ").append(rendered.size()).append("\n");
            } catch (Exception e) {
                report.append("Rendered query ERROR: ").append(e.toString()).append("\n");
            }

            for (org.maplibre.android.style.sources.Source source : readyStyle.getSources()) {
                report.append("\\nSOURCE: ").append(source.getId())
                    .append(" (").append(source.getClass().getSimpleName()).append(")\\n");
                if (!(source instanceof VectorSource)) continue;
                VectorSource vector = (VectorSource) source;
                String[] layers = {"housenumber", "building", "address", "poi"};
                for (String layerName : layers) {
                    try {
                        List<Feature> features = vector.querySourceFeatures(
                            new String[]{layerName}, null);
                        int count = features == null ? 0 : features.size();
                        report.append("  ").append(layerName).append(": ")
                            .append(count).append(" loaded features\\n");
                        if ("housenumber".equals(layerName)) houseTotal += count;
                        if ("building".equals(layerName)) buildingTotal += count;
                        int sampled = 0;
                        if (features != null) for (Feature feature : features) {
                            String props = feature.properties() == null
                                ? "{}" : feature.properties().toString();
                            if (props.contains("housenumber") || props.contains("addr:")) {
                                addressProperties++;
                                if (sampled < 5) {
                                    report.append("    ADDRESS SAMPLE: ")
                                        .append(props).append("\\n");
                                    sampled++;
                                }
                            } else if (sampled < 2 && "housenumber".equals(layerName)) {
                                report.append("    SAMPLE: ").append(props).append("\\n");
                                sampled++;
                            }
                        }
                    } catch (Exception e) {
                        report.append("  ").append(layerName).append(" query ERROR: ")
                            .append(e.toString()).append("\\n");
                    }
                }
            }
            report.append("\\nTOTALS across loaded sources (may include tile duplicates)\\n");
            report.append("housenumber features: ").append(houseTotal).append("\\n");
            report.append("building features: ").append(buildingTotal).append("\\n");
            report.append("features with address properties: ")
                .append(addressProperties).append("\\n");
            report.append("A zero count only describes currently loaded tiles,")
                .append(" NOT statewide coverage.\\n");
        } catch (Exception e) {
            report.append("\\nDIAGNOSTIC ERROR: ").append(e.toString()).append("\\n");
        }
        String result = report.toString();
        try {
            ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cb.setPrimaryClip(ClipData.newPlainText("MapLibre house diagnostics", result));
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME,
                "maplibre_house_diagnostics_" + System.currentTimeMillis() + ".txt");
            values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri uri = getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Downloads insertion returned null");
            try (java.io.OutputStream stream = getContentResolver().openOutputStream(uri)) {
                if (stream == null) throw new Exception("Output stream unavailable");
                stream.write(result.getBytes(StandardCharsets.UTF_8));
            }
            status.setText("Diagnostics saved to Downloads and copied to clipboard • "
                + houseTotal + " house records, " + buildingTotal + " buildings");
        } catch (Exception e) {
            status.setText("Diagnostics copied to clipboard; file save failed: " + e.getMessage());
        }
    }

    private String formatSize(long bytes) {
        return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
    }

    private void checkOfflineRegions() {
        OfflineManager.getInstance(this).listOfflineRegions(
            new OfflineManager.ListOfflineRegionsCallback() {
                @Override public void onList(OfflineRegion[] regions) {
                    savedRegions.clear();
                    if (regions != null) for (OfflineRegion region : regions) {
                        String metadata = new String(region.getMetadata(), StandardCharsets.UTF_8);
                        savedRegions.put(metadata, region);
                    }
                    regionsReady = true;
                    allButton.setEnabled(true);
                    refreshSelectedRegion();
                }
                @Override public void onError(String error) {
                    offlineStatus.setText("Offline database error: " + error);
                }
            });
    }

    private void refreshSelectedRegion() {
        int index = regionPicker.getSelectedItemPosition();
        if (index < 0 || index >= REGION_IDS.length) return;
        OfflineRegion region = savedRegions.get(REGION_IDS[index]);
        downloadButton.setEnabled(regionsReady && !downloadAll);
        downloadButton.setText(region == null ? "Download selected region" : "Check / resume region");
        if (region == null) {
            offlineStatus.setText(REGION_NAMES[index] + ": not downloaded (zoom " + ((index <= 1 || index >= 6) ? "9–16" : "9–12") + ")");
            return;
        }
        region.getStatus(new OfflineRegion.OfflineRegionStatusCallback() {
            @Override public void onStatus(OfflineRegionStatus st) {
                if (index != regionPicker.getSelectedItemPosition() || downloading || downloadAll) return;
                offlineStatus.setText(REGION_NAMES[index] + ": " +
                    (st.isComplete() ? "COMPLETE" : "incomplete") + " • " +
                    st.getCompletedTileCount() + " tiles • " +
                    formatSize(st.getCompletedResourceSize()) +
                    "\nConfigured zoom 9–" + ((index <= 1 || index >= 6) ? "16" : "12") +
                    " • resources " + st.getCompletedResourceCount() + "/" +
                    st.getRequiredResourceCount() +
                    "\nSDK tile count is NOT the theoretical XYZ tile count.");
                downloadButton.setText(st.isComplete() ? "Region already saved" : "Resume selected region");
                downloadButton.setEnabled(regionsReady && !downloadAll && !st.isComplete());
            }
            @Override public void onError(String error) {
                offlineStatus.setText("Status error: " + error);
            }
        });
    }

    private void applyMarkerSize(int percent) {
        markerPercent=percent;
        getPreferences(MODE_PRIVATE).edit().putInt("marker_percent",percent).apply();
        if(readyStyle!=null) {
            Layer layer=readyStyle.getLayer("numbered-stops");
            if(layer instanceof SymbolLayer) layer.setProperties(PropertyFactory.iconSize(percent/100f));
        }
    }
    private void showMarkerSettings() {
        LinearLayout panel=new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(24,16,24,16);
        TextView label=new TextView(this); label.setText("Marker size: "+markerPercent+"%");
        panel.addView(label);
        android.widget.SeekBar slider=new android.widget.SeekBar(this);
        slider.setMax(36); slider.setProgress((markerPercent-20)/5);
        LinearLayout sizing=new LinearLayout(this);
        Button minus=new Button(this);minus.setText("−");minus.setOnClickListener(v->slider.setProgress(slider.getProgress()-1));
        Button plus=new Button(this);plus.setText("+");plus.setOnClickListener(v->slider.setProgress(slider.getProgress()+1));
        sizing.addView(minus,new LinearLayout.LayoutParams(dp(48),-2));sizing.addView(slider,new LinearLayout.LayoutParams(0,-2,1));sizing.addView(plus,new LinearLayout.LayoutParams(dp(48),-2));panel.addView(sizing);
        slider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean user){
                int percent=20+progress*5; label.setText("Marker size: "+percent+"%"); applyMarkerSize(percent);
            }
            public void onStartTrackingTouch(android.widget.SeekBar bar){}
            public void onStopTrackingTouch(android.widget.SeekBar bar){}
        });
        Button reset=new Button(this); reset.setText("Reset to 75%"); panel.addView(reset);
        reset.setOnClickListener(v->slider.setProgress(11));
        for(boolean font:new boolean[]{true,false}){
            TextView title=new TextView(this);title.setText(font?"Address font: "+fontSp+" sp":"Row height: "+rowDp+" dp");panel.addView(title);
            android.widget.SeekBar bar=new android.widget.SeekBar(this);bar.setMax(font?18:64);bar.setProgress(font?fontSp-12:rowDp-36);panel.addView(bar);
            bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(android.widget.SeekBar b,int p,boolean user){
                    if(font)fontSp=12+p;else rowDp=36+p;
                    title.setText(font?"Address font: "+fontSp+" sp":"Row height: "+rowDp+" dp");
                    prefs().edit().putInt("font_sp",fontSp).putInt("row_dp",rowDp).apply();
                    renderDeliveryRows(deliveryScroll.getScrollY());
                }
                public void onStartTrackingTouch(android.widget.SeekBar b){}
                public void onStopTrackingTouch(android.widget.SeekBar b){}
            });
        }
        Button resetList=new Button(this);resetList.setText("Reset list position");panel.addView(resetList);
        resetList.setOnClickListener(v->{nextStop=0;prefs().edit().putInt("next_"+deliveryKey,0).putInt("scroll_"+deliveryKey,0).apply();renderDeliveryRows(0);});
        Button navSettings=new Button(this);navSettings.setText("Navigation settings");/* Office: navigation settings hidden. */navSettings.setOnClickListener(v->showNavigationSettings());
        new android.app.AlertDialog.Builder(this).setTitle("Display settings").setView(panel).setPositiveButton("Done",null).show();
    }

    private void startOfflineDownload() {
        if (downloading || !regionsReady) return;
        int index = regionPicker.getSelectedItemPosition();
        if (index < 0 || index >= REGION_IDS.length) return;
        if (getFilesDir().getUsableSpace() < 512L * 1024 * 1024) {
            downloadAll = false;
            allButton.setEnabled(true);
            offlineStatus.setText("Download stopped: less than 512 MiB free storage");
            return;
        }
        allButton.setEnabled(false);
        downloading = true;
        retryCount=0; retryProgress=-1; retryPending=false;
        downloadStart = android.os.SystemClock.elapsedRealtime();
        initialBytes = -1;
        lastDownloadStatus = null;
        activeRegionIndex = index;
        regionPicker.setEnabled(false);
        downloadButton.setEnabled(false);
        offlineStatus.setText("Preparing " + REGION_NAMES[index] + "...");
        OfflineRegion existing = savedRegions.get(REGION_IDS[index]);
        if (existing != null) {
            existing.getStatus(new OfflineRegion.OfflineRegionStatusCallback() {
                @Override public void onStatus(OfflineRegionStatus st) {
                    if (st.isComplete()) {
                        downloading = false;
                        activeRegionIndex = -1;
                        regionPicker.setEnabled(true);
                        refreshSelectedRegion();
                        advanceBatch(index, st);
                    } else {
                        initialBytes = st.getCompletedResourceSize();
                        activateRegion(existing, index);
                    }
                }
                @Override public void onError(String error) {
                    finishWithError("Status error: " + error);
                }
            });
            return;
        }

        double[] a = AREAS[index];
        LatLngBounds bounds = new LatLngBounds.Builder()
            .include(new LatLng(a[0], a[2]))
            .include(new LatLng(a[1], a[3])).build();
        OfflineTilePyramidRegionDefinition definition =
            new OfflineTilePyramidRegionDefinition(STYLE_URL, bounds,
                9.0, (index <= 1 || index >= 6) ? 16.0 : 12.0, 1.0f, false);
        OfflineManager.getInstance(this).createOfflineRegion(definition,
            REGION_IDS[index].getBytes(StandardCharsets.UTF_8),
            new OfflineManager.CreateOfflineRegionCallback() {
                @Override public void onCreate(OfflineRegion region) {
                    savedRegions.put(REGION_IDS[index], region);
                    initialBytes = 0;
                    activateRegion(region, index);
                }
                @Override public void onError(String error) {
                    finishWithError("Create error: " + error);
                }
            });
    }

    private void finishWithError(String message) {
        retryHandler.removeCallbacksAndMessages(null); retryPending=false;
        downloadAll = false;
        allButton.setEnabled(regionsReady);
        if (activeRegionIndex >= 0) saveDownloadReport(activeRegionIndex, lastDownloadStatus, message);
        downloading = false;
        activeRegionIndex = -1;
        regionPicker.setEnabled(true);
        downloadButton.setEnabled(true);
        offlineStatus.setText(message);
    }

    private void activateRegion(OfflineRegion region, int index) {
        offlineRegion=region;
        region.setObserver(new OfflineRegion.OfflineRegionObserver() {
            @Override public void onStatusChanged(OfflineRegionStatus st) {
                if (activeRegionIndex != index || retryPending || isDestroyed()) return;
                if(st.getCompletedResourceCount()>retryProgress){retryProgress=st.getCompletedResourceCount(); retryCount=0;}
                lastDownloadStatus = st;
                long tiles = st.getCompletedTileCount();
                long bytes = st.getCompletedResourceSize();
                if (st.isComplete()) {
                    saveDownloadReport(index, st, "COMPLETE");
                    region.setDownloadState(OfflineRegion.STATE_INACTIVE);
                    downloading = false;
                    activeRegionIndex = -1;
                    regionPicker.setEnabled(true);
                    offlineStatus.setText(REGION_NAMES[index] + " COMPLETE: " +
                        tiles + " SDK tiles • " + formatSize(bytes) +
                        "\nResources " + st.getCompletedResourceCount() + "/" +
                        st.getRequiredResourceCount() +
                        " • zoom 9–" + ((index <= 1 || index >= 6) ? "16" : "12") +
                        "\nVerify detail offline; tile count may reflect source maxzoom.");
                    downloadButton.setText("Region already saved");
                    downloadButton.setEnabled(false);
                    advanceBatch(index, st);
                } else if (getFilesDir().getUsableSpace() < 256L * 1024 * 1024 || tiles >= (index >= 7 ? 50000 : index == 6 ? 15000 : 2900) || bytes >= (index >= 7 ? 1024L : index == 6 ? 256L : 48L) * 1024 * 1024) {
                    region.setDownloadState(OfflineRegion.STATE_INACTIVE);
                    finishWithError("Stopped near per-download limit: " +
                        tiles + " tiles • " + formatSize(bytes));
                } else {
                    offlineStatus.setText((downloadAll ? "Massachusetts region " + (index-FIRST_STATE_REGION+1) + "/4 • " : "") + REGION_NAMES[index] + ": " +
                        st.getCompletedResourceCount() + " / " +
                        st.getRequiredResourceCount() + " resources • " +
                        tiles + " tiles • " + formatSize(bytes));
                }
            }
            @Override public void onError(OfflineRegionError error) {
                if(activeRegionIndex!=index || retryPending || isDestroyed()) return;
                String reason=String.valueOf(error.getReason());
                String detail=error.getMessage();
                String lower=(reason+" "+detail).toLowerCase(Locale.ROOT);
                boolean transientError=lower.contains("connection") || lower.contains("server") || lower.contains("resolve host") || lower.contains("timeout") || lower.contains("network");
                if(!transientError || retryCount>=5){
                    region.setDownloadState(OfflineRegion.STATE_INACTIVE);
                    finishWithError("Download error: "+detail); return;
                }
                retryPending=true;
                int attempt=++retryCount;
                long delay=attempt==1?10000L:attempt==2?30000L:60000L;
                region.setDownloadState(OfflineRegion.STATE_INACTIVE);
                logDebug("DOWNLOAD retry "+attempt+" in "+delay+"ms: "+detail);
                offlineStatus.setText(REGION_NAMES[index]+": retry "+attempt+"/5 in "+(delay/1000)+" sec. Saved tiles retained.");
                retryHandler.postDelayed(()->{
                    if(isDestroyed() || activeRegionIndex!=index || !downloading) return;
                    retryPending=false;
                    if(getFilesDir().getUsableSpace()<256L*1024*1024){finishWithError("Download stopped: low storage");return;}
                    offlineStatus.setText("Resuming "+REGION_NAMES[index]+"...");
                    region.setDownloadState(OfflineRegion.STATE_ACTIVE);
                },delay);
            }
            @Override public void mapboxTileCountLimitExceeded(long limit) {
                region.setDownloadState(OfflineRegion.STATE_INACTIVE);
                finishWithError("SDK tile limit: " + limit);
            }
        });
        region.setDownloadState(OfflineRegion.STATE_ACTIVE);
    }

    private void advanceBatch(int index, OfflineRegionStatus st) {
        if (!downloadAll) { allButton.setEnabled(regionsReady); return; }
        batchBytes += st.getCompletedResourceSize(); batchTiles += st.getCompletedTileCount();
        if (index + 1 < REGION_IDS.length) {
            regionPicker.setSelection(index + 1);
            regionPicker.post(() -> { if (downloadAll && !downloading) startOfflineDownload(); });
        } else {
            downloadAll = false;
            allButton.setEnabled(true);
            String summary = "Massachusetts: 4/4 regions COMPLETE • " + batchTiles + " summed SDK tiles • " + formatSize(batchBytes) + " summed resource sizes (shared resources may repeat)";
            offlineStatus.setText(summary);
            status.setText(summary);
            ((ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Massachusetts download summary",summary));
        }
    }

    private void saveDownloadReport(int index, OfflineRegionStatus st, String outcome) {
        double[] a = AREAS[index];
        double area = 6371.0 * 6371.0 * Math.toRadians(a[3]-a[2]) * (Math.sin(Math.toRadians(a[1]))-Math.sin(Math.toRadians(a[0])));
        double seconds = Math.max(0.001, (android.os.SystemClock.elapsedRealtime()-downloadStart)/1000.0);
        StringBuilder b = new StringBuilder("MAPLIBRE DOWNLOAD REPORT v1.3\n");
        b.append("Region: ").append(REGION_NAMES[index]).append("\nBounds S,N,W,E: ").append(java.util.Arrays.toString(a));
        b.append(String.format(Locale.US,"\nArea: %.2f km2\nZoom: 9-%d\nElapsed session seconds: %.2f\n",area,(index <= 1 || index >= 6)?16:12,seconds));
        b.append("Outcome: ").append(outcome).append("\n");
        if (st != null) {
            long bytes = st.getCompletedResourceSize();
            b.append("Resources: ").append(st.getCompletedResourceCount()).append("/").append(st.getRequiredResourceCount()).append("\n");
            b.append("Required count precise: ").append(st.isRequiredResourceCountPrecise()).append("\n");
            b.append("SDK tiles: ").append(st.getCompletedTileCount()).append("\nRegion resource bytes: ").append(bytes).append("\n");
            if(initialBytes >= 0) b.append(String.format(Locale.US,"Session resource growth: %d bytes\nAverage resource growth: %.2f KiB/s\n",Math.max(0,bytes-initialBytes),Math.max(0,bytes-initialBytes)/1024.0/seconds));
        }
        b.append("Database files (including sidecars, if present):\n");
        appendDatabaseFiles(getFilesDir(), b, 3);
        appendDatabaseFiles(getCacheDir(), b, 3);
        appendDatabaseFiles(new java.io.File(getApplicationInfo().dataDir,"databases"), b, 3);
        String result = b.toString();
        try {
            ((ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("MapLibre download report",result));
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME,"maplibre_download_"+System.currentTimeMillis()+".txt");
            values.put(MediaStore.Downloads.MIME_TYPE,"text/plain");
            values.put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
            if(uri == null) throw new Exception("Unable to create report");
            try(java.io.OutputStream out = getContentResolver().openOutputStream(uri)) { if(out == null) throw new Exception("Unable to open report"); out.write(result.getBytes(StandardCharsets.UTF_8)); }
            status.setText("Download report saved to Downloads and clipboard");
        } catch(Exception e) { status.setText("Download report export error: "+e.getMessage()); }
    }

    private void appendDatabaseFiles(java.io.File dir, StringBuilder b, int depth) {
        if(dir == null || depth < 0) return;
        java.io.File[] files = dir.listFiles();
        if(files == null) return;
        for(java.io.File f : files) {
            if(f.isDirectory()) appendDatabaseFiles(f,b,depth-1);
            else if(f.getName().matches("(?i).*(\\.db|\\.sqlite|\\.sqlite3)(-wal|-shm|-journal)?$")) b.append(f.getAbsolutePath()).append(": ").append(f.length()).append(" bytes\n");
        }
    }

    // Proven Build #10 route rendering retained without behavior changes.
    private void loadRoute(Style style, MapLibreMap map) throws Exception {
        JSONObject route = new JSONObject(readAsset("route_demo.json"));
        clearRouteLayers(style);
        JSONArray stops = route.getJSONArray("stops");
        JSONArray geometry = route.getJSONArray("geometry");
        List<Feature> pointFeatures = new ArrayList<>();
        LatLngBounds.Builder bounds = new LatLngBounds.Builder();
        for (int i = 0; i < stops.length(); i++) {
            JSONObject stop = stops.getJSONObject(i);
            double lat = stop.getDouble("lat"), lon = stop.getDouble("lon");
            int number = stop.optInt("number", i + 1);
            String icon = "stop_" + number;
            style.addImage(icon, numberIcon(number));
            Feature feature = Feature.fromGeometry(Point.fromLngLat(lon, lat));
            feature.addStringProperty("icon", icon);
            feature.addStringProperty("address", stop.optString("address", ""));
            pointFeatures.add(feature);
            bounds.include(new LatLng(lat, lon));
        }
        style.addSource(new GeoJsonSource("stops-source", FeatureCollection.fromFeatures(pointFeatures)));
        SymbolLayer markers = new SymbolLayer("numbered-stops", "stops-source");
        markers.withProperties(
            PropertyFactory.iconImage("{icon}"),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconSize(markerPercent/100f)
        );
        style.addLayer(markers);
        if (geometry.length() >= 2) {
            List<Point> coords = new ArrayList<>();
            for (int i = 0; i < geometry.length(); i++) {
                JSONArray p = geometry.getJSONArray(i);
                coords.add(Point.fromLngLat(p.getDouble(0), p.getDouble(1)));
            }
            style.addSource(new GeoJsonSource("route-source",
                Feature.fromGeometry(LineString.fromLngLats(coords))));
            addStyledRouteLine(style,"here-route-line",java.util.Collections.singletonList(Feature.fromGeometry(LineString.fromLngLats(coords))));
        }
        routeBounds=bounds.build();
        map.moveCamera(org.maplibre.android.camera.CameraUpdateFactory
            .newLatLngBounds(routeBounds, 90));
        status.setText(stops.length() + " numbered stops • overlap enabled • demo route");
    }


    private final java.util.Map<String,Expression> originalStreetSizes=new java.util.HashMap<>();
    private final java.util.Map<String,org.maplibre.android.style.layers.PropertyValue<Float>> mapWidths=new java.util.HashMap<>();
    private final java.util.Map<String,org.maplibre.android.style.layers.PropertyValue<String>> mapColors=new java.util.HashMap<>();
    private int mapTextPercent(){return getPreferences(MODE_PRIVATE).getInt("map_text_percent",100);}
    private int roadAppearance(){return getPreferences(MODE_PRIVATE).getInt("road_appearance",0);}
    private Expression scaledMapExpression(Expression original,double factor)throws Exception{
        Object parsed=new org.json.JSONTokener(original.toString()).nextValue();
        if(parsed instanceof Number)return Expression.literal(((Number)parsed).doubleValue()*factor);
        if(parsed instanceof JSONArray){
            JSONArray expr=(JSONArray)parsed;String op=expr.optString(0);
            if("interpolate".equals(op)||"step".equals(op)){
                int start="interpolate".equals(op)?4:2;
                for(int k=start;k<expr.length();k+=2){
                    Object value=expr.get(k);
                    expr.put(k,value instanceof Number?((Number)value).doubleValue()*factor:new JSONArray().put("*").put(value).put(factor));
                }
                return Expression.Converter.convert(expr.toString());
            }
        }
        return Expression.product(original,Expression.literal(factor));
    }
    private void applyMapAppearance(){
        if(readyStyle==null)return;
        float factor=mapTextPercent()/100f;int mode=roadAppearance();
        for(Layer layer:readyStyle.getLayers())try{
            if(layer instanceof SymbolLayer){
                SymbolLayer label=(SymbolLayer)layer;String source=label.getSourceLayer();
                boolean road="transportation_name".equals(source);
                if("route-street-labels".equals(label.getId())){label.setProperties(PropertyFactory.textSize(14f*factor));continue;}
                if(!road&&!"place".equals(source)&&!"housenumber".equals(source))continue;
                if(!originalStreetSizes.containsKey(label.getId())){
                    org.maplibre.android.style.layers.PropertyValue<Float> size=label.getTextSize();
                    if(size.isExpression())originalStreetSizes.put(label.getId(),size.getExpression());
                    else if(size.isValue())originalStreetSizes.put(label.getId(),Expression.literal(size.getValue()));
                }
                Expression original=originalStreetSizes.get(label.getId());
                if(original!=null)label.setProperties(PropertyFactory.textSize(scaledMapExpression(original,factor*(road?1.1:1.0))));
            }else if(layer instanceof LineLayer){
                LineLayer road=(LineLayer)layer;String id=road.getId().toLowerCase(Locale.ROOT);
                if(!"transportation".equals(road.getSourceLayer())||!id.matches(".*(minor|residential|service|tertiary|secondary|unclassified).*"))continue;
                if(!mapWidths.containsKey(id)){mapWidths.put(id,road.getLineWidth());mapColors.put(id,road.getLineColor());}
                org.maplibre.android.style.layers.PropertyValue<Float> width=mapWidths.get(id);
                float scale=mode==0?1f:mode==1?1.4f:1.75f;
                if(width.isExpression())road.setProperties(PropertyFactory.lineWidth(mode==0?width.getExpression():scaledMapExpression(width.getExpression(),scale)));
                else if(width.isValue())road.setProperties(PropertyFactory.lineWidth(width.getValue()*scale));
                org.maplibre.android.style.layers.PropertyValue<String> color=mapColors.get(id);
                if(mode==0){if(color.isExpression())road.setProperties(PropertyFactory.lineColor(color.getExpression()));else if(color.isValue())road.setProperties(PropertyFactory.lineColor(color.getValue()));}
                else if(id.contains("casing")||id.contains("outline"))road.setProperties(PropertyFactory.lineColor(mode==1?"#A0A0A0":"#747A80"));
            }
        }catch(Exception e){logDebug("Map appearance "+layer.getId()+" "+e);}
    }
    private void showMapAppearance(){
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(20),dp(8),dp(20),dp(8));
        TextView roads=new TextView(this);roads.setText("Road visibility");panel.addView(roads);
        Spinner choices=new Spinner(this);choices.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"Standard","Enhanced","High contrast"}));choices.setSelection(roadAppearance());panel.addView(choices);
        TextView label=new TextView(this);label.setText("Map text size: "+mapTextPercent()+"%");panel.addView(label);
        android.widget.SeekBar slider=new android.widget.SeekBar(this);slider.setMax(12);slider.setProgress((mapTextPercent()-80)/10);panel.addView(slider);
        choices.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onItemSelected(android.widget.AdapterView<?> parent,android.view.View view,int pos,long id){getPreferences(MODE_PRIVATE).edit().putInt("road_appearance",pos).apply();applyMapAppearance();}
            public void onNothingSelected(android.widget.AdapterView<?> parent){}
        });
        slider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean user){int percent=80+progress*10;label.setText("Map text size: "+percent+"%");getPreferences(MODE_PRIVATE).edit().putInt("map_text_percent",percent).apply();applyMapAppearance();}
            public void onStartTrackingTouch(android.widget.SeekBar bar){}
            public void onStopTrackingTouch(android.widget.SeekBar bar){}
        });
        Button reset=new Button(this);reset.setText("Restore defaults");panel.addView(reset);reset.setOnClickListener(v->{choices.setSelection(0);slider.setProgress(2);});
        new android.app.AlertDialog.Builder(this).setTitle("Map Appearance").setView(panel).setPositiveButton("Done",null).show();
    }

    private void addStyledRouteLine(Style style,String id,List<Feature> routeLines) {
        // Use one native street label layer set for all roads.
        String anchor=null;
        int labelCount=0;
        for(Layer candidate:style.getLayers()){
            if(!(candidate instanceof SymbolLayer))continue;
            SymbolLayer label=(SymbolLayer)candidate;
            if(!"transportation_name".equals(label.getSourceLayer()))continue;
            if(anchor==null)anchor=label.getId();
            label.setProperties(PropertyFactory.textColor("#000000"),
                PropertyFactory.textHaloColor(android.graphics.Color.TRANSPARENT),
                PropertyFactory.textHaloWidth(0.0f),
                PropertyFactory.textLetterSpacing(0.08f),
                PropertyFactory.textHaloBlur(0.0f));
            labelCount++;
        }
        LineLayer border=new LineLayer("route-line-border","route-source");
        border.withProperties(PropertyFactory.lineColor("#303BB5"),
            PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(),Expression.zoom(),Expression.stop(9,4f),Expression.stop(13,6f),Expression.stop(17,12f))),
            PropertyFactory.lineCap("round"),PropertyFactory.lineJoin("round"));
        LineLayer line=new LineLayer(id,"route-source");
        line.withProperties(PropertyFactory.lineColor("#6976EF"),
            PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(),Expression.zoom(),Expression.stop(9,2.5f),Expression.stop(13,4f),Expression.stop(17,9f))),
            PropertyFactory.lineCap("round"),PropertyFactory.lineJoin("round"));
        if(anchor==null && style.getLayer("delivery-house-numbers")!=null)anchor="delivery-house-numbers";
        if(anchor==null && style.getLayer("numbered-stops")!=null)anchor="numbered-stops";
        if(anchor!=null){style.addLayerBelow(border,anchor);style.addLayerBelow(line,anchor);}
        else{style.addLayer(border);style.addLayer(line);}
        logDebug("ROUTE STYLE anchor="+anchor+" road labels="+labelCount);
        // No separate route street labels or suppression filters.
    }

    private List<Feature> activeLabelRoute;
    private final java.util.Map<String,Expression> originalRoadFilters=new java.util.HashMap<>();
    private static final double LABEL_SX=111320.0*Math.cos(Math.toRadians(42.5)), LABEL_SY=111320.0;
    private org.locationtech.jts.geom.LineString labelLine(org.locationtech.jts.geom.GeometryFactory gf,List<Point> pts){
        org.locationtech.jts.geom.Coordinate[] cs=new org.locationtech.jts.geom.Coordinate[pts.size()];
        for(int i=0;i<pts.size();i++)cs[i]=new org.locationtech.jts.geom.Coordinate(pts.get(i).longitude()*LABEL_SX,pts.get(i).latitude()*LABEL_SY);
        return gf.createLineString(cs);
    }
    private void refreshRouteLabels(){
        if(readyStyle==null||readyMap==null||activeLabelRoute==null)return;
        try{
            Style style=readyStyle;
            if(!(style.getSource("openmaptiles") instanceof VectorSource))return;
            org.locationtech.jts.geom.GeometryFactory gf=new org.locationtech.jts.geom.GeometryFactory();
            List<org.locationtech.jts.geom.Geometry> route=new ArrayList<>();
            for(Feature f:activeLabelRoute)if(f.geometry() instanceof LineString){
                List<Point> pts=((LineString)f.geometry()).coordinates();
                if(pts.size()>1)route.add(labelLine(gf,pts));
            }
            if(route.isEmpty())return;
            org.locationtech.jts.geom.Geometry corridor=gf.buildGeometry(route).buffer(12,4);
            List<Feature> roads=((VectorSource)style.getSource("openmaptiles")).querySourceFeatures(new String[]{"transportation_name"},null);
            List<Feature> labels=new ArrayList<>();
            java.util.Set<String> seen=new java.util.HashSet<>();
            java.util.Set<String> matchedNames=new java.util.HashSet<>();
            int skipped=0,processed=0,multi=0;
            for(Feature road:roads){
                try {
                if(!road.hasProperty("name"))continue;
                String name=road.getStringProperty("name");
                if(name==null||name.isEmpty())continue;
                List<LineString> lines=new ArrayList<>();
                if(road.geometry() instanceof LineString)lines.add((LineString)road.geometry());
                else if(road.geometry() instanceof org.maplibre.geojson.MultiLineString){
                    multi++;
                    for(List<Point> points:((org.maplibre.geojson.MultiLineString)road.geometry()).coordinates())lines.add(LineString.fromLngLats(points));
                }else{skipped++;continue;}
                processed++;
                for(LineString segment:lines){
                try {
                List<Point> pts=segment.coordinates();
                if(pts.size()<2)continue;
                org.locationtech.jts.geom.LineString full=labelLine(gf,pts);
                if(!full.getEnvelopeInternal().intersects(corridor.getEnvelopeInternal()))continue;
                org.locationtech.jts.geom.Geometry overlap=full.intersection(corridor);
                for(int i=0;i<overlap.getNumGeometries();i++){
                    org.locationtech.jts.geom.Geometry part=overlap.getGeometryN(i);
                    if(!(part instanceof org.locationtech.jts.geom.LineString)||part.getLength()<35)continue;
                    List<Point> coords=new ArrayList<>();
                    for(org.locationtech.jts.geom.Coordinate q:part.getCoordinates())coords.add(Point.fromLngLat(q.x/LABEL_SX,q.y/LABEL_SY));
                    String key=name+coords.toString();
                    if(!seen.add(key))continue;
                    Feature f=Feature.fromGeometry(LineString.fromLngLats(coords));
                    f.addStringProperty("name",name);labels.add(f);matchedNames.add(name);
                    if(labels.size()<=40)logDebug("LABEL MATCH "+name+" overlap="+Math.round(part.getLength())+"m total="+Math.round(full.getLength())+"m");
                }
                }catch(Exception e){skipped++;if(skipped<=5)logDebug("LABEL SEGMENT SKIP "+e);}
                }
                }catch(Exception e){skipped++;if(skipped<=5)logDebug("LABEL FEATURE SKIP "+e);}
            }
            GeoJsonSource source=(GeoJsonSource)style.getSource("route-street-source");
            if(source==null){
                source=new GeoJsonSource("route-street-source",FeatureCollection.fromFeatures(labels));style.addSource(source);
                SymbolLayer layer=new SymbolLayer("route-street-labels","route-street-source");
                layer.withProperties(PropertyFactory.symbolPlacement("line"),PropertyFactory.textField(Expression.get("name")),
                    PropertyFactory.textFont(new String[]{"Noto Sans Regular"}),PropertyFactory.textSize(14f*mapTextPercent()/100f),
                    PropertyFactory.textColor("#FFFFFF"),PropertyFactory.textHaloColor("#30376A"),
                    PropertyFactory.textHaloWidth(0.7f),PropertyFactory.textHaloBlur(0.25f),PropertyFactory.textLetterSpacing(0.08f),
                    PropertyFactory.textAllowOverlap(false),PropertyFactory.textIgnorePlacement(false),
                    PropertyFactory.textPadding(6f),PropertyFactory.symbolSpacing(300f));
                layer.setMinZoom(13f);
                style.addLayer(layer);
            }else source.setGeoJson(FeatureCollection.fromFeatures(labels));
            // Hide black labels only on features entirely within the route corridor.
            // Partial features remain black outside the route; duplicate labels are possible.
            List<Expression> inside=new ArrayList<>();
            for(int i=0;i<corridor.getNumGeometries();i++){
                org.locationtech.jts.geom.Geometry g=corridor.getGeometryN(i);
                if(!(g instanceof org.locationtech.jts.geom.Polygon))continue;
                org.locationtech.jts.geom.Polygon poly=(org.locationtech.jts.geom.Polygon)g;
                List<List<Point>> rings=new ArrayList<>();
                for(int k=-1;k<poly.getNumInteriorRing();k++){
                    List<Point> ring=new ArrayList<>();
                    for(org.locationtech.jts.geom.Coordinate q:(k<0?poly.getExteriorRing():poly.getInteriorRingN(k)).getCoordinates())ring.add(Point.fromLngLat(q.x/LABEL_SX,q.y/LABEL_SY));
                    rings.add(ring);
                }
                inside.add(Expression.within(org.maplibre.geojson.Polygon.fromLngLats(rings)));
            }
            Expression outside=inside.isEmpty()?Expression.literal(true):Expression.all(inside.stream().map(e -> Expression.not(e)).toArray(Expression[]::new));
            int filterLayers=0;
            for(Layer l:style.getLayers())if(l instanceof SymbolLayer && "transportation_name".equals(((SymbolLayer)l).getSourceLayer())){
                SymbolLayer sl=(SymbolLayer)l;
                sl.setProperties(PropertyFactory.textAllowOverlap(false),PropertyFactory.textIgnorePlacement(false));
                if(!originalRoadFilters.containsKey(sl.getId()))originalRoadFilters.put(sl.getId(),sl.getFilter());
                Expression original=originalRoadFilters.get(sl.getId());
                sl.setFilter(original==null?outside:Expression.all(original,outside));
                filterLayers++;
            }
            logDebug("LABEL SUMMARY roads="+roads.size()+" matched="+labels.size()+" names="+matchedNames.size()+" processed="+processed+" multi="+multi+" skipped="+skipped+" suppressionLayers="+filterLayers+" corridorPolygons="+inside.size());
        }catch(Exception e){logDebug("LABEL MATCH ERROR "+e);}
    }

    private void clearRouteLayers(Style style) {
        activeLabelRoute=null;
        for(java.util.Map.Entry<String,Expression> e:originalRoadFilters.entrySet()){
            Layer l=style.getLayer(e.getKey());
            if(l instanceof SymbolLayer)((SymbolLayer)l).setFilter(e.getValue()==null?Expression.literal(true):e.getValue());
        }
        originalRoadFilters.clear();
        if(style.getLayer("route-street-labels")!=null)style.removeLayer("route-street-labels");
        if(style.getSource("route-street-source")!=null)style.removeSource("route-street-source");
        for (String id : new String[]{"numbered-stops","here-route-line","tomtom-route-line","route-line-border","unrouted-line","office-shapes"}) {
            if (style.getLayer(id) != null) style.removeLayer(id);
        }
        for (String id : new String[]{"stops-source","route-source","unrouted-source","office-shapes-source"}) {
            if (style.getSource(id) != null) style.removeSource(id);
        }
    }

    private Point checkedPoint(double lat, double lon) throws Exception {
        if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat)>90 || Math.abs(lon)>180)
            throw new Exception("Invalid coordinate");
        return Point.fromLngLat(lon,lat);
    }

    private JSONObject validateRoute(String raw) throws Exception {
        JSONObject route = new JSONObject(raw);
        String slot = route.getString("route");
        if (!java.util.Arrays.asList(routeSlots).contains(slot)) throw new Exception("Expected AM, PM or EX");
        if (!"tomtom".equals(route.getString("provider")) && !"here".equals(route.getString("provider"))) throw new Exception("Expected TomTom or HERE provider");
        JSONArray stops = route.getJSONArray("stops"), legs = route.getJSONArray("legs");
        if (stops.length()<1 || stops.length()>150 || legs.length()!=stops.length()+(route.has("shop")?1:-1))
            throw new Exception("Invalid stop or leg count");
        for(int i=0;i<stops.length();i++){
            JSONObject s=stops.getJSONObject(i);
            checkedPoint(s.getDouble("lat"),s.getDouble("lon"));
            s.getString("address");
        }
        for(int i=0;i<legs.length();i++){
            JSONObject leg=legs.getJSONObject(i);
            JSONArray pts=leg.getJSONArray("points");
            if(pts.length()==0 && leg.getJSONObject("summary").getLong("lengthInMeters")!=0)
                throw new Exception("Missing geometry for leg "+(i+1));
            for(int j=0;j<pts.length();j++){
                JSONObject p=pts.getJSONObject(j);
                checkedPoint(p.getDouble("latitude"),p.getDouble("longitude"));
            }
        }
        return route;
    }

    private void updateCompass(){
        if(compass==null || readyMap==null)return;
        int bearing=(int)Math.round((readyMap.getCameraPosition().bearing+360)%360)%360;
        compass.setText(rotationUnlocked?"N "+bearing+"°":"↑ N");
        compass.setContentDescription(rotationUnlocked?"Rotation unlocked. Tap to lock north up.":"North up locked. Long press to unlock rotation.");
    }
    private void lockNorth(){
        rotationUnlocked=false;
        if(readyMap!=null){readyMap.getUiSettings().setRotateGesturesEnabled(false);readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newCameraPosition(new org.maplibre.android.camera.CameraPosition.Builder(readyMap.getCameraPosition()).bearing(0).build()));}
        updateCompass();
    }
    private void updateHouseDensity(){
        if(readyStyle==null || readyMap==null)return;
        Layer layer=readyStyle.getLayer("delivery-house-numbers");
        if(layer instanceof SymbolLayer){double z=readyMap.getCameraPosition().zoom; layer.setProperties(PropertyFactory.textAllowOverlap(z>=17),PropertyFactory.textPadding(z<16?2f:0f));}
    }
    private void clearDraftMarker(){
        if(readyStyle==null)return;
        if(readyStyle.getLayer("draft-delivery")!=null)readyStyle.removeLayer("draft-delivery");
        if(readyStyle.getSource("draft-delivery-source")!=null)readyStyle.removeSource("draft-delivery-source");
    }
    private android.app.AlertDialog draftDialog;
    private Button draftResume;
    private LatLng draftPoint;
    private JSONObject draftOriginal;
    private String draftSlot, draftAddress="";
    private int draftIndex;
    private double[] nearestLeg(JSONArray legs, double lat,double lon) throws Exception {
        return nearestLeg(legs,lat,lon,false);
    }
    private double[] nearestLeg(JSONArray legs, double lat,double lon,boolean includeUnrouted) throws Exception {
        double best=Double.POSITIVE_INFINITY,second=best,blat=lat,blon=lon;int leg=-1;
        double scale=Math.cos(Math.toRadians(lat));
        for(int i=0;i<legs.length();i++){
            JSONObject l=legs.getJSONObject(i);if(!includeUnrouted&&l.optBoolean("unrouted"))continue;
            JSONArray pts=l.getJSONArray("points");double local=Double.POSITIVE_INFINITY,la=lat,lo=lon;
            for(int j=1;j<pts.length();j++){
                JSONObject p=pts.getJSONObject(j-1),q=pts.getJSONObject(j);
                double x=(p.getDouble("longitude")-lon)*scale,y=p.getDouble("latitude")-lat;
                double dx=(q.getDouble("longitude")-p.getDouble("longitude"))*scale,dy=q.getDouble("latitude")-p.getDouble("latitude");
                double d=dx*dx+dy*dy,t=d==0?0:Math.max(0,Math.min(1,-(x*dx+y*dy)/d));
                double dist=Math.hypot(x+t*dx,y+t*dy)*111195;
                if(dist<local){local=dist;la=p.getDouble("latitude")+t*dy;lo=p.getDouble("longitude")+t*(q.getDouble("longitude")-p.getDouble("longitude"));}
            }
            if(local<best){second=best;best=local;leg=i;blat=la;blon=lo;}else if(local<second)second=local;
        }
        return new double[]{leg,best,blat,blon,second};
    }
    private JSONArray originalLegs(JSONObject route)throws Exception{
        JSONArray legs=route.optJSONArray("original_legs");return legs==null?route.getJSONArray("legs"):legs;
    }
    private int suggestedIndex(JSONObject route,LatLng point)throws Exception{
        JSONArray stops=route.getJSONArray("stops"),legs=route.getJSONArray("legs");
        JSONObject shop=route.optJSONObject("shop");
        boolean aligned=legs.length()==stops.length()+(shop==null?-1:1);
        double best=Double.POSITIVE_INFINITY;int chosen=0;
        logDebug("INSERTION target="+point.getLatitude()+","+point.getLongitude()+" stops="+stops.length());
        for(int i=0;i<=stops.length();i++){
            JSONObject a=i==0?shop:stops.getJSONObject(i-1);
            JSONObject b=i==stops.length()?shop:stops.getJSONObject(i);
            if(a==null&&b==null)continue;
            double da=locationDistance(a,point),db=locationDistance(b,point);
            double direct=a==null||b==null?0:locationDistance(a,new LatLng(b.getDouble("lat"),b.getDouble("lon")));
            double extra=Math.max(0,da+db-direct);
            double near=a==null?db:b==null?da:Math.min(da,db);
            if(a!=null&&b!=null){
                double scale=Math.cos(Math.toRadians(point.getLatitude()));
                double x=(a.getDouble("lon")-point.getLongitude())*scale,y=a.getDouble("lat")-point.getLatitude();
                double dx=(b.getDouble("lon")-a.getDouble("lon"))*scale,dy=b.getDouble("lat")-a.getDouble("lat");
                double d=dx*dx+dy*dy,t=d==0?0:Math.max(0,Math.min(1,-(x*dx+y*dy)/d));
                near=Math.hypot(x+t*dx,y+t*dy)*111195;
            }
            int leg=i-(shop==null?1:0);
            if(aligned&&leg>=0&&leg<legs.length()){
                double[] hit=nearestLeg(new JSONArray().put(legs.getJSONObject(leg)),point.getLatitude(),point.getLongitude());
                if(hit[0]>=0&&Double.isFinite(hit[1]))near=hit[1];
            }
            double score=extra+0.25*near+0.10*(da+db);
            logDebug(String.format(java.util.Locale.US,"INSERTION after=%d extra=%.1f line=%.1f surrounding=%.1f score=%.1f",i,extra,near,da+db,score));
            if(score<best){best=score;chosen=i;}
        }
        logDebug("INSERTION chosen after="+chosen+" score="+best);
        return chosen;
    }
    private double locationDistance(JSONObject stop,LatLng point)throws Exception{
        if(stop==null)return 0;
        return Math.hypot((stop.getDouble("lon")-point.getLongitude())*Math.cos(Math.toRadians(point.getLatitude())),stop.getDouble("lat")-point.getLatitude())*111195;
    }
    private void cancelDraft(){
        clearDraftMarker();draftPoint=null;draftOriginal=null;
        if(draftResume!=null){rootFrame.removeView(draftResume);draftResume=null;}
    }
    private String nearbyStreet(List<Feature> roads, Point point, double limit){
        org.locationtech.jts.geom.GeometryFactory gf=new org.locationtech.jts.geom.GeometryFactory();
        org.locationtech.jts.geom.Point target=gf.createPoint(new org.locationtech.jts.geom.Coordinate(point.longitude()*LABEL_SX,point.latitude()*LABEL_SY));
        java.util.Map<String,Double> distances=new java.util.HashMap<>();
        for(Feature road:roads)try{
            if(!road.hasProperty("name"))continue;
            String name=road.getStringProperty("name");if(name==null||name.trim().isEmpty())continue;
            List<List<Point>> segments=new ArrayList<>();
            if(road.geometry() instanceof LineString)segments.add(((LineString)road.geometry()).coordinates());
            else if(road.geometry() instanceof org.maplibre.geojson.MultiLineString)segments.addAll(((org.maplibre.geojson.MultiLineString)road.geometry()).coordinates());
            for(List<Point> pts:segments)if(pts.size()>1){
                double d=labelLine(gf,pts).distance(target);
                if(d<=limit&&(!distances.containsKey(name)||d<distances.get(name)))distances.put(name,d);
            }
        }catch(Exception ignored){}
        String best="";double first=Double.POSITIVE_INFINITY,second=first;
        for(java.util.Map.Entry<String,Double> e:distances.entrySet()){
            double d=e.getValue();logDebug("ADD ADDRESS road "+e.getKey()+" "+Math.round(d)+"m");
            if(d<first){second=first;first=d;best=e.getKey();}else if(d<second)second=d;
        }
        return second-first<12?"":best;
    }
    private String suggestDraftAddress(LatLng location){
        long start=android.os.SystemClock.elapsedRealtime();String result="Added";
        try{
            Point point=Point.fromLngLat(location.getLongitude(),location.getLatitude());
            logDebug("ADD ADDRESS selected "+location.getLatitude()+","+location.getLongitude());
            if(!(readyStyle.getSource("openmaptiles") instanceof VectorSource))return result;
            VectorSource source=(VectorSource)readyStyle.getSource("openmaptiles");
            List<Feature> roads=source.querySourceFeatures(new String[]{"transportation_name"},null);
            String street=nearbyStreet(roads,point,75);
            if(!street.isEmpty())result=street;
            List<Feature> houses=source.querySourceFeatures(new String[]{"housenumber"},null);
            java.util.Map<String,Double> candidates=new java.util.HashMap<>();
            for(Feature house:houses)try{
                if(!(house.geometry() instanceof Point)||!house.hasProperty("housenumber"))continue;
                Point hp=(Point)house.geometry();
                double d=Math.hypot((hp.longitude()-point.longitude())*LABEL_SX,(hp.latitude()-point.latitude())*LABEL_SY);
                if(d>60)continue;
                String number=house.getStringProperty("housenumber");if(number==null||number.trim().isEmpty())continue;
                String name="";
                for(String key:new String[]{"addr:street","street"})if(house.hasProperty(key)){name=house.getStringProperty(key);if(name!=null&&!name.trim().isEmpty())break;}
                if(name==null||name.trim().isEmpty())name=nearbyStreet(roads,hp,75);
                logDebug("ADD ADDRESS house "+number+" "+name+" "+Math.round(d)+"m");
                if(name.isEmpty()||(!street.isEmpty()&&!street.equalsIgnoreCase(name)))continue;
                String full=number+" "+name;
                if(!candidates.containsKey(full)||d<candidates.get(full))candidates.put(full,d);
            }catch(Exception ignored){}
            String best="";double first=Double.POSITIVE_INFINITY,second=first;
            for(java.util.Map.Entry<String,Double> e:candidates.entrySet()){
                double d=e.getValue();if(d<first){second=first;first=d;best=e.getKey();}else if(d<second)second=d;
            }
            if(first<=40&&second-first>=15)result=best;
        }catch(Exception e){logDebug("ADD ADDRESS lookup error "+e);}
        finally{logDebug("ADD ADDRESS result "+result+" elapsed="+(android.os.SystemClock.elapsedRealtime()-start)+"ms");}
        return result;
    }

    private String pendingSharedLocation;
    private void receiveSharedLocation(android.content.Intent intent){
        if(intent!=null&&android.content.Intent.ACTION_SEND.equals(intent.getAction())){
            CharSequence value=intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT);
            if(value!=null)pendingSharedLocation=value.toString();
            intent.removeExtra(android.content.Intent.EXTRA_TEXT);
        }
    }
    private void processSharedLocation(){
        if(pendingSharedLocation==null||readyStyle==null)return;
        String value=pendingSharedLocation;pendingSharedLocation=null;
        mapView.post(()->parseSharedLocation(value));
    }
    private void pasteLocation(){
        ClipboardManager clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        String value="";
        if(clipboard!=null&&clipboard.hasPrimaryClip()){
            ClipData clip=clipboard.getPrimaryClip();
            if(clip!=null&&clip.getItemCount()>0)value=clip.getItemAt(0).coerceToText(this).toString();
        }
        android.widget.EditText input=new android.widget.EditText(this);input.setText(value);input.setHint("Coordinates or shared map link");
        new android.app.AlertDialog.Builder(this).setTitle("Paste Location").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Continue",(d,w)->parseSharedLocation(input.getText().toString())).show();
    }
    private static final String COORD="([+-]?\\d{1,3}(?:\\.\\d+)?)";
    private static final String PAIR=COORD+"(?:\\s*,\\s*|\\s+)"+COORD;
    private String normalizeOsmAndAddress(String address){
        // OsmAnd may place the house number after the street name.
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("^(.+?)\\s+(\\d+[A-Za-z]?(?:[-/]\\d+[A-Za-z]?)?)(\\s*,.*)?$").matcher(address);
        if(!m.matches())return address;
        String street=m.group(1).trim();
        if(street.matches("^\\d.*"))return address;
        street=street.replaceFirst("\\s*\\([^()]+\\)\\s*$","").trim();
        if(street.isEmpty())return address;
        return m.group(2)+" "+street+(m.group(3)==null?"":m.group(3));
    }
    private void parseSharedLocation(String raw){
        if(raw==null||raw.trim().isEmpty()||raw.length()>16000){locationMessage("No valid location text");return;}
        if(deliveryRoute==null||pendingSlot==null||readyStyle==null){locationMessage("Open the route to add a location, then paste or share again");return;}
        if(moveOriginal!=null||draftOriginal!=null||relocatingIndex>=0){locationMessage("Finish or cancel the current edit first");return;}
        String value=raw.trim();
        try{
            java.util.regex.Matcher match=java.util.regex.Pattern.compile("^"+PAIR+"$").matcher(value);
            String name=null;
            if(!match.find()){
                match=java.util.regex.Pattern.compile("(?i)(?:geo:|[?&](?:pin|q|query|destination)=|!3d)"+COORD+"(?:\\s*,\\s*|!4d)"+COORD+"(?![\\d.])").matcher(value);
                if(!match.find()){
                    if(value.matches("https://maps\\.app\\.goo\\.gl/[A-Za-z0-9_-]+/?")){
                        resolveSharedGoogle(value);return;
                    }
                    locationMessage("No destination coordinates found. Copy the latitude and longitude from Maps instead.");return;
                }
                if(value.contains("Location: geo:")){
                    name=normalizeOsmAndAddress(value.substring(0,value.indexOf("Location: geo:")).trim());
                    if(name.isEmpty())name=null;
                }
            }
            double lat=Double.parseDouble(match.group(1)),lon=Double.parseDouble(match.group(2));
            checkedPoint(lat,lon);
            LatLng point=new LatLng(lat,lon);
            final String address=name;
            JSONArray stops=deliveryRoute.getJSONArray("stops");
            for(int i=0;i<stops.length();i++){
                JSONObject stop=stops.getJSONObject(i);
                if(locationDistance(stop,point)<=10){
                    new android.app.AlertDialog.Builder(this).setTitle("Possible duplicate delivery").setMessage("Stop "+(i+1)+": "+stop.optString("address")+"\nAdd another delivery here?").setNegativeButton("Cancel",null).setPositiveButton("Add anyway",(d,w)->openSharedDraft(point,address)).show();return;
                }
            }
            openSharedDraft(point,address);
        }catch(Exception e){locationMessage("Cannot read location: "+e.getMessage());}
    }
    private void locationMessage(String message){Toast.makeText(this,message,Toast.LENGTH_LONG).show();}
    private void openSharedDraft(LatLng point,String address){
        if(deliveryRoute==null||pendingSlot==null||readyMap==null)return;
        readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(point,17));
        final JSONObject expected=deliveryRoute;
        mapView.postDelayed(()->{if(!isFinishing()&&deliveryRoute==expected&&draftOriginal==null)beginAddDelivery(point,address);},800);
    }
    private void resolveSharedGoogle(String url){
        final JSONObject expected=deliveryRoute;
        locationMessage("Resolving Google Maps link...");
        new Thread(()->{
            try{
                okhttp3.OkHttpClient client=new okhttp3.OkHttpClient.Builder().callTimeout(12,java.util.concurrent.TimeUnit.SECONDS).build();
                String expanded;
                try(okhttp3.Response response=client.newCall(new okhttp3.Request.Builder().url(url).build()).execute()){
                    expanded=response.request().url().toString();
                }
                String decoded=android.net.Uri.decode(expanded);
                runOnUiThread(()->{
                    if(isFinishing()||deliveryRoute!=expected)return;
                    if(expanded.equals(url)||expanded.startsWith("https://maps.app.goo.gl/"))locationMessage("Cannot resolve Google link. Copy coordinates instead.");
                    else parseSharedLocation(decoded);
                });
            }catch(Exception e){runOnUiThread(()->locationMessage("Google link requires internet. Copy coordinates instead."));}
        }).start();
    }

    private void beginAddDelivery(LatLng point){beginAddDelivery(point,null);}
    private void beginAddDelivery(LatLng point,String suppliedAddress){
        if(deliveryRoute==null||readyStyle==null||pendingSlot==null)return;
        if(deliveryRoute.optJSONArray("stops").length()>=150)return;
        try{
            if(draftOriginal!=deliveryRoute){cancelDraft();draftOriginal=deliveryRoute;draftSlot=pendingSlot;draftAddress=suppliedAddress==null?suggestDraftAddress(point):suppliedAddress;}
            draftPoint=point;draftIndex=suggestedIndex(draftOriginal,point);
            clearDraftMarker();
            readyStyle.addSource(new GeoJsonSource("draft-delivery-source",Feature.fromGeometry(Point.fromLngLat(point.getLongitude(),point.getLatitude()))));
            org.maplibre.android.style.layers.CircleLayer marker=new org.maplibre.android.style.layers.CircleLayer("draft-delivery","draft-delivery-source");
            marker.withProperties(PropertyFactory.circleColor(0xFFFF8800),PropertyFactory.circleRadius(12f),PropertyFactory.circleStrokeColor(Color.WHITE),PropertyFactory.circleStrokeWidth(2f));readyStyle.addLayer(marker);
            if(draftResume==null)openDraft();
        }catch(Exception e){Toast.makeText(this,e.toString(),Toast.LENGTH_LONG).show();}
    }
    private void openDraft(){
        if(draftOriginal==null||draftOriginal!=deliveryRoute){cancelDraft();return;}
        if(draftResume!=null){rootFrame.removeView(draftResume);draftResume=null;}
        JSONArray stops=draftOriginal.optJSONArray("stops");
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(dp(20),dp(8),dp(20),dp(8));
        TextView coords=new TextView(this);coords.setText(String.format(Locale.US,"%.5f, %.5f",draftPoint.getLatitude(),draftPoint.getLongitude()));form.addView(coords);
        android.widget.EditText address=new android.widget.EditText(this);address.setHint("Street address, town, MA");address.setText(draftAddress);form.addView(address);
        TextView label=new TextView(this);label.setText("Add after (verify suggested position):");form.addView(label);
        Spinner position=new Spinner(this);List<String> choices=new ArrayList<>();choices.add("0 — Before first delivery");
        for(int i=0;i<stops.length();i++)choices.add((i+1)+" — "+stops.optJSONObject(i).optString("address"));
        position.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,choices));position.setSelection(draftIndex);form.addView(position);
        Button noAddress=new Button(this);noAddress.setText("Do Not Use Address");form.addView(noAddress);
        noAddress.setOnClickListener(v->saveDraft("Added",position.getSelectedItemPosition()));
        draftDialog=new android.app.AlertDialog.Builder(this).setTitle("Add delivery to "+draftSlot).setView(form).setNegativeButton("Cancel",(d,w)->cancelDraft()).setNeutralButton("Minimize",(d,w)->{
            draftAddress=address.getText().toString();draftIndex=position.getSelectedItemPosition();
            draftResume=new Button(this);draftResume.setText("New delivery • reopen");draftResume.setTextColor(0xFFE88A19);
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT);lp.bottomMargin=dp(65);rootFrame.addView(draftResume,lp);draftResume.setOnClickListener(v->openDraft());
        }).setPositiveButton("Save",null).create();
        draftDialog.setOnCancelListener(d->cancelDraft());draftDialog.show();
        draftDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String name=address.getText().toString().trim();if(name.isEmpty()){address.setError("Enter delivery address");return;}
            saveDraft(name,position.getSelectedItemPosition());
        });
    }
    private void saveDraft(String name,int index){
        try{insertDelivery(draftSlot,draftOriginal,draftPoint,name,index);draftDialog.dismiss();cancelDraft();}
        catch(Exception e){Toast.makeText(this,"Cannot add delivery: "+e.getMessage(),Toast.LENGTH_LONG).show();}
    }
    private JSONObject draftLeg(JSONObject a,JSONObject b)throws Exception{
        JSONArray pts=new JSONArray();for(JSONObject s:new JSONObject[]{a,b})pts.put(new JSONObject().put("latitude",s.getDouble("lat")).put("longitude",s.getDouble("lon")));
        return new JSONObject().put("unrouted",true).put("points",pts).put("summary",new JSONObject().put("lengthInMeters",0));
    }
    private void insertDelivery(String slot,JSONObject original,LatLng point,String address,int index)throws Exception{
        JSONObject route=currentForEdit(original);
        if(!slot.equals(route.getString("route")))throw new Exception("Route changed; select location again");
        JSONArray old=route.getJSONArray("stops"),stops=new JSONArray();
        if(index<0||index>old.length())throw new Exception("Invalid delivery position");
        rememberEdit(route);
        JSONObject added=new JSONObject().put("address",address).put("lat",point.getLatitude()).put("lon",point.getLongitude()).put("added",true);
        for(int i=0;i<=old.length();i++){if(i==index)stops.put(added);if(i<old.length())stops.put(old.getJSONObject(i));}
        saveEdited(route,stops,nextStop+(index<nextStop?1:0));
        Toast.makeText(this,"Delivery added",Toast.LENGTH_SHORT).show();
    }
    private void installRoute(String raw) throws Exception {
        JSONObject route=RouteInstaller.validate(raw);
        RouteInstaller.assignOriginalIndexes(this,route);
        raw=route.toString();
        String slot=route.getString("route");
        android.util.AtomicFile file=new android.util.AtomicFile(new java.io.File(getFilesDir(),"route_"+slot+".json"));
        java.io.FileOutputStream out=file.startWrite();
        try {
            out.write(raw.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch(Exception e) { file.failWrite(out); throw e; }
        refreshSlotLabels();
        pendingSlot=slot;
        if(readyStyle!=null) showSavedRoute(slot);
        else status.setText(slot+" saved; waiting for map");
    }

    private void showSavedRoute(String slot) {
        shapeDragRoute=null;shapeDragIndex=-1;cancelRouting();setFollowTruck(false);
        if(moveOriginal!=null)clearMove();
        try {
            android.util.AtomicFile file=new android.util.AtomicFile(new java.io.File(getFilesDir(),"route_"+slot+".json"));
            JSONObject route=RouteInstaller.validate(new String(file.readFully(),StandardCharsets.UTF_8));
            pendingSlot=slot;
            demoRouteShown=false;
            if(readyStyle==null || readyMap==null) return;
            boolean legacyDeleted=hasDeleted(route.getJSONArray("stops"))&&route.optInt("deleted_routing_version",0)!=1;
            if(legacyDeleted){route.put("shaping_points",keepShapes(route,route.getJSONArray("stops")));route.put("legs",activeDraftLegs(route,route.getJSONArray("stops"))).put("deleted_routing_version",1);updateRouteSummary(route);writeOfficeRoute(route);}
            int knownAccess=applyKnownRoadAccess(route);
            if(knownAccess>0){RouteInstaller.validate(route.toString());writeOfficeRoute(route);}
            JSONArray stops=route.getJSONArray("stops"), legs=route.getJSONArray("legs");
            List<Feature> markers=new ArrayList<>(), lines=new ArrayList<>(), unrouted=new ArrayList<>();
            LatLngBounds.Builder bounds=new LatLngBounds.Builder();
            clearRouteLayers(readyStyle);
            for(int i=0;i<stops.length();i++){
                JSONObject s=stops.getJSONObject(i);
                double lat=s.getDouble("lat"),lon=s.getDouble("lon");
                int count=1;
                boolean later=false;
                for(int j=0;j<stops.length();j++){
                    if(j==i) continue;
                    JSONObject other=stops.getJSONObject(j);
                    if(lat==other.getDouble("lat") && lon==other.getDouble("lon")){
                        if(j<i) later=true;
                        else count++;
                    }
                }
                if(later) continue;
                String icon="installed_stop_"+(i+1)+"_"+count;
                readyStyle.addImage(icon,numberIcon(i+1,count,stopColor(s,0xFF1A6DB3)));
                Feature f=Feature.fromGeometry(checkedPoint(lat,lon));
                f.addStringProperty("icon",icon);
                f.addStringProperty("address",s.getString("address"));
                f.addNumberProperty("number",i+1);
                markers.add(f);
                bounds.include(new LatLng(lat,lon));
            }
            JSONObject shop=route.optJSONObject("shop");
            if(shop!=null){double lat=shop.getDouble("lat"),lon=shop.getDouble("lon");
                readyStyle.addImage("shop_marker",numberIcon(0,1));
                Feature f=Feature.fromGeometry(checkedPoint(lat,lon)); f.addStringProperty("icon","shop_marker"); markers.add(f); bounds.include(new LatLng(lat,lon));}
            int points=0;
            for(int i=0;i<legs.length();i++){
                JSONArray pts=legs.getJSONObject(i).getJSONArray("points");
                List<Point> coords=new ArrayList<>();
                for(int j=0;j<pts.length();j++){
                    JSONObject p=pts.getJSONObject(j);
                    double lat=p.getDouble("latitude"),lon=p.getDouble("longitude");
                    coords.add(checkedPoint(lat,lon));
                    bounds.include(new LatLng(lat,lon));
                    points++;
                }
                if(coords.size()>=2){
                    Feature f=Feature.fromGeometry(LineString.fromLngLats(coords));
                    f.addNumberProperty("leg",i+1);
                    if(legs.getJSONObject(i).optBoolean("unrouted"))unrouted.add(f);else lines.add(f);
                }
            }
            for(int i=0;i<stops.length();i++){
                JSONObject s=stops.getJSONObject(i);if(s.optBoolean("deleted")||(!s.optBoolean("added")&&!s.optBoolean("relocated")))continue;
                double lat=s.getDouble("lat"),lon=s.getDouble("lon");double[] hit=nearestLeg(legs,lat,lon);
                if(hit[0]>=0&&hit[1]>10)unrouted.add(Feature.fromGeometry(LineString.fromLngLats(java.util.Arrays.asList(Point.fromLngLat(lon,lat),Point.fromLngLat(hit[3],hit[2])))));
            }
            readyStyle.addSource(new GeoJsonSource("route-source",FeatureCollection.fromFeatures(lines)));
            addStyledRouteLine(readyStyle,"tomtom-route-line",lines);
            if(!unrouted.isEmpty()){readyStyle.addSource(new GeoJsonSource("unrouted-source",FeatureCollection.fromFeatures(unrouted)));LineLayer dashed=new LineLayer("unrouted-line","unrouted-source");dashed.withProperties(PropertyFactory.lineColor(0xFFFF8800),PropertyFactory.lineWidth(4f),PropertyFactory.lineDasharray(new Float[]{2f,2f}));readyStyle.addLayer(dashed);}
            readyStyle.addSource(new GeoJsonSource("stops-source",FeatureCollection.fromFeatures(markers)));
            SymbolLayer layer=new SymbolLayer("numbered-stops","stops-source");
            layer.withProperties(PropertyFactory.iconImage(Expression.get("icon")),PropertyFactory.iconAllowOverlap(true),PropertyFactory.iconIgnorePlacement(true),PropertyFactory.iconSize(markerPercent/100f));
            readyStyle.addLayer(layer);
            renderShapes(shapes(route),null);
            raiseTruckLayer();
            try {
                routeBounds=bounds.build();
                lockNorth();
                readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngBounds(routeBounds,90));
            } catch(Exception e) {
                JSONObject s=stops.getJSONObject(0);
                readyMap.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(new LatLng(s.getDouble("lat"),s.getDouble("lon")),16));
            }
            long meters=0,seconds=0; boolean timeKnown=true;
            for(int i=0;i<legs.length();i++){JSONObject summary=legs.getJSONObject(i).getJSONObject("summary");meters+=summary.getLong("lengthInMeters");long s=summary.optLong("travelTimeInSeconds",-1);if(s<0)timeKnown=false;else seconds+=s;}
            int deleted=0;for(int i=0;i<stops.length();i++)if(stops.optJSONObject(i).optBoolean("deleted"))deleted++;
            status.setText(RouteInstaller.label(this,slot)+" • "+(deleted==0?stops.length()+" stops":(stops.length()-deleted)+" active\n"+deleted+" deleted"));
            status.setGravity(Gravity.LEFT);
            long minutes=Math.round(seconds/60.0);
            mileage.setText((unrouted.isEmpty()?String.format(Locale.US,"%.1f mi",meters/1609.344):"Partial: "+String.format(Locale.US,"%.1f mi",meters/1609.344))+"\n"+(timeKnown?(minutes/60>0?minutes/60+" hr ":"")+minutes%60+" min":"Time unavailable")+"\n"+("here".equals(route.optString("provider"))?"HERE":"TomTom"));
            populateDelivery(route,slot);
            saveView();
            if(legacyDeleted&&prefs().getBoolean("routing_auto",true))requestRouting();
            if(knownAccess>0){
                Toast.makeText(this,"Applied "+knownAccess+" saved road access points",Toast.LENGTH_LONG).show();
                if(prefs().getBoolean("routing_auto",true))requestRouting();
            }
            logDebug("ROUTE "+slot+" stops="+stops.length()+" markers="+markers.size()+" points="+points);
            hideControls();
            mapView.postDelayed(() -> snapshotDebug("route + 5 seconds"),5000);
        } catch(Exception e) { status.setText(slot+" route unavailable: "+e.getMessage()); }
    }

    @Override protected void onActivityResult(int request,int result,android.content.Intent data){
        super.onActivityResult(request,result,data);
        if(request==TICKET_FOLDER){if(result==RESULT_OK&&data!=null&&data.getData()!=null){try{getContentResolver().takePersistableUriPermission(data.getData(),android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);prefs().edit().putString("ticket_tree",data.getData().toString()).apply();Toast.makeText(this,"Ticket folder saved",Toast.LENGTH_SHORT).show();}catch(Exception e){editError(e);}}return;}
        if(request!=IMPORT_ROUTE || result!=RESULT_OK || data==null || data.getData()==null) return;
        try(InputStream in=getContentResolver().openInputStream(data.getData());
            ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(in==null) throw new Exception("Cannot open route");
            byte[] buffer=new byte[8192]; int n;
            while((n=in.read(buffer))!=-1){
                if(out.size()+n>8*1024*1024) throw new Exception("Route file too large");
                out.write(buffer,0,n);
            }
            installRoute(out.toString("UTF-8"));
        } catch(Exception e){status.setText("Import failed: "+e.getMessage());}
    }

    private Bitmap numberIcon(int n) { return numberIcon(n,1); }
    private Bitmap numberIcon(int n,int count) { return numberIcon(n,count,false); }
    private Bitmap numberIcon(int n,int count,boolean added) {return numberIcon(n,count,added?0xFFE88A19:0xFF1A6DB3);}
    private Bitmap numberIcon(int n,int count,int color) {
        Bitmap b = Bitmap.createBitmap(88, 88, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(n==0?0xFF278344:color); c.drawCircle(44, 44, 39, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(6);
        p.setColor(Color.WHITE); c.drawCircle(44, 44, 36, p);
        p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
        p.setTextSize(n >= 100 ? 31 : 39);
        c.drawText(n==0?"S":String.valueOf(n), 44, 57, p);
        if(count>1){
            p.setColor(Color.WHITE); c.drawCircle(72,16,16,p);
            p.setColor(0xFFF5B82E); c.drawCircle(72,16,14,p);
            p.setColor(0xFF222222); p.setTextSize(count>=10?15:21);
            c.drawText(String.valueOf(count),72,23,p);
        }
        return b;
    }


    private void hideControls(){
        controls.setVisibility(android.view.View.GONE);
        ((android.view.View)menuButton.getTag()).setVisibility(android.view.View.VISIBLE);
    }
    private synchronized void logDebug(String s){
        if(debugLog.length()>250000) debugLog.delete(0,50000);
        debugLog.append(new java.text.SimpleDateFormat("HH:mm:ss.SSS",Locale.US).format(new java.util.Date())).append(" ").append(s).append("\n");
    }
    private String networkState(){
        try {
            android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni=cm.getActiveNetworkInfo();
            return ni==null?"network=none":"network="+ni.getTypeName()+" connected="+ni.isConnected();
        } catch(Exception e){return "network unknown "+e;}
    }
    private void snapshotDebug(String reason){
        logDebug("SNAPSHOT "+reason+" "+networkState());
        if(readyMap!=null) logDebug("CAMERA "+readyMap.getCameraPosition());
        if(readyStyle!=null) for(org.maplibre.android.style.sources.Source source:readyStyle.getSources()){
            logDebug("SOURCE "+source.getId());
            if(source instanceof VectorSource) for(String layer:new String[]{"transportation","water","building","housenumber","poi"}) try{
                logDebug("  "+layer+"="+((VectorSource)source).querySourceFeatures(new String[]{layer},null).size());
            }catch(Exception e){logDebug("query "+e);}
        }
        StringBuilder db=new StringBuilder(); appendDatabaseFiles(getFilesDir(),db,3); logDebug(db.toString());
        for(String id:new ArrayList<>(savedRegions.keySet())){
            OfflineRegion region=savedRegions.get(id);
            region.getStatus(new OfflineRegion.OfflineRegionStatusCallback(){
                @Override public void onStatus(OfflineRegionStatus s){logDebug("REGION "+id+" complete="+s.isComplete()+" tiles="+s.getCompletedTileCount()+" bytes="+s.getCompletedResourceSize()+" resources="+s.getCompletedResourceCount()+"/"+s.getRequiredResourceCount());}
                @Override public void onError(String e){logDebug("REGION "+id+" "+e);}
            });
        }
    }
    private void reloadMap(){
        if(readyMap==null || downloading || reloading) return;
        snapshotDebug("before reload");
        reloadCamera=readyMap.getCameraPosition();
        reloading=true; readyStyle=null;
        status.setText("Reloading map...");
        loadMapStyle(readyMap);
        mapView.postDelayed(() -> {if(reloading){reloading=false;logDebug("RELOAD timeout");status.setText("Reload timed out; export debug log");}},15000);
    }
    private void exportDebug(){
        snapshotDebug("export");
        String currentStyle = readyStyle == null ? "" : readyStyle.getJson();
        Toast.makeText(this,"Inspecting offline database...",Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            inspectDatabase(currentStyle);
            runOnUiThread(() -> mapView.postDelayed(() -> {
            String result;
            synchronized(this){result=debugLog.toString();}
            try{
                ContentValues values=new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME,"maplibre_debug_"+System.currentTimeMillis()+".txt");
                values.put(MediaStore.Downloads.MIME_TYPE,"text/plain");
                values.put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);
                android.net.Uri uri=getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
                if(uri==null) throw new Exception("Cannot create log");
                try(java.io.OutputStream out=getContentResolver().openOutputStream(uri)){out.write(result.getBytes(StandardCharsets.UTF_8));}
                Toast.makeText(this,"Debug log saved to Downloads",Toast.LENGTH_LONG).show();
            }catch(Exception e){status.setText("Export error "+e);}
        },1200));
        }).start();
    }


    private void dbQuery(android.database.sqlite.SQLiteDatabase db,StringBuilder b,String sql){
        b.append("\nSQL ").append(sql).append("\n");
        try(android.database.Cursor cur=db.rawQuery(sql,null)){
            b.append(java.util.Arrays.toString(cur.getColumnNames())).append("\n");
            int rows=0;
            while(cur.moveToNext() && rows++<100){
                for(int i=0;i<cur.getColumnCount();i++){
                    if(i>0)b.append(" | ");
                    if(cur.getType(i)==android.database.Cursor.FIELD_TYPE_BLOB)b.append("<blob>");
                    else b.append(cur.getString(i));
                }
                b.append("\n");
            }
        }catch(Exception e){b.append("QUERY ERROR ").append(e).append("\n");}
    }
    private void inspectDatabase(String styleJson){
        StringBuilder b=new StringBuilder("\nOFFLINE DATABASE READ-ONLY INSPECTION v0.1.2\n");
        try{
            JSONObject sources=new JSONObject(styleJson).optJSONObject("sources");
            b.append("CURRENT STYLE SOURCES: ").append(sources).append("\n");
        }catch(Exception e){b.append("Style JSON error ").append(e).append("\n");}
        java.io.File file=new java.io.File(getFilesDir(),"mbgl-offline.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY|android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS)){
            dbQuery(db,b,"PRAGMA quick_check");
            dbQuery(db,b,"SELECT name,sql FROM sqlite_master WHERE type='table' ORDER BY name");
            dbQuery(db,b,"SELECT url_template,pixel_ratio,z,COUNT(*) AS tiles FROM tiles GROUP BY url_template,pixel_ratio,z ORDER BY url_template,z");
            dbQuery(db,b,"SELECT url_template,pixel_ratio,z,x,y,length(data) AS bytes FROM tiles ORDER BY z DESC LIMIT 15");
            dbQuery(db,b,"SELECT region_id,COUNT(*) AS tile_links FROM region_tiles GROUP BY region_id");
            dbQuery(db,b,"SELECT rt.region_id,t.z,COUNT(*) AS tiles FROM region_tiles rt JOIN tiles t ON t.id=rt.tile_id GROUP BY rt.region_id,t.z ORDER BY rt.region_id,t.z");
            dbQuery(db,b,"SELECT id,definition FROM regions");
            dbQuery(db,b,"SELECT kind,COUNT(*) FROM resources GROUP BY kind");
            dbQuery(db,b,"SELECT url,kind,length(data) AS bytes FROM resources WHERE url LIKE '%style%' OR url LIKE '%tilejson%' OR url LIKE '%/planet%' LIMIT 60");
            // TileJSON is often compressed in the native cache; decode only small JSON resources.
            try(android.database.Cursor cur=db.rawQuery("SELECT url,data,compressed FROM resources WHERE kind IN (1,2) AND length(data)<2000000 LIMIT 30",null)){
                while(cur.moveToNext()){
                    byte[] bytes=cur.getBlob(1); if(bytes==null)continue;
                    try{
                        if(cur.getInt(2)!=0){
                            java.io.InputStream in=new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(bytes));
                            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;
                            while((n=in.read(buf))!=-1){if(out.size()+n>4000000)throw new Exception("JSON too large");out.write(buf,0,n);}in.close();bytes=out.toByteArray();
                        }
                        JSONObject j=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
                        b.append("CACHED JSON ").append(cur.getString(0)).append(" tiles=").append(j.optJSONArray("tiles")).append(" sources=").append(j.optJSONObject("sources")).append("\n");
                    }catch(Exception e){b.append("Cached JSON decode ").append(cur.getString(0)).append(" ").append(e).append("\n");}
                }
            }catch(Exception e){b.append("Cached JSON query ").append(e).append("\n");}
            // Check actual z15 tile containing downtown Hyannis, including parent tiles.
            for(int z=9;z<=16;z++){
                double lat=41.6525,lon=-70.2881;int n=1<<z;
                int x=(int)Math.floor((lon+180)/360*n);
                int y=(int)Math.floor((1-Math.log(Math.tan(Math.toRadians(lat))+1/Math.cos(Math.toRadians(lat)))/Math.PI)/2*n);
                dbQuery(db,b,"SELECT url_template,z,x,y,length(data) FROM tiles WHERE z="+z+" AND x="+x+" AND y="+y);
            }
        }catch(Exception e){b.append("DATABASE OPEN ERROR ").append(e).append("\n");}
        try{
            Process p=new ProcessBuilder("logcat","-d","-t","1500","--pid="+android.os.Process.myPid()).redirectErrorStream(true).start();
            try(java.io.BufferedReader reader=new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))){
                String line;int count=0;
                while((line=reader.readLine())!=null && count<300){
                    String lower=line.toLowerCase(Locale.US);
                    if(lower.contains("maplibre")||lower.contains("mbgl")||lower.contains("tile")||lower.contains("offline")){b.append(line).append("\n");count++;}
                }
            }finally{p.destroy();}
        }catch(Exception e){b.append("Native log unavailable ").append(e).append("\n");}
        logDebug(b.toString());
    }


    // Use the exact tile cache key associated with the largest installed coverage.
    // Read only: never rename tiles, alter regions, or delete the database.
    private String offlineStyleJson() {
        java.io.File file = new java.io.File(getFilesDir(),"mbgl-offline.db");
        if(!file.exists()) return null;
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY|android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS)){
            String template;
            try(android.database.Cursor cur=db.rawQuery("SELECT t.url_template,COUNT(*) AS n FROM region_tiles rt JOIN tiles t ON t.id=rt.tile_id WHERE t.url_template LIKE 'https://tiles.openfreemap.org/%' AND t.url_template LIKE '%.pbf' AND length(t.data)>0 GROUP BY t.url_template ORDER BY n DESC LIMIT 1",null)){
                if(!cur.moveToFirst()) {logDebug("PIN no downloaded vector tiles");return null;}
                template=cur.getString(0);
                logDebug("PIN selected "+template+" region links="+cur.getLong(1));
            }
            JSONObject json=readCachedJson(db,STYLE_URL);
            JSONObject source=json.getJSONObject("sources").getJSONObject("openmaptiles");
            String sourceUrl=template.contains("/backup_planet/")?"https://tiles.openfreemap.org/backup_planet":"https://tiles.openfreemap.org/planet";
            // Inline the exact template to avoid a mutable TileJSON redirect.
            // Copy source metadata only if the cached TileJSON matches this template.
            int maxZoom=14;
            int minZoom=0;
            try{
                JSONObject tileJson=readCachedJson(db,sourceUrl);
                JSONArray urls=tileJson.optJSONArray("tiles");
                if(urls!=null && template.equals(urls.optString(0))){
                    maxZoom=tileJson.optInt("maxzoom",14);
                    minZoom=tileJson.optInt("minzoom",0);
                    if(tileJson.has("attribution"))source.put("attribution",tileJson.get("attribution"));
                    if(tileJson.has("bounds"))source.put("bounds",tileJson.get("bounds"));
                    if(tileJson.has("scheme"))source.put("scheme",tileJson.get("scheme"));
                }
            }catch(Exception e){logDebug("PIN TileJSON metadata fallback "+e);}
            source.remove("url");
            source.put("tiles",new JSONArray().put(template));
            source.put("minzoom",minZoom);
            source.put("maxzoom",maxZoom);
            logDebug("PIN style source "+source);
            return json.toString();
        }catch(Exception e){logDebug("PIN failed; using original style "+e);return null;}
    }
    private JSONObject readCachedJson(android.database.sqlite.SQLiteDatabase db,String url) throws Exception {
        try(android.database.Cursor cur=db.rawQuery("SELECT data,compressed FROM resources WHERE url=?",new String[]{url})){
            if(!cur.moveToFirst() || cur.isNull(0))throw new java.io.IOException("Missing cached resource "+url);
            byte[] bytes=cur.getBlob(0);
            if(cur.getInt(1)!=0){
                try(java.io.InputStream in=new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(bytes)); ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] buf=new byte[4096];int n;
                    while((n=in.read(buf))!=-1){if(out.size()+n>4000000)throw new java.io.IOException("Cached JSON too large");out.write(buf,0,n);}
                    bytes=out.toByteArray();
                }
            }
            return new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        }
    }

    private String readAsset(String filename) throws Exception {
        try (InputStream in = getAssets().open(filename);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }

    @Override public void onBackPressed(){if(moveOriginal!=null){finishMove(false);return;}super.onBackPressed();}
    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        String event = "CONFIG keyboard=" + newConfig.keyboard + " keyboardHidden=" + newConfig.keyboardHidden + " hardKeyboardHidden=" + newConfig.hardKeyboardHidden;
        logDebug(event);
        android.util.Log.i("RouteLifecycle", event);
    }
    @Override protected void onStart() { super.onStart(); mapView.onStart(); }
    private final android.content.BroadcastReceiver routeChanged=new android.content.BroadcastReceiver(){
 @Override public void onReceive(Context c,android.content.Intent i){
     refreshSlotLabels();
     String slot=i.getStringExtra("route");
     if("AM".equals(slot)||"PM".equals(slot)||"EX".equals(slot))showSavedRoute(slot);
 }
 };
 private void styleMenuButton(Button b){b.setMinHeight(dp(72));b.setTextSize(20);b.setTypeface(null,android.graphics.Typeface.BOLD);}
 @Override public boolean dispatchTouchEvent(android.view.MotionEvent e){
     int action=e.getActionMasked();
     if(action==android.view.MotionEvent.ACTION_DOWN){
         dismissMenuGesture=false;
         if(controls!=null&&controls.isShown()){
             android.graphics.Rect rect=new android.graphics.Rect();controls.getGlobalVisibleRect(rect);
             if(!rect.contains((int)e.getRawX(),(int)e.getRawY())){hideControls();dismissMenuGesture=true;}
         }
     }
     if(shapeDragRoute!=null){if(action==android.view.MotionEvent.ACTION_MOVE){int[] loc=new int[2];mapView.getLocationOnScreen(loc);shapeDragPoint=readyMap.getProjection().fromScreenLocation(new android.graphics.PointF(e.getRawX()-loc[0],e.getRawY()-loc[1]));if(Math.hypot(e.getRawX()-shapeDownX,e.getRawY()-shapeDownY)>dp(8))shapeMoved=true;renderShapes(shapes(shapeDragRoute),shapeDragPoint);return true;}if(action==android.view.MotionEvent.ACTION_UP||action==android.view.MotionEvent.ACTION_CANCEL||action==android.view.MotionEvent.ACTION_POINTER_DOWN){android.view.MotionEvent cancel=android.view.MotionEvent.obtain(e);cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();finishShapeDrag(action==android.view.MotionEvent.ACTION_UP);return true;}}
     if(action==android.view.MotionEvent.ACTION_DOWN){shapeDownX=e.getRawX();shapeDownY=e.getRawY();}
     if(dismissMenuGesture){if(action==android.view.MotionEvent.ACTION_UP||action==android.view.MotionEvent.ACTION_CANCEL)dismissMenuGesture=false;return true;}
     return super.dispatchTouchEvent(e);
 }
 private boolean hasRoute(String slot){return RouteInstaller.file(this,slot).getBaseFile().isFile();}
 private void deleteEx(boolean expiredOnly){
     android.util.AtomicFile f=RouteInstaller.file(this,"EX");
     synchronized(RouteInstaller.class){
         java.io.File base=f.getBaseFile();
         if(!base.isFile())return;
         long modified=base.lastModified();
         if(expiredOnly&&(modified<=0||System.currentTimeMillis()-modified<=7L*24*60*60*1000))return;
         f.delete();
         if(base.exists())return;
     }
     if("EX".equals(pendingSlot)){
         if(moveOriginal!=null)clearMove();
         cancelDraft();
         pendingSlot=hasRoute("AM")?"AM":hasRoute("PM")?"PM":null;
         if(pendingSlot!=null)showSavedRoute(pendingSlot);
         else{if(readyStyle!=null)clearRouteLayers(readyStyle);routeBounds=null;deliveryRoute=null;deliveryRows.removeAllViews();status.setText("No route selected");mileage.setText("");saveView();}
     }
 }
 private void refreshSlotLabels(){
     deleteEx(true);
     if(menuDate!=null)menuDate.setText("Office Route Builder");
     for(String s:routeSlots){Button b=slotButtons.get(s);if(b!=null){b.setText(RouteInstaller.label(this,s));if("EX".equals(s))b.setVisibility(hasRoute(s)?android.view.View.VISIBLE:android.view.View.GONE);}}
     if(deleteExButton!=null)deleteExButton.setVisibility(hasRoute("EX")?android.view.View.VISIBLE:android.view.View.GONE);
 }
    @Override protected void onNewIntent(android.content.Intent intent){super.onNewIntent(intent);setIntent(intent);receiveSharedLocation(intent);processSharedLocation();}
    @Override protected void onResume() { super.onResume(); clearOsmLocation(); initializeAccessBackup(); hideFloating(); mapView.onResume(); refreshSlotLabels(); gpsForeground=true;if(truckGpsEnabled()){startTruckGps(!prefs().getBoolean("gps_asked",false));prefs().edit().putBoolean("gps_asked",true).apply();gpsHandler.removeCallbacks(gpsExpiry);gpsHandler.post(gpsExpiry);}else renderTruck(); }
    @Override protected void onPause() { stopTruckGps();saveView();if(deliveryRoute!=null&&!panelCollapsed)prefs().edit().putInt("scroll_"+deliveryKey,deliveryScroll.getScrollY()).apply(); mapView.onPause(); super.onPause(); if(viewingOsmLocation)showFloating(); }
    @Override protected void onStop() { mapView.onStop(); super.onStop(); }
    @Override protected void onDestroy() { android.util.Log.i("RouteLifecycle", "ACTIVITY_DESTROY finishing=" + isFinishing() + " changingConfigurations=" + isChangingConfigurations()); routingDestroyed=true;cancelRouting();stopTruckGps();clearMove(); hideFloating(); navHandler.removeCallbacksAndMessages(null); retryHandler.removeCallbacksAndMessages(null); if(downloading && offlineRegion!=null){activeRegionIndex=-1;offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE);} unregisterReceiver(routeChanged); mapView.onDestroy(); super.onDestroy(); }
    @Override public void onLowMemory() { super.onLowMemory(); mapView.onLowMemory(); }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state); mapView.onSaveInstanceState(state);
    }
}
