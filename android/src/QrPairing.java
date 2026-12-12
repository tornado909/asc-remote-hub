package ru.ascdev.remotehub;
import org.json.JSONObject;
final class QrPairing {
 final String server,code;
 private QrPairing(String server,String code){this.server=server;this.code=code;}
 static QrPairing parse(String raw)throws Exception{
  if(raw==null||raw.length()>4096)throw new IllegalArgumentException("Invalid QR");
  JSONObject obj=new JSONObject(raw);
  if(!"asc-remote-hub-pair".equals(obj.getString("type"))||obj.getInt("v")!=1)throw new IllegalArgumentException("Invalid QR type");
  String s=obj.getString("server"),c=obj.getString("code");
  if(!s.startsWith("https://")||!c.matches("[A-Za-z0-9_-]{43}"))throw new IllegalArgumentException("Invalid QR fields");
  return new QrPairing(HubAddress.normalize(s),c);
 }
}
