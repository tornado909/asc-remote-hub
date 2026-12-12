package ru.ascdev.remotehub;
import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
public final class HubService extends Service {
 static final ConcurrentHashMap<String,String> states=new ConcurrentHashMap<>();
 static final Object JOB_LOCK=new Object();
 static volatile String status="Подключение…";
 volatile boolean running;Config cfg;final Map<String,Thread> workers=new HashMap<>();
 final Handler handler=new Handler(Looper.getMainLooper());
 final Runnable updateTask=new Runnable(){public void run(){if(running&&cfg.enabled()){Updater.get(HubService.this).check(false);handler.postDelayed(this,6*60*60*1000L);}}};
 public IBinder onBind(Intent i){return null;}
 public void onCreate(){super.onCreate();cfg=new Config(this);getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("hub","Удалённое управление",NotificationManager.IMPORTANCE_LOW));}
 static String bindingStatus(Config.Binding b){return b.enabled?states.getOrDefault(b.key(),"Подключение…"):"Привязка отозвана".equals(states.get(b.key()))?"Привязка отозвана":"Отключено";}
 Notification notification(){PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,HubService.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE);return new Notification.Builder(this,"hub").setSmallIcon(getResources().getIdentifier("ic_hub","drawable",getPackageName())).setContentTitle("ASC Remote Hub").setContentText(status).setContentIntent(open).addAction(new Notification.Action.Builder(null,"Остановить все",stop).build()).setOngoing(true).build();}
 void refresh(){int online=0,total=0;for(Config.Binding b:cfg.bindings())if(b.enabled){total++;if("Подключено".equals(states.get(b.key())))online++;}status="Подключено: "+online+" / "+total;if(running)getSystemService(NotificationManager.class).notify(7,notification());}
 void state(Config.Binding b,String s){states.put(b.key(),s);handler.post(()->{if(running)refresh();});}
 public int onStartCommand(Intent i,int flags,int id){
  if(i!=null&&"STOP".equals(i.getAction())){cfg.enabled(false);stopSelf();return START_NOT_STICKY;}
  if(!cfg.enabled()){stopSelf();return START_NOT_STICKY;}
  startForeground(7,notification());boolean first=!running;running=true;
  for(Config.Binding b:cfg.bindings())if(b.enabled){Thread old=workers.get(b.key());if(old==null||!old.isAlive()){states.put(b.key(),"Подключение…");Thread t=new Thread(()->loop(b),"asc-hub");workers.put(b.key(),t);t.start();}}
  for(Map.Entry<String,Thread> e:workers.entrySet())if(!cfg.enabled(e.getKey()))e.getValue().interrupt();
  if(first){handler.removeCallbacks(updateTask);handler.post(updateTask);}refresh();return START_STICKY;
 }
 boolean active(Config.Binding b){return running&&cfg.enabled(b.key())&&!Thread.currentThread().isInterrupted();}
 void loop(Config.Binding b){
  int delay=1000;String server=b.server,id=b.id;
  try{String token=cfg.token(b);Tools tools=new Tools(this);while(active(b)){
   try{
    JSONObject hello=Api.post(server,"/agent/hello",Api.obj("machine_info",tools.info(),"version",Config.VERSION,"tools",Tools.names()),id,token);
    if(!hello.optBoolean("ok")||!id.equals(hello.optString("device_id")))throw new Exception("Invalid hello");
    state(b,"Подключено");delay=1000;
    while(active(b)){
     JSONObject r=Api.post(server,"/agent/next",new JSONObject(),id,token);if(!active(b))break;JSONObject j=r.optJSONObject("job");if(j==null)continue;
     long deadline=SystemClock.elapsedRealtime()+(long)(Math.max(0,j.optDouble("ttl_seconds",0)-2)*1000);JSONObject result;
     synchronized(JOB_LOCK){if(!active(b)||SystemClock.elapsedRealtime()>=deadline)result=Tools.error("ExpiredBeforeExecution");else result=tools.handle(j.getString("tool"),j.optJSONObject("arguments"));}
     for(int attempt=0;attempt<3&&active(b);attempt++){
      try{Api.post(server,"/agent/result",Api.obj("id",j.getString("id"),"result",result),id,token);break;}
      catch(Api.Http e){if(e.status==401)throw e;if(e.status<500)break;}catch(Exception e){}
      if(attempt<2)Thread.sleep(500);
     }
    }
   }catch(Api.Http e){if(e.status==401){cfg.enabled(b.key(),false);state(b,"Привязка отозвана");break;}state(b,"Нет связи");}
    catch(Exception e){if(active(b))state(b,"Нет связи");}
   if(active(b)){Thread.sleep(delay);delay=Math.min(delay*2,30000);}
  }}catch(Exception e){if(active(b))state(b,"Ошибка подключения");}
  finally{Thread self=Thread.currentThread();handler.postDelayed(()->{if(workers.get(b.key())==self)workers.remove(b.key());if(running){if(!cfg.enabled())stopSelf();else if(cfg.enabled(b.key()))onStartCommand(null,0,0);else refresh();}},1000);}
 }
 public void onDestroy(){handler.removeCallbacks(updateTask);running=false;for(Thread t:workers.values())t.interrupt();workers.clear();states.clear();status="Отключено";super.onDestroy();}
}
