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
    private volatile boolean closed;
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
            String command="CLASSPATH="+quote(apk)+" exec app_process /system/bin "+
                    RootForegroundHelper.class.getName()+" "+pid+" "+ticks;
            Process child=new ProcessBuilder("su","-c",command).redirectErrorStream(true).start();
            process=child;
            if(closed){child.destroy();return;}
            try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))) {
                String line;
                while(!closed && (line=in.readLine())!=null) {
                    if(!line.startsWith("HYDRA_FG\t")) continue;
                    String[] fields=line.split("\\t",-1);
                    if(fields.length!=3) continue;
                    lastReply=SystemClock.elapsedRealtime();
                    String pkg=fields[2];
                    if(pkg.isEmpty() || "com.android.systemui".equals(pkg)) continue;
                    if(!pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) continue;
                    lastKnown=lastReply;
                    main.post(()->{if(!closed)listener.onPackage(pkg,fields[1]);});
                }
            }
            if(!closed)fail("Root foreground helper exited.");
        }catch(Exception e){if(!closed)fail("Root foreground helper unavailable.");}
    }
    private static String quote(String s){return "'"+s.replace("'","'\\''")+"'";}
    private final Runnable watch=new Runnable(){
        @Override public void run(){
            if(closed)return;
            long now=SystemClock.elapsedRealtime();
            if(now-lastReply>20000 || now-lastKnown>45000){fail("Foreground detection unavailable.");return;}
            main.postDelayed(this,3000);
        }
    };
    private void fail(String message){main.post(()->{if(!closed){close();listener.onFailure(message);}});}
    @Override public void close(){
        closed=true;main.removeCallbacks(watch);
        Process p=process;
        if(p!=null){try{p.getOutputStream().close();}catch(IOException ignored){}p.destroy();}
    }
}
