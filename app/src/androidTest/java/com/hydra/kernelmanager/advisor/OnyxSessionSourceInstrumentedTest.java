package com.hydra.kernelmanager.advisor;

import android.content.Context;
import android.content.ContentValues;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.InputStream;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Requires mutually trusted installed ONYX and HYDRA APKs and a saved ONYX session.
 * For official separately signed APKs, use -PhydraReleaseInstrumentation=true.
 */
@RunWith(AndroidJUnit4.class)
public class OnyxSessionSourceInstrumentedTest {
    private Context context(){return InstrumentationRegistry.getInstrumentation().getTargetContext();}
    private Uri index(){return Uri.parse("content://"+OnyxSessionSource.AUTHORITY+"/v1/sessions");}

    @Test public void readsOriginalHistoryWithCompanionSignature()throws Exception{
        OnyxSessionSource source=new OnyxSessionSource(context());
        assertEquals(OnyxSessionSource.Availability.AVAILABLE,source.availability());
        List<OnyxSessionSource.Entry> entries=source.page(0,10);
        assertFalse("Record at least one ONYX session before running this test",entries.isEmpty());
        assertTrue(entries.size()<=10);
        try(InputStream in=source.open(entries.get(0))){
            assertTrue("Original session stream should contain data",in.read()!=-1);
        }
    }
    @Test public void groupProjectionPreservesBothLegacyShapesAndSessionIdentity()throws Exception{
        OnyxSessionSource source=new OnyxSessionSource(context());
        List<OnyxSessionSource.Entry> entries=source.page(0,10);
        assertFalse("Save a session in ONYX before running this test",entries.isEmpty());
        String[] grouped={"session_id","modified_ms","size_bytes","display_name","group_name"};
        Uri uri=index().buildUpon().appendQueryParameter("limit","10").build();
        for(int width:new int[]{3,4,5}){
            String[] columns=java.util.Arrays.copyOf(grouped,width);
            try(android.database.Cursor c=context().getContentResolver().query(uri,columns,null,null,null)){
                assertNotNull(c);
                assertArrayEquals(columns,c.getColumnNames());
                assertEquals(entries.size(),c.getCount());
                int i=0;
                while(c.moveToNext()){
                    OnyxSessionSource.Entry e=entries.get(i++);
                    assertEquals(e.id,c.getString(0));
                    assertEquals(e.modifiedMs,c.getLong(1));
                    assertEquals(e.sizeBytes,c.getLong(2));
                    if(width>=4)assertEquals(e.displayName,c.getString(3));
                    if(width==5)assertEquals(e.groupName,c.getString(4));
                }
            }
        }
    }
    @Test public void historySnapshotMatchesFirstPageAndRejectsNonIndexRequests()throws Exception{
        OnyxSessionSource source=new OnyxSessionSource(context());
        List<OnyxSessionSource.Entry> recent=source.page(0,10);
        List<OnyxSessionSource.Entry> all=source.history(null);
        assertTrue(all.size()>=recent.size());
        for(int i=0;i<recent.size();i++){
            assertEquals(recent.get(i).id,all.get(i).id);
            assertEquals(recent.get(i).groupName,all.get(i).groupName);
        }
        android.os.CancellationSignal signal=new android.os.CancellationSignal();
        signal.cancel();
        assertThrows(java.io.InterruptedIOException.class,()->source.history(signal));
        Uri history=Uri.parse("content://"+OnyxSessionSource.AUTHORITY+"/v1/history");
        String[] grouped={"session_id","modified_ms","size_bytes","display_name","group_name"};
        try(android.database.Cursor cursor=context().getContentResolver().query(history,grouped,null,null,null)){
            assertNotNull(cursor);
            assertEquals(all.size(),cursor.getCount());
        }
        assertThrows(IllegalArgumentException.class,()->{
            try(android.database.Cursor ignored=context().getContentResolver().query(history,null,null,null,null)){}
        });
        assertThrows(IllegalArgumentException.class,()->{
            Uri invalid=history.buildUpon().appendQueryParameter("limit","10").build();
            try(android.database.Cursor ignored=context().getContentResolver().query(invalid,grouped,null,null,null)){}
        });
    }
    @Test public void acceptsEmptyProviderRuleArraysButRejectsActualRules(){
        android.content.pm.ProviderInfo info=new android.content.pm.ProviderInfo();
        info.packageName=OnyxSessionSource.PACKAGE;
        info.authority=OnyxSessionSource.AUTHORITY;
        info.exported=true;info.enabled=true;
        info.readPermission=OnyxSessionSource.PERMISSION;
        info.writePermission=OnyxSessionSource.PERMISSION;
        assertNull(OnyxSessionSource.providerProblem(info));
        info.uriPermissionPatterns=new android.os.PatternMatcher[0];
        info.pathPermissions=new android.content.pm.PathPermission[0];
        assertNull(OnyxSessionSource.providerProblem(info));
        info.uriPermissionPatterns=new android.os.PatternMatcher[]{
                new android.os.PatternMatcher("/",android.os.PatternMatcher.PATTERN_PREFIX)};
        assertNotNull(OnyxSessionSource.providerProblem(info));
        info.uriPermissionPatterns=null;
        info.pathPermissions=new android.content.pm.PathPermission[]{
                new android.content.pm.PathPermission("/",android.os.PatternMatcher.PATTERN_PREFIX,null,null)};
        assertNotNull(OnyxSessionSource.providerProblem(info));
        info.pathPermissions=null;
        info.grantUriPermissions=true;
        assertNotNull(OnyxSessionSource.providerProblem(info));
    }
    @Test public void rejectsUnknownQueryArgumentsAndInvalidPaging()throws Exception{
        assertEquals(OnyxSessionSource.Availability.AVAILABLE,new OnyxSessionSource(context()).availability());
        for(Uri uri:new Uri[]{
                index().buildUpon().appendQueryParameter("limit","0").build(),
                index().buildUpon().appendQueryParameter("limit","101").build(),
                index().buildUpon().appendQueryParameter("offset","-1").build(),
                index().buildUpon().appendQueryParameter("limit","1").appendQueryParameter("limit","2").build(),
                index().buildUpon().appendQueryParameter("selection","*").build()}){
            try(android.database.Cursor ignored=context().getContentResolver().query(uri,null,null,null,null)){
                fail("Invalid query accepted: "+uri);
            }catch(IllegalArgumentException expected){}
        }
        try(android.database.Cursor ignored=context().getContentResolver().query(index(),new String[]{"_data"},null,null,null)){
            fail("Arbitrary projection accepted");
        }catch(IllegalArgumentException expected){}
        try{context().getContentResolver().delete(index(),null,null);fail("Delete accepted");}
        catch(SecurityException expected){}
        try{context().getContentResolver().update(index(),new ContentValues(),null,null);fail("Update accepted");}
        catch(SecurityException expected){}
    }
    @Test public void rejectsMalformedPathAndWrites()throws Exception{
        OnyxSessionSource source=new OnyxSessionSource(context());
        assertEquals(OnyxSessionSource.Availability.AVAILABLE,source.availability());
        try(ParcelFileDescriptor ignored=context().getContentResolver().openFileDescriptor(
                index().buildUpon().appendPath("../session_history.txt").build(),"r")){
            fail("Invalid path accepted");
        }catch(IllegalArgumentException | SecurityException | java.io.FileNotFoundException expected){}
        try{
            context().getContentResolver().insert(index(),new ContentValues());
            fail("Insert accepted");
        }catch(SecurityException expected){}
        try(ParcelFileDescriptor ignored=context().getContentResolver().openFileDescriptor(
                index().buildUpon().appendPath("session_1900-01-01_00-00-00.csv").build(),"rw")){
            fail("Write mode accepted");
        }catch(SecurityException expected){}
    }
}
