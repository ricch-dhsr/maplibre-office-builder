package com.routeviewer.maplibre;
import java.util.*;
import java.text.Normalizer;
import java.util.regex.*;
final class OfficeKnownGoodIdentity {
Map mapping=new HashMap();
List towns=new ArrayList();
Map normMemo=new HashMap();
boolean normMemoReady=false;
long normCacheHits=0L,normCacheMisses=0L;
String apos(String s) { return s.replaceAll("(?i)(?<=\\w)['’](?=s\\b)", ""); }
/* Cache pure normalization by exact input, not by location ID. Town mapping is fixed for this run. */
String[] norm(String input) {
 if(!normMemoReady)return normUncached(input);
 String[] hit=(String[])normMemo.get(input);
 if(hit!=null){normCacheHits++;return hit;}
 normCacheMisses++;
 String[] value=normUncached(input);
 if(normMemo.size()<20000)normMemo.put(input,value);
 return value;
}
String[] normUncached(String input) {
 String s=apos(input).replaceAll("(?i)\\b(street|st|road|rd|avenue|ave|drive|dr|lane|ln|court|ct|circle|cir|place|pl)\\.?\\s+#\\s*(\\d+[a-z]?)(?=\\s*,)", "$1 apt $2");
 s=Normalizer.normalize(s,Normalizer.Form.NFKC).toLowerCase(Locale.US).trim();
 s=s.replaceAll("\\b(?:ma|massachusetts)\\s*(?:\\d{5}(?:-\\d{4})?)?\\s*$", "").replaceAll("^[ ,]+|[ ,]+$", "").replaceAll("\\s+\\d{5}(?:-\\d{4})?$", "").replaceAll("^[ ,]+|[ ,]+$", "");
 String town="", flags="";
 for(int j=0;j<towns.size();j++){String t=(String)towns.get(j);if(s.endsWith(" "+t)||s.endsWith(","+t)){town=t;s=s.substring(0,s.length()-t.length()).replaceAll("^[ ,]+|[ ,]+$", "");break;}}
 if(town.length()==0)flags="missing_town";
 List m=(List)mapping.get(town);if(m!=null){if(m.size()==1)town=(String)m.get(0);else if(m.size()>1)flags="ambiguous_community";}
 s=s.replaceAll("(?<=\\d)\\s*&\\s*(?=\\d)"," & ").replaceAll("(?<=\\d)\\s*-\\s*(?=\\d)","-");
 String[] words={"first","second","third","fourth","fifth"};String[] ord={"1st","2nd","3rd","4th","5th"};
 for(int j=0;j<words.length;j++)s=s.replaceAll("\\b"+words[j]+"\\s+(?:floor|fl)\\b",ord[j]+" floor");
 s=s.replaceAll("[/,-]+\\s*(?=(?:\\d+(?:st|nd|rd|th)\\s+(?:floor|fl)\\b|apt\\b|apartment\\b|unit\\b|lot\\b))"," ").replaceAll("[.,]"," ").replaceAll("\\b(apartment|apt)\\b\\s*#?\\s*","apt ").replaceAll("\\b(lot|unit)\\b\\s*#?\\s*","$1 ").replaceAll("\\bfl\\b","floor");
 String[] shortS={"st","rd","ave","av","hwy","dr","ln","ct","cir","ter","pl","blvd","pkwy","trl","ext"};String[] longS={"street","road","avenue","avenue","highway","drive","lane","court","circle","terrace","place","boulevard","parkway","trail","extension"};
 for(int j=0;j<shortS.length;j++)s=s.replaceAll("\\b"+shortS[j]+"\\b(?=\\s*(?:$|apt\\b|unit\\b|lot\\b|#|\\d+(?:st|nd|rd|th)\\s+floor\\b))",longS[j]);
 String[] dirs={"n","s","e","w"};String[] full={"north","south","east","west"};for(int j=0;j<4;j++)s=s.replaceAll("^(\\d+(?:-\\d+)?\\s+)"+dirs[j]+"\\s+","$1"+full[j]+" ");
 s=s.trim().replaceAll("\\s+"," ");String g=s.replaceAll("\\s+(?:(?:apt|unit)\\s+[\\w-]+|\\d+(?:st|nd|rd|th)\\s+floor)$","");
 /* Recognize only explicit trailing delivery descriptors after a street suffix. */
 String cleaned=g.replaceAll("(?i)(\\b(?:street|st|road|rd|avenue|ave|drive|dr|lane|ln|highway|hwy|court|ct|circle|cir|place|pl|terrace|ter|boulevard|blvd|parkway|pkwy|trail|trl))\\s*(?:[/\\-]\\s*house|\\s+downstairs\\s+[a-z])$","$1");
 if(!cleaned.equals(g)){g=cleaned;for(int j=0;j<shortS.length;j++)g=g.replaceAll("\\b"+shortS[j]+"\\b$",longS[j]);}
 if(s.contains("#")||s.matches(".*\\b(?:apt|unit|lot)$")||!s.matches("^\\d.*"))flags="unsupported";
 return new String[]{(s+" "+town).trim(),(g+" "+town).trim(),flags};
}
String cleanPark(String a){String s=a.toLowerCase(Locale.US).trim().replaceAll("\\bma(?:ssachusetts)?\\b(?:\\s+\\d{5})?\\s*$","").replaceAll("[,.;]"," ").replaceAll("\\s+"," ").trim();String[] x={"st","rd","hwy","e","dr","ct"};String[] y={"street","road","highway","east","drive","court"};for(int i=0;i<x.length;i++)s=s.replaceAll("\\b"+x[i]+"\\b",y[i]);return s;}
String[] numbers={"519","739","113"};String[] streets={"EAST RIVER STREET","DANIEL SHAYS HIGHWAY","NEW ATHOL ROAD"};String[] sites={"LEISURE WOODS","MILLER'S WOODS AND RIVER BEND","PIONEER PLACE CONDOMINIUMS"};String[] ptowns={"ORANGE","ATHOL","ORANGE"};String[] pnames={"leisure","daniel","pioneer"};
String parkUncached(String a){Matcher m=Pattern.compile("(.+) (orange|athol)").matcher(cleanPark(a));if(!m.matches())return "";String s=m.group(1),t=m.group(2);String u="([0-9]+[a-z]?)",q="(?:lot|unit|apt|apartment|#)\\s*";for(int i=0;i<3;i++){if(!t.equalsIgnoreCase(ptowns[i])&&!(i==1&&t.equals("orange")))continue;String b=numbers[i]+" "+streets[i].toLowerCase(Locale.US);List pats=new ArrayList();pats.add(b+"\\s*"+q+u);pats.add("#\\s*"+u+" "+b);pats.add(numbers[i]+"-"+u+" "+streets[i].toLowerCase(Locale.US));if(i==0){pats.add(u+" leisure woods");pats.add("leisure woods "+q+u);if(s.equals("106 patricia lane"))return "leisure:106";}if(i==2)pats.add(u+" pioneer place");if(i==1){if(t.equals("athol"))pats.add(u+" (?:ronny court|carol circle|earl drive|jeri drive|joanne drive|millers river drive|robert drive)");if(s.equals("156 lori circle"))return "daniel:156";}for(int j=0;j<pats.size();j++){Matcher p=Pattern.compile((String)pats.get(j)).matcher(s);if(p.matches())return pnames[i]+":"+p.group(1).toUpperCase(Locale.US);}}return "";}
Map parkMemo=new HashMap();
String park(String a){String hit=(String)parkMemo.get(a);if(hit!=null)return hit;String result=parkUncached(a);if(parkMemo.size()<20000)parkMemo.put(a,result);return result;}

OfficeKnownGoodIdentity(Map<?,?> map,List<?> ts){mapping=map;towns=ts;normMemoReady=true;}

/** Match only complete delivery identity or the established explicit park/lot identity.
 *  Collect all matching IDs; shared coordinates are never identity evidence.
 */
boolean hasUnambiguousTown(String input){
 String s=Normalizer.normalize(input,Normalizer.Form.NFKC).toLowerCase(Locale.US).trim();
 s=s.replaceAll("\\b(?:ma|massachusetts)\\s*(?:\\d{5}(?:-\\d{4})?)?\\s*$", "").replaceAll("^[ ,]+|[ ,]+$", "").replaceAll("\\s+\\d{5}(?:-\\d{4})?$", "").replaceAll("^[ ,]+|[ ,]+$", "");
 for(Object raw:towns){String t=(String)raw;if(s.endsWith(" "+t)||s.endsWith(","+t)){
  List m=(List)mapping.get(t);return m==null||m.size()==1;
 }}
 return false;
}
static final class MatcherForAddress {
 final OfficeKnownGoodIdentity n; final String key,park; final boolean valid;
 MatcherForAddress(OfficeKnownGoodIdentity n,String address){
  this.n=n;String[] normalized=n.norm(address);key=normalized[0];park=n.park(address);
  valid=!key.isEmpty()&&(!park.isEmpty()||n.hasUnambiguousTown(address));
 }
 boolean matches(String candidate){
  if(!valid)return false;
  return key.equals(n.norm(candidate)[0])||(!park.isEmpty()&&park.equals(n.park(candidate)));
 }
}
}
