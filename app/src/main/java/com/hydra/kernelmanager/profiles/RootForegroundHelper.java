// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.ComponentName;
import android.os.IBinder;
import android.os.SystemClock;
import java.io.*;
import java.lang.reflect.Method;
import java.util.concurrent.*;

/** Root-only helper. ONYX's framework task listener and bounded Binder dump fallback. */
public final class RootForegroundHelper {
    private final ScheduledThreadPoolExecutor worker=new ScheduledThreadPoolExecutor(1,r->{
        Thread t=new Thread(r,"HydraTaskQuery"); t.setDaemon(true); return t;
    });
    private final ForegroundBinderDump dump=new ForegroundBinderDump(true);
    private final ForegroundBinderDump activities=new ForegroundBinderDump(false);
    private String lastReported="";
    private String lastStructured="";
    private long lastIndependent;
    private final java.util.concurrent.atomic.AtomicLong events=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicBoolean requested=new java.util.concurrent.atomic.AtomicBoolean();
    private final PrintStream out=new PrintStream(new FileOutputStream(FileDescriptor.out),true);
    private Object manager,listener;
    private IBinder binder;
    private Method focused,unregister;
    private ScheduledFuture<?> pending;
    private long burst;
    private boolean registered;
    private long retryAt;
    private volatile boolean closed;
    private static final String PREFIX="HYDRA_FG\t";

    public static void main(String[] args) {
        if (android.os.Process.myUid()!=0 || args.length!=2) {System.err.println("HYDRA_HELPER invalid uid/args");return;}
        try {
            int pid=Integer.parseInt(args[0]);long ticks=Long.parseLong(args[1]);
            if (!HelperProcessIdentity.matches(pid,ticks)) {System.err.println("HYDRA_HELPER owner identity mismatch");return;}
            RootForegroundHelper helper=new RootForegroundHelper();
            helper.worker.setRemoveOnCancelPolicy(true);
            Thread watchdog=new Thread(()->{
                while (HelperProcessIdentity.matches(pid,ticks)) {
                    try {Thread.sleep(3000);} catch(InterruptedException e){return;}
                }
                System.exit(0);
            },"HydraOwnerWatch");watchdog.setDaemon(true);watchdog.start();
            helper.worker.execute(helper::query);
            // Client requests fresh reads; EOF terminates the helper.
            try(BufferedReader input=new BufferedReader(new InputStreamReader(System.in))) {
                String line;
                while ((line=input.readLine())!=null) {
                    if ("Q".equals(line)) helper.requestFresh();
                }
            }
        } catch(Throwable e) {System.err.println("HYDRA_HELPER "+e.getClass().getSimpleName());} finally {System.exit(0);}
    }

    private void requestFresh() {
        if(!requested.compareAndSet(false,true)) return;
        worker.execute(()->{try{query();}finally{requested.set(false);}});
    }

    private synchronized void changed() {
        if (closed) return;
        events.incrementAndGet();
        long now=SystemClock.elapsedRealtime();
        if (pending==null || pending.isDone()) burst=now;
        else {
            if(now-burst>=350) return;
            pending.cancel(false);
        }
        pending=worker.schedule(()->{
            synchronized(this){pending=null;}
            query();
        },Math.max(0,Math.min(120,350-(now-burst))),TimeUnit.MILLISECONDS);
    }

    private void connect() throws Exception {
        if(binder!=null && binder.isBinderAlive() && manager!=null) return;
        registered=false;listener=null;manager=null;
        binder=(IBinder)Class.forName("android.os.ServiceManager").getMethod("checkService",String.class)
                .invoke(null,"activity_task");
        if(binder==null) throw new IllegalStateException("activity_task unavailable");
        Class<?> type=Class.forName("android.app.IActivityTaskManager");
        manager=Class.forName("android.app.IActivityTaskManager$Stub").getMethod("asInterface",IBinder.class).invoke(null,binder);
        focused=type.getMethod("getFocusedRootTaskInfo");
    }

    private void register() {
        if(registered || SystemClock.elapsedRealtime()<retryAt || android.os.Build.VERSION.SDK_INT<31) return;
        try {
            Class<?> type=Class.forName("android.app.IActivityTaskManager");
            Class<?> callback=Class.forName("android.app.ITaskStackListener");
            unregister=type.getMethod("unregisterTaskStackListener",callback);
            listener=new HydraTaskStackListener(this::changed);
            type.getMethod("registerTaskStackListener",callback).invoke(manager,listener);
            registered=true;
            System.err.println("HYDRA_HELPER task listener registered");
        } catch(Throwable e) {
            System.err.println("HYDRA_HELPER task listener unavailable: "+e.getClass().getSimpleName());
            if(listener!=null && unregister!=null && manager!=null) {
                try{unregister.invoke(manager,listener);}catch(Throwable ignored){}
            }
            listener=null;retryAt=SystemClock.elapsedRealtime()+30000;
        }
    }

    private void query() {
        String pkg="";
        try {
            connect();register();
            Object task=focused.invoke(manager);
            if(task!=null) {
                Object top=task.getClass().getField("topActivity").get(task);
                if(top instanceof ComponentName) pkg=((ComponentName)top).getPackageName();
            }
        } catch(Throwable e) {System.err.println("HYDRA_HELPER structured query: "+e.getClass().getSimpleName());}
        String transport=registered?"EVENT":"STRUCTURED";
        long now=SystemClock.elapsedRealtime();
        if(valid(pkg) && pkg.equals(lastStructured) && now-lastIndependent>=4000) {
            lastIndependent=now;
            String checked=activities.readPackage();
            if(valid(checked) && !"com.android.systemui".equals(checked)) {
                if(!pkg.equals(checked)) {pkg=checked;transport="ACTIVITY_BINDER";}
            }
        }
        lastStructured=pkg;
        if(!valid(pkg) || "com.android.systemui".equals(pkg)) {
            try{pkg=activities.readPackage();transport="ACTIVITY_BINDER";}catch(Throwable ignored){pkg="";}
        }
        if(!valid(pkg) || "com.android.systemui".equals(pkg)) {
            try{pkg=dump.readPackage();transport="WINDOW_BINDER";}catch(Throwable ignored){pkg="";}
        }
        if(!valid(pkg)) pkg="";
        String report=transport+":"+(pkg.isEmpty()?"unknown":pkg);
        if(!report.equals(lastReported)) {
            System.err.println("HYDRA_HELPER foreground="+report+" callbacks="+events.get());
            lastReported=report;
        }
        out.println(PREFIX+transport+"\t"+pkg);
        out.flush();
    }

    private static boolean valid(String pkg) {
        return pkg!=null && pkg.length()<=255 && pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");
    }
}
