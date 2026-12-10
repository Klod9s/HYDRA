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
    private long lastHeartbeat;
    private long lastQuery;
    private Object powerManager,windowManager;
    private Method interactive,keyguardLocked;
    private final java.util.concurrent.atomic.AtomicLong events=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicBoolean requested=new java.util.concurrent.atomic.AtomicBoolean();
    private final PrintStream out=new PrintStream(new FileOutputStream(FileDescriptor.out),true);
    private final ArrayBlockingQueue<String> statuses=new ArrayBlockingQueue<>(16);
    private RootAutoProfileEngine engine;
    private android.os.Handler main;
    private final java.util.concurrent.atomic.AtomicReference<String> latest=new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean delivery=new java.util.concurrent.atomic.AtomicBoolean();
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
            if(android.os.Looper.getMainLooper()==null)android.os.Looper.prepareMainLooper();
            RootForegroundHelper helper=new RootForegroundHelper();
            helper.main=new android.os.Handler(android.os.Looper.getMainLooper());
            helper.engine=new RootAutoProfileEngine(helper::status);
            helper.worker.setRemoveOnCancelPolicy(true);
            Thread watchdog=new Thread(()->{
                while(HelperProcessIdentity.matches(pid,ticks)){
                    try{Thread.sleep(3000);}catch(InterruptedException e){return;}
                }
                android.util.Log.w("HydraRootProfiles","Owner gone; exiting");
                System.exit(0);
            },"HydraOwnerWatch");watchdog.setDaemon(true);watchdog.start();
            Thread writer=new Thread(()->{
                try{while(true){helper.out.println("HYDRA_STATUS\t"+helper.statuses.take());helper.out.flush();}}
                catch(InterruptedException ignored){}
            },"HydraProfileStatus");writer.setDaemon(true);writer.start();
            helper.engine.start();
            helper.worker.execute(helper::query);
            helper.worker.scheduleWithFixedDelay(helper::safetyRead,2,2,TimeUnit.SECONDS);
            Thread reader=new Thread(()->{
                try(BufferedReader input=new BufferedReader(new InputStreamReader(System.in,java.nio.charset.StandardCharsets.UTF_8))){
                    String device=android.os.Build.DEVICE+" | "+System.getProperty("os.version","Unavailable");
                    String line;
                    while((line=AutoProfileConfig.line(input))!=null){
                        if("STOP".equals(line)){helper.main.post(()->helper.engine.stop());continue;}
                        if(line.startsWith("DELAY ")){
                            int seconds=RestorationGrace.parseCommand(line);
                            helper.main.post(()->helper.engine.setRestorationDelay(seconds));continue;
                        }
                        if(line.startsWith("PRIORITY ")){
                            ProfilePriority priority=ProfilePriority.parse(line);
                            helper.main.post(()->helper.engine.setPriority(priority));continue;
                        }
                        AutoProfileConfig cfg=AutoProfileConfig.read(input,line,device);
                        helper.main.post(()->helper.engine.configure(cfg));
                    }
                }catch(Exception e){android.util.Log.w("HydraRootProfiles","Config pipe: "+e.getClass().getSimpleName());}
                // Owner loss is not permission to keep tuning.
                System.exit(0);
            },"HydraProfileConfig");reader.setDaemon(true);reader.start();
            android.os.Looper.loop();
        } catch(Throwable e) {android.util.Log.e("HydraRootProfiles","Helper startup failed",e);} finally {System.exit(0);}
    }

    private void status(String message) {
        String safe=message.replace('\n',' ').replace('\r',' ');
        if(!statuses.offer(safe)){statuses.poll();statuses.offer(safe);}
    }
    private void deliver(String pkg) {
        if(!valid(pkg) || "com.android.systemui".equals(pkg))return;
        latest.set(pkg);
        if(delivery.compareAndSet(false,true))main.post(this::deliverLatest);
    }
    private void deliverLatest(){
        String pkg=latest.getAndSet(null);
        if(pkg!=null){if(pkg.isEmpty())engine.normal();else engine.foreground(pkg);}
        delivery.set(false);
        if(latest.get()!=null && delivery.compareAndSet(false,true))main.post(this::deliverLatest);
    }

    private void safetyRead() {
        long now=SystemClock.elapsedRealtime();
        if(now-lastHeartbeat>=10000) {
            lastHeartbeat=now;
            android.util.Log.i("HydraRootProfiles","Heartbeat pid="+android.os.Process.myPid()+" callbacks="+events.get());
        }
        if(now-lastQuery>=(registered?5000:1500))requestFresh();
    }

    // Screen state is checked in the privileged process too. A confirmed
    // screen-off/keyguard state uses normal values; failure to read it does not
    // manufacture a foreground package.
    private boolean locked() {
        try {
            if(powerManager==null) {
                IBinder service=(IBinder)Class.forName("android.os.ServiceManager")
                        .getMethod("checkService",String.class).invoke(null,"power");
                Class<?> type=Class.forName("android.os.IPowerManager");
                powerManager=Class.forName("android.os.IPowerManager$Stub")
                        .getMethod("asInterface",IBinder.class).invoke(null,service);
                interactive=type.getMethod("isInteractive");
            }
            if(Boolean.FALSE.equals(interactive.invoke(powerManager)))return true;
        }catch(Throwable ignored){powerManager=null;}
        try {
            if(windowManager==null) {
                IBinder service=(IBinder)Class.forName("android.os.ServiceManager")
                        .getMethod("checkService",String.class).invoke(null,"window");
                Class<?> type=Class.forName("android.view.IWindowManager");
                windowManager=Class.forName("android.view.IWindowManager$Stub")
                        .getMethod("asInterface",IBinder.class).invoke(null,service);
                keyguardLocked=type.getMethod("isKeyguardLocked");
            }
            return Boolean.TRUE.equals(keyguardLocked.invoke(windowManager));
        }catch(Throwable ignored){windowManager=null;return false;}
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
            android.util.Log.i("HydraRootProfiles","Task listener registered");
        } catch(Throwable e) {
            System.err.println("HYDRA_HELPER task listener unavailable: "+e.getClass().getSimpleName());
            if(listener!=null && unregister!=null && manager!=null) {
                try{unregister.invoke(manager,listener);}catch(Throwable ignored){}
            }
            listener=null;retryAt=SystemClock.elapsedRealtime()+30000;
        }
    }

    private void query() {
        lastQuery=SystemClock.elapsedRealtime();
        if(locked()){
            latest.set("");
            if(delivery.compareAndSet(false,true))main.post(this::deliverLatest);
            return;
        }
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
            android.util.Log.i("HydraRootProfiles","Foreground "+report+" callbacks="+events.get());
            lastReported=report;
        }
        deliver(pkg);
    }

    private static boolean valid(String pkg) {
        return pkg!=null && pkg.length()<=255 && pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");
    }
}
