// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.app.*;
import android.content.*;
import android.os.*;
import com.hydra.kernelmanager.HydraApplication;
import com.hydra.kernelmanager.MainActivity;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.model.DeviceInfo;
import com.hydra.kernelmanager.root.*;
import java.util.Map;

/** Opt-in, non-sticky app switching. Uses the same serialized root controller as the UI. */
public final class AutoProfileService extends Service {
    private static final String START="com.hydra.kernelmanager.AUTO_START";
    private static final String STOP="com.hydra.kernelmanager.AUTO_STOP";
    private static final String CHANNEL="automatic_profiles";
    private static final int NOTIFICATION=7401;
    private static volatile boolean active;
    private static volatile String status="Off";
    private final Handler main=new Handler(Looper.getMainLooper());
    private ForegroundProbe probe;
    private RootController root;
    private AutoProfilePlan plan;
    private volatile boolean owned;
    private boolean inFlight,stopping,ending,reloading;
    private int configVersion;
    private String failure;
    private TuningProfile desired,applied;
    private String lastPackage;
    private SharedPreferences profilePrefs,assignmentPrefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener changed=(prefs,key)->
            main.post(()->{
                if(!owned || ending || stopping) return;
                configVersion++;
                reloading=true;
                if(plan!=null) desired=plan.fallback;
                updateStatus("Updating assignments");
                pump();
            });

