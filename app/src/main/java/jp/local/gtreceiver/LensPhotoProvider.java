package jp.local.gtreceiver;
import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

/** Non-exported provider; only explicitly granted temporary JPEG URI is accessible. */
public class LensPhotoProvider extends ContentProvider {
    @Override public boolean onCreate(){return true;}
    private File file(Uri u) throws FileNotFoundException {
        if(!u.getAuthority().equals(getContext().getPackageName()+".lensphoto") || u.getPathSegments().size()!=1 || !u.getLastPathSegment().matches("lens_[a-f0-9]{32}\\.jpg")) throw new FileNotFoundException("Invalid photo URI");
        File f=new File(new File(getContext().getCacheDir(),"lens_capture"),u.getLastPathSegment());
        if(!f.isFile())throw new FileNotFoundException("Unknown photo");return f;
    }
    @Override public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{
        return ParcelFileDescriptor.open(file(u),ParcelFileDescriptor.parseMode(mode));
    }
    @Override public String getType(Uri u){return "image/jpeg";}
    @Override public Cursor query(Uri u,String[] projection,String selection,String[] args,String sort){
        try{File f=file(u);String[] cols=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;MatrixCursor c=new MatrixCursor(cols);Object[] row=new Object[cols.length];for(int i=0;i<cols.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(cols[i]))row[i]=f.getName();else if(OpenableColumns.SIZE.equals(cols[i]))row[i]=f.length();}c.addRow(row);return c;}catch(FileNotFoundException e){return null;}
    }
    @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
}
