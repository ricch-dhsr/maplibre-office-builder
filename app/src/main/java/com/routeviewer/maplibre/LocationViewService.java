package com.routeviewer.maplibre;
import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

public class LocationViewService extends AccessibilityService {
 private static final String MAPS="com.google.android.apps.maps";
 private static LocationViewService instance;
 private final Handler handler=new Handler(Looper.getMainLooper());
 private long deadline;
 private final Runnable poll=new Runnable(){public void run(){
   if(SystemClock.elapsedRealtime()>=deadline)return;
   AccessibilityNodeInfo root=getRootInActiveWindow();
   if(root!=null && MAPS.contentEquals(root.getPackageName())){
     for(AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByViewId(MAPS+":id/street_view_thumbnail")){
       if(!node.isVisibleToUser())continue;
       AccessibilityNodeInfo target=node;
       for(int i=0;i<=4 && target!=null;i++,target=target.getParent()){
         if(target.isClickable()&&target.isEnabled()&&target.isVisibleToUser()){
           if(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))return;
           break;
         }
       }
     }
   }
   handler.postDelayed(this,200);
 }};
 @Override protected void onServiceConnected(){instance=this;}
 @Override public void onAccessibilityEvent(AccessibilityEvent e){}
 @Override public void onInterrupt(){handler.removeCallbacks(poll);}
 @Override public void onDestroy(){handler.removeCallbacks(poll);if(instance==this)instance=null;super.onDestroy();}
 public static void open(Activity activity,double lat,double lon){
   if(!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(lat)>90||Math.abs(lon)>180)throw new IllegalArgumentException("Invalid location");
   if(instance==null){
     new android.app.AlertDialog.Builder(activity).setTitle("Location View").setMessage("Enable this app's Location View accessibility service for automatic Street View. You can still open the property map without it.").setPositiveButton("Settings",(d,w)->activity.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))).setNeutralButton("Open map",(d,w)->launch(activity,lat,lon)).setNegativeButton("Cancel",null).show();
   }else launch(activity,lat,lon);
 }
 private static void launch(Activity activity,double lat,double lon){
   LocationViewService s=instance;
   if(s!=null)s.handler.removeCallbacks(s.poll);
   activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q="+lat+","+lon)).setPackage(MAPS));
   if(s!=null){s.deadline=SystemClock.elapsedRealtime()+5000;s.handler.postDelayed(s.poll,700);}
 }
}
