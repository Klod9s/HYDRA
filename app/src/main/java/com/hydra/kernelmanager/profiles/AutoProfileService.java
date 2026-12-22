// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.lang.Process;
import android.util.Log;
import com.hydra.kernelmanager.HydraApplication;
import com.hydra.kernelmanager.MainActivity;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.model.DeviceInfo;
import com.hydra.kernelmanager.root.RootController;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** UI owner of the opt-in session; all automatic writes run in the guarded root helper. */
public final class AutoProfileService extends Service {
    private static final String START="com.hydra.kernelmanager.AUTO_START",STOP="com.hydra.kernelmanager.AUTO_STOP";
    private static final String START_TILE="com.hydra.kernelmanager.AUTO_START_TILE";
    private static final String CHANNEL="automatic_profiles";
    private static final int NOTIFICATION=7401;
    private static volatile boolean active;
    private static volatile String status="Off";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService commands=Executors.newSingleThreadExecutor();
    private RootController root;
    private final java.util.concurrent.atomic.AtomicReference<Process> process=new java.util.concurrent.atomic.AtomicReference<>();
    private volatile BufferedWriter output;
    private volatile boolean closing,finishing;
    private boolean stopping,owned;
    private AutoProfileResume resume;
    private String sessionDevice;
    private final ProfileJournal journal=new ProfileJournal();
    // Only the command writer touches this flag.
    private boolean stopFailed;
    private SharedPreferences profiles,assignments,delaySettings;
    private final Runnable reloadDelay=()->sendDelay();
    private final SharedPreferences.OnSharedPreferenceChangeListener delayChanged=(prefs,key)->{
        if(AutoProfileSettings.APPLIED_TOAST.equals(key))return;
        main.removeCallbacks(reloadDelay);main.postDelayed(reloadDelay,150);
    };
    private static final long STOP_IDLE_TIMEOUT_MS=20000L;
    private final Runnable stopTimeout=()->finish("Error · stop timed out; current values retained",true);
    private void resetStopTimeout(){main.removeCallbacks(stopTimeout);main.postDelayed(stopTimeout,STOP_IDLE_TIMEOUT_MS);}
    private final Runnable reload=()->sendConfig();
    private final SharedPreferences.OnSharedPreferenceChangeListener changed=(prefs,key)->{
        main.removeCallbacks(reload);main.postDelayed(reload,150);
    };
    public static boolean isActive(){return active;}
    public static String status(){return status;}
    public static void start(Context context){
        androidx.core.content.ContextCompat.startForegroundService(context,new Intent(context,AutoProfileService.class).setAction(START));
    }
    static void startFromTile(Context context){
        androidx.core.content.ContextCompat.startForegroundService(context,
                new Intent(context,AutoProfileService.class).setAction(START_TILE));
    }
    public static void stop(Context context){
        context.startService(new Intent(context,AutoProfileService.class).setAction(STOP));
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onCreate(){
        super.onCreate();
        com.hydra.kernelmanager.root.SupportDiagnostics.event("Automatic profiles","Service created");
        Log.i("HydraProfiles","Profile service created pid="+android.os.Process.myPid());
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        String action=intent==null?null:intent.getAction();
        if(START_TILE.equals(action))AutoProfileTileService.startDelivered();
        Log.i("HydraProfiles","Service start action="+action+" flags="+flags+" owned="+owned);
        if(STOP.equals(action)){
            if(closing || finishing)return START_NOT_STICKY;
            if(!owned){
                // A Stop can arrive before the replacement service has claimed its journal.
                stopping=true;
                resume=new AutoProfileResume(this);
                finish("Off · restart cancelled",false);return START_NOT_STICKY;
            }
            if(!stopping)beginStop("Stopping…");
            return START_NOT_STICKY;
        }
        if(closing){
            if(START.equals(action) || START_TILE.equals(action)){
                try{
                    NotificationManager manager=getSystemService(NotificationManager.class);
                    manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Automatic profiles",NotificationManager.IMPORTANCE_LOW));
                    if(Build.VERSION.SDK_INT>=34)startForeground(NOTIFICATION,notification("Stopping…"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                    else startForeground(NOTIFICATION,notification("Stopping…"));
                    stopForeground(STOP_FOREGROUND_REMOVE);
                }catch(RuntimeException ignored){}
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if(stopping)return START_NOT_STICKY;
        if(owned)return START_STICKY;
        if(action!=null && !START.equals(action) && !START_TILE.equals(action))return START_NOT_STICKY;
        boolean restarting=action==null || (flags&(START_FLAG_RETRY|START_FLAG_REDELIVERY))!=0;
        return startSession(restarting,START_TILE.equals(action));
    }
    /** Used by both normal service starts and a task-removed callback delivered
     * to a newly recreated service before onStartCommand. */
    private int startSession(boolean restarting,boolean fromTile){
        if(closing || stopping)return START_NOT_STICKY;
        if(owned)return START_STICKY;
        try{
            NotificationManager manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Automatic profiles",NotificationManager.IMPORTANCE_LOW));
            manager.cancel(NOTIFICATION+1);
            if(Build.VERSION.SDK_INT>=34)startForeground(NOTIFICATION,notification("Starting…"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTIFICATION,notification("Starting…"));
            if(RestoreGate.busy())throw new IllegalStateException("Wait for backup restore to finish.");
            resume=new AutoProfileResume(this);
            if(new BackupStore(this).recoveryPending())throw new IllegalStateException("Backup recovery pending; restart HYDRA");
            root=((HydraApplication)getApplication()).rootController();
            sessionDevice=Build.DEVICE+" | "+DeviceInfo.read().kernel;
            Future<AutoProfileResume.Saved> prepared=ProfileJournal.submit(()->{
                if(restarting){
                    AutoProfileResume.Saved saved=resume.load(sessionDevice);
                    if(saved==null)Log.w("HydraProfiles","Recovery refused: "+resume.recoveryDiagnostic(sessionDevice));
                    return saved;
                }
                if(!resume.disable())throw new IllegalStateException("Could not initialize session journal");
                return null;
            });
            // A cold QS start does not require opening MainActivity or its root shell.
            // Reserve the same manual-tuning lock; the helper connects to root itself.
            if(!((restarting || fromTile)?root.beginAutomaticRecoveryMode():root.beginAutomaticMode()))
                throw new IllegalStateException("Root busy or pending edits");
            owned=true;active=true;
            try{startService(new Intent(this,ForegroundBridgeService.class));}catch(RuntimeException e){Log.w("HydraForegroundShare","Bridge unavailable",e);}
            update(restarting?"Recovering root profile session":"Starting root profile engine");
            profiles=getSharedPreferences("tuning_profiles_v1",MODE_PRIVATE);
            assignments=getSharedPreferences("app_profiles_v1",MODE_PRIVATE);
            profiles.registerOnSharedPreferenceChangeListener(changed);
            assignments.registerOnSharedPreferenceChangeListener(changed);
            delaySettings=AutoProfileSettings.preferences(this);
            delaySettings.registerOnSharedPreferenceChangeListener(delayChanged);
            int initialDelay=AutoProfileSettings.effectiveSeconds(this);
            AutoProfileConfig initial=config();
            if(!restarting && initial.assignments.isEmpty())throw new IllegalStateException("Assign at least one app in HYDRA first");
            String apk=getApplicationInfo().sourceDir;
            int pid=android.os.Process.myPid();long ticks=HelperProcessIdentity.readStartTime(pid);
            if(ticks<0)throw new IllegalStateException("Owner identity unavailable");
            ProfilePriority initialPriority=AutoProfileSettings.priority(this,initial.profiles);
            commands.execute(()->{
                try{
                    AutoProfileResume.Saved saved=prepared.get();
                    if(closing || finishing)return;
                    if(restarting && saved==null){
                        main.post(()->finish("Off · no valid same-boot session to resume",false));return;
                    }
                    if(saved!=null && !AutoProfileResume.compatible(saved.baseline,initial)){
                        main.post(()->finish("Error · Saved baseline does not match assigned settings",true));return;
                    }
                    launch(apk,pid,ticks,initial,initialDelay,initialPriority,saved);
                }catch(InterruptedException e){Thread.currentThread().interrupt();}
                catch(ExecutionException | RuntimeException e){
                    main.post(()->finish("Error · could not initialize session journal",true));
                }
            });
        }catch(RuntimeException e){finish("Error · "+e.getMessage(),true);return START_NOT_STICKY;}
        return START_STICKY;
    }
    private AutoProfileConfig config(){
        return new AutoProfileConfig(new ProfileStore(this).list(),new AppAssignments(this).list(),Build.DEVICE+" | "+DeviceInfo.read().kernel);
    }
    private void launch(String apk,int pid,long ticks,AutoProfileConfig initial,int delay,ProfilePriority priority,AutoProfileResume.Saved saved){
        try{
            String cmd="CLASSPATH="+quote(apk)+" exec /system/bin/app_process /system/bin --nice-name=hydra_root_helper "+
                    RootForegroundHelper.class.getName()+" "+pid+" "+ticks+
                    (saved==null?" 0 0":" "+saved.pid+" "+saved.ticks);
            Process child=new ProcessBuilder("su","-c",cmd).redirectErrorStream(true).start();
            process.set(child);
            if(closing || finishing){closeChild(process.getAndSet(null));return;}
            output=new BufferedWriter(new OutputStreamWriter(child.getOutputStream(),StandardCharsets.UTF_8));
            Thread reader=new Thread(()->read(child),"HydraRootStatus");reader.setDaemon(true);reader.start();
            output.write(RestorationGrace.command(delay));output.write(priority.command());output.flush();
            if(saved!=null){output.write("RESUME "+saved.baseline.encodeStored());output.write('\n');}
            initial.write(output);
        }catch(Exception e){
            main.post(()->finish("Error · root helper start failed",true));
            closeChild(process.getAndSet(null));
        }
    }
    // Called off the main thread. Closing stdin signals EOF even when su owns
    // the process and the app cannot signal it directly.
    static void closeChild(Process child){
        if(child==null)return;
        try{child.getOutputStream().close();}catch(IOException ignored){}
        try{child.destroyForcibly();}catch(RuntimeException ignored){}
        try{child.getInputStream().close();}catch(IOException ignored){}
        try{child.getErrorStream().close();}catch(IOException ignored){}
    }
    private static String quote(String s){return "'"+s.replace("'","'\\''")+"'";}
    private void read(Process child){
        try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))){
            String line;
            while((line=AutoProfileConfig.line(in))!=null && !closing){
                if(!line.startsWith("HYDRA_STATUS\t"))continue;
                String message=line.substring("HYDRA_STATUS\t".length());
                if(message.startsWith("BASELINE "))Log.i("HydraProfiles","Baseline received on status pipe; chars="+message.length());
                main.post(()->receive(message));
            }
        }catch(IOException e){if(!closing)Log.w("HydraProfiles","Status pipe read failed",e);}
        main.post(()->{if(!closing)finish("Error · root helper exited; current values retained",true);});
    }
    private void receive(String message){
        if(closing || finishing)return;
        if(message.startsWith("CHECK ")){
            ProfileHistory.receive(this,message.substring(6));
            return;
        }
        if(message.startsWith("FOREGROUND ")){
            if(!stopping)try{ForegroundBridgeService.observation(ForegroundObservation.parse(message.substring(11)));}
            catch(RuntimeException e){Log.w("HydraForegroundShare","Invalid helper observation",e);}
            return;
        }
        if(message.startsWith("BASELINE ")){
            try{
                String[] parts=message.split(" ",4);
                if(parts.length!=4)throw new IllegalArgumentException("Invalid baseline message");
                AutoProfileResume.Saved record=new AutoProfileResume.Saved(TuningProfile.decodeStored(parts[3]),
                        Integer.parseInt(parts[1]),Long.parseLong(parts[2]));
                if(!sessionDevice.equals(record.baseline.device))throw new IllegalArgumentException("Baseline device mismatch");
                // A recovered helper may need the ACK to finish restoring Normal.
                // Once stopping, STOP is already queued and no save may re-enable recovery.
                if(stopping){acknowledge(record.baseline.id);return;}
                ProfileJournal.execute(()->{
                    try{
                        if(!journal.commit(record.baseline.id,()->resume.save(record)))
                            throw new IllegalStateException("Could not save session baseline");
                        main.post(()->acknowledge(record.baseline.id));
                    }catch(RuntimeException e){
                        main.post(()->finish("Error · session baseline unavailable",true));
                    }
                });
            }catch(RuntimeException ex){finish("Error · session baseline unavailable",true);}
            return;
        }
        if(message.startsWith("PROFILE_APPLIED "))return; // Older helper compatibility.
        if(message.startsWith("STOPPED ")){finish("Off · "+message.substring(8),false);return;}
        if(message.startsWith("ERROR ")||message.startsWith("PAUSED "))ProfileHistory.blocked(this,message);
        if(message.startsWith("ERROR ")){finish("Error · "+message.substring(6),true);return;}
        if(stopping){resetStopTimeout();return;}
        update(message.startsWith("ACTIVE ")?"Active · "+message.substring(7):message);
    }
    private void acknowledge(String id){
        if(closing || finishing)return;
        commands.execute(()->{
            try{
                if(!stopFailed && !closing && !finishing && output!=null){
                    output.write("BASELINE_ACK "+id+"\n");output.flush();
                    Log.i("HydraProfiles","Baseline ACK flushed id="+id);
                }
            }catch(IOException ex){main.post(()->finish("Error · baseline acknowledgment failed",true));}
        });
    }
    private void sendConfig(){
        if(closing || stopping)return;
        try{
            AutoProfileConfig next=config();
            ProfilePriority priority=AutoProfileSettings.priority(this,next.profiles);
            commands.execute(()->{
                try{if(!closing && !finishing && output!=null){output.write(priority.command());next.write(output);}}
                catch(IOException e){main.post(()->finish("Error · configuration delivery failed",true));}
            });
            update("Updating assignments");
        }catch(RuntimeException e){
            beginStop("Stopping · Invalid assignments · "+e.getMessage());
        }
    }
    private void beginStop(String reason){
        stopping=true;
        main.removeCallbacks(reload);main.removeCallbacks(reloadDelay);
        ForegroundBridgeService.invalidate();
        stopService(new Intent(this,ForegroundBridgeService.class));
        Future<Boolean> revoked=ProfileJournal.submit(this::revoke);
        update(reason);resetStopTimeout();sendStop(revoked);
    }
    private void sendDelay(){
        if(closing || stopping)return;
        int seconds=AutoProfileSettings.effectiveSeconds(this);
        ProfilePriority priority=AutoProfileSettings.priority(this,new ProfileStore(this).list());
        commands.execute(()->{
            try{
                if(!closing && !finishing && output!=null){output.write(RestorationGrace.command(seconds));output.write(priority.command());output.flush();}
            }catch(IOException e){main.post(()->finish("Error · restoration delay delivery failed",true));}
        });
    }
    private boolean revoke(){
        try{return resume==null || resume.disable();}
        catch(RuntimeException e){Log.e("HydraProfiles","Resume revocation failed",e);return false;}
    }
    private void sendStop(Future<Boolean> revoked){
        commands.execute(()->{
            stopFailed=true;
            try{
                if(!revoked.get())throw new IllegalStateException("Resume revocation failed");
                if(!closing && !finishing && output!=null){
                    output.write("STOP\n");output.flush();stopFailed=false;
                }
            }catch(InterruptedException e){Thread.currentThread().interrupt();}
            catch(ExecutionException | RuntimeException e){main.post(()->finish("Error · could not revoke restart authorization",true));}
            catch(IOException e){main.post(()->finish("Error · stop delivery failed",true));}
        });
    }
    private void update(String next){
        if(!next.equals(status))com.hydra.kernelmanager.root.SupportDiagnostics.event("Automatic profiles",next);
        status=next;Log.i("HydraProfiles",next);
        AutoProfileTileService.requestSync();
        try{getSystemService(NotificationManager.class).notify(NOTIFICATION,notification(next));}catch(RuntimeException ignored){}
    }
    private Notification notification(String message){
        int flags=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),flags);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,AutoProfileService.class).setAction(STOP),flags);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_cpu).setContentTitle("HYDRA · App profiles")
                .setContentText(message).setOnlyAlertOnce(true).setOngoing(true).setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(open).addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build();
    }
    private void finish(String message,boolean error){
        if(closing || finishing)return;
        finishing=true;stopping=true;
        main.removeCallbacks(stopTimeout);
        ProfileJournal.execute(()->{
            boolean revoked=revoke();
            main.post(()->complete(revoked?message:"Error · could not revoke restart authorization",error || !revoked));
        });
    }
    private void complete(String message,boolean error){
        if(closing)return;
        com.hydra.kernelmanager.root.SupportDiagnostics.event("Automatic profiles",message);
        status=message;Log.i("HydraProfiles",message);release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if(error)try{
            getSystemService(NotificationManager.class).notify(NOTIFICATION+1,new Notification.Builder(this,CHANNEL)
                .setSmallIcon(R.drawable.ic_cpu).setContentTitle("HYDRA · App profiles stopped").setContentText(message).setAutoCancel(true).build());
        }catch(RuntimeException ignored){}
        stopSelf();
    }
    private void release(){
        if(closing)return;
        ForegroundBridgeService.invalidate();
        stopService(new Intent(this,ForegroundBridgeService.class));
        closing=true;active=false;main.removeCallbacks(reload);main.removeCallbacks(reloadDelay);main.removeCallbacks(stopTimeout);
        if(profiles!=null)profiles.unregisterOnSharedPreferenceChangeListener(changed);
        if(assignments!=null)assignments.unregisterOnSharedPreferenceChangeListener(changed);
        if(delaySettings!=null)delaySettings.unregisterOnSharedPreferenceChangeListener(delayChanged);
        Process child=process.getAndSet(null);
        // EOF tells the helper to terminate. Never wait on a pipe on the UI thread.
        if(child!=null){
            Thread cleanup=new Thread(()->closeChild(child),"HydraProfileClose");
            cleanup.setDaemon(true);cleanup.start();
        }
        commands.shutdownNow();
        if(owned && root!=null){owned=false;root.endAutomaticMode();root.refreshAfterAutomaticMode();}
        AutoProfileTileService.requestSync();
    }
    @Override public void onTaskRemoved(Intent rootIntent){
        Log.i("HydraProfiles","Recents task removed; foreground service remains owned="+owned);
        if(AutoProfileResume.recoverOnTaskRemoved(owned,stopping,closing)){
            // HyperOS can recreate this service for the pending task-removal
            // callback without first delivering a normal start command.
            // This is an existing system service callback, not a UI/boot launch.
            Log.i("HydraProfiles","Unowned task-removal callback; checking saved session");
            startSession(true,false);
        }
        super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy(){
        // A pending terminal revoke survives command shutdown on the journal queue.
        // Unexpected framework teardown must not erase a valid restart record.
        boolean preserve=owned && !stopping && !closing;
        if(!preserve && !closing && !finishing && resume!=null)
            ProfileJournal.execute(()->{if(!revoke())Log.e("HydraProfiles","Could not revoke resume record on destroy");});
        Log.i("HydraProfiles","Profile service destroyed; preserveRestart="+preserve);
        release();super.onDestroy();
    }
}
