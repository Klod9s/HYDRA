// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.*;
import java.util.*;
import java.util.function.Consumer;

/** Same planner, root worker and verified transactions as the UI, owned by UID 0.
 * All state transitions on the helper's main looper; foreground query worker never writes. */
final class RootAutoProfileEngine {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final RootController root=new RootController();
    private final Consumer<String> status;
    private final Consumer<TuningProfile> baselineSink;
    private TuningProfile recoveryBaseline;
    private HardwareSnapshot adapterScopeBaseline;
    private AutoProfilePlan awaitingPlan;
    private AutoProfileConfig awaitingConfig;
    private boolean awaitingRecovered;
    // Startup only: tolerate delayed background owner/pipe delivery without
    // allowing any profile writes before the durable baseline ACK.
    private static final long BASELINE_ACK_TIMEOUT_MS=45000, BASELINE_RETRY_MS=5000;
    private static final int MAX_BASELINE_SENDS=5;
    private int baselineSends;
    private long baselineStarted;
    private final Runnable baselineRetry=this::retryBaseline;
    private final Runnable baselineTimeout=()->{
        main.removeCallbacks(baselineRetry);
        if(awaitingPlan==null)return;
        Log.w("HydraRootProfiles","Baseline ACK missing after "+baselineSends+" sends; elapsedMs="+baselineElapsed());
        awaitingPlan=null;awaitingConfig=null;inFlight=false;fail("Session baseline acknowledgment timed out");
    };
    private long baselineElapsed(){return android.os.SystemClock.uptimeMillis()-baselineStarted;}
    private void retryBaseline(){
        if(finished || awaitingPlan==null || baselineSends>=MAX_BASELINE_SENDS)return;
        try{
            baselineSends++;
            Log.i("HydraRootProfiles","Baseline offer "+baselineSends+"/"+MAX_BASELINE_SENDS+" id="+awaitingPlan.fallback.id);
            baselineSink.accept(awaitingPlan.fallback);
            if(baselineSends<MAX_BASELINE_SENDS)main.postDelayed(baselineRetry,BASELINE_RETRY_MS);
        }catch(RuntimeException e){
            main.removeCallbacks(baselineTimeout);main.removeCallbacks(baselineRetry);
            awaitingPlan=null;awaitingConfig=null;inFlight=false;fail("Baseline delivery failed");
        }
    }
    private AutoProfileConfig requested,loaded;
    private AutoProfilePlan plan;
    private TuningProfile applied;
    private volatile TuningProfile desired;
    private final ProfileTransitionEpoch transition=new ProfileTransitionEpoch();
    private void setDesired(TuningProfile next){
        if(!AutoProfilePlan.sameValues(desired,next)){
            transition.invalidate();pausedTarget=null;staleRetries=0;
        }
        desired=next;
    }
    private String foreground;
    private final WaltRecovery waltRecovery=new WaltRecovery();
    private int restorationSeconds=RestorationGrace.DEFAULT_SECONDS;
    private ProfilePriority priority=new ProfilePriority(false,Collections.emptyList());
    private final RestorationGrace restorationGrace=new RestorationGrace();
    private final Runnable restoreLater=()->{resolveForeground(false);pump();};
    private boolean inFlight,stopping,finished,owned;
    private String failure;
    private String lastStatus;
    private static final int MAX_STALE_RETRIES=2;
    private int staleRetries;
    private TuningProfile pausedTarget,retryTarget,pendingProfile;
    private final PendingCpuVerification pendingCpu=new PendingCpuVerification();
    private final SwitchBurst burst=new SwitchBurst();
    private final Runnable settled=this::pump;
    private void resetBurst(){main.removeCallbacks(settled);burst.reset();}
    private final Runnable pumpLater=()->pump();
    private final Runnable retryLater=()->{retryTarget=null;inFlight=false;pump();};
    RootAutoProfileEngine(Consumer<String> status,Consumer<TuningProfile> baselineSink){
        this.status=status;this.baselineSink=baselineSink;
        this.root.setBatchProgressListener(()->{if(stopping&&!finished)status.accept("STOPPING Restoring…");});
    }
    void resumeBaseline(TuningProfile baseline){
        if(finished || plan!=null || requested!=null || awaitingPlan!=null ||
                baseline==null || !"Normal".equals(baseline.name)){fail("Invalid recovery baseline");return;}
        recoveryBaseline=baseline;
    }
    void ackBaseline(String id){
        if(finished || awaitingPlan==null || !awaitingPlan.fallback.id.equals(id))return;
        main.removeCallbacks(baselineTimeout);main.removeCallbacks(baselineRetry);
        Log.i("HydraRootProfiles","Baseline ACK accepted id="+id+" sends="+baselineSends+" elapsedMs="+baselineElapsed());
        plan=awaitingPlan;loaded=awaitingConfig;applied=awaitingRecovered?null:plan.fallback;
        awaitingPlan=null;awaitingConfig=null;recoveryBaseline=null;inFlight=false;
        setDesired(stopping || loaded!=requested?plan.fallback:plan.forPackage(foreground));
        report("READY "+loaded.assignments.size()+" app assignments");
        pump();
    }
    void start(){root.connect();}
    void configure(AutoProfileConfig config){
        if(finished || (stopping && recoveryBaseline==null))return;
        resetBurst();
        requested=config;
        waltRecovery.reset();
        cancelRestoration();
        pausedTarget=null;staleRetries=0;
        transition.invalidate();
        if(plan!=null)setDesired(plan.fallback);
        cancelPendingRetry();
        pump();
    }
    void setPriority(ProfilePriority next){
        if(finished || stopping)return;
        priority=next;
        Log.i("HydraRootProfiles","Profile priority "+(next.enabled?"enabled":"disabled")+" ("+next.order.size()+" ranks)");
        resolveForeground(false);pump();
    }
    void setRestorationDelay(int seconds){
        if(finished || stopping)return;
        if(!RestorationGrace.validSeconds(seconds))throw new IllegalArgumentException("Invalid restoration delay");
        restorationSeconds=seconds;
        Log.i("HydraRootProfiles","Normal restoration delay: "+seconds+" s");
        resolveForeground(false);pump();
    }
    void foreground(String pkg){
        if(finished || stopping || pkg==null || pkg.isEmpty() || "com.android.systemui".equals(pkg))return;
        boolean changed=!pkg.equals(foreground);
        foreground=pkg;
        resolveForeground(changed);
        pump();
    }
    private void cancelRestoration(){
        main.removeCallbacks(restoreLater);restorationGrace.cancel();
    }
    private void resolveForeground(boolean changed){
        if(finished || stopping || plan==null || loaded!=requested || foreground==null)return;
        boolean assigned=plan.isAssigned(foreground);
        TuningProfile next=waltRecovery.resolve(foreground,plan.forPackage(foreground),plan.fallback);
        // Leaving an unfinished application must invalidate its epoch immediately.
        // The next preflight reads any writes that already reached the kernel.
        boolean retain=priority.retainsTarget(desired,next,plan.fallback,AutoProfilePlan.sameValues(applied,desired));
        boolean wasPending=restorationGrace.pending();
        long remaining=restorationGrace.remaining(android.os.SystemClock.uptimeMillis(),restorationSeconds,retain);
        main.removeCallbacks(restoreLater);
        if(remaining>0){
            if(!wasPending)Log.i("HydraRootProfiles","Profile downgrade scheduled in "+remaining+" ms; retaining "+desired.name);
            main.postDelayed(restoreLater,remaining);
            return;
        }
        if(wasPending)Log.i("HydraRootProfiles","Profile downgrade delay ended or cancelled; next="+next.name);
        boolean targetChanged=!AutoProfilePlan.sameValues(desired,next);
        if((targetChanged || (assigned && changed)) && !inFlight){pausedTarget=null;staleRetries=0;}
        if(targetChanged){
            main.removeCallbacks(settled);
            if(changed)burst.changed(android.os.SystemClock.uptimeMillis(),AutoProfilePlan.sameValues(next,plan.fallback));
            else burst.reset();
        }
        setDesired(next);
        if(changed || targetChanged)Log.i("HydraRootProfiles","Resolved "+foreground+" → "+desired.name);
        if(retryTarget!=null && !AutoProfilePlan.sameValues(retryTarget,desired))cancelPendingRetry();
    }
    void normal(){
        if(finished || stopping)return;
        cancelRestoration();
        if(foreground!=null && !inFlight){pausedTarget=null;staleRetries=0;}
        resetBurst();
        foreground=null;waltRecovery.reset();
        if(plan!=null)setDesired(plan.fallback);
        if(retryTarget!=null && !AutoProfilePlan.sameValues(retryTarget,desired))cancelPendingRetry();
        pump();
    }
    void stop(){
        resetBurst();
        stopping=true;cancelRestoration();pausedTarget=null;staleRetries=0;
        // A fresh session waiting for its first ACK has not applied anything.
        // Cancel immediately instead of holding Stop until the extended deadline.
        if(plan==null && awaitingPlan!=null && !awaitingRecovered){
            awaitingPlan=null;awaitingConfig=null;inFlight=false;
            finish("STOPPED Normal");return;
        }
        transition.invalidate();
        if(plan!=null)setDesired(plan.fallback);
        cancelPendingRetry();pump();
    }
    private void clearPendingCpu(){pendingProfile=null;pendingCpu.reset();}
    private void waitForPendingCpu(TuningProfile target,long delay){
        retryTarget=target;inFlight=true;
        String msg="VERIFYING "+target.name+" · Waiting for effective CPU limits";
        if(stopping&&!finished&&msg.equals(lastStatus))status.accept("STOPPING Verifying CPU limits…");
        else report(msg);
        Log.i("HydraRootProfiles","Read-only CPU verification in "+delay+" ms");
        main.postDelayed(retryLater,delay);
    }
    private void cancelPendingRetry(){
        if(retryTarget==null)return;
        main.removeCallbacks(retryLater);retryTarget=null;inFlight=false;staleRetries=0;
        // A cancelled plan may have accepted CPU writes still taking effect.
        // Retain the settle barrier until the next target has read them back.
    }
    private void scheduleRetry(TuningProfile target,long delay,String reason){
        staleRetries++;retryTarget=target;inFlight=true;
        report("RETRYING "+target.name+" · "+reason);
        Log.i("HydraRootProfiles","Fresh profile preflight in "+delay+" ms (attempt "+staleRetries+")");
        main.postDelayed(retryLater,delay);
    }
    private void retryWalt(TuningProfile target,String reason){
        applied=null;
        if(!AutoProfilePlan.sameValues(target,desired)){reconcileObsolete();return;}
        long delay=WaltRecovery.retryDelay(staleRetries);
        if(delay>=0){scheduleRetry(target,delay,reason);return;}
        if(!stopping && waltRecovery.fallback(foreground,target,plan.fallback)){
            report("PAUSED "+target.name+" · WALT keeps changing; restoring Normal");
            cancelRestoration();
            setDesired(plan.fallback);
            inFlight=false;pump();
        }else pause(target,reason+"; retry budget exhausted");
    }
    private void retryCpuDrift(TuningProfile target,String reason){
        applied=null;
        if(!AutoProfilePlan.sameValues(target,desired)){
            staleRetries=0;inFlight=false;pump();return;
        }
        long delay=ProfileRetryPolicy.unchangedDelay(staleRetries);
        if(delay>=0)scheduleRetry(target,delay,reason);
        else pause(target,reason+"; retry budget exhausted");
    }
    private void report(String s){if(s.equals(lastStatus))return;lastStatus=s;Log.i("HydraRootProfiles",s);status.accept(s); }
    private void fail(String why){failure=why;pump();}
    private void pause(TuningProfile target,String why){
        inFlight=false;applied=null;clearPendingCpu();
        if(stopping){fail("Could not restore Normal: "+why);return;}
        pausedTarget=target;staleRetries=0;
        report("PAUSED "+target.name+" · "+why);
        if(!AutoProfilePlan.sameValues(target,desired))pump();
    }
    private void finish(String message){
        resetBurst();
        if(finished)return;finished=true;cancelRestoration();main.removeCallbacks(pumpLater);main.removeCallbacks(retryLater);main.removeCallbacks(baselineTimeout);main.removeCallbacks(baselineRetry);
        report(message);
        // Terminal status is emitted by a separate writer; allow it to drain.
        main.postDelayed(()->System.exit(0),750);
    }
    private void pump(){
        if(finished || inFlight)return;
        if(failure!=null){finish("ERROR "+failure);return;}
        RootController.State state=root.state().getValue();
        if(state==null || state.busy){main.removeCallbacks(pumpLater);main.postDelayed(pumpLater,100);return;}
        if(!state.connected){finish("ERROR Root disconnected");return;}
        if(!owned){
            if(!root.beginAutomaticMode()){finish("ERROR Root unavailable");return;}
            owned=true;
        }
        if(plan==null){
            if(stopping && recoveryBaseline==null){finish("STOPPED Normal");return;}
            if(requested!=null)load(requested);
            return;
        }
        if(desired==null)return;
        if(AutoProfilePlan.sameValues(pausedTarget,desired))return;
        if(pausedTarget!=null){pausedTarget=null;staleRetries=0;}
        if(!pendingCpu.waiting() && AutoProfilePlan.sameValues(applied,desired)){
            if(stopping){finish("STOPPED Normal");return;}
            if(loaded!=requested){load(requested);return;}
            // Equal settings can belong to two apps. Attribute the next observed
            // switch to the most recent logical owner without another write.
            applied=desired;
            report("ACTIVE "+desired.name+(restorationGrace.pending()?" · Lower-priority switch pending":""));
            return;
        }
        long remaining=burst.remaining(android.os.SystemClock.uptimeMillis());
        if(remaining>0){
            main.removeCallbacks(settled);
            main.postDelayed(settled,remaining);
            Log.i("HydraRootProfiles","Rapid switch; settling for "+remaining+" ms");
            return;
        }
        TuningProfile target=desired;
        long epoch=transition.capture();
        inFlight=true;report("APPLYING "+target.name);
        if(!root.prepareProfile(target,()->transition.current(epoch),snapshot->preflight(target,epoch,snapshot))){
            inFlight=false;fail("Profile discovery rejected");
        }
    }
    private void load(AutoProfileConfig config){
        if(config==null || config.assignments.isEmpty()){
            finish(recoveryBaseline==null?"STOPPED No assigned apps":"ERROR Recovery assignments changed; current values retained");return;
        }
        try{
            Set<String> keys=AutoProfilePlan.assignedKeys(config.profiles,config.assignments,config.device);
            EnumSet<HardwareSnapshot.Page> pages=EnumSet.noneOf(HardwareSnapshot.Page.class);
            for(String key:keys)pages.add(TuningProfile.page(key));
            inFlight=true;
            if(!root.prepareProfilePages(pages,snapshot->{
                inFlight=false;
                if(snapshot==null){fail("Baseline discovery failed");return;}
                if(stopping && recoveryBaseline==null){pump();return;}
                if(config!=requested){pump();return;}
                try{
                    Map<String,String> baseline=new LinkedHashMap<>();
                    boolean recovered=recoveryBaseline!=null;
                    boolean scoped=keys.stream().anyMatch(TuningProfile::scopedKey);
                    if(recovered){
                        AutoProfileResume.requireRecoverable(recoveryBaseline,config);
                        baseline.putAll(recoveryBaseline.values);
                    }else for(String key:keys)baseline.put(key,RootController.batchValue(snapshot,key));
                    awaitingPlan=AutoProfilePlan.fromBaseline(config.profiles,config.assignments,config.device,"com.hydra.kernelmanager",baseline);
                    String unrestorable=ProfilePlanner.unrestorableCpuBaseline(snapshot,awaitingPlan.fallback);
                    if(unrestorable!=null)
                        throw new IllegalArgumentException("Normal CPU limit is not a restorable listed step: "+unrestorable+
                                ". Choose a supported limit manually before starting automatic profiles.");
                    String unrestorableExtra=ProfilePlanner.unrestorableExtraBaseline(snapshot,awaitingPlan.fallback);
                    if(unrestorableExtra!=null)throw new IllegalArgumentException("Normal Extras value not restorable: "+unrestorableExtra);
                    if(scoped && !ProfilePlanner.sameAutomaticScope(snapshot,snapshot,awaitingPlan.fallback))
                        throw new IllegalArgumentException("Cannot verify the original hardware settings for restoration.");
                    adapterScopeBaseline=scoped?snapshot:null;
                    awaitingConfig=config;awaitingRecovered=recovered;
                    inFlight=true;
                    baselineSends=0;
                    baselineStarted=android.os.SystemClock.uptimeMillis();
                    report("Waiting for session baseline acknowledgment");
                    main.postDelayed(baselineTimeout,BASELINE_ACK_TIMEOUT_MS);
                    retryBaseline();
                    if(recovered)Log.i("HydraRootProfiles","Restored original session baseline; awaiting durable acknowledgment");
                }catch(RuntimeException e){
                    inFlight=false;awaitingPlan=null;awaitingConfig=null;main.removeCallbacks(baselineTimeout);main.removeCallbacks(baselineRetry);
                    fail("Baseline incompatible: "+e.getMessage());
                }
            })){inFlight=false;fail("Baseline discovery rejected");}
        }catch(RuntimeException e){inFlight=false;fail("Invalid configuration: "+e.getMessage());}
    }
    private void reconcileObsolete(){
        Log.i("HydraRootProfiles","Obsolete profile stopped; reconcile latest foreground");
        applied=null;staleRetries=0;inFlight=false;pump();
    }
    // Use the existing verified snapshot and the next fresh preflight. The merged
    // automatic target includes Normal values, so count only the saved profile keys.
    private void observe(TuningProfile target,HardwareSnapshot snapshot,ProfileEvidence.Source source){
        if(target==null||loaded==null||target==plan.fallback||snapshot==null)return;
        try{
            for(TuningProfile saved:loaded.profiles)if(saved.id.equals(target.id)){
                status.accept("CHECK "+ProfileEvidence.event(saved,source,key->RootController.batchValue(snapshot,key)));
                return;
            }
        }catch(RuntimeException ignored){Log.w("HydraRootProfiles","Profile history unavailable");}
    }
    private void preflight(TuningProfile target,long epoch,HardwareSnapshot snapshot){
        if(failure!=null || !transition.current(epoch)){inFlight=false;pump();return;}
        if(snapshot==null){inFlight=false;fail("Profile discovery failed");return;}
        if(!ProfilePlanner.sameAutomaticScope(adapterScopeBaseline,snapshot,target)){
            pause(target,"Hardware identity or control availability changed. Review current settings.");return;
        }
        if(applied!=null && !AutoProfilePlan.sameValues(applied,target))
            observe(applied,snapshot,ProfileEvidence.Source.EXIT);
        boolean inheritedPending=!AutoProfilePlan.sameValues(pendingProfile,target);
        if(inheritedPending && !pendingCpu.waiting())clearPendingCpu();
        if(pendingCpu.waiting()){
            for(String key:new ArrayList<>(pendingCpu.keys())){
                String actual=RootController.batchValue(snapshot,key);
                if(!TuningProfile.valid(key,actual)){
                    inFlight=false;fail("Pending CPU read-back unavailable");return;
                }
                pendingCpu.observed(key,actual);
            }
            if(pendingCpu.waiting()){
                long delay=pendingCpu.nextDelay();
                if(delay>=0){waitForPendingCpu(target,delay);return;}
                if(!pendingCpu.allowRewrite() && !inheritedPending){
                    pause(target,"CPU limit remains constrained after read-only verification");return;
                }
                Log.i("HydraRootProfiles","CPU settle budget exhausted; one fresh validated replan");
            }else Log.i("HydraRootProfiles","Pending CPU limits now verified by live preflight");
            if(inheritedPending)clearPendingCpu();
        }
        // Recheck the baseline after discovery in case the vendor table changed
        // during this session. Never begin a new mutation with an invalid restore target.
        String unrestorable=ProfilePlanner.unrestorableCpuBaseline(snapshot,plan.fallback);
        if(unrestorable!=null){
            pause(target,"Normal CPU limit is not restorable: "+unrestorable);return;
        }
        String unrestorableExtra=ProfilePlanner.unrestorableExtraBaseline(snapshot,plan.fallback);
        if(unrestorableExtra!=null){pause(target,"Normal Extras value not restorable: "+unrestorableExtra);return;}
        ProfilePlanner.Review review=ProfilePlanner.reviewAppTransition(snapshot,target,plan.fallback);
        if(!review.blocked.isEmpty()){
            for(String key:review.blocked) {
                String path=key.substring(0,key.lastIndexOf('/'));
                boolean kgsl=GpuLimitTransaction.PATH.equals(path);
                boolean gpu=kgsl || TuningProfile.standardGpuKey(key);
                String min=path+(gpu?"/min_freq":"/scaling_min_freq");
                String max=path+(gpu?"/max_freq":"/scaling_max_freq");
                Log.w("HydraRootProfiles","Blocked "+key+" current="+RootController.batchValue(snapshot,key)+" requested="+target.values.get(key)
                        +" min="+RootController.batchValue(snapshot,min)+" max="+RootController.batchValue(snapshot,max)
                        +" targetMin="+target.values.get(min)+" targetMax="+target.values.get(max)
                        +(kgsl?" reportedCeiling="+RootController.batchGpuCeiling(snapshot)
                            +" kgslMax="+RootController.batchValue(snapshot,"/sys/class/kgsl/kgsl-3d0/max_gpuclk")
                            +" steps="+RootController.batchValue(snapshot,path+"/available_frequencies")
                            +" minWritable="+RootController.batchValue(snapshot,path+"/min_freq_writable")
                            +" maxWritable="+RootController.batchValue(snapshot,path+"/max_freq_writable"):""));
            }
            pause(target,review.kgslRestriction!=null?
                    "Normal GPU limit unavailable in the current KGSL range: "+review.kgslRestriction:
                    "Incompatible setting: "+review.blocked.get(0));return;
        }
        if(review.changes.isEmpty()){verify(target,epoch,review.partialRestore);return;}
        // A partial batch can invalidate the last verified profile.
        applied=null;
        if(!root.runAutomaticBatch(snapshot,review.changes,()->transition.current(epoch),success->{
            if(!success){
                RootController.State failed=root.state().getValue();
                if(failed!=null)Log.w("HydraRootProfiles",failed.detail);
                // Earlier entries may already have been written. Never assume the
                // last verified profile still represents the kernel after a partial batch.
                applied=null;
                boolean readable=failed!=null && failed.connected && failed.snapshot!=null;
                Map<String,String> pending=root.automaticPendingCpuTargets();
                // An obsolete, known-outcome batch is cancellation, not a fatal
                // conflict. Never suppress a lost transport or unknown write.
                if(!transition.current(epoch) && readable
                        && RootController.knownAutomaticOutcome(failed.detail)){
                    if(!pending.isEmpty()){
                        if(!pendingCpu.waiting()){clearPendingCpu();pendingProfile=target;}
                        if(!pendingCpu.accept(pending)){
                            inFlight=false;fail("Pending CPU settle budget exhausted; current values retained");return;
                        }
                    }
                    reconcileObsolete();return;
                }
                if(readable && !pending.isEmpty()){
                    if(!AutoProfilePlan.sameValues(pendingProfile,target)){
                        clearPendingCpu();pendingProfile=target;
                    }
                    if(!pendingCpu.accept(pending)){
                        pause(target,"CPU limits repeatedly changed; pending phase budget exhausted");return;
                    }
                    if(root.hasAutomaticWaltConflict())retryWalt(target,"CPU and WALT changed; recheck live values");
                    else waitForPendingCpu(target,pendingCpu.nextDelay());
                    return;
                }
                if(readable && root.hasAutomaticCpuUnchangedConflict()){
                    long delay=ProfileRetryPolicy.unchangedDelay(staleRetries);
                    if(delay>=0){
                        // During app launch an effective cpufreq bound may still
                        // reflect a temporary vendor boost. Replan after a bounded
                        // delay; if the requested value has appeared, no write is needed.
                        scheduleRetry(target,delay,"CPU limit unchanged; waiting for constraints to settle");
                    }else pause(target,"CPU limit remains constrained after bounded retries");
                    return;
                }
                if(root.hasAutomaticCpuDrift()){
                    retryCpuDrift(target,"CPU limit overridden after verified write");return;
                }
                if(readable && root.hasAutomaticWaltBlock()){
                    pause(target,"WALT governor, access or supported values changed; review current settings");return;
                }
                if(readable && root.hasAutomaticWaltConflict()){
                    retryWalt(target,"WALT values changed coherently; replan required");return;
                }
                if(readable && root.hasAutomaticCpusetDrift()){
                    retryCpuDrift(target,"Cpuset changed during or after transaction");return;
                }
                if(root.canRetryAutomaticCpuStale() && failed!=null && failed.connected && failed.snapshot!=null
                        && staleRetries<MAX_STALE_RETRIES){
                    scheduleRetry(target,150,"CPU limit changed before write");
                    return;
                }
                if(root.canRetryAutomaticCpuStale() && failed!=null && failed.connected && failed.snapshot!=null){
                    pause(target,"CPU limits keep changing; will retry on a new app transition");return;
                }
                inFlight=false;fail("Profile write failed; current values retained");return;
            }
            if(!transition.current(epoch)){reconcileObsolete();return;}
            verify(target,epoch,review.partialRestore);
        })){inFlight=false;fail("Profile batch rejected");}
    }
    private void verify(TuningProfile target,long epoch,TuningProfile partialRestore){
        if(!transition.current(epoch)){reconcileObsolete();return;}
        if(!root.verifyProfileForLaunch(partialRestore==null?target:partialRestore,()->transition.current(epoch),success->{
            inFlight=false;
            RootController.State checked=root.state().getValue();
            if(!transition.current(epoch) && checked!=null && checked.connected){
                reconcileObsolete();return;
            }
            if(!success){
                if(root.hasAutomaticCpuDrift()){
                    Map<String,String> drift=root.launchCpuDrift();
                    if(drift.isEmpty()){retryCpuDrift(target,"CPU limit changed during final verification");return;}
                    if(!AutoProfilePlan.sameValues(pendingProfile,target)){
                        clearPendingCpu();pendingProfile=target;
                    }
                    applied=null;
                    if(!pendingCpu.accept(drift)){
                        pause(target,"CPU limits repeatedly changed during final verification");return;
                    }
                    if(root.hasAutomaticWaltConflict())retryWalt(target,"CPU and WALT changed; recheck live values");
                    else waitForPendingCpu(target,pendingCpu.nextDelay());
                    return;
                }
                if(root.hasAutomaticCpusetDrift()){
                    retryCpuDrift(target,"Cpuset changed during final verification");return;
                }
                if(root.hasAutomaticWaltConflict()){
                    retryWalt(target,"WALT read-back changed; recheck live policy values");return;
                }
                fail("Profile verification failed; current values retained");return;
            }
            if(partialRestore!=null){
                pause(target,"Partial restore: Normal GPU limit unavailable in the current KGSL range. Other settings verified.");return;
            }
            staleRetries=0;clearPendingCpu();applied=target;
            if(checked!=null)observe(target,checked.snapshot,ProfileEvidence.Source.AUTO);
            // Publish the current logical identity and grace state only in pump.
            pump();
        })){inFlight=false;fail("Verification rejected");}
    }
}
