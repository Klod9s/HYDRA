// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** On-demand ONYX history reader. No local database, polling, or file copying. */
public final class OnyxSessionSource {
    public static final String PACKAGE="com.onyx.perfmonitor";
    public static final String AUTHORITY=PACKAGE+".sessions";
    public static final String PERMISSION=PACKAGE+".permission.READ_SESSIONS";
    private static final Uri INDEX=Uri.parse("content://"+AUTHORITY+"/v1/sessions");
    private static final String[] COLUMNS={"session_id","modified_ms","size_bytes"};
    private static final String[] LABELED_COLUMNS={"session_id","modified_ms","size_bytes","display_name"};
    public static final int MAX_PAGE=100;
    public enum Availability { AVAILABLE, ONYX_NOT_INSTALLED, UPDATE_ONYX, SIGNATURE_MISMATCH, PERMISSION_DENIED }
    public static final class Entry {
        public final String id,displayName;
        public final long modifiedMs,sizeBytes;
        Entry(String id,long modifiedMs,long sizeBytes){
            this(id,modifiedMs,sizeBytes,"");
        }
        Entry(String id,long modifiedMs,long sizeBytes,String displayName){
            this.id=id;this.modifiedMs=modifiedMs;this.sizeBytes=sizeBytes;this.displayName=SessionNames.clean(displayName);
        }
    }

    private final Context context;
    public OnyxSessionSource(Context context){this.context=context.getApplicationContext();}
    public Availability availability(){
        PackageManager pm=context.getPackageManager();
        try{pm.getPackageInfo(PACKAGE,0);}
        catch(PackageManager.NameNotFoundException e){return Availability.ONYX_NOT_INSTALLED;}
        if(pm.checkSignatures(context.getPackageName(),PACKAGE)!=PackageManager.SIGNATURE_MATCH)
            return Availability.SIGNATURE_MISMATCH;
        ProviderInfo provider=pm.resolveContentProvider(AUTHORITY,0);
        if(provider==null)return Availability.UPDATE_ONYX;
        if(!PACKAGE.equals(provider.packageName) || !provider.exported ||
                !PERMISSION.equals(provider.readPermission) || provider.grantUriPermissions)
            return Availability.PERMISSION_DENIED;
        if(context.checkSelfPermission(PERMISSION)!=PackageManager.PERMISSION_GRANTED)
            return Availability.PERMISSION_DENIED;
        return Availability.AVAILABLE;
    }
    private void requireAvailable()throws IOException{
        Availability state=availability();
        if(state!=Availability.AVAILABLE)throw new IOException("ONYX session source: "+state);
    }
    static boolean validId(String id){
        return id!=null && id.length()<=96 &&
                id.matches("session_(?:imported_)?[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}(?:-[0-9]{1,6})?\\.csv");
    }
    /** Call from a worker thread. An empty page represents the end of the history. */
    public List<Entry> page(int offset,int limit)throws IOException{
        if(offset<0 || offset>1000000 || limit<1 || limit>MAX_PAGE)
            throw new IllegalArgumentException("Invalid session page");
        requireAvailable();
        Uri uri=INDEX.buildUpon().appendQueryParameter("offset",Integer.toString(offset))
                .appendQueryParameter("limit",Integer.toString(limit)).build();
        try{return queryPage(uri,limit,LABELED_COLUMNS);}
        catch(IllegalArgumentException oldProvider){return queryPage(uri,limit,COLUMNS);}
    }
    private List<Entry> queryPage(Uri uri,int limit,String[] columns)throws IOException{
        List<Entry> rows=new ArrayList<>();
        try(Cursor cursor=context.getContentResolver().query(uri,columns,null,null,null)){
            if(cursor==null)throw new IOException("Session index unavailable");
            if(cursor.getCount()>limit || cursor.getColumnCount()!=columns.length)
                throw new IOException("Unexpected session index response");
            int id=cursor.getColumnIndexOrThrow(COLUMNS[0]),modified=cursor.getColumnIndexOrThrow(COLUMNS[1]),
                    size=cursor.getColumnIndexOrThrow(COLUMNS[2]);
            int label=cursor.getColumnIndex("display_name");
            while(cursor.moveToNext()){
                String name=cursor.getString(id);
                long bytes=cursor.getLong(size),stamp=cursor.getLong(modified);
                if(!validId(name) || bytes<=0 || stamp<0)throw new IOException("Invalid session index row");
                rows.add(new Entry(name,stamp,bytes,label<0?"":cursor.getString(label)));
            }
        }catch(IllegalArgumentException e){throw e;}
        catch(RuntimeException e){throw new IOException("Unable to read ONYX session index",e);}
        return Collections.unmodifiableList(rows);
    }
    /** Read the original session in place. Caller owns and must close the stream. */
    public InputStream open(Entry entry)throws IOException{
        if(entry==null || !validId(entry.id))throw new IllegalArgumentException("Invalid session");
        requireAvailable();
        Uri uri=INDEX.buildUpon().appendPath(entry.id).build();
        ParcelFileDescriptor fd;
        try{fd=context.getContentResolver().openFileDescriptor(uri,"r");}
        catch(RuntimeException e){throw new IOException("Unable to open ONYX session",e);}
        if(fd==null)throw new FileNotFoundException("Session no longer available");
        long size=fd.getStatSize();
        if(size>=0 && size!=entry.sizeBytes){
            fd.close();throw new IOException("Session changed; refresh history");
        }
        return new ParcelFileDescriptor.AutoCloseInputStream(fd);
    }
}
