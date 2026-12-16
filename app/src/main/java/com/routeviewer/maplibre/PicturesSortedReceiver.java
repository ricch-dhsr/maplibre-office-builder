package com.routeviewer.maplibre;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
public class PicturesSortedReceiver extends BroadcastReceiver {
 @Override public void onReceive(Context context,Intent intent){
  if(!"com.routebuilder.office.PICTURES_SORTED".equals(intent.getAction()))return;
  String name=intent.getStringExtra("list_name"),order=intent.getStringExtra("new_order");
  if(name==null||order==null||name.trim().isEmpty()||order.isEmpty())return;
  name=name.trim();
  SharedPreferences p=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE);
  if(!p.getBoolean("ticket_exported_"+name,false)||!order.equals(p.getString("ticket_pending_"+name,"")))return;
  String[] parts=order.split(",",-1);boolean[] seen=new boolean[parts.length];
  try{for(String part:parts){int n=Integer.parseInt(part);if(n<1||n>parts.length||seen[n-1]||!part.equals(Integer.toString(n)))return;seen[n-1]=true;}}catch(NumberFormatException e){return;}
  if(p.edit().putString("ticket_order_"+name,order).remove("ticket_pending_"+name).putBoolean("ticket_exported_"+name,false).commit())
   android.util.Log.i("OfficeTickets","Confirmed picture order for "+name);
 }
}
