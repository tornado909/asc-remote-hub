package ru.ascdev.remotehub;

import android.app.Activity;
import android.content.Intent;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import android.graphics.ImageFormat;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class QrScanActivity extends Activity implements SurfaceHolder.Callback {
 private SurfaceView preview;
 private TextView hint;
 private Camera camera;
 private boolean active,done;
 private int generation;
 private final Handler main=new Handler(Looper.getMainLooper());
 private final ExecutorService worker=Executors.newSingleThreadExecutor();
 @Override public void onCreate(Bundle state){
  super.onCreate(state);
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_SECURE);
  LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);layout.setBackgroundColor(0xff10151c);
  layout.setOnApplyWindowInsetsListener((v,in)->{android.graphics.Insets z=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(z.left,z.top,z.right,z.bottom);return in;});
  hint=new TextView(this);hint.setText("Наведите камеру на QR-код Remote Hub");hint.setTextSize(18);hint.setTextColor(0xffedf3fa);hint.setGravity(Gravity.CENTER);hint.setPadding(20,28,20,28);layout.addView(hint,new LinearLayout.LayoutParams(-1,-2));
  preview=new SurfaceView(this);preview.getHolder().addCallback(this);layout.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
  Button close=new Button(this);close.setAllCaps(false);close.setText("Отмена");close.setOnClickListener(v->finish());layout.addView(close,new LinearLayout.LayoutParams(-1,-2));
  setContentView(layout);
 }
 @Override protected void onResume(){super.onResume();active=true;open();}
 @Override protected void onPause(){active=false;release();super.onPause();}
 @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
 @Override public void surfaceCreated(SurfaceHolder h){open();}
 @Override public void surfaceChanged(SurfaceHolder h,int format,int w,int height){}
 @Override public void surfaceDestroyed(SurfaceHolder h){release();}
 private void release(){generation++;if(camera!=null){try{camera.setOneShotPreviewCallback(null);camera.stopPreview();}catch(Exception ignored){}try{camera.release();}catch(Exception ignored){}camera=null;}}
 private void open(){
  if(!active||done||camera!=null||preview==null||!preview.getHolder().getSurface().isValid())return;
  try{
   int id=-1;Camera.CameraInfo info=new Camera.CameraInfo();
   for(int i=0;i<Camera.getNumberOfCameras();i++){Camera.getCameraInfo(i,info);if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){id=i;break;}}
   if(id<0)throw new IllegalStateException("Нет задней камеры");
   camera=Camera.open(id);Camera.getCameraInfo(id,info);
   Camera.Parameters p=camera.getParameters();p.setPreviewFormat(ImageFormat.NV21);
   Camera.Size best=p.getPreviewSize();long score=Long.MAX_VALUE;
   for(Camera.Size s:p.getSupportedPreviewSizes()){long cost=Math.abs((long)s.width*s.height-1280L*720L);if(cost<score){best=s;score=cost;}}
   p.setPreviewSize(best.width,best.height);
   if(p.getSupportedFocusModes()!=null&&p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
   camera.setParameters(p);
   int degrees=getWindowManager().getDefaultDisplay().getRotation()*90;
   camera.setDisplayOrientation((info.orientation-degrees+360)%360);camera.setPreviewDisplay(preview.getHolder());camera.startPreview();
   arm();
  }catch(Exception e){release();hint.setText("Не удалось открыть камеру. Вернитесь и введите код вручную.");}
 }
 private void arm(){if(active&&!done&&camera!=null){try{camera.setOneShotPreviewCallback(this::frame);}catch(Exception ignored){}}}
 private void frame(byte[] bytes,Camera c){
  if(!active||done||c!=camera||bytes==null)return;
  Camera.Size size=c.getParameters().getPreviewSize();int w=size.width,h=size.height,epoch=generation;
  worker.execute(()->{
   String raw=null;
   try{
    PlanarYUVLuminanceSource source=new PlanarYUVLuminanceSource(bytes,w,h,0,0,w,h,false);
    Result result=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)));
    raw=result.getText();
    QrPairing.parse(raw);
   }catch(Exception e){raw=null;}
   final String accepted=raw;
   main.post(()->{
    if(!active||done||epoch!=generation)return;
    if(accepted!=null){done=true;release();setResult(RESULT_OK,new Intent().putExtra("payload",accepted));finish();}
    else main.postDelayed(()->{if(epoch==generation)arm();},160);
   });
  });
 }
}
