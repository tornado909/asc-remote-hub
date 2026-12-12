package ru.ascdev.remotehub;
import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
/** Read-only provider for the verified update, granted only to the system installer by a user action. */
public final class UpdateProvider extends ContentProvider {
 static final Uri URI=Uri.parse("content://ru.ascdev.remotehub.update/agent.apk");
 File file(Uri u)throws FileNotFoundException{
  if(!URI.equals(u)||getContext()==null)throw new FileNotFoundException();
  File f=new File(getContext().getFilesDir(),"update/agent.apk");
  if(!f.isFile())throw new FileNotFoundException();return f;
 }
 public boolean onCreate(){return true;}
 public String getType(Uri u){return URI.equals(u)?"application/vnd.android.package-archive":null;}
 public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{
  if(!"r".equals(mode))throw new FileNotFoundException();
  return ParcelFileDescriptor.open(file(u),ParcelFileDescriptor.MODE_READ_ONLY);
 }
 public Cursor query(Uri u,String[] projection,String selection,String[] args,String sort){
  try{File f=file(u);String[] cols=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
   MatrixCursor c=new MatrixCursor(cols);Object[] row=new Object[cols.length];
   for(int i=0;i<cols.length;i++)row[i]=OpenableColumns.DISPLAY_NAME.equals(cols[i])?"asc-remote-hub.apk":OpenableColumns.SIZE.equals(cols[i])?f.length():null;
   c.addRow(row);return c;
  }catch(FileNotFoundException e){return null;}
 }
 public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
 public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
 public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
