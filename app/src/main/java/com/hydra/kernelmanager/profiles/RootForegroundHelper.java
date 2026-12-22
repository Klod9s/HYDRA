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
    private long lastSafety=-1;
    private long queryCount,eventQueries,safetyQueries,duplicateReports,publishedReports,dumpReads,maxQueryMs,maxEventWaitMs;
    private Object powerManager,windowManager;
    private Method interactive,keyguardLocked;
    private synchronized long eventCount(){return gate.revision();}
    private final ForegroundQueryGate gate=new ForegroundQueryGate();
    private final PrintStream out=new PrintStream(new FileOutputStream(FileDescriptor.out),true);
    private final ArrayBlockingQueue<String> statuses=new ArrayBlockingQueue<>(16);
    private final java.util.concurrent.atomic.AtomicReference<String> sharedObservation=new java.util.concurrent.atomic.AtomicReference<>();
    private final Semaphore statusWake=new Semaphore(0);
    private boolean screenKnown,screenInteractive,keyguardKnown,screenLocked;
    private volatile int stableLockedCycles;
    private int stableForegroundCycles;
    private RootAutoProfileEngine engine;
    private android.os.Handler main;
    private boolean deliveryPosted;
    private Object manager,listener;
    private IBinder binder;
    private Method focused,unregister;
    private ScheduledFuture<?> pending;
    private boolean registered;
    private long retryAt;

    public static void main(String[] args) {
        if (android.os.Process.myUid()!=0 || args.length!=4) {System.err.println("HYDRA_HELPER invalid uid/args");return;}
        try {
            int pid=Integer.parseInt(args[0]);long ticks=Long.parseLong(args[1]);
            if (!HelperProcessIdentity.matches(pid,ticks)) {System.err.println("HYDRA_HELPER owner identity mismatch");return;}
            int previousPid=Integer.parseInt(args[2]);long previousTicks=Long.parseLong(args[3]);
            // Wait for the former owner's helper to exit; never kill an arbitrary PID
            // or overlap two writers. A stuck previous helper makes recovery fail closed.
            if(previousPid>0){
                long deadline=SystemClock.elapsedRealtime()+6000;
                while(HelperProcessIdentity.matches(previousPid,previousTicks) && SystemClock.elapsedRealtime()<deadline)
                    Thread.sleep(50);
                if(HelperProcessIdentity.matches(previousPid,previousTicks))throw new IOException("Previous helper still alive");
            }
            if(!HelperProcessIdentity.matches(pid,ticks))return;
            if(android.os.Looper.getMainLooper()==null)android.os.Looper.prepareMainLooper();
            RootForegroundHelper helper=new RootForegroundHelper();
            helper.main=new android.os.Handler(android.os.Looper.getMainLooper());
            int helperPid=android.os.Process.myPid();
            long helperTicks=HelperProcessIdentity.readStartTime(helperPid);
            if(helperTicks<0)throw new IOException("Helper identity unavailable");
            helper.engine=new RootAutoProfileEngine(helper::status,baseline->
                    helper.status("BASELINE "+helperPid+" "+helperTicks+" "+baseline.encodeStored()));
            helper.worker.setRemoveOnCancelPolicy(true);
            Thread watchdog=new Thread(()->{
                while(HelperProcessIdentity.matches(pid,ticks)){
                    try{Thread.sleep(3000);}catch(InterruptedException e){return;}
                }
                android.util.Log.w("HydraRootProfiles","Owner gone; exiting");
                System.exit(0);
            },"HydraOwnerWatch");watchdog.setDaemon(true);watchdog.start();
            Thread writer=new Thread(()->{
                try{while(true){
                    helper.statusWake.acquire();
                    String message=helper.statuses.poll();
                    if(message==null)message=helper.sharedObservation.getAndSet(null);
                    if(message==null)continue;
                    boolean baseline=message.startsWith("BASELINE ");
                    if(baseline)android.util.Log.i("HydraRootProfiles","Baseline pipe write started; chars="+message.length());
                    helper.out.println("HYDRA_STATUS\t"+message);helper.out.flush();
                    if(helper.out.checkError())android.util.Log.w("HydraRootProfiles","Status pipe write failed");
                    else if(baseline)android.util.Log.i("HydraRootProfiles","Baseline pipe write flushed");
                }}
                catch(InterruptedException ignored){}
            },"HydraProfileStatus");writer.setDaemon(true);writer.start();
            helper.engine.start();
            helper.requestFresh();
            helper.worker.scheduleWithFixedDelay(helper::safetyRead,2,2,TimeUnit.SECONDS);
            Thread reader=new Thread(()->{
                try(BufferedReader input=new BufferedReader(new InputStreamReader(System.in,java.nio.charset.StandardCharsets.UTF_8))){
                    String device=android.os.Build.DEVICE+" | "+System.getProperty("os.version","Unavailable");
                    String line;
                    while((line=AutoProfileConfig.line(input))!=null){
                        if("STOP".equals(line)){helper.main.post(()->helper.engine.stop());continue;}
                        if(line.startsWith("RESUME ")){
                            TuningProfile baseline=TuningProfile.decodeStored(line.substring(7));
                            helper.main.post(()->helper.engine.resumeBaseline(baseline));continue;
                        }
                        if(line.startsWith("BASELINE_ACK ")){
                            String id=line.substring(13);
                            android.util.Log.i("HydraRootProfiles","Baseline ACK received on config pipe id="+id);
                            helper.main.post(()->helper.engine.ackBaseline(id));continue;
                        }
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
                android.util.Log.w("HydraRootProfiles","Owner config pipe closed; exiting");
                System.exit(0);
            },"HydraProfileConfig");reader.setDaemon(true);reader.start();
            android.os.Looper.loop();
        } catch(Throwable e) {android.util.Log.e("HydraRootProfiles","Helper startup failed",e);} finally {System.exit(0);}
    }

    private void status(String message) {
        String safe=message.replace('\n',' ').replace('\r',' ');
        // Diagnostic observations must not evict baseline or lifecycle messages.
        if(safe.startsWith("CHECK ") && statuses.remainingCapacity()<4)return;
        if(!statuses.offer(safe)){statuses.poll();statuses.offer(safe);}
        statusWake.release();
    }
    private synchronized void publish(String pkg,long sequence){
        if(!gate.offer(pkg,sequence)){duplicateReports++;return;}
        publishedReports++;
        if(!deliveryPosted){deliveryPosted=true;main.post(this::deliverLatest);}
    }

    private void deliverLatest(){
        String pkg;
        synchronized(this){
            deliveryPosted=false;
            pkg=gate.take();
        }
        if(pkg==null)return;
        if(pkg.isEmpty())engine.normal();else engine.foreground(pkg);
    }

    private void safetyRead() {
        long now=SystemClock.elapsedRealtime();
        if(now-lastHeartbeat>=30000) {
            lastHeartbeat=now;
            android.util.Log.i("HydraRootProfiles","Heartbeat pid="+android.os.Process.myPid()+" callbacks="+eventCount()
                    +" queries="+queryCount+" eventQueries="+eventQueries+" safetyQueries="+safetyQueries
                    +" published="+publishedReports+" duplicates="+duplicateReports+" dumpReads="+dumpReads
                    +" maxQueryMs="+maxQueryMs+" maxEventWaitMs="+maxEventWaitMs);
        }
        boolean screenOffOrLocked=screenKnown && (!screenInteractive || screenLocked);
        int lockedCount=stableLockedCycles;
        long lockedInterval=lockedCount<2?3000:(lockedCount<4?6000:12000);
        long interval=screenOffOrLocked?lockedInterval:(registered?5000:1500);
        if(lastSafety<0 || now-lastSafety>=interval)requestFresh();
    }

    // Screen state is checked in the privileged process too. A confirmed
    // screen-off/keyguard state uses normal values; failure to read it does not
    // manufacture a foreground package.
    private boolean locked() {
        screenKnown=false;keyguardKnown=false;screenInteractive=false;screenLocked=false;
        try {
            if(powerManager==null) {
                IBinder service=(IBinder)Class.forName("android.os.ServiceManager")
                        .getMethod("checkService",String.class).invoke(null,"power");
                Class<?> type=Class.forName("android.os.IPowerManager");
                powerManager=Class.forName("android.os.IPowerManager$Stub")
                        .getMethod("asInterface",IBinder.class).invoke(null,service);
                interactive=type.getMethod("isInteractive");
            }
            Object state=interactive.invoke(powerManager);
            screenKnown=state instanceof Boolean;screenInteractive=Boolean.TRUE.equals(state);
            if(Boolean.FALSE.equals(state))return true;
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
            Object state=keyguardLocked.invoke(windowManager);
            keyguardKnown=state instanceof Boolean;screenLocked=Boolean.TRUE.equals(state);
            return screenLocked;
        }catch(Throwable ignored){windowManager=null;return false;}
    }

    private synchronized void requestFresh(){
        gate.safety();scheduleWake();
    }

    private synchronized void changed(){
        stableLockedCycles=0;
        gate.event(SystemClock.elapsedRealtime());scheduleWake();
    }

    // One scheduled wake at most. A wake re-evaluates the deadline instead of
    // canceling/recreating a Future for every framework callback.
    private void scheduleWake(){
        if(pending!=null)return;
        long delay=gate.delay(SystemClock.elapsedRealtime());
        if(delay>=0)pending=worker.schedule(this::runWake,delay,TimeUnit.MILLISECONDS);
    }

    private void runWake(){
        ForegroundQueryGate.Read read;
        synchronized(this){
            pending=null;read=gate.begin(SystemClock.elapsedRealtime());
            if(read==null){scheduleWake();return;}
        }
        long started=SystemClock.elapsedRealtime();
        queryCount++;
        if(read.event){eventQueries++;maxEventWaitMs=Math.max(maxEventWaitMs,read.eventWaitMs);}
        if(read.safety){safetyQueries++;lastSafety=started;}
        try{query(read.safety);}
        catch(RuntimeException e){shared("",false);android.util.Log.w("HydraRootProfiles","Foreground query failed",e);}
        finally{
            long now=SystemClock.elapsedRealtime();
            maxQueryMs=Math.max(maxQueryMs,now-started);
            synchronized(this){gate.finish(now);scheduleWake();}
        }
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

    // Worker-only. Cache members, never task instances. Keep topActivity
    // independent of optional display metadata on vendor implementations.
    private java.lang.reflect.Field topActivity,displayId,configuration,windowConfiguration;
    private Method windowingMode;

    private Class<?> taskType,configType,windowType;

    private boolean defaultFullscreen(Object task) throws ReflectiveOperationException {
        if(displayId==null)displayId=taskType.getField("displayId");
        if(displayId.getInt(task)!=0)return false;
        if(configuration==null)configuration=taskType.getField("configuration");
        Object config=configuration.get(task);
        if(configType!=config.getClass()){
            windowConfiguration=config.getClass().getField("windowConfiguration");
            configType=config.getClass();
        }
        Object window=windowConfiguration.get(config);
        if(windowType!=window.getClass()){
            windowingMode=window.getClass().getMethod("getWindowingMode");
            windowType=window.getClass();
        }
        return Integer.valueOf(1).equals(windowingMode.invoke(window));
    }

    private void query(boolean safety) {
        long sequence=eventCount();
        if(locked()){
            stableForegroundCycles=0;
            if(stableLockedCycles<10)stableLockedCycles++;
            shared("",false);
            publish("",sequence);
            return;
        }
        stableLockedCycles=0;
        String pkg="";
        boolean defaultFullscreen=false;
        try {
            connect();register();
            Object task=focused.invoke(manager);
            if(task!=null) {
                if(taskType!=task.getClass()){
                    topActivity=task.getClass().getField("topActivity");
                    taskType=task.getClass();
                    displayId=configuration=null;
                }
                Object top=topActivity.get(task);
                if(top instanceof ComponentName) pkg=((ComponentName)top).getPackageName();
                // Only a positively identified default-display fullscreen task is shareable.
                try{
                    defaultFullscreen=defaultFullscreen(task);
                }catch(Throwable ignored){}
            }
        } catch(Throwable e) {System.err.println("HYDRA_HELPER structured query: "+e.getClass().getSimpleName());}
        String structured=pkg;
        String transport=registered?"EVENT":"STRUCTURED";
        long now=SystemClock.elapsedRealtime();
        boolean stable=valid(pkg) && pkg.equals(lastStructured);
        lastStructured=pkg;
        if(!stable || !registered)stableForegroundCycles=0;
        else if(safety && stableForegroundCycles<10)stableForegroundCycles++;
        // Independent cross-check belongs to the periodic safety read, not
        // every foreground callback. Invalid structured results still fall back immediately.
        long crossCheckMs=!registered?4000:(stableForegroundCycles<3?4000:(stableForegroundCycles<6?8000:15000));
        if(safety && stable && now-lastIndependent>=crossCheckMs && eventCount()==sequence) {
            lastIndependent=now;dumpReads++;
            String checked=activities.readPackage();
            if(eventCount()==sequence && valid(checked) && !"com.android.systemui".equals(checked)) {
                if(!pkg.equals(checked)) {pkg=checked;transport="ACTIVITY_BINDER";stableForegroundCycles=0;}
            }
        }
        if(!valid(pkg) || "com.android.systemui".equals(pkg)) {
            try{dumpReads++;pkg=activities.readPackage();transport="ACTIVITY_BINDER";}catch(Throwable ignored){pkg="";}
        }
        if(!valid(pkg) || "com.android.systemui".equals(pkg)) {
            try{dumpReads++;pkg=dump.readPackage();transport="WINDOW_BINDER";}catch(Throwable ignored){pkg="";}
        }
        if(!valid(pkg)) pkg="";
        String report=transport+":"+(pkg.isEmpty()?"unknown":pkg);
        if(!report.equals(lastReported)) {
            android.util.Log.i("HydraRootProfiles","Foreground "+report+" callbacks="+eventCount());
            lastReported=report;
        }
        boolean usable=ForegroundObservation.packageName(pkg);
        boolean eligible=usable&&defaultFullscreen&&screenKnown&&screenInteractive&&keyguardKnown&&!screenLocked
                &&pkg.equals(structured);
        // Commit both decisions against one event revision. No Binder calls under this lock.
        synchronized(this){
            boolean consistent=gate.revision()==sequence;
            if(consistent && usable)publish(pkg,sequence);
            shared(pkg,eligible&&consistent,eligible&&!consistent);
        }
    }

    // Only the serialized query worker publishes observations.
    private ForegroundObservation previousObservation;
    private void shared(String pkg,boolean valid){shared(pkg,valid,false);}
    private void shared(String pkg,boolean valid,boolean transientUnknown){
        // -2 explicitly marks an event race on a verified default-display fullscreen task.
        // -1 remains hard invalid (lock, unknown display, query failure, etc.).
        ForegroundObservation observation=new ForegroundObservation(SystemClock.elapsedRealtime(),valid?0:transientUnknown?-2:-1,
                valid?pkg:"",valid,screenKnown&&screenInteractive,keyguardKnown&&screenLocked);
        // Preserve valid heartbeats for ONYX and transitions between invalid states.
        if(observation.repeatsInvalid(previousObservation))return;
        previousObservation=observation;
        // Coalesce on the existing status writer. Never block profile evaluation
        // and never evict baseline/status records to make room for observations.
        if(sharedObservation.getAndSet("FOREGROUND "+observation.encode())==null)statusWake.release();
    }

    private static boolean valid(String pkg) {
        return ForegroundObservation.wellFormed(pkg);
    }
}
