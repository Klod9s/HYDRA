// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Dedicated root process, asynchronous event stream; no UsageStats polling. */
final class ForegroundProbe implements AutoCloseable {
    interface Listener { void onPackage(String pkg,String transport); void onFailure(String reason); }
    private final Handler main;
    private final Listener listener;
    private volatile Process process;
    private volatile boolean closed,fallback;
    private volatile Process fallbackProcess;
    private Thread fallbackThread;
    private long lastFallbackLog;
    private final java.util.concurrent.ScheduledExecutorService watchdog=java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"HydraForegroundWatch");t.setDaemon(true);return t;});
    private volatile long replies;
    private volatile String lastPackage="";
    private volatile long lastPackageChange=SystemClock.elapsedRealtime();
    private volatile long lastCheck;
    private volatile long lastLog;
    private volatile boolean checking;
    private volatile long lastRequest;
    private volatile long lastReply=SystemClock.elapsedRealtime();
    private volatile long lastKnown=lastReply;
    ForegroundProbe(Context context,Handler main,Listener listener) {
        this.main=main;this.listener=listener;
        String apk=context.getApplicationInfo().sourceDir;
        int pid=android.os.Process.myPid();
        long ticks=HelperProcessIdentity.readStartTime(pid);
        Thread reader=new Thread(()->read(apk,pid,ticks),"HydraForegroundPipe");
        reader.setDaemon(true);reader.start();
        watchdog.scheduleWithFixedDelay(this::watch,1,2,java.util.concurrent.TimeUnit.SECONDS);
    }
    private void read(String apk,int pid,long ticks) {
        try {
            if(ticks<0) throw new IOException("Owner identity unavailable");
            String command="export CLASSPATH="+quote(apk)+"; exec /system/bin/app_process /system/bin --nice-name=hydra_root_helper "+
                    RootForegroundHelper.class.getName()+" "+pid+" "+ticks;
            Process child=new ProcessBuilder("su","-c",command).redirectErrorStream(true).start();
            process=child;
            if(closed || fallback){child.destroy();return;}
            try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))) {
                String line;
                while(!closed && !fallback && (line=in.readLine())!=null) {
                    if(!line.startsWith("HYDRA_FG\t")) {if(line.startsWith("HYDRA_HELPER") || line.contains("Exception") || line.contains("Error")) android.util.Log.w("HydraForeground",line.substring(0,Math.min(240,line.length())));continue;}
                    String[] fields=line.split("\\t",-1);
                    if(fields.length!=3) continue;
                    lastReply=SystemClock.elapsedRealtime();
                    replies++;
                    String pkg=fields[2];
                    if(pkg.isEmpty() || "com.android.systemui".equals(pkg)) continue;
                    if(!pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) continue;
                    lastKnown=lastReply;
                    if(!pkg.equals(lastPackage)){lastPackage=pkg;lastPackageChange=lastReply;}
                    main.post(()->{if(!closed && !fallback)listener.onPackage(pkg,fields[1]);});
                }
            }
            if(!closed && !fallback) startFallback("Root foreground helper exited.");
        }catch(Exception e){if(!closed && !fallback)startFallback("Root foreground helper unavailable: "+e.getClass().getSimpleName());}
    }
    private static String quote(String s){return "'"+s.replace("'","'\\''")+"'";}
    private void watch() {
        if(closed)return;
        long now=SystemClock.elapsedRealtime();
        if(now-lastLog>=10000) {
            lastLog=now;
            android.util.Log.i("HydraForeground","Watch replies="+replies+" age="+(now-lastReply)+"ms last="+lastPackage+" fallback="+fallback);
        }
        if(fallback) {
            if(now-lastKnown>45000) fail("Foreground detection unavailable.");
            return;
        }
        if(now-lastReply>8000 || now-lastKnown>15000) {
            startFallback("No fresh usable root helper reply.");return;
        }
        Process child=process;
        if(child!=null && !checking && now-lastRequest>=2000) {
            lastRequest=now;
            try {
                child.getOutputStream().write(new byte[]{'Q',10});
                child.getOutputStream().flush();
            }catch(IOException e){startFallback("Foreground request pipe closed.");return;}
        }
        // A valid but unchanged package can be stale. Independently verify it
        // every 8s while interactive; never treat missing results as a transition.
        if(now-lastPackageChange>=5000 && now-lastCheck>=8000 && !checking) {
            checking=true;lastCheck=now;
            Thread verifier=new Thread(()->{
                try {
                    String before=lastPackage;
                    String actual=readResumed();
                    if(!closed && !fallback && !actual.isEmpty() && !actual.equals(before) && before.equals(lastPackage)) {
                        android.util.Log.w("HydraForeground","Stale helper: "+before+" vs "+actual);
                        startFallback("Independent foreground verification disagreed.");
                    }
                }catch(Exception e){android.util.Log.w("HydraForeground","Independent read failed: "+e.getClass().getSimpleName());}
                finally{checking=false;}
            },"HydraForegroundVerify");
            verifier.setDaemon(true);verifier.start();
        }
    }

    private String readResumed() throws IOException {
        Process child=new ProcessBuilder("su","-c","dumpsys -t 2 activity activities 2>/dev/null | grep -E 'topResumedActivity=|mTopResumedActivity=|mResumedActivity[:=]|ResumedActivity:'").redirectErrorStream(true).start();
        fallbackProcess=child;
        java.util.concurrent.ScheduledFuture<?> timeout=watchdog.schedule(()->child.destroy(),3,java.util.concurrent.TimeUnit.SECONDS);
        try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))) {
            StringBuilder raw=new StringBuilder();
            String line;
            while(!closed && (line=in.readLine())!=null && raw.length()<32768)raw.append(line).append('\n');
            return ForegroundDumpParser.parseTopResumed(raw.toString());
        } finally {timeout.cancel(false);child.destroy();if(fallbackProcess==child)fallbackProcess=null;}
    }

    // Legacy ONYX fallback. Keep it isolated from kernel writes and use only
    // if the root helper exits or never provides a usable foreground.
    private synchronized void startFallback(String reason) {
            if(closed || fallback)return;
            fallback=true;
            android.util.Log.w("HydraForeground",reason+" Using bounded dumpsys fallback.");
            Process child=process;
            if(child!=null){try{child.getOutputStream().close();}catch(IOException ignored){}child.destroy();}
            fallbackThread=new Thread(this::fallbackLoop,"HydraForegroundFallback");
            fallbackThread.setDaemon(true);fallbackThread.start();
    }

    private void fallbackLoop() {
        while(!closed && fallback) {
            if(checking) {
                try{Thread.sleep(100);}catch(InterruptedException e){return;}
                continue;
            }
            try {
                String pkg=readResumed();
                if(!pkg.isEmpty() && !"com.android.systemui".equals(pkg)) {
                    lastKnown=lastReply=SystemClock.elapsedRealtime();
                    replies++;
                    if(!pkg.equals(lastPackage)){lastPackage=pkg;lastPackageChange=lastReply;}
                    main.post(()->{if(!closed && fallback)listener.onPackage(pkg,"DUMPSYS");});
                }else if(SystemClock.elapsedRealtime()-lastFallbackLog>5000) {
                    lastFallbackLog=SystemClock.elapsedRealtime();
                    android.util.Log.w("HydraForeground","No unambiguous resumed activity in fallback");
                }
            }catch(Exception e){
                long now=SystemClock.elapsedRealtime();
                if(now-lastFallbackLog>5000){lastFallbackLog=now;android.util.Log.w("HydraForeground","Fallback query failed: "+e.getClass().getSimpleName());}
            }
            try{Thread.sleep(1000);}catch(InterruptedException e){return;}
        }
    }

    private void fail(String message){main.post(()->{if(!closed){close();listener.onFailure(message);}});}
    @Override public void close(){
        closed=true;watchdog.shutdownNow();
        Process legacy=fallbackProcess;if(legacy!=null)legacy.destroy();
        if(fallbackThread!=null)fallbackThread.interrupt();
        Process p=process;
        if(p!=null){try{p.getOutputStream().close();}catch(IOException ignored){}p.destroy();}
    }
}
