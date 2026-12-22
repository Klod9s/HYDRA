// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.app.*;
import android.content.Intent;
import android.os.*;
import androidx.lifecycle.Observer;
import com.hydra.kernelmanager.HydraApplication;
import com.hydra.kernelmanager.MainActivity;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.*;

/** One-shot boot job. Shares the normal root owner; never runs alongside app profiles. */
public final class BootProfileService extends Service {
    private static final int NOTIFICATION=7403;
    private static final String CHANNEL="boot_profile";
    private final Handler main=new Handler(Looper.getMainLooper());
    private RootController root;
    private BootProfileSettings settings;
    private TuningProfile profile;
    private ZramBootSettings zram;
    private ZramSwap.Target swap;
    private int boot=-1;
    private boolean started,owned,connecting,operation,coresVerified;
    private volatile boolean finished,destroyed;
    private final Runnable start=this::apply;
    private final Observer<RootController.State> connection=this::connected;

    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(started)return START_NOT_STICKY;
        started=true;
        settings=new BootProfileSettings(this);
        try{
            NotificationManager manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Apply on boot",NotificationManager.IMPORTANCE_LOW));
            Intent open=new Intent(this,MainActivity.class);
            Notification notification=new Notification.Builder(this,CHANNEL)
                    .setSmallIcon(R.drawable.ic_hydra_tile).setContentTitle("HYDRA · Apply on boot")
                    .setContentText("Checking boot settings").setOngoing(true)
                    .setContentIntent(PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build();
            if(Build.VERSION.SDK_INT>=34)startForeground(NOTIFICATION,notification,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTIFICATION,notification);
            zram=new ZramBootSettings(this);
            swap=zram.claim();
            profile=settings.claim();
            boot=settings.bootCount();
            if(profile==null&&swap==null){finish(null);return START_NOT_STICKY;}
            // Let post-unlock framework and vendor startup work settle. No wakelock or alarm.
            main.postDelayed(start,20000);
        }catch(RuntimeException ex){finish("Skipped: "+ex.getClass().getSimpleName());}
        return START_NOT_STICKY;
    }
    private boolean current(){return !destroyed&&!finished&&settings.authorized(boot);}
    private boolean swapCurrent(){
        return !destroyed&&!finished&&swap!=null&&zram.authorized();
    }
    private void apply(){
        if(!current()&&!swapCurrent()){finish("Skipped: authorization changed");return;}
        if(RestoreGate.busy()||new BackupStore(this).recoveryPending()||getPackageManager().isSafeMode()){
            finish("Skipped: recovery pending or safe mode");return;
        }
        root=((HydraApplication)getApplication()).rootController();
        if(!root.beginBootMode()){finish("Skipped: root busy or app profiles running");return;}
        owned=true;
        RootController.State state=root.state().getValue();
        if(state!=null&&state.connected){applySettings();return;}
        connecting=true;
        root.connect();
        root.state().observeForever(connection);
    }
    private void connected(RootController.State state){
        if(!connecting||state==null||state.busy)return;
        connecting=false;root.state().removeObserver(connection);
        if(destroyed){release();return;}
        if(!state.connected){finish("Failed: root not available");return;}
        applySettings();
    }
    private void applySettings(){
        if(!swapCurrent()){afterSwap();return;}
        operation=true;
        if(!zram.begin() || !root.changeSwap(null,swap,this::swapCurrent,result->{
            operation=false;
            zram.complete(result);
            afterSwap();
        })){
            operation=false;
            zram.skipped("Skipped: ZRAM preflight unavailable");
            afterSwap();
        }
    }
    private void afterSwap(){
        swap=null;
        if(profile==null){finish(null);return;}
        preflight();
    }
    private void preflight(){
        if(!current()){finish("Skipped: authorization changed");return;}
        operation=true;
        if(!root.prepareProfilePages(profile.pages(),snapshot->{
            operation=false;
            if(!current()){finish("Stopped: authorization changed");return;}
            if(snapshot==null){finish("Failed: hardware discovery");return;}
            if(!ProfilePlanner.sameAutomaticScope(snapshot,snapshot,profile)){
                finish("Skipped: control identity or restoration check failed");return;
            }
            ProfilePlanner.Review review=ProfilePlanner.reviewAutomatic(snapshot,profile);
            if(!review.blocked.isEmpty()){finish("Skipped: incompatible setting "+review.blocked.get(0));return;}
            String mask=settings.coreMask();
            if(!coresVerified && !mask.isEmpty()){
                if(!settings.beginWrites(boot)){finish("Skipped: CPU authorization changed");return;}
                operation=true;
                if(!root.applyBootCores(mask,this::current,ok->{
                    operation=false;
                    if(!ok||!current()){finish("Stopped: CPU mask could not be verified");return;}
                    coresVerified=true;
                    preflight();
                })){operation=false;finish("Stopped: boot core check unavailable");}
                return;
            }
            if(review.changes.isEmpty()){verify();return;}
            // Only clear this durable marker after independent final verification.
            // If the service dies first, the next boot will disarm the profile.
            if(!settings.beginWrites(boot)){finish("Skipped: could not authorize and record boot writes");return;}
            operation=true;
            if(!root.runAutomaticBatch(snapshot,review.changes,this::current,success->{
                operation=false;
                if(!success||!current()){finish("Stopped: write not fully verified; current values retained");return;}
                verify();
            })){operation=false;finish("Skipped: batch rejected");}
        })){operation=false;finish("Skipped: preflight rejected");}
    }
    private void verify(){
        if(!current()){finish("Stopped: authorization changed");return;}
        operation=true;
        if(!root.verifyBootProfile(profile,settings.coreMask(),this::current,success->{
            operation=false;
            if(success && (!current() || !settings.verified(boot))){
                finish("Stopped: boot authorization changed or verification could not be recorded");return;
            }
            if(success && root.state().getValue()!=null)
                ProfileHistory.record(this,profile,ProfileEvidence.Source.BOOT,root.state().getValue().snapshot);
            finish(success?"Applied and verified: "+profile.name:"Failed: final verification; current values retained");
        })){operation=false;finish("Failed: final verification unavailable");}
    }
    private void release(){
        if(root!=null&&owned&&!operation&&!connecting){
            owned=false;
            root.endAutomaticMode();
            root.refreshAfterAutomaticMode();
        }
    }
    private void finish(String status){
        if(finished){release();return;}
        finished=true;main.removeCallbacks(start);
        if(status!=null&&swap!=null)zram.skipped(status);
        if(status!=null&&profile!=null){
            settings.status(status);
            if(!status.startsWith("Applied and verified"))ProfileHistory.blocked(this,"Boot · "+status);
        }
        release();
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onDestroy(){
        destroyed=true;main.removeCallbacks(start);
        if(root!=null&&connecting){connecting=false;root.state().removeObserver(connection);}
        // In-flight callbacks release the reservation only after the root worker stops.
        if(!finished){
            finished=true;
            if(swap!=null&&zram.authorized())zram.status("Interrupted: check ZRAM after reboot");
            if(profile!=null)settings.status("Interrupted: unverified writes prevent automatic retry");
        }
        release();super.onDestroy();
    }
}