    public static boolean isActive() { return active; }
    public static String status() { return status; }
    public static void start(Context context) {
        Intent intent=new Intent(context,AutoProfileService.class).setAction(START);
        androidx.core.content.ContextCompat.startForegroundService(context,intent);
    }
    public static void stop(Context context) {
        context.startService(new Intent(context,AutoProfileService.class).setAction(STOP));
    }

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent==null) { stopSelf(); return START_NOT_STICKY; }
        if (STOP.equals(intent.getAction())) {
            if (!owned) stopSelf();
            else {
                stopping=true; reloading=false; if(plan!=null) desired=plan.fallback;
                updateStatus("Stopping · restoring normal values");
                pump();
            }
            return START_NOT_STICKY;
        }
        if (!START.equals(intent.getAction()) || owned || ending) return START_NOT_STICKY;
        try {
            NotificationManager manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Automatic profiles",NotificationManager.IMPORTANCE_LOW));
            manager.cancel(NOTIFICATION+1);
            if (Build.VERSION.SDK_INT>=34)
                startForeground(NOTIFICATION,notification("Starting…"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTIFICATION,notification("Starting…"));
            root=((HydraApplication)getApplication()).rootController();
            if (!root.beginAutomaticMode()) throw new IllegalStateException("Root is busy or pending edits exist.");
            owned=true; active=true;
            profilePrefs=getSharedPreferences("tuning_profiles_v1",MODE_PRIVATE);
            assignmentPrefs=getSharedPreferences("app_profiles_v1",MODE_PRIVATE);
            profilePrefs.registerOnSharedPreferenceChangeListener(changed);
            assignmentPrefs.registerOnSharedPreferenceChangeListener(changed);
            loadAssignments();
        } catch (RuntimeException e) {
            abort(e.getMessage()==null?"Could not start automatic profiles.":e.getMessage());
        }
        return START_NOT_STICKY;
    }

    private void loadAssignments() {
        if(!owned || ending) return;
        if(stopping) {finish("Off · normal values",false);return;}
        if(probe!=null){probe.close();probe=null;}
        plan=null;desired=null;applied=null;lastPackage=null;
        reloading=false;
        final int version=configVersion;
        try {
            java.util.List<TuningProfile> saved=new ProfileStore(this).list();
            Map<String,String> assignments=new AppAssignments(this).list();
            if(assignments.isEmpty()) {finish("Off · no assigned apps",false);return;}
            String device=Build.DEVICE+" | "+DeviceInfo.read().kernel;
            java.util.Set<String> keys=AutoProfilePlan.assignedKeys(saved,assignments,device);
            java.util.EnumSet<HardwareSnapshot.Page> pages=java.util.EnumSet.noneOf(HardwareSnapshot.Page.class);
            for(String key:keys) pages.add(TuningProfile.page(key));
            inFlight=true;
            if(!root.prepareProfilePages(pages,snapshot->{
                inFlight=false;
                if(!owned || ending) return;
                if(failure!=null){pump();return;}
                if(stopping){finish("Off",false);return;}
                if(version!=configVersion){loadAssignments();return;}
                try {
                    if(snapshot==null) throw new IllegalStateException("Could not capture current settings.");
                    Map<String,String> baseline=new java.util.LinkedHashMap<>();
                    for(String key:keys) baseline.put(key,RootController.batchValue(snapshot,key));
                    plan=AutoProfilePlan.fromBaseline(saved,assignments,device,getPackageName(),baseline);
                    applied=plan.fallback;
                    android.util.Log.i("HydraProfiles","Loaded "+assignments.size()+" app assignments, "+keys.size()+" settings");
                    updateStatus("Waiting for foreground app");
                    probe=new ForegroundProbe(this,main,new ForegroundProbe.Listener(){
                        @Override public void onPackage(String pkg,String transport){observe(pkg,transport);}
                        @Override public void onFailure(String reason){abort(reason);}
                    });
                }catch(RuntimeException e){abort(e.getMessage()==null?"Could not capture current settings.":e.getMessage());}
            })){inFlight=false;abort("Could not read current settings.");}
        }catch(RuntimeException e){inFlight=false;abort(e.getMessage()==null?"Could not load app profiles.":e.getMessage());}
    }

    private void observe(String pkg,String transport) {
        if (!owned || ending || plan==null) return;
        if (stopping || reloading || failure!=null) { pump(); return; }
        PowerManager power=getSystemService(PowerManager.class);
        KeyguardManager keyguard=getSystemService(KeyguardManager.class);
        if(power==null || keyguard==null) return;
        boolean locked=!power.isInteractive() || keyguard.isKeyguardLocked();
        TuningProfile next=locked?plan.fallback:plan.forPackage(pkg);
        if(!pkg.equals(lastPackage) || !AutoProfilePlan.sameValues(desired,next)) {
            android.util.Log.i("HydraProfiles","Foreground "+pkg+" via "+transport+" → "+next.name);
            lastPackage=pkg; desired=next;
        }
        pump();
    }

    private final Runnable retryPump=()->pump();

    private void pump() {
        if (ending || inFlight) return;
        if (failure!=null) { finish("Stopped · "+failure,true); return; }
        if (!owned || plan==null || desired==null) return;
        RootController.State state=root.state().getValue();
        if (state==null || !state.connected) { abort("Root disconnected."); return; }
        if (state.busy) {main.removeCallbacks(retryPump);main.postDelayed(retryPump,250);return;}
        if (state.snapshot==null) { abort("Kernel state needs a manual refresh."); return; }
        if (AutoProfilePlan.sameValues(applied,desired)) {
            if (stopping) finish("Off · normal values",false);
            else if(reloading) loadAssignments();
            else updateStatus("Active · "+desired.name);
            return;
        }
        final TuningProfile target=desired;
        inFlight=true;
        updateStatus("Applying "+target.name);
        if (!root.prepareProfile(target,snapshot->preflight(target,snapshot))) {
            inFlight=false; abort("Could not read profile settings.");
        }
    }

    private void preflight(TuningProfile target,HardwareSnapshot snapshot) {
        if (!owned || ending) return;
        if (failure!=null || !AutoProfilePlan.sameValues(target,desired)) {
            inFlight=false; pump(); return;
        }
        RootController.State state=root.state().getValue();
        if (snapshot==null || state==null || state.snapshot!=snapshot || !state.connected) {
            inFlight=false; abort("Profile preflight failed."); return;
        }
        for (Map.Entry<String,String> e:target.values.entrySet()) {
            String key=e.getKey();
            if (key.equals(GpuLimitTransaction.PATH+"/min_freq") || key.equals(GpuLimitTransaction.PATH+"/max_freq")) {
                if (!RootController.batchGpuFrequencyAllowed(snapshot,Long.parseLong(e.getValue()))) {
                    inFlight=false; abort("GPU frequency exceeds the reported maximum."); return;
                }
            }
        }
        ProfilePlanner.Review review=ProfilePlanner.review(snapshot,target);
        if (!review.blocked.isEmpty()) {
            inFlight=false; abort("Incompatible setting in "+target.name+"."); return;
        }
        if (review.changes.isEmpty()) { verify(target); return; }
        if (!root.runAutomaticBatch(snapshot,review.changes,success->{
            if (!owned || ending) return;
            if (!success) { inFlight=false; abort("Profile write or verification failed."); return; }
            if (failure!=null) { inFlight=false; pump(); return; }
            verify(target);
        })) {
            inFlight=false; abort("Profile could not be applied.");
        }
    }

    private void verify(TuningProfile target) {
        if (!root.verifyProfileForLaunch(target,success->{
            if (!owned || ending) return;
            inFlight=false;
            if (!success) { abort("Profile verification failed."); return; }
            applied=target;
            updateStatus("Active · "+target.name);
            android.util.Log.i("HydraProfiles","Verified profile "+target.name);
            pump();
        })) {
            inFlight=false; abort("Profile read-back unavailable.");
        }
    }

    private void abort(String reason) {
        if (ending) return;
        if (failure==null) failure=reason;
        if (!inFlight) finish("Stopped · "+failure,true);
    }

    private void updateStatus(String next) {
        if (next.equals(status)) return;
        status=next;
        try { getSystemService(NotificationManager.class).notify(NOTIFICATION,notification(next)); }
        catch (RuntimeException ignored) {}
    }

    private Notification notification(String message) {
        int flags=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),flags);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,AutoProfileService.class).setAction(STOP),flags);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_cpu)
                .setContentTitle("HYDRA · Automatic profiles").setContentText(message)
                .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build();
    }

    private void finish(String message,boolean failed) {
        if (ending) return;
        ending=true;
        status=message;
        release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (failed) {
            android.util.Log.w("HydraProfiles",message);
            try {
                PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
                Notification notice=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_cpu)
                        .setContentTitle("HYDRA · Automatic switching stopped").setContentText(message)
                        .setStyle(new Notification.BigTextStyle().bigText(message)).setAutoCancel(true)
                        .setContentIntent(open).build();
                getSystemService(NotificationManager.class).notify(NOTIFICATION+1,notice);
            } catch (RuntimeException ignored) {}
        }
        stopSelf();
    }

    private void release() {
        boolean wasOwned=owned;
        owned=false; active=false;
        main.removeCallbacks(retryPump);
        if (profilePrefs!=null) profilePrefs.unregisterOnSharedPreferenceChangeListener(changed);
        if (assignmentPrefs!=null) assignmentPrefs.unregisterOnSharedPreferenceChangeListener(changed);
        if (probe!=null) probe.close();
        if (wasOwned && root!=null) root.endAutomaticMode();
    }

    @Override public void onDestroy() {
        if (!ending) {
            status="Stopped · current kernel values retained";
            ending=true;
        }
        release();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
