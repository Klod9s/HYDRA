// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import com.hydra.kernelmanager.HydraApplication;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Private local snapshots. ONYX can signal an edge, never fetch settings or submit commands. */
public final class RecordingProvider extends ContentProvider {
    private static final String ONYX="com.onyx.perfmonitor";
    private static final String PERMISSION="com.hydra.kernelmanager.permission.READ_FOREGROUND";
    private static final Object LOCK=new Object();
    private static final int MAX_BYTES=65536;
    @Override public boolean onCreate(){return true;}

    @Override public Bundle call(String method,String id,Bundle args){
        Context context=getContext();
        if(context==null)return null;
        String[] packages=context.getPackageManager().getPackagesForUid(Binder.getCallingUid());
        if(packages==null||packages.length!=1||!ONYX.equals(packages[0])
                ||context.checkCallingPermission(PERMISSION)!=PackageManager.PERMISSION_GRANTED
                ||!CompanionTrust.trusted(context,ONYX))throw new SecurityException("Trusted ONYX required");
        if(!KernelRecord.validId(id)||args==null||!("start".equals(method)||"stop".equals(method)))return null;
        long time=args.getLong("elapsed",-1);
        long caller=Binder.clearCallingIdentity();
        try{
            long now=SystemClock.elapsedRealtime();
            if(time<0||time>now||now-time>3000)return null;
            File dir=directory(context),file=new File(dir,id+"."+method);
            synchronized(LOCK){if(file.exists())return null;}
            // Never perform root shell work while holding the boundary-file lock.
            String raw=((HydraApplication)context.getApplicationContext()).rootController().recordingRead(time);
            long end=SystemClock.elapsedRealtime();
            if(raw.isEmpty()||end-time>3000){
                android.util.Log.i("HydraAdvisor",method+" snapshot unavailable or delayed");
                return null;
            }
            byte[] data=("@elapsed\t"+end+"\n"+raw).getBytes(StandardCharsets.UTF_8);
            if(data.length>MAX_BYTES)return null;
            synchronized(LOCK){
                if(file.exists()||(!dir.isDirectory()&&!dir.mkdirs()))return null;
                evictOldestPairs(dir,id);
                // Do not leave a partially written boundary that could later be
                // mistaken for a valid measurement. Publish in the same directory.
                java.nio.file.Path temp=Files.createTempFile(dir.toPath(),"boundary-",".tmp");
                try{
                    Files.write(temp,data);
                    Files.move(temp,file.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                }finally{Files.deleteIfExists(temp);}
                android.util.Log.i("HydraAdvisor",method+" snapshot saved in "+(end-time)+" ms");
            }
        }catch(IOException|RuntimeException ignored){ /* Recording continues independently. */ }
        finally{Binder.restoreCallingIdentity(caller);}
        return null;
    }
    private static void evictOldestPairs(File dir,String currentId){
        File[] files=dir.listFiles();
        if(files==null||files.length<200)return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified));
        int remaining=files.length;
        for(File candidate:files){
            if(remaining<200)break;
            if(!candidate.exists())continue;
            String name=candidate.getName();
            if(name.endsWith(".tmp"))continue;
            int dot=name.lastIndexOf('.');
            String recId=dot>0?name.substring(0,dot):"";
            if(recId.equals(currentId))continue;
            if(dot>0&&(name.endsWith(".start")||name.endsWith(".stop"))){
                File start=new File(dir,recId+".start"),stop=new File(dir,recId+".stop");
                if(start.exists()&&start.delete())remaining--;
                if(stop.exists()&&stop.delete())remaining--;
            }else if(candidate.delete()){
                remaining--;
            }
        }
    }
    private static File directory(Context c){return new File(c.getNoBackupFilesDir(),"advisor-v1");}
    private static String readLive(Context c,long time){
        return ((HydraApplication)c.getApplicationContext()).rootController().advisorRead(time);
    }
    private static String read(File file){
        try{
            if(file.isFile()&&file.length()<=MAX_BYTES)return new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8);
        }catch(IOException ignored){}
        return "";
    }
    static KernelRecord load(Context c,SessionStatistics stats){
        String id=stats.session.metadata.get("Meta HYDRA recording");
        if(!KernelRecord.validId(id))return KernelRecord.EMPTY;
        String first,last;
        synchronized(LOCK){
            File dir=directory(c);
            first=read(new File(dir,id+".start"));
            last=read(new File(dir,id+".stop"));
        }
        if(first.isEmpty()&&last.isEmpty())return KernelRecord.EMPTY;
        long requested=SystemClock.elapsedRealtime();
        String live=readLive(c,requested);
        if(SystemClock.elapsedRealtime()-requested>3000)live="";
        return new KernelRecord(first,last,live,stats.session.durationSeconds);
    }
    /** Read all local boundaries together and reuse one current kernel snapshot.
     * Never performs root work while holding the boundary-file lock. */
    static List<KernelRecord> loadBatch(Context c,List<SessionStatistics> sessions){
        if(sessions.size()<BatchAnalysis.MIN||sessions.size()>BatchAnalysis.MAX)
            throw new IllegalArgumentException("Choose 2–6 recordings.");
        List<String> first=new ArrayList<>(),last=new ArrayList<>();
        boolean any=false;
        synchronized(LOCK){
            File dir=directory(c);
            for(SessionStatistics stats:sessions){
                String id=stats.session.metadata.get("Meta HYDRA recording");
                String start=KernelRecord.validId(id)?read(new File(dir,id+".start")):"";
                String stop=KernelRecord.validId(id)?read(new File(dir,id+".stop")):"";
                first.add(start);last.add(stop);
                any|=!start.isEmpty()&&!stop.isEmpty();
            }
        }
        String live="";
        if(any){
            long requested=SystemClock.elapsedRealtime();
            live=readLive(c,requested);
            if(SystemClock.elapsedRealtime()-requested>3000)live="";
        }
        List<KernelRecord> records=new ArrayList<>();
        for(int i=0;i<sessions.size();i++){
            records.add(first.get(i).isEmpty()&&last.get(i).isEmpty()?KernelRecord.EMPTY:
                    new KernelRecord(first.get(i),last.get(i),live,sessions.get(i).session.durationSeconds));
        }
        return records;
    }

    @Override public String getType(Uri uri){return null;}
    @Override public Cursor query(Uri uri,String[] p,String s,String[] a,String order){return null;}
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
