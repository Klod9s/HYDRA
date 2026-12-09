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
    private volatile long lastReply=SystemClock.elapsedRealtime();
    private volatile long lastKnown=lastReply;
    ForegroundProbe(Context context,Handler main,Listener listener) {
        this.main=main;this.listener=listener;
        String apk=context.getApplicationInfo().sourceDir;
        int pid=android.os.Process.myPid();
        long ticks=HelperProcessIdentity.readStartTime(pid);
        Thread reader=new Thread(()->read(apk,pid,ticks),"HydraForegroundPipe");
        reader.setDaemon(true);reader.start();
        main.postDelayed(watch,3000);
    }
    private void read(String apk,int pid,long ticks) {
        try {
            if(ticks<0) throw new IOException("Owner identity unavailable");
            String command="export CLASSPATH="+quote(apk)+"; exec /system/bin/app_process /system/bin "+
                    RootForegroundHelper.class.getName()+" "+pid+" "+ticks;
            Process child=new ProcessBuilder("su","-c",command).redirectErrorStream(true).start();
            process=child;
            if(closed){child.destroy();return;}
            try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))) {
                String line;
                while(!closed && !fallback && (line=in.readLine())!=null) {
                    if(!line.startsWith("HYDRA_FG\t")) {if(line.startsWith("HYDRA_HELPER") || line.contains("Exception") || line.contains("Error")) android.util.Log.w("HydraForeground",line.substring(0,Math.min(240,line.length())));continue;}
                    String[] fields=line.split("\\t",-1);
                    if(fields.length!=3) continue;
                    lastReply=SystemClock.elapsedRealtime();
                    String pkg=fields[2];
                    if(pkg.isEmpty() || "com.android.systemui".equals(pkg)) continue;
                    if(!pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) continue;
                    lastKnown=lastReply;
                    main.post(()->{if(!closed && !fallback)listener.onPackage(pkg,fields[1]);});
                }
            }
            if(!closed && !fallback) startFallback("Root foreground helper exited.");
        }catch(Exception e){if(!closed && !fallback)startFallback("Root foreground helper unavailable: "+e.getClass().getSimpleName());}
    }
    private static String quote(String s){return "'"+s.replace("'","'\\''")+"'";}
    private final Runnable watch=new Runnable(){
        @Override public void run(){
            if(closed)return;
            long now=SystemClock.elapsedRealtime();
            if(!fallback && (now-lastReply>15000 || now-lastKnown>30000)) startFallback("Root helper returned no usable foreground.");
            if(fallback && now-lastKnown>45000){fail("Foreground detection unavailable.");return;}
            main.postDelayed(this,3000);
        }
    };
    // Legacy ONYX fallback. Keep it isolated from kernel writes and use only
    // if the root helper exits or never provides a usable foreground.
    private void startFallback(String reason) {
        main.post(()->{
            if(closed || fallback)return;
            fallback=true;
            android.util.Log.w("HydraForeground",reason+" Using bounded dumpsys fallback.");
            Process child=process;
            if(child!=null){try{child.getOutputStream().close();}catch(IOException ignored){}child.destroy();}
            fallbackThread=new Thread(this::fallbackLoop,"HydraForegroundFallback");
            fallbackThread.setDaemon(true);fallbackThread.start();
        });
    }

    private void fallbackLoop() {
        while(!closed && fallback) {
            Process child=null;
            try {
                child=new ProcessBuilder("su","-c","dumpsys -t 2 activity activities 2>/dev/null | grep -E 'topResumedActivity=|mTopResumedActivity=|mResumedActivity[:=]|ResumedActivity:'").redirectErrorStream(true).start();
                fallbackProcess=child;
                final Process running=child;
                // Bound the process even if its output stream never closes.
                Runnable timeout=()->{if(fallbackProcess==running)running.destroy();};
                main.postDelayed(timeout,3000);
                StringBuilder raw=new StringBuilder();
                try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))) {
                    String line;
                    while(!closed && (line=in.readLine())!=null && raw.length()<32768) raw.append(line).append('\n');
                } finally {main.removeCallbacks(timeout);child.destroy();fallbackProcess=null;}
                String pkg=ForegroundDumpParser.parseTopResumed(raw.toString());
                if(pkg.isEmpty()) {
                    long now=SystemClock.elapsedRealtime();
                    if(now-lastFallbackLog>5000){lastFallbackLog=now;android.util.Log.w("HydraForeground","No unambiguous resumed activity in fallback");}
                }
                if(pkg!=null && !pkg.isEmpty() && !"com.android.systemui".equals(pkg)) {
                    lastKnown=lastReply=SystemClock.elapsedRealtime();
                    final String detected=pkg;
                    main.post(()->{if(!closed && fallback)listener.onPackage(detected,"DUMPSYS");});
                }
            }catch(Exception e){
                long now=SystemClock.elapsedRealtime();
                if(now-lastFallbackLog>5000){lastFallbackLog=now;android.util.Log.w("HydraForeground","Fallback query failed: "+e.getClass().getSimpleName());}
            }finally{if(child!=null)child.destroy();fallbackProcess=null;}
            try{Thread.sleep(1000);}catch(InterruptedException e){return;}
        }
    }

    private void fail(String message){main.post(()->{if(!closed){close();listener.onFailure(message);}});}
    @Override public void close(){
        closed=true;main.removeCallbacks(watch);
        Process legacy=fallbackProcess;if(legacy!=null)legacy.destroy();
        if(fallbackThread!=null)fallbackThread.interrupt();
        Process p=process;
        if(p!=null){try{p.getOutputStream().close();}catch(IOException ignored){}p.destroy();}
    }
}
