// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.PermissionInfo;
import java.util.HashSet;
import java.util.Arrays;
import java.util.Set;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.CancellationSignal;
import android.util.Log;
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
    private static final Uri HISTORY=Uri.parse("content://"+AUTHORITY+"/v1/history");
    private static final String[] COLUMNS={"session_id","modified_ms","size_bytes"};
    private static final String[] LABELED_COLUMNS={"session_id","modified_ms","size_bytes","display_name"};
    private static final String[] GROUPED_COLUMNS={"session_id","modified_ms","size_bytes","display_name","group_name"};
    public static final int MAX_PAGE=100;
    public enum Availability { AVAILABLE, ONYX_NOT_INSTALLED, UPDATE_ONYX, SIGNATURE_MISMATCH, PERMISSION_DENIED }
    public static final class Entry {
        public final String id,displayName,groupName;
        public final long modifiedMs,sizeBytes;
        Entry(String id,long modifiedMs,long sizeBytes){
            this(id,modifiedMs,sizeBytes,"");
        }
        Entry(String id,long modifiedMs,long sizeBytes,String displayName){
            this(id,modifiedMs,sizeBytes,displayName,"");
        }
        Entry(String id,long modifiedMs,long sizeBytes,String displayName,String groupName){
            this.id=id;this.modifiedMs=modifiedMs;this.sizeBytes=sizeBytes;this.displayName=SessionNames.clean(displayName);
            this.groupName=SessionNames.clean(groupName);
        }
    }

    private final Context context;
    public OnyxSessionSource(Context context){this.context=context.getApplicationContext();}
    public Availability availability(){
        PackageManager pm=context.getPackageManager();
        try{pm.getPackageInfo(PACKAGE,0);}
        catch(PackageManager.NameNotFoundException e){return Availability.ONYX_NOT_INSTALLED;}
        if(!CompanionTrust.trusted(context,PACKAGE))
            return Availability.SIGNATURE_MISMATCH;
        ProviderInfo provider=pm.resolveContentProvider(AUTHORITY,PackageManager.GET_URI_PERMISSION_PATTERNS);
        if(provider==null)return Availability.UPDATE_ONYX;
        String problem=providerProblem(provider);
        if(problem!=null)return denied(problem);
        try{
            PermissionInfo permission=pm.getPermissionInfo(PERMISSION,0);
            if(!PACKAGE.equals(permission.packageName))
                return denied("Permission owner: "+permission.packageName);
            if((permission.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE)!=PermissionInfo.PROTECTION_SIGNATURE)
                return denied("Permission protection: 0x"+Integer.toHexString(permission.protectionLevel));
        }catch(PackageManager.NameNotFoundException e){return denied("Permission metadata not found");}
        if(context.checkSelfPermission(PERMISSION)!=PackageManager.PERMISSION_GRANTED)
            return denied("Android permission not granted");
        return Availability.AVAILABLE;
    }
    private static Availability denied(String reason){
        Log.w("HydraOnyx","Session access rejected: "+reason);
        return Availability.PERMISSION_DENIED;
    }
    // Android may return either null or an empty array for undeclared URI rules.
    // Only actual grant or path rules weaken the expected provider contract.
    static String providerProblem(ProviderInfo provider){
        if(!PACKAGE.equals(provider.packageName))return "Provider package: "+provider.packageName;
        if(!AUTHORITY.equals(provider.authority))return "Provider authority: "+provider.authority;
        if(!provider.exported || !provider.enabled)return "Provider exported="+provider.exported+", enabled="+provider.enabled;
        if(!PERMISSION.equals(provider.readPermission))return "Provider read permission: "+provider.readPermission;
        if(!PERMISSION.equals(provider.writePermission))return "Provider write permission: "+provider.writePermission;
        if(provider.grantUriPermissions)return "Provider permits URI grants";
        if(provider.uriPermissionPatterns!=null && provider.uriPermissionPatterns.length>0)return "Provider has URI grant patterns";
        if(provider.pathPermissions!=null && provider.pathPermissions.length>0)return "Provider has path permissions";
        return null;
    }
    private void requireAvailable()throws IOException{
        Availability state=availability();
        if(state!=Availability.AVAILABLE)throw new IOException("ONYX session source: "+state);
    }
    private static final java.util.regex.Pattern SESSION_ID=java.util.regex.Pattern.compile(
            "session_(?:imported_)?[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}(?:-[0-9]{1,6})?\\.csv");
    static boolean validId(String id){
        return id!=null && id.length()<=96 && SESSION_ID.matcher(id).matches();
    }
    /** One metadata cursor avoids repeated directory scans and moving page boundaries.
     * The older page contract is used only if ONYX rejects the snapshot query. */
    List<Entry> history(CancellationSignal signal)throws IOException{
        requireAvailable();
        checkCancelled(signal);
        try{return queryPage(HISTORY,Integer.MAX_VALUE,GROUPED_COLUMNS,signal);}
        catch(IllegalArgumentException unsupported){return pagedHistory(signal);}
    }
    private List<Entry> pagedHistory(CancellationSignal signal)throws IOException{
        Pages pages=new Pages(signal);
        List<Entry> result=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(int start=0;;start+=MAX_PAGE){
            checkCancelled(signal);
            List<Entry> rows=pages.read(start,MAX_PAGE);
            int before=result.size();
            for(Entry row:rows)if(seen.add(row.id))result.add(row);
            if(rows.size()<MAX_PAGE)return Collections.unmodifiableList(result);
            if(before==result.size())throw new IOException("Session index did not advance. Refresh history.");
        }
    }
    public List<Entry> page(int offset,int limit)throws IOException{
        return new Pages(null).read(offset,limit);
    }

    // Negotiate once per refresh. Never retry malformed responses or permission failures.
    private final class Pages {
        private final CancellationSignal signal;
        private String[] columns;
        Pages(CancellationSignal signal){this.signal=signal;}
        List<Entry> read(int offset,int limit)throws IOException{
            if(offset<0 || offset>1000000 || limit<1 || limit>MAX_PAGE)
                throw new IllegalArgumentException("Invalid session page");
            requireAvailable();
            Uri uri=INDEX.buildUpon().appendQueryParameter("offset",Integer.toString(offset))
                    .appendQueryParameter("limit",Integer.toString(limit)).build();
            if(columns!=null)return queryPage(uri,limit,columns,signal);
            for(String[] candidate:new String[][]{GROUPED_COLUMNS,LABELED_COLUMNS,COLUMNS}){
                try{
                    List<Entry> rows=queryPage(uri,limit,candidate,signal);
                    columns=candidate;
                    return rows;
                }catch(IllegalArgumentException unsupported){
                    if(candidate==COLUMNS)throw unsupported;
                }
            }
            throw new IOException("Session index unavailable");
        }
    }
    private static void checkCancelled(CancellationSignal signal)throws IOException{
        if(Thread.currentThread().isInterrupted() || (signal!=null && signal.isCanceled()))
            throw new java.io.InterruptedIOException("History cancelled");
    }
    private List<Entry> queryPage(Uri uri,int limit,String[] columns,CancellationSignal signal)throws IOException{
        checkCancelled(signal);
        List<Entry> rows=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        // Only an unsupported projection at query time can trigger the old-provider fallback.
        final Cursor response;
        try{response=context.getContentResolver().query(uri,columns,null,null,null,signal);}
        catch(IllegalArgumentException e){throw e;}
        catch(RuntimeException e){throw new IOException("Unable to query ONYX session index",e);}
        try(Cursor cursor=response){
            if(cursor==null)throw new IOException("Session index unavailable");
            int count=cursor.getCount();
            if(count<0 || count>limit || !Arrays.equals(cursor.getColumnNames(),columns))
                throw new IOException("Unexpected session index response");
            int id=cursor.getColumnIndexOrThrow(COLUMNS[0]),modified=cursor.getColumnIndexOrThrow(COLUMNS[1]),
                    size=cursor.getColumnIndexOrThrow(COLUMNS[2]);
            int label=cursor.getColumnIndex("display_name"),group=cursor.getColumnIndex("group_name");
            while(cursor.moveToNext()){
                checkCancelled(signal);
                if(cursor.getType(id)!=Cursor.FIELD_TYPE_STRING ||
                        cursor.getType(size)!=Cursor.FIELD_TYPE_INTEGER ||
                        cursor.getType(modified)!=Cursor.FIELD_TYPE_INTEGER ||
                        (label>=0&&!cursor.isNull(label)&&cursor.getType(label)!=Cursor.FIELD_TYPE_STRING) ||
                        (group>=0&&!cursor.isNull(group)&&cursor.getType(group)!=Cursor.FIELD_TYPE_STRING))
                    throw new IOException("Invalid session index field type");
                String name=cursor.getString(id);
                long bytes=cursor.getLong(size),stamp=cursor.getLong(modified);
                if(!validId(name) || !seen.add(name) || bytes<=0 || stamp<0 || rows.size()>=limit)
                    throw new IOException("Invalid or duplicate session index row");
                String groupName=group<0||cursor.isNull(group)?"":cursor.getString(group);
                if(groupName.length()>48)throw new IOException("Invalid session group");
                rows.add(new Entry(name,stamp,bytes,label<0?"":cursor.getString(label),groupName));
            }
            if(rows.size()!=count)throw new IOException("Incomplete session index");
        }catch(RuntimeException e){throw new IOException("Unable to read ONYX session index",e);}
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
