package com.routeviewer.maplibre;
import java.util.*;
public class IdentityTest {
 static final OfficeKnownGoodIdentity n=new OfficeKnownGoodIdentity(Map.of("north orange",List.of("orange"),"ambiguous",List.of("orange","athol")),List.of("north orange","ambiguous","new salem","athol","orange"));
 static void check(boolean b,String msg){if(!b)throw new AssertionError(msg);}
 static void match(String a,String b,boolean expected){check(new OfficeKnownGoodIdentity.MatcherForAddress(n,a).matches(b)==expected,a+" / "+b);}
 static Set<Long> ids(String address,Map<Long,List<String>> rows){Set<Long> ids=new HashSet<>();OfficeKnownGoodIdentity.MatcherForAddress m=new OfficeKnownGoodIdentity.MatcherForAddress(n,address);rows.forEach((id,names)->{for(String name:names)if(m.matches(name))ids.add(id);});return ids;}
 public static void main(String[] args){
  match("90 Lockes Village Rd., Orange, MA 01364","90 Lockes Village Road Orange, MA",true);
  match("90 Lockes Village Rd., Orange, MA 01364","190 Lockes Village Road Orange, MA",false);
  match("23 Main St., North Orange, MA 01364","23 Main Street, Orange, MA",true);
  match("23 Main St., Orange, MA","23 Main Street, Athol, MA",false);
  match("519 East River St. #78, Orange, MA 01364","519 East River St lot 78., Orange, MA 01364",true);
  match("519 East River St., Orange, MA 01364","519 East River St lot 78., Orange, MA 01364",false);
  match("78 Leisure Woods, Orange, MA","519 East River St Lot 78, Orange, MA",true);
  match("78 Leisure Woods, Orange, MA","519 East River St Lot 79, Orange, MA",false);
  match("739 Daniel Shays Hwy Lot 156, Athol, MA","156 Lori Circle, Athol, MA",true);
  match("12 Pioneer Place, Orange, MA","113 New Athol Road Lot 12, Orange, MA",true);
  match("12 Pioneer Place, Orange, MA","13 Pioneer Place, Orange, MA",false);
  match("90 Main Street Apt 1, Orange, MA","90 Main Street Apt 2, Orange, MA",false);
  match("90 Main Street Apt 1, Orange, MA","90 Main Street, Orange, MA",false);
  match("90 Main Street #1","90 Main Street #1",false);
  match("90 Main Street, Ambiguous, MA","90 Main Street, Ambiguous, MA",false);
  Map<Long,List<String>> rows=new HashMap<>();rows.put(1L,List.of("90 Main Street, Orange, MA","90 Main St, Orange, MA"));rows.put(2L,List.of("91 Main Street, Orange, MA"));
  check(ids("90 Main Street, Orange, MA",rows).equals(Set.of(1L)),"Aliases deduplicate by ID");
  rows.put(3L,List.of("90 Main St, Orange, MA"));
  check(ids("90 Main Street, Orange, MA",rows).equals(Set.of(1L,3L)),"Conflicting identity remains ambiguous");
  System.out.println("PASS: 17 complete address, alias, lot, missing-town and ambiguity tests");
 }
}
