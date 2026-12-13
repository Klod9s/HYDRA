package com.hydra.kernelmanager.profiles;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import com.hydra.companion.IForegroundCallback;
import com.hydra.companion.IForegroundSource;
import com.hydra.kernelmanager.advisor.CompanionTrust;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only bridge for an already-running profile session. Never starts root work. */
public final class ForegroundBridgeService extends Service {
    static final String PERMISSION="com.hydra.kernelmanager.permission.READ_FOREGROUND";
    static final String ONYX="com.onyx.perfmonitor";
    static final String READY="com.hydra.kernelmanager.FOREGROUND_READY";
    static final String STOPPED="com.hydra.kernelmanager.FOREGROUND_STOPPED";
    private static volatile ForegroundBridgeService instance;
    public static String diagnosticStatus(){
        ForegroundBridgeService bridge=instance;
        if(bridge==null)return "Not running";
        synchronized(bridge.lock){
            return "Running="+(!bridge.closed&&!bridge.sourceStopped)
                    +"; subscriber="+(bridge.subscriber!=null)
                    +"; observations="+bridge.updates+"; delivered callbacks="+bridge.callbacks;
        }
    }
    // Profile service and bridge lifecycle/observations run on the app main thread.
    // Keep the latest snapshot even if the root helper beats bridge onCreate.
    private static ForegroundObservation pendingObservation;
    private final Object lock=new Object();
    private final ExecutorService dispatch=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"HydraForegroundPublish");t.setDaemon(true);return t;
    });
    private final long generation=SystemClock.elapsedRealtimeNanos();
    private long sequence,delivered=-1,updates,callbacks;
    private ForegroundObservation latest;
    private IForegroundCallback subscriber;
    private IBinder.DeathRecipient death;
    private boolean queued,closed,sourceStopped;
    private final IForegroundSource.Stub endpoint=new IForegroundSource.Stub(){
        @Override public int protocolVersion(){enforcePeer();return 1;}
        @Override public void subscribe(IForegroundCallback callback){
            enforcePeer();
            if(callback==null)throw new IllegalArgumentException("Missing callback");
            synchronized(lock){
                if(closed||sourceStopped||!AutoProfileService.isActive())throw new IllegalStateException("Profile source inactive");
                removeLocked();
                IBinder token=callback.asBinder();
                death=()->{synchronized(lock){if(subscriber!=null&&subscriber.asBinder()==token)removeLocked();}};
                try{token.linkToDeath(death,0);}catch(RemoteException e){death=null;return;}
                subscriber=callback;delivered=-1;queueLocked();
            }
        }
        @Override public void unsubscribe(IForegroundCallback callback){
            enforcePeer();
            synchronized(lock){if(subscriber!=null&&callback!=null&&subscriber.asBinder().equals(callback.asBinder()))removeLocked();}
        }
    };
    private void enforcePeer(){
        String[] packages=getPackageManager().getPackagesForUid(Binder.getCallingUid());
        if(packages==null||packages.length!=1||!ONYX.equals(packages[0])
                ||checkCallingPermission(PERMISSION)!=PackageManager.PERMISSION_GRANTED
                ||!CompanionTrust.trusted(this,ONYX))throw new SecurityException("Trusted ONYX required");
    }
    @Override public void onCreate(){
        super.onCreate();instance=this;
        ForegroundObservation initial=pendingObservation;
        if(initial==null)initial=new ForegroundObservation(0,-1,"",false,false,false);
        accept(initial,true);
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(!AutoProfileService.isActive()){stopSelf();return START_NOT_STICKY;}
        synchronized(lock){
            sourceStopped=false;
            // A restarted helper can report before this start reaches an existing bridge.
            if(pendingObservation!=null && pendingObservation!=latest)accept(pendingObservation,false);
        }
        sendBroadcast(new Intent(READY).setPackage(ONYX),PERMISSION);
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent){return endpoint;}
    static void observation(ForegroundObservation observation){
        if(!AutoProfileService.isActive())return;
        pendingObservation=observation;
        ForegroundBridgeService bridge=instance;
        if(bridge!=null)bridge.accept(observation,false);
    }
    private void accept(ForegroundObservation observation,boolean lifecycle){
        synchronized(lock){
            if(closed||(!lifecycle&&(sourceStopped||!AutoProfileService.isActive())))return;
            if(latest!=null&&observation.observedMs<latest.observedMs)return;
            updates++;
            // Preserve valid heartbeats for ONYX freshness and always send lifecycle changes.
            boolean redundant=!lifecycle && observation.repeatsInvalid(latest);
            latest=observation;
            if(!redundant){sequence++;queueLocked();}
        }
    }
    private void queueLocked(){
        if(queued||closed||subscriber==null||latest==null||delivered==sequence)return;
        queued=true;dispatch.execute(this::drain);
    }
    private void drain(){
        for(;;){
            IForegroundCallback target;ForegroundObservation value;long seq;
            synchronized(lock){
                if(closed||subscriber==null||latest==null||delivered==sequence){queued=false;return;}
                target=subscriber;value=latest;seq=sequence;delivered=seq;
            }
            try{
                target.onObservation(generation,seq,value.observedMs,value.displayId,value.pkg,
                        value.valid,value.interactive,value.locked);
                synchronized(lock){callbacks++;}
            }catch(RemoteException|RuntimeException e){
                synchronized(lock){if(subscriber==target)removeLocked();}
            }
        }
    }
    private void removeLocked(){
        if(subscriber!=null&&death!=null)try{subscriber.asBinder().unlinkToDeath(death,0);}catch(RuntimeException ignored){}
        subscriber=null;death=null;delivered=-1;
    }
    private static ForegroundObservation invalidObservation(){
        return new ForegroundObservation(SystemClock.elapsedRealtime(),-1,"",false,false,false);
    }
    static void invalidate(){
        pendingObservation=null;
        ForegroundBridgeService bridge=instance;
        if(bridge!=null){
            synchronized(bridge.lock){if(bridge.sourceStopped)return;bridge.sourceStopped=true;}
            bridge.accept(invalidObservation(),true);
            // Lifecycle only: drop the binding even if the final callback is coalesced.
            bridge.sendBroadcast(new Intent(STOPPED).setPackage(ONYX),PERMISSION);
        }
    }
    @Override public void onDestroy(){
        synchronized(lock){
            closed=true;removeLocked();
            com.hydra.kernelmanager.root.SupportDiagnostics.event("Foreground bridge","Stopped; observations="+updates+"; callbacks="+callbacks);
            Log.i("HydraForegroundShare","Stopped observations="+updates+" callbacks="+callbacks);
        }
        // invalidate() owns session cleanup. A new session may already have a pending value.
        if(instance==this)instance=null;
        dispatch.shutdownNow();super.onDestroy();
    }
}
