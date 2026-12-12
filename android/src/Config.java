package ru.ascdev.remotehub;
import android.content.*;
import android.security.keystore.*;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.util.*;
import org.json.*;
final class Config {
 static final String VERSION="0.6.2";
 static final Object LOCK=new Object();
 final SharedPreferences p;
 static final class Binding {
  final String server,id,iv,cipher;final boolean enabled;
  Binding(JSONObject j)throws JSONException{server=j.getString("server");id=j.getString("id");iv=j.getString("iv");cipher=j.getString("token");enabled=j.getBoolean("enabled");}
  JSONObject json(boolean on)throws JSONException{return new JSONObject().put("server",server).put("id",id).put("iv",iv).put("token",cipher).put("enabled",on);}
  String key(){return server+"|"+id;}
 }
 Config(Context c){
  p=c.getSharedPreferences("hub",0);
  synchronized(LOCK){
   if(!p.contains("bindings")){
    JSONArray a=new JSONArray();
    try{if(!p.getString("id","").isEmpty()&&p.contains("server"))a.put(new JSONObject().put("server",p.getString("server","")).put("id",p.getString("id","")).put("iv",p.getString("iv","")).put("token",p.getString("token","")).put("enabled",p.getBoolean("enabled",false)));}catch(JSONException e){throw new IllegalStateException(e);}
    if(!p.edit().putString("bindings",a.toString()).remove("id").remove("server").remove("iv").remove("token").remove("enabled").commit())throw new IllegalStateException("Cannot migrate bindings");
   }
  }
 }
 List<Binding> bindings(){synchronized(LOCK){try{JSONArray a=new JSONArray(p.getString("bindings","[]"));List<Binding> out=new ArrayList<>();for(int i=0;i<a.length();i++)out.add(new Binding(a.getJSONObject(i)));return out;}catch(JSONException e){throw new IllegalStateException(e);}}}
 Binding first(){List<Binding> a=bindings();return a.isEmpty()?null:a.get(0);}
 Binding find(String key){for(Binding b:bindings())if(b.key().equals(key))return b;return null;}
 boolean containsServer(String server){for(Binding b:bindings())if(b.server.equals(server))return true;return false;}
 String server(){Binding b=first();return b==null?"":b.server;}
 String id(){Binding b=first();return b==null?"":b.id;}
 boolean paired(){return first()!=null;}
 boolean enabled(){for(Binding b:bindings())if(b.enabled)return true;return false;}
 boolean enabled(String key){Binding b=find(key);return b!=null&&b.enabled;}
 void write(JSONArray a){if(!p.edit().putString("bindings",a.toString()).commit())throw new IllegalStateException("Cannot save bindings");}
 void enabled(boolean on){change(null,on,false);}
 void enabled(String key,boolean on){change(key,on,false);}
 void remove(String key){change(key,false,true);}
 private void change(String key,boolean on,boolean remove){synchronized(LOCK){try{JSONArray a=new JSONArray();for(Binding b:bindings()){boolean match=key==null||b.key().equals(key);if(match&&remove)continue;a.put(b.json(match?on:b.enabled));}write(a);}catch(JSONException e){throw new IllegalStateException(e);}}}
 private static javax.crypto.SecretKey key()throws Exception{synchronized(LOCK){KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);if(!ks.containsAlias("asc-hub-key")){KeyGenerator g=KeyGenerator.getInstance("AES","AndroidKeyStore");g.init(new KeyGenParameterSpec.Builder("asc-hub-key",KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());g.generateKey();}return (javax.crypto.SecretKey)ks.getKey("asc-hub-key",null);}}
 void save(String server,String id,String token)throws Exception{synchronized(LOCK){server=HubAddress.normalize(server);if(containsServer(server))throw new IllegalStateException("Hub already paired");if(bindings().size()>=16)throw new IllegalStateException("Hub limit");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());JSONArray a=new JSONArray();for(Binding b:bindings())a.put(b.json(b.enabled));a.put(new JSONObject().put("server",server).put("id",id).put("iv",Base64.encodeToString(c.getIV(),2)).put("token",Base64.encodeToString(c.doFinal(token.getBytes("UTF-8")),2)).put("enabled",true));write(a);}}
 String token(Binding b)throws Exception{Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(b.iv,2)));return new String(c.doFinal(Base64.decode(b.cipher,2)),"UTF-8");}
}
