package com.routeviewer.maplibre;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
public class PicturesSortedReceiver extends BroadcastReceiver {
 private void report(Context c,String message){android.util.Log.i("OfficeTickets",message);android.widget.Toast.makeText(c,message,android.widget.Toast.LENGTH_LONG).show();}
 @Override public void onReceive(Context context,Intent intent){
  if(!"com.routebuilder.office.PICTURES_SORTED".equals(intent.getAction()))return;
  String name=intent.getStringExtra("list_name"),order=intent.getStringExtra("new_order");
  if(name==null||order==null||name.trim().isEmpty()||order.isEmpty()){report(context,"Ticket confirmation missing extras: "+name+" / "+order);return;}
  name=name.trim();
  String activityClass=MainActivity.class.getName();
  String prefix=context.getPackageName()+".";
  String preferenceName=activityClass.startsWith(prefix)?activityClass.substring(prefix.length()):activityClass;
  SharedPreferences p=context.getSharedPreferences(preferenceName,Context.MODE_PRIVATE);
  if(!p.getBoolean("ticket_exported_"+name,false)){report(context,"No pending ticket export for "+name+" (store: "+preferenceName+")");return;}
  String pending=p.getString("ticket_pending_"+name,"");
  if(!order.equals(pending)){report(context,"Ticket order mismatch: expected "+pending+" received "+order);return;}
  String[] parts=order.split(",",-1);boolean[] seen=new boolean[parts.length];
  try{for(String part:parts){int n=Integer.parseInt(part);if(n<1||n>parts.length||seen[n-1]||!part.equals(Integer.toString(n))){report(context,"Invalid ticket order: "+order);return;}seen[n-1]=true;}}catch(NumberFormatException e){report(context,"Invalid ticket order: "+order);return;}
  if(p.edit().putString("ticket_order_"+name,order).putString("ticket_addresses_"+name,p.getString("ticket_pending_addresses_"+name,"")).remove("ticket_pending_addresses_"+name).remove("ticket_pending_"+name).putBoolean("ticket_exported_"+name,false).commit())
   report(context,"Ticket order confirmed: "+name);else report(context,"Ticket order save failed");
 }
}
