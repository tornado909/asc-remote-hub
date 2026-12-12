package ru.ascdev.remotehub;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int BG=0xff10151c, CARD=0xff1b2430, TEXT=0xffedf3fa, MUTED=0xffa8b6c6, BLUE=0xff8dc8ff, GREEN=0xff75d9ad, AMBER=0xffffc47e;
    private Config cfg;
    private LinearLayout root, body, checks;
    private TextView state, summary;
    private final java.util.Map<String,TextView> hubStates=new java.util.HashMap<>();
    private final java.util.Map<String,Button> hubButtons=new java.util.HashMap<>();
    private boolean adding;
    private Button primary, secondary, updateButton;
    private TextView updateStatus;
    private EditText code, name, server;
    private String serverDraft="";
    private boolean busy, accessPage;
    private static final int CAMERA_PERMISSION=70, QR_SCAN=71;
    private int step;
    private final Handler h=new Handler(Looper.getMainLooper());
    private final Runnable ticker=new Runnable(){public void run(){update();h.postDelayed(this,1000);}};
    private int dp(float v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
    private GradientDrawable shape(int color,int radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(1);return l;}
    private TextView text(String value,int size,int color,boolean bold){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return t;}
    private void gap(LinearLayout l,int n){View v=new View(this);l.addView(v,new LinearLayout.LayoutParams(1,dp(n)));}
    private void line(LinearLayout l,String s,int size,int c,boolean b){l.addView(text(s,size,c,b));}
    private LinearLayout card(LinearLayout l){LinearLayout v=column();v.setPadding(dp(18),dp(18),dp(18),dp(18));v.setBackground(shape(CARD,20));l.addView(v,new LinearLayout.LayoutParams(-1,-2));return v;}
    private Button button(LinearLayout l,String label,boolean accent,Runnable action){Button b=new Button(this);b.setAllCaps(false);b.setText(label);b.setTextSize(15);b.setTextColor(accent?BG:TEXT);b.setBackgroundTintList(null);b.setBackground(shape(accent?BLUE:0xff2a3645,14));b.setMinHeight(dp(52));b.setPadding(dp(12),dp(10),dp(12),dp(10));l.addView(b,new LinearLayout.LayoutParams(-1,-2));b.setOnClickListener(v->action.run());return b;}
    private void section(String title,String sub){line(body,title,30,TEXT,true);if(!sub.isEmpty()){gap(body,8);line(body,sub,16,MUTED,false);}gap(body,24);}
    private String deviceName(){return Build.MANUFACTURER.equalsIgnoreCase("google")?"Google "+Build.MODEL:Build.MANUFACTURER+" "+Build.MODEL;}
    private boolean ui(){return UiService.instance!=null;}
    private boolean files(){return Environment.isExternalStorageManager();}
    private boolean battery(){return getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());}
    private boolean notifications(){return getSystemService(NotificationManager.class).areNotificationsEnabled()&&(Build.VERSION.SDK_INT<33||checkSelfPermission("android.permission.POST_NOTIFICATIONS")==0);}
    private boolean ready(){return ui()&&files()&&battery()&&notifications();}
    private void settings(String action,boolean pkg){try{startActivity(new Intent(action,pkg?Uri.parse("package:"+getPackageName()):null));}catch(Exception e){startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}}
    private void notifyPermission(){if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0){requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},1);}else{startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()));}}
    @Override public void onCreate(Bundle saved){super.onCreate(saved);cfg=new Config(this);step=saved==null?0:saved.getInt("step");accessPage=saved!=null&&saved.getBoolean("access");adding=saved!=null&&saved.getBoolean("adding");serverDraft=saved==null?"":saved.getString("serverDraft","");getWindow().setDecorFitsSystemWindows(false);getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);getWindow().getDecorView().setSystemUiVisibility(0);render();if(cfg.paired()&&cfg.enabled())startHub();}
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putInt("step",step);out.putBoolean("access",accessPage);out.putBoolean("adding",adding);out.putString("serverDraft",server==null?serverDraft:server.getText().toString());}
    private void render(){
        hubStates.clear();hubButtons.clear();state=null;summary=null;primary=null;secondary=null;updateButton=null;updateStatus=null;checks=null;code=null;name=null;server=null;
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);sc.setBackgroundColor(BG);
        root=column();root.setPadding(dp(24),dp(20),dp(24),dp(24));sc.addView(root);
        sc.setOnApplyWindowInsetsListener((v,in)->{android.graphics.Insets z=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());android.graphics.Insets ime=in.getInsets(WindowInsets.Type.ime());root.setPadding(dp(24)+z.left,dp(20)+z.top,dp(24)+z.right,dp(24)+Math.max(z.bottom,ime.bottom));return in;});
        setContentView(sc);sc.requestApplyInsets();
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);root.addView(top);
        ImageView mark=new ImageView(this);mark.setImageResource(getResources().getIdentifier("ic_hub","drawable",getPackageName()));mark.setScaleType(ImageView.ScaleType.FIT_CENTER);mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);top.addView(mark,new LinearLayout.LayoutParams(dp(42),dp(42)));
        TextView brand=text("ASC Remote Hub",19,TEXT,true);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(0,-2,1);bp.leftMargin=dp(12);top.addView(brand,bp);
        if(cfg.paired()&&!accessPage&&!adding){TextView more=text("⋮",28,MUTED,true);more.setGravity(Gravity.CENTER);more.setContentDescription("Дополнительно");top.addView(more,new LinearLayout.LayoutParams(dp(44),dp(48)));more.setOnClickListener(v->menu(more));}
        gap(root,32);body=column();root.addView(body);
        if(cfg.paired()&&!accessPage&&!adding){dashboard();}
        else if(accessPage||step==1){permissions();}
        else if(step==2){if(!ready()){step=1;permissions();}else pairing();}
        else welcome();
        update();
    }
    private void welcome(){section("Подключение","");button(body,"Начать настройку",true,()->{step=1;render();});}
    private void permissions(){line(body,accessPage?"":"ШАГ 2 ИЗ 3",12,BLUE,true);gap(body,12);section("Разрешения","");checks=column();body.addView(checks);renderChecks();gap(body,18);primary=button(body,accessPage?"Готово":"Продолжить",true,()->{if(accessPage){accessPage=false;render();}else if(ready()){step=2;render();}});gap(body,10);button(body,"Назад",false,()->{if(accessPage)accessPage=false;else if(adding){adding=false;step=0;}else step=0;render();});}
    private void permissionRow(String title,String description,boolean done,Runnable action){LinearLayout c=card(checks);line(c,(done?"✓  ":"○  ")+title,17,done?GREEN:TEXT,true);if(!done){if(!description.isEmpty()){gap(c,5);line(c,description,14,MUTED,false);}gap(c,12);button(c,"Настроить",false,action);}gap(checks,10);}
    private int mask=-1;
    private void renderChecks(){if(checks==null)return;mask=(ui()?1:0)|(files()?2:0)|(battery()?4:0)|(notifications()?8:0);checks.removeAllViews();permissionRow("Управление приложениями","Специальные возможности",ui(),()->settings(Settings.ACTION_ACCESSIBILITY_SETTINGS,false));permissionRow("Общие файлы","",files(),()->settings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,true));permissionRow("Фоновая работа","Батарея: без ограничений",battery(),()->settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,true));permissionRow("Уведомления","",notifications(),this::notifyPermission);}
    private EditText field(String hint,String value,int type){EditText e=new EditText(this);e.setSingleLine(true);e.setTextSize(17);e.setTextColor(TEXT);e.setHintTextColor(MUTED);e.setHint(hint);e.setInputType(type);e.setText(value);e.setPadding(dp(16),dp(12),dp(16),dp(12));e.setBackground(shape(CARD,14));body.addView(e,new LinearLayout.LayoutParams(-1,dp(60)));return e;}
    private void pairing(){line(body,"ШАГ 3 ИЗ 3",12,BLUE,true);gap(body,12);section(adding?"Добавить хаб":"Подключение","");button(body,"Сканировать QR-код",true,this::scanQr);gap(body,20);line(body,"Вручную",12,MUTED,true);gap(body,12);server=field("https://hub.example.org",serverDraft,17);gap(body,6);line(body,"Адрес вашего сервера",14,MUTED,false);gap(body,14);name=field("Имя устройства",deviceName(),1);gap(body,12);code=field("Код привязки","",129);gap(body,20);primary=button(body,"Подключить устройство",false,()->{if(!ready()){step=1;render();return;}String addr=selectedServer();if(addr==null)return;new AlertDialog.Builder(this).setTitle("Подключить устройство?").setMessage(addr+"\n\nАгенты вашей учётной записи получат доступ к приложениям и разрешённым файлам. Вы можете отключить управление в любой момент.").setNegativeButton("Отмена",null).setPositiveButton("Подключить",(a,b)->enroll()).show();});gap(body,10);button(body,"Получить код",false,()->{String addr=selectedServer();if(addr!=null)startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(addr)));});gap(body,10);button(body,"Назад",false,()->{if(!busy){serverDraft=server.getText().toString();if(adding){adding=false;serverDraft="";}else step=1;render();}});}
    private void dashboard(){
        section(deviceName(),"");
        line(body,"Хабы",20,TEXT,true);gap(body,10);
        for(Config.Binding b:cfg.bindings()){
            LinearLayout c=card(body);line(c,b.server,16,TEXT,true);gap(c,5);
            TextView hs=text(HubService.bindingStatus(b),14,MUTED,false);c.addView(hs);hubStates.put(b.key(),hs);
            gap(c,12);
            hubButtons.put(b.key(),button(c,b.enabled?"Отключить":"Подключить",false,()->{Config.Binding current=cfg.find(b.key());if(current!=null){cfg.enabled(current.key(),!current.enabled);syncHub();render();}}));
            gap(c,6);button(c,"Отвязать",false,()->new AlertDialog.Builder(this).setTitle("Отвязать хаб?").setMessage(b.server).setNegativeButton("Отмена",null).setPositiveButton("Отвязать",(x,y)->unpair(b)).show());
            gap(body,10);
        }
        button(body,"Добавить хаб",true,()->{if(busy)return;adding=true;step=2;serverDraft="";render();});
        gap(body,10);secondary=button(body,"Разрешения",false,()->{accessPage=true;render();});
        gap(body,18);LinearLayout uc=card(body);line(uc,"Обновления",17,TEXT,true);gap(uc,6);
        updateStatus=text("",14,MUTED,false);uc.addView(updateStatus);gap(uc,4);line(uc,cfg.server(),12,MUTED,false);gap(uc,10);
        updateButton=button(uc,"Проверить обновления",false,()->{Updater u=Updater.get(this);if(u.ready())u.install(this);else u.check(true);update();});
    }
    private void menu(View anchor){PopupMenu p=new PopupMenu(this,anchor);p.getMenu().add("Сведения");p.setOnMenuItemClickListener(i->{LinearLayout info=column();info.setPadding(dp(24),dp(12),dp(24),0);line(info,"Версия "+Config.VERSION,16,TEXT,false);gap(info,12);TextView link=text("github.com/tornado909/asc-remote-hub",14,BLUE,false);link.setPaintFlags(link.getPaintFlags()|android.graphics.Paint.UNDERLINE_TEXT_FLAG);link.setOnClickListener(v->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/tornado909/asc-remote-hub")));}catch(ActivityNotFoundException e){Toast.makeText(this,"Браузер недоступен",Toast.LENGTH_SHORT).show();}});info.addView(link);new AlertDialog.Builder(this).setTitle("ASC Remote Hub").setView(info).setPositiveButton("Закрыть",null).show();return true;});p.show();}
    private void syncHub(){if(cfg.enabled())startHub();else stopService(new Intent(this,HubService.class));}
    private void update(){
        if(cfg==null)return;
        if(checks!=null){int now=(ui()?1:0)|(files()?2:0)|(battery()?4:0)|(notifications()?8:0);if(mask!=now)renderChecks();if(primary!=null)primary.setEnabled(accessPage||ready());}
        for(Config.Binding b:cfg.bindings()){TextView v=hubStates.get(b.key());if(v!=null){String s=HubService.bindingStatus(b);v.setText(s);v.setTextColor("Подключено".equals(s)?GREEN:MUTED);Button btn=hubButtons.get(b.key());if(btn!=null){btn.setText(b.enabled?"Отключить":"Подключить");btn.setEnabled(!busy);}}}
        if(updateButton!=null){Updater u=Updater.get(this);updateStatus.setText(u.status());updateButton.setText(u.ready()?"Установить обновление":u.working()?"Загрузка…":"Проверить обновления");updateButton.setEnabled(!busy&&!u.working());}
        if(code!=null&&primary!=null){primary.setEnabled(!busy&&ready());primary.setText(busy?"Подключение…":"Подключить устройство");}
    }
    private void startHub(){try{startForegroundService(new Intent(this,HubService.class));}catch(Exception e){Toast.makeText(this,"Не удалось запустить подключение",Toast.LENGTH_LONG).show();}}
    @Override protected void onResume(){super.onResume();if(cfg!=null&&cfg.paired())Updater.get(this).check(false);h.removeCallbacks(ticker);h.post(ticker);}
    @Override protected void onPause(){h.removeCallbacks(ticker);super.onPause();}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==CAMERA_PERMISSION){if(g.length>0&&g[0]==0)scanQr();else Toast.makeText(this,"Камера недоступна. Используйте код вручную.",Toast.LENGTH_LONG).show();}update();}
    private void scanQr(){
        if(busy||step!=2||!ready()||(cfg.paired()&&!adding))return;
        if(checkSelfPermission(android.Manifest.permission.CAMERA)!=0){requestPermissions(new String[]{android.Manifest.permission.CAMERA},CAMERA_PERMISSION);return;}
        startActivityForResult(new Intent(this,QrScanActivity.class),QR_SCAN);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=QR_SCAN||result!=RESULT_OK||data==null||busy||(cfg.paired()&&!adding))return;
        try{
            QrPairing parsed=QrPairing.parse(data.getStringExtra("payload"));
            if(step!=2||server==null||!ready())throw new IllegalStateException("Настройте разрешения и повторите сканирование");
            server.setText(parsed.server);code.setText(parsed.code);
            new AlertDialog.Builder(this).setTitle("Подключить устройство?").setMessage(parsed.server+"\n\nРазрешить управление устройством из учётной записи на этом сервере?").setNegativeButton("Отмена",(a,b)->code.setText("")).setOnCancelListener(a->code.setText("")).setPositiveButton("Подключить",(a,b)->enroll()).show();
        }catch(Exception e){Toast.makeText(this,"Некорректный QR-код Remote Hub",Toast.LENGTH_LONG).show();}
    }
    private String selectedServer(){try{return HubAddress.normalize(server.getText().toString());}catch(IllegalArgumentException e){server.setError(e.getMessage());return null;}}
    private void enroll(){if(busy||!ready()||(cfg.paired()&&!adding))return;String addr=selectedServer();if(addr==null)return;if(cfg.containsServer(addr)){server.setError("Хаб уже добавлен");return;}if(cfg.bindings().size()>=16){server.setError("Лимит: 16 хабов");return;}String c=code.getText().toString().trim(),n=name.getText().toString().trim();if(c.isEmpty()||n.isEmpty()){Toast.makeText(this,"Укажите код и имя",Toast.LENGTH_SHORT).show();return;}busy=true;server.setEnabled(false);update();new Thread(()->{try{JSONObject r=Api.post(addr,"/agent/enroll",Api.obj("pairing_code",c,"name",n,"platform",Tools.platform(),"tools",Tools.names()),null,null);cfg.save(addr,r.getString("device_id"),r.getString("device_token"));runOnUiThread(()->{busy=false;accessPage=false;adding=false;serverDraft="";startHub();render();});}catch(Exception e){runOnUiThread(()->{busy=false;if(server!=null)server.setEnabled(true);update();Toast.makeText(this,"Не удалось подключить. Проверьте код и связь.",Toast.LENGTH_LONG).show();});}}).start();}
    private void unpair(Config.Binding binding){
        if(busy)return;busy=true;cfg.enabled(binding.key(),false);syncHub();render();
        new Thread(()->{
            try{Api.post(binding.server,"/agent/unpair",Api.obj("confirm_device_id",binding.id),binding.id,cfg.token(binding));cfg.remove(binding.key());}
            catch(Api.Http e){if(e.status==401)cfg.remove(binding.key());else runOnUiThread(()->Toast.makeText(this,"Отзыв не подтверждён",1).show());}
            catch(Exception e){runOnUiThread(()->Toast.makeText(this,"Хаб недоступен. Привязка отключена.",1).show());}
            finally{runOnUiThread(()->{Updater.get(this).reset();busy=false;adding=false;step=0;accessPage=false;serverDraft="";syncHub();render();});}
        }).start();
    }
}
