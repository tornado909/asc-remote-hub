package ru.ascdev.remotehub;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

final class Updater {
 static final String PACKAGE="ru.ascdev.remotehub", APK="/downloads/asc-remote-hub-android.apk", META="/downloads/asc-remote-hub-android.json";
 static final int MAX=64*1024*1024, NOTIFY=8;
 static final long INTERVAL=6*60*60*1000L;
 static Updater instance;
 static synchronized Updater get(Context c){if(instance==null)instance=new Updater(c.getApplicationContext());return instance;}
 final Context c;final ExecutorService worker=Executors.newSingleThreadExecutor();final Handler main=new Handler(Looper.getMainLooper());
 final File dir,file;volatile boolean working;volatile String status="Версия "+Config.VERSION;volatile Release release;volatile long last;volatile int epoch;
 private Updater(Context c){this.c=c;dir=new File(c.getFilesDir(),"update");file=new File(dir,"agent.apk");}
 static class Release{
  final String server,id,name,hash;final long code,size;
  Release(String server,String id,JSONObject j)throws Exception{
   this.server=server;this.id=id;name=j.getString("version");code=j.getLong("version_code");size=j.getLong("size");hash=j.getString("sha256");
   if(!PACKAGE.equals(j.getString("package"))||!name.matches("[0-9]+(\\.[0-9]+){1,3}")||code<1||size<1||size>MAX||!hash.matches("[0-9a-f]{64}"))throw new IOException("Invalid update metadata");
  }
 }
 String status(){return status;}boolean working(){return working;}
 boolean current(Release r){Config cfg=new Config(c);return cfg.paired()&&cfg.id().equals(r.id)&&cfg.server().equals(r.server);}
 boolean ready(){Release r=release;return r!=null&&current(r)&&file.isFile()&&!working;}
 synchronized void reset(){epoch++;release=null;last=0;status="Версия "+Config.VERSION;cancelNotification();}
 synchronized void check(boolean force){
  Config cfg=new Config(c);if(!cfg.paired()||working)return;
  long now=SystemClock.elapsedRealtime();if(!force&&last>0&&now-last<INTERVAL)return;
  String server=cfg.server(),id=cfg.id();int task=epoch;last=now;working=true;status="Проверка обновлений…";
  worker.execute(()->{
   File tmp=new File(dir,"agent.part.apk");
   try{
    Release r=new Release(server,id,new JSONObject(new String(fetch(server,META,16384),StandardCharsets.UTF_8)));
    long installed=c.getPackageManager().getPackageInfo(PACKAGE,0).getLongVersionCode();
    if(task!=epoch||!current(r))return;
    if(r.code<=installed){release=null;status="Версия "+Config.VERSION;file.delete();cancelNotification();return;}
    status="Загрузка версии "+r.name+"…";
    if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Storage unavailable");
    if(!file.isFile()||!valid(file,r)){
     tmp.delete();download(r,tmp);
     if(!valid(tmp,r))throw new SecurityException("APK verification failed");
     if(task!=epoch||!current(r))return;
     if(!tmp.renameTo(file))throw new IOException("Cannot prepare update");
    }
    if(task!=epoch||!current(r))return;
    release=r;status="Доступна версия "+r.name;notifyReady(r);
   }catch(Exception e){if(task==epoch){release=null;status="Ошибка проверки обновлений";cancelNotification();}}
   finally{tmp.delete();working=false;}
  });
 }
 static HttpURLConnection connection(String server,String path)throws Exception{
  HttpURLConnection conn=(HttpURLConnection)new URL(HubAddress.normalize(server)+path).openConnection();
  conn.setInstanceFollowRedirects(false);conn.setConnectTimeout(10000);conn.setReadTimeout(20000);conn.setRequestProperty("Accept-Encoding","identity");return conn;
 }
 static byte[] fetch(String server,String path,int max)throws Exception{
  HttpURLConnection conn=connection(server,path);
  try{if(conn.getResponseCode()!=200)throw new IOException("Update endpoint unavailable");
   try(InputStream in=conn.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("Response too large");out.write(b,0,n);}return out.toByteArray();}
  }finally{conn.disconnect();}
 }
 void download(Release r,File out)throws Exception{
  HttpURLConnection conn=connection(r.server,APK);
  try{if(conn.getResponseCode()!=200)throw new IOException("Download failed");long total=0;long end=SystemClock.elapsedRealtime()+180000;
   try(InputStream in=conn.getInputStream();FileOutputStream f=new FileOutputStream(out)){byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1){total+=n;if(total>r.size||SystemClock.elapsedRealtime()>end||!current(r))throw new IOException("Download interrupted");f.write(b,0,n);}f.getFD().sync();}
   if(total!=r.size)throw new IOException("Wrong APK size");
  }finally{conn.disconnect();}
 }
 static String sha(File f)throws Exception{MessageDigest md=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1)md.update(b,0,n);}StringBuilder s=new StringBuilder();for(byte b:md.digest())s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
 boolean valid(File f,Release r)throws Exception{
  if(f.length()!=r.size||!sha(f).equals(r.hash))return false;
  PackageManager pm=c.getPackageManager();PackageInfo incoming=pm.getPackageArchiveInfo(f.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
  PackageInfo installed=pm.getPackageInfo(PACKAGE,PackageManager.GET_SIGNING_CERTIFICATES);
  if(incoming==null||!PACKAGE.equals(incoming.packageName)||incoming.getLongVersionCode()!=r.code||r.code<=installed.getLongVersionCode()||!r.name.equals(incoming.versionName)||incoming.signingInfo==null||installed.signingInfo==null)return false;
  Set<Signature> oldSigners=new HashSet<>(Arrays.asList(installed.signingInfo.getApkContentsSigners()));
  Set<Signature> newSigners=new HashSet<>(Arrays.asList(incoming.signingInfo.getApkContentsSigners()));
  return !oldSigners.isEmpty()&&oldSigners.equals(newSigners);
 }
 void notifyReady(Release r){
  if(!current(r))return;
  NotificationManager nm=c.getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel("updates","Обновления",NotificationManager.IMPORTANCE_DEFAULT));
  PendingIntent open=PendingIntent.getActivity(c,8,new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
  Notification n=new Notification.Builder(c,"updates").setSmallIcon(c.getResources().getIdentifier("ic_hub","drawable",PACKAGE)).setContentTitle("Доступно обновление ASC Remote Hub").setContentText("Версия "+r.name+" загружена. Откройте приложение для установки.").setContentIntent(open).setAutoCancel(true).build();
  nm.notify(NOTIFY,n);
 }
 void cancelNotification(){c.getSystemService(NotificationManager.class).cancel(NOTIFY);}
 synchronized void install(Activity activity){
  Release r=release;if(!ready()||r==null)return;
  if(!c.getPackageManager().canRequestPackageInstalls()){
   new AlertDialog.Builder(activity).setTitle("Разрешение на обновление").setMessage("Разрешите установку приложений из этого источника, затем вернитесь и нажмите «Установить обновление».").setNegativeButton("Отмена",null).setPositiveButton("Настройки",(a,b)->activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+PACKAGE)))).show();return;
  }
  working=true;worker.execute(()->{
   try{
    if(!current(r)||!valid(file,r))throw new SecurityException("Invalid APK");
    main.post(()->{working=false;if(!current(r)||activity.isFinishing()||activity.isDestroyed())return;try{
     Intent intent=new Intent(Intent.ACTION_VIEW).setDataAndType(UpdateProvider.URI,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
     intent.setClipData(ClipData.newRawUri("APK",UpdateProvider.URI));activity.startActivity(intent);
    }catch(Exception e){Toast.makeText(activity,"Не удалось открыть установщик",Toast.LENGTH_LONG).show();}});
   }catch(Exception e){working=false;release=null;last=0;status="Проверка APK не пройдена";cancelNotification();}
  });
 }
}
