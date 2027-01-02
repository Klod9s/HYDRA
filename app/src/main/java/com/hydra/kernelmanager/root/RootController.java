// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import androidx.lifecycle.LiveData;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-scoped root owner shared by the UI and optional profile service. */
public final class RootController extends ViewModel {
    public static final class State {
        public final String title, detail, gpuNotice, cpuNotice;
        public final boolean busy, connected;
        public final HardwareSnapshot snapshot;
        State(String title, String detail, boolean busy, boolean connected) {
            this(title, detail, busy, connected, null);
        }
        State(String title, String detail, boolean busy, boolean connected, HardwareSnapshot snapshot) {
            this(title, detail, busy, connected, snapshot, null);
        }
        State(String title, String detail, boolean busy, boolean connected, HardwareSnapshot snapshot, String gpuNotice) {
            this(title,detail,busy,connected,snapshot,gpuNotice,null);
        }
        State(String title,String detail,boolean busy,boolean connected,HardwareSnapshot snapshot,String gpuNotice,String cpuNotice){
            this.cpuNotice=cpuNotice;
            this.gpuNotice = gpuNotice;
            this.title = title; this.detail = detail; this.busy = busy; this.connected = connected;
            this.snapshot = snapshot;
        }
    }

    private final CpuConstraintNotes cpuNotes=new CpuConstraintNotes();
    private String batchCpuNotice;
    public String cpuConstraintWarning(HardwareSnapshot snapshot,String key,String target){
        return cpuNotes.warning(snapshot,key,target,android.os.SystemClock.elapsedRealtime());
    }

    private final RootSession session = new RootSession();
    private final CpuRestoreHistory restoreHistory = new CpuRestoreHistory();
    private final DiagnosticLog diagnosticLog=new DiagnosticLog();
    /** Binder/analysis worker only. Never connects or changes the reviewed UI snapshot. */
    public String advisorRead(long eventMs) {
        return advisorRead(eventMs,false);
    }

    // An explicit Disconnect stays effective until Connect or a fresh process.
    private volatile boolean recordingDisconnected;

    /** Only the authenticated recording provider may request a temporary shell. */
    public String recordingRead(long eventMs) {
        return advisorRead(eventMs,true);
    }

    private String advisorRead(long eventMs,boolean recording) {
        long remaining=AdvisorRead.remaining(eventMs,android.os.SystemClock.elapsedRealtime());
        if(remaining<=0 || worker.isShutdown())return "";
        State current=state.getValue();
        if(current==null || current.busy || (!current.connected && !recording))return "";
        java.util.concurrent.Future<String> future;
        try{
            future=worker.submit(()->{
                State live=state.getValue();
                if(live==null || live.busy || (recording && recordingDisconnected))return "";
                if(recording && !session.isAlive())return session.temporaryRecordingRead(eventMs);
                if(!live.connected)return "";
                String raw=session.advisorRead(eventMs);
                if(raw.isEmpty() && !session.isAlive()){
                    // Ownership-checked disconnect: never route through publish()/advanceBatch().
                    mainHandler.post(()->{
                        State latest=state.getValue();
                        if(batchRunning || latest==null || !latest.connected || latest.busy || session.isAlive())return;
                        extraHistory.clear();
                        State disconnected=new State("Disconnected","Root shell closed during advisor read.",false,false,latest.snapshot);
                        diagnosticLog.add(disconnected.detail);
                        reconcileCoreEdits(disconnected);
                        state.setValue(disconnected);
                    });
                }
                return raw;
            });
        }catch(java.util.concurrent.RejectedExecutionException e){return "";}
        try{
            return future.get(remaining,java.util.concurrent.TimeUnit.MILLISECONDS);
        }catch(java.util.concurrent.TimeoutException e){
            future.cancel(false);return "";
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();future.cancel(false);return "";
        }catch(Exception e){return "";}
    }
    public String diagnosticLog(){return diagnosticLog.report();}
    public void clearDiagnosticLog(){diagnosticLog.clear();}
    private final GpuRestoreHistory gpuRestoreHistory = new GpuRestoreHistory();
    private final SystemRestoreHistory systemRestoreHistory = new SystemRestoreHistory();
    private final SchedulingRestoreHistory schedulingRestoreHistory = new SchedulingRestoreHistory();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HydraRootWorker");
        t.setDaemon(true);
        return t;
    });
    private final MutableLiveData<State> state = new MutableLiveData<>(
            new State("Not connected", "HYDRA connects to root when opened.", false, false));

    public LiveData<State> state() { return state; }

    /** Called by HydraApplication before the UI can request root discovery. */
    public void configureManualDiscovery(String installedApk) {
        session.configureManualDiscovery(installedApk);
    }

    // Main-thread only. Manual discovery is scoped to the visible UI.
    private boolean manualUiVisible=true;
    public void manualUiVisible(boolean visible){
        manualUiVisible=visible;
        updateManualDiscoveryVisibility();
    }
    private void updateManualDiscoveryVisibility(){
        boolean enabled=manualUiVisible && !automaticMode;
        session.setManualDiscoveryVisible(enabled);
        if(!enabled && !worker.isShutdown())worker.execute(session::closeManualDiscovery);
    }

    // Main-thread only. Prevent manual staging/batches while the service owns tuning.
    private boolean bootMode;
    public boolean beginBootMode(){
        if(!beginAutomaticRecoveryMode())return false;
        bootMode=true;
        return true;
    }
    private boolean automaticMode;
    public boolean automaticMode() { return automaticMode; }
    public boolean beginAutomaticMode() {
        State current=state.getValue();
        if (automaticMode || current==null || !current.connected || current.busy ||
                current.snapshot==null || !stagedItems().isEmpty() || hasPendingCoreEdits() || worker.isShutdown()) return false;
        automaticMode=true;
        updateManualDiscoveryVisibility();
        state.setValue(current);
        return true;
    }
    /** A system-restarted FGS must reserve manual tuning before the UI reconnects.
     * The root helper still independently connects and validates all live values. */
    public boolean beginAutomaticRecoveryMode(){
        State current=state.getValue();
        if(automaticMode || current==null || current.busy || batchRunning ||
                !stagedItems().isEmpty() || hasPendingCoreEdits() || worker.isShutdown())return false;
        automaticMode=true;updateManualDiscoveryVisibility();state.setValue(current);return true;
    }
    public void refreshAfterAutomaticMode() {
        State current=state.getValue();
        if(current==null || current.busy || !current.connected) return;
        // Never expose cached pre-helper values as current after another process wrote them.
        failedPages.clear();
        state.setValue(new State("Connected","Kernel settings will refresh on demand.",false,true,HardwareSnapshot.empty()));
    }
    public void endAutomaticMode() {
        if (!automaticMode) return;
        bootMode=false;automaticMode=false;
        updateManualDiscoveryVisibility();
        State current=state.getValue();
        if (current!=null) state.setValue(current);
    }

    @FunctionalInterface public interface BatchAction {
        boolean run(RootController controller,HardwareSnapshot snapshot);
    }
    public static final class BatchItem {
        public final String key,description,requested;
        private final BatchAction action;
        public BatchItem(String key,String description,String requested,BatchAction action) {
            this.key=key; this.description=description; this.requested=requested; this.action=action;
        }
    }
    private final java.util.LinkedHashMap<String,BatchItem> staged=new java.util.LinkedHashMap<>();
    private HardwareSnapshot stagedSnapshot;
    private final CoreEditState coreEdits=new CoreEditState();
    public CoreEditState coreEdits(){return coreEdits;}
    public boolean hasPendingCoreEdits(){return coreEdits.hasDraft();}
    public void reconcileCoreEdits(State current){
        if(current!=null)coreEdits.reconcile(current.snapshot,current.connected,current.busy,automaticMode,current.detail);
    }
    private volatile boolean batchRunning;
    private boolean dispatching;
    private State stepState;
    private java.util.List<BatchItem> batchItems;
    private int batchIndex, batchApplied;
    private StringBuilder batchLog;
    private final android.os.Handler mainHandler=new android.os.Handler(android.os.Looper.getMainLooper());

    private State currentState() { return dispatching?stepState:state.getValue(); }
    private void beginStep(State value) {
        if (dispatching) stepState=value; else state.setValue(value);
    }
    private void publish(State value) {
        if(!value.connected)extraHistory.clear();
        diagnosticLog.add(value.detail);
        if (batchRunning) mainHandler.post(()->advanceBatch(value));
        else if(!value.connected||value.detail.startsWith("CPU hotplug / cores:"))
            mainHandler.post(()->{
                // Finish hotplug ownership even if the Activity is paused or recreated.
                reconcileCoreEdits(value);state.setValue(value);
            });
        else state.postValue(value);
    }
    public java.util.List<BatchItem> stagedItems() {
        State current=state.getValue();
        if (current==null || current.snapshot!=stagedSnapshot) { staged.clear(); stagedSnapshot=null; }
        return new java.util.ArrayList<>(staged.values());
    }
    public boolean stage(HardwareSnapshot snapshot,BatchItem item) {
        if (automaticMode || hasPendingCoreEdits()) return false;
        State current=state.getValue();
        if (current==null || current.busy || !current.connected || snapshot==null
                || current.snapshot!=snapshot || item==null) return false;
        stagedItems();
        if (!staged.containsKey(item.key) && staged.size()>=TuningProfile.MAX_SETTINGS) return false;
        stagedSnapshot=snapshot;
        staged.put(item.key,item);
        return true;
    }
    public void clearStaged() { staged.clear(); stagedSnapshot=null; }
    public String pendingValue(String key) {
        stagedItems();
        BatchItem item=staged.get(key);
        return item==null?null:item.requested;
    }
    public boolean removePending(HardwareSnapshot snapshot,String key) {
        if (automaticMode) return false;
        State current=state.getValue();
        if (current==null || current.busy || !current.connected || current.snapshot!=snapshot || snapshot==null) return false;
        stagedItems();
        staged.remove(key);
        return true;
    }
    public boolean runBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items) {
        return runBatch(snapshot,items,null);
    }

    /** Snapshot-only preflight for Apply and Restore; actual writes are independently verified. */
    public static boolean restoreSelectionCompatible(HardwareSnapshot snapshot,java.util.List<BatchItem> items) {
        return ProfilePlanner.selectionProblem(snapshot,items)==null;
    }

    /** Reject missing prerequisites before clearing drafts or dispatching any kernel writes. */
    public boolean runRestoreBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items) {
        return runBatchInternal(snapshot,items,null,false,false,true,()->true);
    }

    /** Completion is delivered once, after final verification, on the main thread. */
    public boolean runBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items,
            java.util.function.Consumer<Boolean> completion) {
        return runBatchInternal(snapshot,items,completion,false,false,false,()->true);
    }

    /** Explicit manual profile apply only. Never relax restore, staged edits or app-launch verification. */
    public boolean runManualProfileBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items){
        return runManualProfileBatch(snapshot,items,null);
    }
    public boolean runManualProfileBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items,
                                         java.util.function.Consumer<Boolean> completion){
        return runBatchInternal(snapshot,items,completion,false,true,false,()->true);
    }

    public boolean runAutomaticBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items,
            java.util.function.Consumer<Boolean> completion) {
        return runAutomaticBatch(snapshot,items,()->true,completion);
    }
    public boolean runAutomaticBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items,
            java.util.function.BooleanSupplier stillCurrent,java.util.function.Consumer<Boolean> completion) {
        return runBatchInternal(snapshot,items,completion,true,false,false,stillCurrent);
    }

    private boolean runBatchInternal(HardwareSnapshot snapshot,java.util.List<BatchItem> items,
            java.util.function.Consumer<Boolean> completion,boolean automatic,boolean allowConstraintSkip,boolean restore,java.util.function.BooleanSupplier stillCurrent) {
        if (automaticMode!=automatic || hasPendingCoreEdits()) return false;
        State current=state.getValue();
        if (batchRunning || current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || items==null || items.isEmpty() || items.size()>TuningProfile.MAX_SETTINGS) return false;
        // Manual profile review can omit a prerequisite after the full profile was
        // planned. Check the final selection before changing state or dispatching a step.
        if(!automatic && ProfilePlanner.selectionProblem(snapshot,items)!=null)return false;
        java.util.HashSet<String> keys=new java.util.HashSet<>();
        for (BatchItem item:items) if (item==null || item.key==null || !keys.add(item.key)) return false;
        if(automatic && keys.stream().anyMatch(k->TuningProfile.manualOnlyKey(k)||(!bootMode && TuningProfile.bootOnlyKey(k))))return false;
        if(!SchedutilTransaction.compatibleBatchKeys(keys))return false;
        java.util.Map<String,HardwareSnapshot.Device> legacy=legacyBatchIdentities(snapshot,items);
        if(legacy==null)return false;
        batchLegacyIdentities=legacy;
        automaticBatchCurrent=stillCurrent;
        restoreBatch=restore;manualProfileBatch=allowConstraintSkip;manualCpuConstraintKey=null;
        manualWaltRetryKey=null;manualWaltVerifiedKey=null;manualWaltRetries=0;
        skippedManualTargets.clear();constrainedCpuTargets.clear();
        pendingCpuTargets.clear();automaticPendingVerification=false;automaticCpuPendingStep=false;
        automaticSuperseded=false;
        automaticCpuUnchangedConflict=false;
        automaticCpuStale=false;
        automaticCpuDrift=false;
        automaticCpusetDrift=false;
        automaticWaltConflict=false;automaticWaltBlocked=false;
        automaticCpuUnchanged=false;
        batchItems=new java.util.ArrayList<>(items);
        batchCpuNotice=null;
        batchIndex=0; batchApplied=0; batchLog=new StringBuilder(); batchStart=System.nanoTime();
        clearStaged();
        batchCompletion=completion;
        batchRunning=true;
        state.setValue(new State("Applying…","Batch / Validating selected settings…",true,true,snapshot));
        if(!automatic && batchItems.size()>1){
            java.util.Map<String,String> limits=reviewedCpuLimits(snapshot,batchItems);
            if(!limits.isEmpty()){
                checkManualCpuLimits(current,limits);
                return true;
            }
        }
        dispatchBatch(current);
        return true;
    }

    // Read both reviewed bounds once per standard policy, before any write.
    // Legacy adapters retain their separate identity checks and transactions.
    static java.util.Map<String,String> reviewedCpuLimits(HardwareSnapshot snapshot,java.util.List<BatchItem> items){
        java.util.Map<String,String> limits=new java.util.LinkedHashMap<>();
        for(BatchItem item:items){
            if(!item.key.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})/scaling_(min|max)_freq"))continue;
            String base=item.key.substring(0,item.key.lastIndexOf('/'));
            for(String node:new String[]{"/scaling_min_freq","/scaling_max_freq"}){
                String key=base+node;
                limits.putIfAbsent(key,batchValue(snapshot,key));
            }
        }
        return limits;
    }

    private void checkManualCpuLimits(State reviewed,java.util.Map<String,String> limits){
        final boolean restoring=restoreBatch;
        final java.util.List<BatchItem> selected=new java.util.ArrayList<>(batchItems);
        worker.execute(()->{
            RootSession.Result result;
            java.util.List<BatchItem> updated=null;
            try{
                result=session.manualCpuPreflight(reviewed.snapshot,limits,selected,restoring);
                if(!restoring && result.status==RootSession.Status.CONNECTED && result.snapshot!=null
                        && result.snapshot!=reviewed.snapshot)
                    updated=ProfilePlanner.replanManualCpu(reviewed.snapshot,result.snapshot,selected);
            }catch(RuntimeException failure){
                session.close();
                result=new RootSession.Result(RootSession.Status.ERROR,"CPU limit check failed.");
            }
            RootSession.Result checked=result;
            java.util.List<BatchItem> replanned=updated;
            mainHandler.post(()->{
                if(!batchRunning || worker.isShutdown())return;
                boolean connected=checked.status==RootSession.Status.CONNECTED;
                if(connected && replanned!=null){
                    batchItems=replanned;
                    batchLog.append("CPU preflight: refreshed stable limits and revalidated selected targets once.\n");
                    dispatchBatch(new State(reviewed.title,reviewed.detail,false,true,checked.snapshot,reviewed.gpuNotice));
                    return;
                }
                if(connected && checked.snapshot==reviewed.snapshot){
                    // A later change still has to pass the individual transaction.
                    dispatchBatch(reviewed);
                    return;
                }
                batchLog.append("CPU preflight stopped before any writes. Rescan and review the limits.\n")
                        .append(checked.detail.replace("Final batch","CPU preflight")).append('\n');
                finishBatch(new State(connected?"Rescan required":"Root disconnected",
                        checked.detail,false,connected,null),false);
            });
        });
    }
    private long batchStart;
    private java.util.Map<String,HardwareSnapshot.Device> batchLegacyIdentities=java.util.Collections.emptyMap();
    static java.util.Map<String,HardwareSnapshot.Device> legacyBatchIdentities(HardwareSnapshot snapshot,
            java.util.List<BatchItem> items){
        java.util.Map<String,HardwareSnapshot.Device> identities=new java.util.LinkedHashMap<>();
        java.util.Map<String,String> values=new java.util.LinkedHashMap<>();
        for(BatchItem item:items){
            int split=item.key.lastIndexOf('/');
            if(split<=0)continue;
            String path=item.key.substring(0,split),node=item.key.substring(split+1);
            if(!com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(path))continue;
            HardwareSnapshot.Device device=com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(snapshot,path);
            if(device==null || !java.util.Arrays.asList("scaling_min_freq","scaling_max_freq","scaling_governor").contains(node))return null;
            if("scaling_governor".equals(node)){
                if(!CpuGovernorTransaction.available(device.value("scaling_available_governors")).contains(item.requested))return null;
            }else{
                try{
                    long requested=Long.parseLong(item.requested);
                    com.hydra.kernelmanager.hardware.CpuFrequencyChoices choices=com.hydra.kernelmanager.hardware.CpuFrequencyChoices.legacy(device,
                        "scaling_min_freq".equals(node)?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX);
                    if(!choices.values.contains(requested))return null;
                }catch(NumberFormatException e){return null;}
            }
            identities.put(path,device);values.put(item.key,item.requested);
        }
        for(String path:identities.keySet()){
            if(!values.containsKey(path+"/scaling_min_freq") && !values.containsKey(path+"/scaling_max_freq"))continue;
            try{
                long min=Long.parseLong(values.getOrDefault(path+"/scaling_min_freq",identities.get(path).value("scaling_min_freq")));
                long max=Long.parseLong(values.getOrDefault(path+"/scaling_max_freq",identities.get(path).value("scaling_max_freq")));
                if(min>max)return null;
            }catch(NumberFormatException e){return null;}
        }
        return identities;
    }
    private volatile boolean manualProfileBatch,restoreBatch;
    private volatile String manualWaltRetryKey,manualWaltVerifiedKey,verifiedWaltUnchangedKey;
    private int manualWaltRetries;
    private static final int MAX_MANUAL_WALT_REPLANS=3;

    static GovernorTunableTransaction.Setting manualWaltSetting(String key){
        if(key==null||key.lastIndexOf('/')<=0)return null;
        int split=key.lastIndexOf('/');
        return GovernorTunableTransaction.supported(key.substring(0,split))
                ?GovernorTunableTransaction.fromNode(key.substring(split+1)):null;
    }
    static boolean manualWaltTargetAllowed(HardwareSnapshot snapshot,String key,String requested){
        GovernorTunableTransaction.Setting setting=manualWaltSetting(key);
        if(snapshot==null||setting==null)return false;
        String path=key.substring(0,key.lastIndexOf('/'));
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        return d!=null&&GovernorTunableTransaction.canRestore(snapshot,d,setting,requested);
    }
    /** Rebind only an explicitly selected WALT target. The typed transaction
     * still validates the live expected value, including no-write verification. */
    private boolean dispatchManualWalt(HardwareSnapshot snapshot,BatchItem item){
        if(!manualWaltTargetAllowed(snapshot,item.key,item.requested))return false;
        String path=item.key.substring(0,item.key.lastIndexOf('/'));
        return applyGovernorTunable(snapshot,path,manualWaltSetting(item.key),
                batchValue(snapshot,item.key),item.requested,true);
    }
    /** Requeue previously verified WALT peers only if fresh evidence shows
     * that a later verified WALT step changed them. Preserve original approved
     * keys and targets; never replay non-WALT operations. */
    private boolean requeueManualWaltPeers(State completed){
        java.util.List<BatchItem> changed=new java.util.ArrayList<>();
        for(int i=0;i<batchIndex;i++){
            BatchItem prior=batchItems.get(i);
            if(manualWaltSetting(prior.key)==null || skippedManualTargets.contains(prior.key)
                    || prior.requested.equals(batchValue(completed.snapshot,prior.key)))continue;
            if(!manualWaltTargetAllowed(completed.snapshot,prior.key,prior.requested))return false;
            changed.add(prior);
        }
        if(changed.isEmpty())return true;
        if(manualWaltRetries>=MAX_MANUAL_WALT_REPLANS)return false;
        manualWaltRetries++;
        for(BatchItem prior:changed){
            batchItems.remove(prior);batchIndex--;batchApplied--;
        }
        batchItems.addAll(batchIndex,changed);
        batchLog.append("Manual WALT peer replan ").append(manualWaltRetries).append('/')
                .append(MAX_MANUAL_WALT_REPLANS).append(": ").append(changed.size()).append(" previously verified target(s).\n");
        android.util.Log.i("HydraPerf","Manual WALT peer replan "+manualWaltRetries+"/"+MAX_MANUAL_WALT_REPLANS);
        return true;
    }
    private volatile String manualCpuConstraintKey,verifiedManualCpuKey;
    private final java.util.Set<String> skippedManualTargets=new java.util.LinkedHashSet<>();
    private final java.util.Set<String> constrainedCpuTargets=new java.util.LinkedHashSet<>();
    private volatile java.util.function.BooleanSupplier automaticBatchCurrent=()->true;
    private volatile boolean automaticSuperseded;
    private volatile boolean automaticCpuUnchangedConflict;
    private volatile boolean automaticCpuPendingStep;
    private boolean automaticPendingVerification;
    private final java.util.Map<String,String> pendingCpuTargets=new java.util.LinkedHashMap<>();
    /** Main-thread batch result; never represents a verified application. */
    public java.util.Map<String,String> automaticPendingCpuTargets(){
        return automaticPendingVerification?new java.util.LinkedHashMap<>(pendingCpuTargets):java.util.Collections.emptyMap();
    }
    public boolean wasAutomaticSuperseded(){return automaticSuperseded;}
    public boolean hasAutomaticCpuUnchangedConflict(){return automaticCpuUnchangedConflict;}
    private volatile boolean automaticCpuStale;
    private volatile boolean automaticCpuDrift;
    private volatile boolean automaticCpuUnchanged;
    private java.util.Map<String,String> launchDrift=java.util.Collections.emptyMap();
    public java.util.Map<String,String> launchCpuDrift(){return launchDrift;}
    public boolean hasAutomaticCpuDrift(){return automaticCpuDrift;}
    private volatile boolean automaticCpusetDrift;
    public boolean hasAutomaticCpusetDrift(){return automaticCpusetDrift;}
    private volatile boolean automaticWaltConflict;
    public boolean hasAutomaticWaltConflict(){return automaticWaltConflict;}
    static boolean coherentWaltValue(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,String value){
        return snapshot!=null && GovernorTunableTransaction.valid(setting,value)
                && ProfileLiveNodes.governorWriteStillValid(snapshot,path,setting,value);
    }
    // Retry only a typed, proven pre-write conflict confirmed by refresh.
    static boolean recoverableWaltStale(HardwareSnapshot snapshot,String path,
            GovernorTunableTransaction.Setting setting,String expected,String requested,
            SystemTuningTransaction.Result result){
        if(result==null || result.status!=CpuLimitTransaction.Status.REJECTED
                || !result.retryableWaltConflict || result.companionChanged
                || !java.util.Objects.equals(requested,result.requested)
                || java.util.Objects.equals(expected,result.observed)
                || !coherentWaltValue(snapshot,path,setting,result.observed))return false;
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        return GovernorTunableTransaction.canRestore(snapshot,d,setting,requested);
    }
    // Recover only an already verified write followed by a coherent, permitted
    // replacement mask. Missing nodes, divergent effective masks and uncertain
    // writes must not enter the retry path.
    static boolean coherentCpusetRefresh(HardwareSnapshot snapshot,String path,String requested,java.util.List<Integer> offered){
        HardwareSnapshot.Device group=CpusetTransaction.find(snapshot,path);
        java.util.List<Integer> allowed=CpusetTransaction.allowed(snapshot,group);
        return offered.equals(allowed) && CpusetTransaction.permits(path,allowed,requested);
    }
    static boolean recoverableCpusetDrift(HardwareSnapshot snapshot,String key,String requested,String detail){
        if(snapshot==null || key==null || !key.endsWith("/cpus") || detail==null ||
                !detail.split("\n",2)[0].contains(": APPLIED — ") ||
                !detail.contains("Cpuset changed after verification.") || detail.contains("Refresh failed"))return false;
        String path=key.substring(0,key.lastIndexOf('/'));
        if(!CpusetTransaction.supported(path))return false;
        HardwareSnapshot.Device group=CpusetTransaction.find(snapshot,path);
        String actual=batchValue(snapshot,key);
        java.util.List<Integer> allowed=CpusetTransaction.allowed(snapshot,group);
        return actual!=null && !actual.equals(requested) &&
                CpusetTransaction.permits(path,allowed,actual) && CpusetTransaction.permits(path,allowed,requested);
    }
    /** True only after a CPU transaction stopped before attempting a write. */
    public boolean canRetryAutomaticCpuStale() { return automaticCpuStale; }
    private java.util.function.Consumer<Boolean> batchCompletion;
    private Runnable batchProgressListener;
    public void setBatchProgressListener(Runnable listener){batchProgressListener=listener;}
    private void logManualConstraint(String message){
        batchLog.append(message).append('\n');
        diagnosticLog.add(message);
    }

    static String constraintSummary(int unchanged,int skipped){
        return "CPU limits unchanged: "+unchanged+". Dependent settings skipped: "+skipped+". See Operations for details.";
    }

    private void dispatchBatch(State current) {
        if(automaticMode && !automaticBatchCurrent.getAsBoolean()){
            automaticSuperseded=true;
            automaticPendingVerification=!pendingCpuTargets.isEmpty();
            batchLog.append("Foreground changed; cancel remaining batch steps.\n");
            finishBatch(current,false);return;
        }
        // A dependent CPU operation must wait until the pending effective limit
        // is observed. Independent operations retain their normal typed validation.
        while(automaticMode && batchIndex<batchItems.size() &&
                PendingCpuBatch.defer(batchItems.get(batchIndex).key,pendingCpuTargets.keySet())){
            batchLog.append("Deferred dependent setting: ").append(batchItems.get(batchIndex).key).append('\n');
            batchIndex++;
        }
        while(manualProfileBatch && batchIndex<batchItems.size() && !constrainedCpuTargets.isEmpty()){
            BatchItem next=batchItems.get(batchIndex);
            String reason=ProfilePlanner.manualDependencyReason(current.snapshot,next,constrainedCpuTargets);
            if(reason==null)break;
            skippedManualTargets.add(next.key);
            logManualConstraint("Skipped "+next.key+" requested="+next.requested+" — "+reason);
            batchIndex++;
        }
        if (batchIndex>=batchItems.size()) {
            if(automaticMode && !pendingCpuTargets.isEmpty()){
                automaticPendingVerification=true;
                batchLog.append("Accepted CPU writes awaiting effective read-back; profile not yet verified.\n");
                finishBatch(current,false);return;
            }
            // One item already passed its transaction read-back and targeted refresh.
            if(manualProfileBatch && batchApplied==0 && !skippedManualTargets.isEmpty())finishBatch(current,true);
            else if (batchItems.size()==1) finishBatch(current,true);
            else verifyCompletedBatch(current);
            return;
        }
        BatchItem item=batchItems.get(batchIndex);
        manualCpuConstraintKey=null;verifiedManualCpuKey=null;
        manualWaltRetryKey=null;manualWaltVerifiedKey=null;verifiedWaltUnchangedKey=null;
        automaticCpuUnchanged=false;automaticCpuPendingStep=false;
        automaticCpuUnchangedConflict=false;automaticCpuStale=false;
        boolean accepted=false;
        stepState=current;
        dispatching=true;
        try { accepted=manualProfileBatch && manualWaltSetting(item.key)!=null
                ?dispatchManualWalt(current.snapshot,item):item.action.run(this,current.snapshot); }
        catch (RuntimeException e) { batchLog.append("Dispatch error: ").append(e.getClass().getSimpleName()).append('\n'); }
        finally { dispatching=false; stepState=null; }
        if (!accepted) {
            batchLog.append(item.description).append("\nNot started: stale or incompatible setting.\n");
            finishBatch(current,false);
        }
    }
    private void advanceBatch(State completed) {
        if (!batchRunning || worker.isShutdown()) return;
        BatchItem item=batchItems.get(batchIndex);
        batchLog.append(item.description).append('\n').append(completed.detail).append("\n\n");
        if(completed.cpuNotice!=null && batchCpuNotice==null)batchCpuNotice=completed.cpuNotice;
        String detail=completed.detail;
        // Each item verifies its live target and refreshes only the affected scope.
        boolean success=completed.connected && completed.snapshot!=null && (isVerifiedBatchDetail(detail) || ((automaticMode && automaticCpuUnchanged || item.key.equals(verifiedManualCpuKey) || item.key.equals(verifiedWaltUnchangedKey)) && detail.split("\\n",2)[0].contains(": UNCHANGED — ")))
                && item.requested.equals(batchValue(completed.snapshot,item.key))
                && !detail.contains("Refresh failed") && !detail.contains("after verification")
                && !detail.contains("Another policy changed") && !detail.contains("no longer present")
                && !detail.contains("became unavailable");
        if(automaticMode && automaticCpuPendingStep && completed.connected && completed.snapshot!=null){
            pendingCpuTargets.put(item.key,item.requested);
            batchLog.append("CPU write accepted; pending live verification. Continuing independent settings.\n");
            android.util.Log.i("HydraPerf","Pending CPU read-back: "+item.key+" → "+item.requested);
            batchIndex++;dispatchBatch(completed);return;
        }
        if(manualProfileBatch && completed.connected && completed.snapshot!=null &&
                item.key.equals(manualCpuConstraintKey)){
            constrainedCpuTargets.add(item.key);skippedManualTargets.add(item.key);
            logManualConstraint("CPU limit unchanged: "+item.key+" requested="+item.requested
                    +" observed="+batchValue(completed.snapshot,item.key)+" kHz after refresh. Cause unknown.");
            batchIndex++;dispatchBatch(completed);return;
        }
        if(manualProfileBatch && completed.connected && completed.snapshot!=null
                && item.key.equals(manualWaltRetryKey)){
            if(manualWaltRetries<MAX_MANUAL_WALT_REPLANS){
                manualWaltRetries++;
                batchLog.append("Manual WALT pre-write replan ").append(manualWaltRetries).append('/')
                        .append(MAX_MANUAL_WALT_REPLANS).append(": ").append(item.key).append('\n');
                android.util.Log.i("HydraPerf","Manual WALT pre-write replan "+manualWaltRetries+"/"+MAX_MANUAL_WALT_REPLANS);
                dispatchBatch(completed);return;
            }
            batchLog.append("Manual WALT replan budget exhausted.\n");
        }
        boolean verifiedManualWalt=manualProfileBatch && completed.connected && completed.snapshot!=null
                && item.key.equals(manualWaltVerifiedKey)
                && item.requested.equals(batchValue(completed.snapshot,item.key));
        if(verifiedManualWalt)success=true;
        if(automaticMode && !automaticBatchCurrent.getAsBoolean() && completed.connected
                && completed.snapshot!=null && knownAutomaticOutcome(detail)){
            automaticSuperseded=true;
            automaticPendingVerification=!pendingCpuTargets.isEmpty();
            batchLog.append("Obsolete batch step completed; reconcile latest target.\n");
            finishBatch(completed,false);return;
        }
        if (!success) {
            batchLog.append("Batch verification failed or refresh did not match the requested value.\n");
            // Only a previously verified CPU write followed by valid observed drift
            // is recoverable. Unknown write outcomes and transport failures stay fatal.
            State next=completed;
            if(automaticMode && automaticCpuDrift && completed.connected && completed.snapshot!=null){
                automaticPendingVerification=!pendingCpuTargets.isEmpty();
                batchLog.append("Verified CPU write with coherent companion drift; stop and replan.\n");
            }
            if(automaticMode && completed.connected && completed.snapshot!=null
                    && detail.split("\\n",2)[0].contains(": APPLIED — ")
                    && detail.contains("Frequency limit changed again after verification:")
                    && !detail.contains("Refresh failed")
                    && RootSession.isCpuLimitDrift(item.key,item.requested,batchValue(completed.snapshot,item.key))){
                automaticCpuDrift=true;
                invalidateBatchHistory(item.key);
                // Automatic preflight checks CPU identity before reusing this template.
                if(bootMode)next=new State(completed.title,detail,false,true,HardwareSnapshot.empty());
            }
            if(automaticMode && completed.connected &&
                    (automaticCpusetDrift || recoverableCpusetDrift(completed.snapshot,item.key,item.requested,detail))){
                automaticCpusetDrift=true;
                invalidateBatchHistory(item.key);
                batchLog.append("Coherent cpuset conflict; replan latest foreground with bounded retries.\n");
            }
            finishBatch(next,false);return;
        }
        batchApplied++; batchIndex++;
        if(batchProgressListener!=null)batchProgressListener.run();
        if(verifiedManualWalt && !requeueManualWaltPeers(completed)){
            batchLog.append("Manual WALT peer state incompatible or replan budget exhausted.\n");
            finishBatch(completed,false);return;
        }
        dispatchBatch(completed);
    }
    /** A readable snapshot alone must not hide an uncertain write. */
    public static boolean knownAutomaticOutcome(String detail){
        if(detail==null)return false;
        String normalized=detail.toLowerCase(java.util.Locale.ROOT);
        return !normalized.contains(": uncertain") && !normalized.contains("outcome unknown")
                && !normalized.contains("refresh failed") && !normalized.contains("transport failure");
    }
    static boolean isVerifiedBatchDetail(String detail) {
        if (detail==null) return false;
        String first=detail.split("\\n",2)[0];
        return first.contains(": APPLIED — ") && !detail.contains("Refresh failed")
                && !detail.contains("after verification") && !detail.contains("Another policy changed")
                && !detail.contains("no longer present") && !detail.contains("became unavailable");
    }
    public static String batchValue(HardwareSnapshot snapshot,String key) {
        if (snapshot==null || key==null || key.lastIndexOf('/')<=0) return null;
        com.hydra.kernelmanager.hardware.ExtraControls.Spec extra=com.hydra.kernelmanager.hardware.ExtraControls.forKey(key);
        if(extra!=null)return com.hydra.kernelmanager.hardware.ExtraControls.current(com.hydra.kernelmanager.hardware.ExtraControls.observed(snapshot,extra));
        int split=SystemTuningTransaction.schedulerSetting(key)==null
                ?key.lastIndexOf('/'):key.indexOf("/iosched/");
        String path=key.substring(0,split),node=key.substring(split+1);
        for (java.util.List<HardwareSnapshot.Device> devices:java.util.Arrays.asList(
                snapshot.cpu,snapshot.gpu,snapshot.memory,snapshot.storage,snapshot.scheduling)) {
            for (HardwareSnapshot.Device d:devices) {
                if (!path.equals(d.path)) continue;
                if (CpusetTransaction.supported(path) && CpusetTransaction.node(path).equals(node))
                    return SchedulingRestoreHistory.current(d,SchedulingRestoreHistory.Field.CPUSET);
                if (UclampTransaction.supported(path))
                    for (UclampTransaction.Setting setting:UclampTransaction.Setting.values())
                        if (setting.node.equals(node)) return UclampTransaction.normalize(setting,d.value(node));
                if ("scheduler".equals(node))
                    return SystemTuningTransaction.currentValue(d,SystemTuningTransaction.Setting.SCHEDULER);
                return d.value(node);
            }
        }
        return null;
    }
    public static long batchGpuCeiling(HardwareSnapshot snapshot) {
        if (snapshot==null) return -1;
        HardwareSnapshot.Device kgsl=null,devfreq=null;
        for (HardwareSnapshot.Device d:snapshot.gpu) {
            if ("/sys/class/kgsl/kgsl-3d0".equals(d.path)) kgsl=d;
            if (GpuLimitTransaction.PATH.equals(d.path)) devfreq=d;
        }
        if (devfreq==null || kgsl==null) return -1;
        return Math.max(0,GpuLimitTransaction.reportedCeiling(kgsl,GpuLimitTransaction.inspect(devfreq)));
    }
    /** Presentation only; the transaction still checks the actual reported ceiling. */
    public static boolean batchGpuWarningRequired(HardwareSnapshot snapshot,long requested){
        if(snapshot==null)return false;
        long ceiling=batchGpuCeiling(snapshot);
        if(ceiling<=0 || requested<=ceiling)return false;
        for(HardwareSnapshot.Device device:snapshot.gpu){
            if(GpuLimitTransaction.PATH.equals(device.path)){
                GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(device);
                return !caps.supported() || GpuLimitTransaction.warningCeiling(caps,ceiling)>0;
            }
        }
        return true;
    }
    public static boolean batchGpuFrequencyAllowed(HardwareSnapshot snapshot,long requested) {
        long ceiling=batchGpuCeiling(snapshot);
        return ceiling>=0 && (ceiling==0 || requested<=ceiling);
    }
    /** An already matching GPU limit needs no write or ceiling override. */
    public static boolean automaticGpuTargetAllowed(HardwareSnapshot snapshot,String key,String requested) {
        if(snapshot==null)return false;
        if(!GpuLimitTransaction.PATH.concat("/min_freq").equals(key) &&
                !GpuLimitTransaction.PATH.concat("/max_freq").equals(key))return false;
        if(!com.hydra.kernelmanager.profiles.TuningProfile.valid(key,requested))return false;
        if(requested.equals(batchValue(snapshot,key)))return true;
        long value=Long.parseLong(requested);
        if(batchGpuFrequencyAllowed(snapshot,value))return true;
        // KGSL max_gpuclk can mirror the user-configured devfreq max.
        // A selected profile authorizes a listed maximum step, not a change
        // to thermal/power controls. Preserve independent KGSL restrictions.
        if(!key.equals(GpuLimitTransaction.PATH+"/max_freq"))return false;
        long ceiling=batchGpuCeiling(snapshot);
        for(HardwareSnapshot.Device device:snapshot.gpu){
            GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(device);
            if(caps.supported() && caps.maxWritable && ceiling==caps.max &&
                    caps.choices(GpuLimitTransaction.Limit.MAX).contains(value))return true;
        }
        return false;
    }

    /** Preflight only. A higher minimum may depend on raising a mirrored
     * devfreq maximum first. The actual MIN action still checks the refreshed
     * KGSL ceiling after MAX is written and verified. */
    static boolean automaticGpuPlanAllowed(HardwareSnapshot snapshot,String key,
            java.util.Map<String,String> values){
        if(snapshot==null || key==null || values==null)return false;
        String requested=values.get(key);
        if(automaticGpuTargetAllowed(snapshot,key,requested))return true;
        String maxKey=GpuLimitTransaction.PATH+"/max_freq";
        String upper=values.get(maxKey);
        if(!key.equals(GpuLimitTransaction.PATH+"/min_freq") ||
                !TuningProfile.valid(key,requested) || !TuningProfile.valid(maxKey,upper))return false;
        long min=Long.parseLong(requested),max=Long.parseLong(upper);
        if(min>max || !automaticGpuTargetAllowed(snapshot,maxKey,upper))return false;
        long ceiling=batchGpuCeiling(snapshot);
        for(HardwareSnapshot.Device device:snapshot.gpu){
            GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(device);
            if(caps.supported() && ceiling==caps.max && min>caps.max && caps.minWritable
                    && caps.maxWritable && caps.steps.contains(min) && caps.steps.contains(max))return true;
        }
        return false;
    }

    /** Only a reviewed, mirrored devfreq maximum may be raised. */
    public static boolean batchGpuFrequencyReviewed(HardwareSnapshot snapshot,long requested,long reviewedCeiling) {
        long ceiling=batchGpuCeiling(snapshot);
        return ceiling>=0 && (ceiling==0 || requested<=ceiling
                || (reviewedCeiling>0 && reviewedCeiling==ceiling && !batchGpuWarningRequired(snapshot,requested)));
    }
    private void verifyCompletedBatch(State current) {
        java.util.Map<String,String> expected=new java.util.LinkedHashMap<>();
        for (BatchItem item:batchItems) {
            if(manualProfileBatch && skippedManualTargets.contains(item.key))continue;
            if (!item.requested.equals(batchValue(current.snapshot,item.key))) {
                batchLog.append("Earlier target changed during batch: ").append(item.key).append('\n');
                // For automatic CPU drift, obtain the complete live read-back
                // before categorizing the conflict. Never mark it successful from cache.
                if(!automaticMode || !RootSession.isCpuLimitDrift(item.key,item.requested,batchValue(current.snapshot,item.key))){
                    for (BatchItem affected:batchItems) invalidateBatchHistory(affected.key);
                    finishBatch(new State(current.title,current.detail,false,current.connected,null),false);
                    return;
                }
            }
            expected.put(item.key,item.requested);
            SystemTuningTransaction.Setting io=SystemTuningTransaction.schedulerSetting(item.key);
            if(io!=null){
                String queue=item.key.substring(0,item.key.indexOf("/iosched/"));
                expected.put(queue+"/scheduler",io.requiredScheduler);
                if(io.idleTunable())expected.put(queue+"/iosched/strict_guarantees","0");
            }
            int split=item.key.lastIndexOf('/');
            String base=item.key.substring(0,split),node=item.key.substring(split+1);
            if (CpusetTransaction.supported(base) && CpusetTransaction.node(base).equals(node))
                expected.put(base+"/"+CpusetTransaction.effectiveNode(base),item.requested);
            if (UclampTransaction.supported(base) && TuningProfile.clamp(node)!=null) {
                for (UclampTransaction.Setting setting:UclampTransaction.Setting.values())
                    addBatchCompanion(expected,current.snapshot,base+"/"+setting.node);
            }
            if (GovernorTunableTransaction.supported(base))
                expected.put(GovernorTunableTransaction.policyPath(base)+"/scaling_governor","walt");
            if(com.hydra.kernelmanager.hardware.SchedutilCatalog.profileKey(item.key))
                expected.put(base.substring(0,base.length()-"/schedutil".length())+"/scaling_governor","schedutil");
            if (node.equals("scaling_min_freq") || node.equals("scaling_max_freq")) {
                addBatchCompanion(expected,current.snapshot,base+"/scaling_min_freq");
                addBatchCompanion(expected,current.snapshot,base+"/scaling_max_freq");
            }
            if ((GpuLimitTransaction.PATH.equals(base)||com.hydra.kernelmanager.profiles.TuningProfile.standardGpuKey(item.key)) && (node.equals("min_freq") || node.equals("max_freq"))) {
                addBatchCompanion(expected,current.snapshot,base+"/min_freq");
                addBatchCompanion(expected,current.snapshot,base+"/max_freq");
            }
            if (SystemTuningTransaction.VM.equals(base) && (node.equals("dirty_ratio") || node.equals("dirty_background_ratio")))
                for (String field:new String[]{"dirty_ratio","dirty_background_ratio","dirty_bytes","dirty_background_bytes"})
                    addBatchCompanion(expected,current.snapshot,base+"/"+field);
        }
        final boolean automatic=automaticMode;
        worker.execute(()->{
            RootSession.Result result;
            try {
                result=batchLegacyIdentities.isEmpty()?session.verifyBatchValues(current.snapshot,expected,automatic,automaticBatchCurrent,!bootMode):
                        session.verifyLegacyBatch(current.snapshot,expected,batchLegacyIdentities);
            }
            catch (RuntimeException e) {
                session.close(); result=new RootSession.Result(RootSession.Status.ERROR,"Final verification error.");
            }
            final RootSession.Result checked=result;
            mainHandler.post(()->{
                if (!batchRunning) return;
                batchLog.append(checked.detail).append('\n');
                if (checked.snapshot==null) {
                    for (BatchItem item:batchItems) invalidateBatchHistory(item.key);
                }
                boolean connected=checked.status==RootSession.Status.CONNECTED;
                automaticCpuDrift=automaticMode && connected && checked.cpuLimitDrift;
                automaticCpusetDrift=automaticMode && connected && checked.cpusetDrift;
                automaticWaltConflict=automaticMode && connected && checked.waltDrift;
                if(!bootMode&&automaticCpuDrift&&!checked.driftTargets.isEmpty()){
                    pendingCpuTargets.putAll(checked.driftTargets);
                    automaticPendingVerification=true;
                }
                if(checked==RootSession.OBSOLETE_CHECK)automaticSuperseded=true;
                HardwareSnapshot next=bootMode&&automaticCpuDrift?HardwareSnapshot.empty():retrySnapshot(current.snapshot,checked,automaticCpuDrift,automaticCpusetDrift,automaticWaltConflict);
                finishBatch(new State(connected?"Connected":"Root disconnected",checked.detail,false,connected,next),
                        checked.snapshot!=null && connected);
            });
        });
    }

    /** An obsolete read or known CPU/WALT-only conflict invalidates values, not discovered topology.
     * This template is consumed by automatic profile preflight, which reads all
     * target nodes and dependencies again; failed reads still trigger discovery.
     * A failed verification never becomes successful by retaining this template.
     */
    static HardwareSnapshot retrySnapshot(HardwareSnapshot previous,RootSession.Result checked,
            boolean cpuDrift,boolean cpusetDrift,boolean waltDrift){
        if(checked.status!=RootSession.Status.CONNECTED)return null;
        if(cpusetDrift||checked.cpusetDrift)return HardwareSnapshot.empty();
        if(checked==RootSession.OBSOLETE_CHECK || (cpuDrift&&checked.cpuLimitDrift) || (waltDrift&&checked.waltDrift))
            return previous==null?HardwareSnapshot.empty():previous;
        return checked.snapshot;
    }

    private static void addBatchCompanion(java.util.Map<String,String> expected,HardwareSnapshot snapshot,String key) {
        String value=batchValue(snapshot,key);
        if (value!=null && !"Unavailable".equals(value)) expected.putIfAbsent(key,value);
    }

    private void invalidateBatchHistory(String key) {
        com.hydra.kernelmanager.hardware.ExtraControls.Spec extra=com.hydra.kernelmanager.hardware.ExtraControls.forKey(key);
        if(extra!=null){extraHistory.remove(extra.id);return;}
        int split=SystemTuningTransaction.schedulerSetting(key)==null
                ?key.lastIndexOf('/'):key.indexOf("/iosched/");
        if (split<=0) return;
        String base=key.substring(0,split),node=key.substring(split+1);
        if (base.startsWith(GovernorTunableTransaction.ROOT+"policy") && base.matches(".*/policy[0-9]+")) {
            try {
                int policy=Integer.parseInt(base.substring(base.lastIndexOf("policy")+6));
                for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values()) restoreHistory.invalidate(policy,field);
            } catch (NumberFormatException ignored) {}
        } else if (com.hydra.kernelmanager.hardware.SchedutilCatalog.rateKey(key)) {
            schedutilUndo=null;
        } else if (GpuLimitTransaction.PATH.equals(base)) {
            for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values()) gpuRestoreHistory.invalidate(field);
        } else {
            for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values())
                if (setting.node.equals(node)) systemRestoreHistory.invalidateAffected(base,setting);
            for (SchedulingRestoreHistory.Field field:SchedulingRestoreHistory.Field.values())
                if (SchedulingRestoreHistory.node(base,field).equals(node) && SchedulingRestoreHistory.supported(base,field))
                    schedulingRestoreHistory.invalidateAffected(base,field);
        }
    }

    private void finishBatch(State current,boolean success) {
        int count=batchItems.size();
        boolean partial=success && manualProfileBatch && !skippedManualTargets.isEmpty();
        String outcome=partial?(batchApplied==0?"NOT APPLIED":"PARTIALLY APPLIED"):success?"APPLIED":automaticPendingVerification?"PENDING":"STOPPED";
        String detail="Batch / "+outcome+" — "+batchApplied+"/"+count
                +" settings verified individually. "+(partial?constraintSummary(constrainedCpuTargets.size(),skippedManualTargets.size()-constrainedCpuTargets.size()):success?"Verified read-back passed.":automaticPendingVerification?"Waiting for effective CPU limits; dependent settings deferred.":"Review logs; execution stopped or final read-back failed. No automatic rollback.")
                +(batchCpuNotice==null?"":"\n"+batchCpuNotice)+"\n\n"+batchLog;
        long elapsed=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-batchStart);
        detail+="\nBatch total: "+elapsed+" ms.";
        android.util.Log.i("HydraPerf","Batch "+batchApplied+"/"+count+" in "+elapsed+" ms");
        java.util.function.Consumer<Boolean> completion=batchCompletion;
        batchCompletion=null;
        automaticBatchCurrent=()->true;
        if(partial)android.util.Log.w("HydraPerf",detail);
        batchRunning=false; batchItems=null; batchLog=null;
        batchLegacyIdentities=java.util.Collections.emptyMap();
        restoreBatch=false;manualProfileBatch=false;manualCpuConstraintKey=null;manualWaltRetryKey=null;manualWaltVerifiedKey=null;
        manualWaltRetries=0;skippedManualTargets.clear();constrainedCpuTargets.clear();
        diagnosticLog.add(detail);
        String notice = current.gpuNotice;
        if (notice != null && count > 1) notice += " Batch stopped. " + batchApplied + "/" + count + " verified.";
        state.setValue(new State(current.title,detail,false,current.connected,current.snapshot,notice,batchCpuNotice));
        if (completion!=null) completion.accept(success && !partial && current.connected && current.snapshot!=null);
    }

    /** Build a review list only from currently eligible, session-owned originals. */
    public java.util.List<BatchItem> restoreCandidates(HardwareSnapshot snapshot) {
        java.util.List<BatchItem> out=new java.util.ArrayList<>();
        State current=state.getValue();
        if (current==null || current.busy || !current.connected || snapshot==null || current.snapshot!=snapshot) return out;
        for(com.hydra.kernelmanager.hardware.ExtraControls.Spec extra:com.hydra.kernelmanager.hardware.ExtraControls.specs()){
            HardwareSnapshot.Device node=com.hydra.kernelmanager.hardware.ExtraControls.observed(snapshot,extra);
            String value=com.hydra.kernelmanager.hardware.ExtraControls.current(node);
            CpuRestoreHistory.Entry entry=extraHistory.get(extra.id);
            if(entry!=null&&entry.canRestore(value)&&com.hydra.kernelmanager.hardware.ExtraControls.editable(extra,node)
                    &&com.hydra.kernelmanager.hardware.ExtraControls.valid(extra,node,entry.original)){
                String key=com.hydra.kernelmanager.hardware.ExtraControls.BASE+"/"+extra.id;
                out.add(new BatchItem(key,extra.label+" restore",entry.original,
                    (c,fresh)->c.changeExtra(fresh,extra.id,value,entry.original)));
            }
        }
        for (HardwareSnapshot.Device d:snapshot.cpu) {
            if (!d.path.matches(".*/cpufreq/policy[0-9]+")) continue;
            int policy;
            try { policy=Integer.parseInt(d.path.substring(d.path.lastIndexOf("policy")+6)); }
            catch (NumberFormatException e) { continue; }
            CpuRestoreHistory.Entry minEntry=restoreHistory.get(policy,CpuRestoreHistory.Field.MIN);
            CpuRestoreHistory.Entry maxEntry=restoreHistory.get(policy,CpuRestoreHistory.Field.MAX);
            boolean hasMin=minEntry!=null && minEntry.canRestore(d.value("scaling_min_freq"));
            boolean hasMax=maxEntry!=null && maxEntry.canRestore(d.value("scaling_max_freq"));
            boolean maxFirst=false;
            if (hasMin && hasMax) {
                try { maxFirst=Long.parseLong(minEntry.original)>Long.parseLong(d.value("scaling_max_freq")); }
                catch (NumberFormatException ignored) {}
            }
            CpuRestoreHistory.Field[] cpuOrder=maxFirst
                    ?new CpuRestoreHistory.Field[]{CpuRestoreHistory.Field.MAX,CpuRestoreHistory.Field.MIN,CpuRestoreHistory.Field.GOVERNOR}
                    :new CpuRestoreHistory.Field[]{CpuRestoreHistory.Field.MIN,CpuRestoreHistory.Field.MAX,CpuRestoreHistory.Field.GOVERNOR};
            Long acceptedLimit=null;
            for (CpuRestoreHistory.Field field:cpuOrder) {
                CpuRestoreHistory.Entry entry=restoreHistory.get(policy,field);
                String node=field==CpuRestoreHistory.Field.MIN?"scaling_min_freq":
                        field==CpuRestoreHistory.Field.MAX?"scaling_max_freq":"scaling_governor";
                if (entry==null || !entry.canRestore(d.value(node))) continue;
                boolean eligible;
                if (field==CpuRestoreHistory.Field.GOVERNOR)
                    eligible=CpuGovernorTransaction.available(d.value("scaling_available_governors")).contains(entry.original);
                else {
                    CpuLimitTransaction.Limit limit=field==CpuRestoreHistory.Field.MIN?
                            CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX;
                    try {
                        long target=Long.parseLong(entry.original);
                        eligible=com.hydra.kernelmanager.hardware.CpuFrequencyChoices.from(d,limit,acceptedLimit).values.contains(target);
                        if (eligible) acceptedLimit=target;
                    } catch (NumberFormatException e) { eligible=false; }
                }
                if (eligible) addRestore(out,d.path+"/"+node,entry,(c,f)->c.restoreCpuValue(f,policy,field,entry));
            }
        }
        for (HardwareSnapshot.Device d:snapshot.gpu) {
            CpuRestoreHistory.Entry minEntry=gpuRestoreHistory.get(CpuRestoreHistory.Field.MIN);
            CpuRestoreHistory.Entry maxEntry=gpuRestoreHistory.get(CpuRestoreHistory.Field.MAX);
            boolean hasMin=minEntry!=null && GpuLimitTransaction.PATH.equals(d.path) && minEntry.canRestore(d.value("min_freq"));
            boolean hasMax=maxEntry!=null && GpuLimitTransaction.PATH.equals(d.path) && maxEntry.canRestore(d.value("max_freq"));
            boolean maxFirst=false;
            if (hasMin && hasMax) {
                try { maxFirst=Long.parseLong(minEntry.original)>Long.parseLong(d.value("max_freq")); }
                catch (NumberFormatException ignored) {}
            }
            CpuRestoreHistory.Field[] gpuOrder=maxFirst
                    ?new CpuRestoreHistory.Field[]{CpuRestoreHistory.Field.MAX,CpuRestoreHistory.Field.MIN,CpuRestoreHistory.Field.GOVERNOR}
                    :new CpuRestoreHistory.Field[]{CpuRestoreHistory.Field.MIN,CpuRestoreHistory.Field.MAX,CpuRestoreHistory.Field.GOVERNOR};
            Long acceptedGpu=null;
            for (CpuRestoreHistory.Field field:gpuOrder) {
                CpuRestoreHistory.Entry entry=gpuRestoreHistory.get(field);
                Long planned=field==CpuRestoreHistory.Field.GOVERNOR?null:acceptedGpu;
                if (GpuRestoreHistory.eligible(d,field,entry,planned)) {
                    if (field!=CpuRestoreHistory.Field.GOVERNOR) {
                        try { acceptedGpu=Long.parseLong(entry.original); } catch (NumberFormatException ignored) {}
                    }
                    addRestore(out,d.path+"/"+GpuRestoreHistory.node(field),entry,(c,f)->c.restoreGpuValue(f,field,entry));
                }
            }
        }
        for (HardwareSnapshot.Device d:SystemRestoreHistoryDevices(snapshot)) {
            boolean vm=SystemTuningTransaction.VM.equals(d.path);
            boolean dirtyRatioFirst=false;
            if (vm) {
                CpuRestoreHistory.Entry bg=systemRestoreHistory.get(d.path,SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO);
                CpuRestoreHistory.Entry ratio=systemRestoreHistory.get(d.path,SystemTuningTransaction.Setting.DIRTY_RATIO);
                if (bg!=null && ratio!=null && bg.canRestore(SystemTuningTransaction.currentValue(d,SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO))
                        && ratio.canRestore(SystemTuningTransaction.currentValue(d,SystemTuningTransaction.Setting.DIRTY_RATIO))) {
                    try { dirtyRatioFirst=Integer.parseInt(bg.original)>=Integer.parseInt(d.value("dirty_ratio")); }
                    catch (NumberFormatException ignored) {}
                }
            }
            java.util.List<SystemTuningTransaction.Setting> settings=new java.util.ArrayList<>(java.util.Arrays.asList(SystemTuningTransaction.Setting.values()));
            if (vm && !dirtyRatioFirst) {
                int rIdx=settings.indexOf(SystemTuningTransaction.Setting.DIRTY_RATIO);
                int bIdx=settings.indexOf(SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO);
                if (rIdx>=0 && bIdx>=0 && rIdx<bIdx) java.util.Collections.swap(settings,rIdx,bIdx);
            }
            Integer acceptedDirty=null;
            for (SystemTuningTransaction.Setting setting:settings) {
                CpuRestoreHistory.Entry entry=systemRestoreHistory.get(d.path,setting);
                boolean dirty=setting==SystemTuningTransaction.Setting.DIRTY_RATIO || setting==SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO;
                Integer planned=dirty?acceptedDirty:null;
                if (SystemRestoreHistory.eligible(d,setting,entry,planned)) {
                    if (dirty) {
                        try { acceptedDirty=Integer.parseInt(entry.original); } catch (NumberFormatException ignored) {}
                    }
                    addRestore(out,d.path+"/"+setting.node,entry,(c,f)->c.restoreSystemValue(f,d.path,setting,entry));
                }
            }
        }
        for (HardwareSnapshot.Device d:snapshot.scheduling) {
            boolean clampMaxFirst=false;
            if (UclampTransaction.supported(d.path)) {
                CpuRestoreHistory.Entry lo=schedulingRestoreHistory.get(d.path,SchedulingRestoreHistory.Field.UCLAMP_MIN);
                CpuRestoreHistory.Entry hi=schedulingRestoreHistory.get(d.path,SchedulingRestoreHistory.Field.UCLAMP_MAX);
                if (lo!=null && hi!=null && lo.canRestore(SchedulingRestoreHistory.current(d,SchedulingRestoreHistory.Field.UCLAMP_MIN))
                        && hi.canRestore(SchedulingRestoreHistory.current(d,SchedulingRestoreHistory.Field.UCLAMP_MAX))) {
                    clampMaxFirst=!UclampTransaction.compatible(lo.original,SchedulingRestoreHistory.current(d,SchedulingRestoreHistory.Field.UCLAMP_MAX));
                }
            }
            java.util.List<SchedulingRestoreHistory.Field> fields=new java.util.ArrayList<>(java.util.Arrays.asList(SchedulingRestoreHistory.Field.values()));
            if (clampMaxFirst) {
                int minIdx=fields.indexOf(SchedulingRestoreHistory.Field.UCLAMP_MIN);
                int maxIdx=fields.indexOf(SchedulingRestoreHistory.Field.UCLAMP_MAX);
                if (minIdx>=0 && maxIdx>=0 && minIdx<maxIdx) java.util.Collections.swap(fields,minIdx,maxIdx);
            }
            String acceptedClamp=null;
            for (SchedulingRestoreHistory.Field field:fields) {
                if (!SchedulingRestoreHistory.supported(d.path,field)) continue;
                CpuRestoreHistory.Entry entry=schedulingRestoreHistory.get(d.path,field);
                String planned=field.clamp!=null?acceptedClamp:null;
                if (SchedulingRestoreHistory.eligible(snapshot,d,field,entry,planned)) {
                    if (field.clamp!=null) acceptedClamp=entry.original;
                    addRestore(out,d.path+"/"+SchedulingRestoreHistory.node(d.path,field),entry,(c,f)->c.restoreSchedulingValue(f,d.path,field,entry));
                }
            }
        }
        out.sort(java.util.Comparator.comparingInt(i->i.key.endsWith("/scaling_governor")?1:0));
        return out.size()>TuningProfile.MAX_SETTINGS?new java.util.ArrayList<>(out.subList(0,TuningProfile.MAX_SETTINGS)):out;
    }

    private static java.util.List<HardwareSnapshot.Device> SystemRestoreHistoryDevices(HardwareSnapshot snapshot) {
        java.util.List<HardwareSnapshot.Device> devices=new java.util.ArrayList<>(snapshot.memory);
        devices.addAll(snapshot.storage);
        return devices;
    }

    private static void addRestore(java.util.List<BatchItem> out,String key,CpuRestoreHistory.Entry entry,BatchAction action) {
        out.add(new BatchItem(key,key+"\n"+entry.lastApplied+" → "+entry.original,entry.original,action));
    }

    public CpuRestoreHistory.Entry originalCpuValue(int policy, CpuRestoreHistory.Field field) {
        return restoreHistory.get(policy, field);
    }

    public boolean restoreCpuValue(HardwareSnapshot snapshot, int policy, CpuRestoreHistory.Field field,
            CpuRestoreHistory.Entry expectedEntry) {
        State current = currentState();
        CpuRestoreHistory.Entry entry = restoreHistory.get(policy, field);
        if (entry == null || entry != expectedEntry || entry.uncertain || current == null ||
                current.snapshot != snapshot || snapshot == null || !current.connected || current.busy) return false;
        String node = field == CpuRestoreHistory.Field.MIN ? "scaling_min_freq" :
                field == CpuRestoreHistory.Field.MAX ? "scaling_max_freq" : "scaling_governor";
        String path = "/sys/devices/system/cpu/cpufreq/policy" + policy;
        for (HardwareSnapshot.Device d : snapshot.cpu) {
            if (!path.equals(d.path) || !entry.canRestore(d.value(node))) continue;
            if (field == CpuRestoreHistory.Field.GOVERNOR)
                return applyCpuGovernor(snapshot, policy, entry.lastApplied, entry.original);
            try {
                CpuLimitTransaction.Limit limit=field==CpuRestoreHistory.Field.MIN
                        ?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX;
                long original=Long.parseLong(entry.original);
                if(!com.hydra.kernelmanager.hardware.CpuFrequencyChoices.from(d,limit).values.contains(original))return false;
                return applyCpuLimit(snapshot,policy,limit,Long.parseLong(entry.lastApplied),original,false);
            } catch (NumberFormatException e) { return false; }
        }
        return false;
    }

    // UI thread only: the busy state prevents duplicate queued commands.
    private boolean startupRequested;

    /** Once per controller lifetime, never on theme changes or repeated tab visits. */
    public void startAutomatically() {
        if (startupRequested) return;
        startupRequested=true;
        State current=state.getValue();
        if (current!=null && !current.busy && !current.connected) connect();
    }

    private final java.util.EnumSet<HardwareSnapshot.Page> failedPages=
            java.util.EnumSet.noneOf(HardwareSnapshot.Page.class);

    public void connect() {
        recordingDisconnected=false;
        failedPages.clear();
        submit("Connecting…", () -> {
            RootSession.Result connected=session.connect();
            if (connected.status!=RootSession.Status.CONNECTED) return connected;
            return new RootSession.Result(RootSession.Status.CONNECTED,"Root connected.",HardwareSnapshot.empty());
        }, false);
    }

    /** On-demand discovery is serialized with writes and never runs a background scan. */
    public void ensurePage(HardwareSnapshot.Page page,boolean retry) {
        State before=state.getValue();
        if (hasPendingCoreEdits() || page==null || before==null || before.busy || !before.connected || before.snapshot==null
                || worker.isShutdown() || before.snapshot.loaded(page)) return;
        if (!retry && failedPages.contains(page)) return;
        failedPages.remove(page);
        HardwareSnapshot baseline=before.snapshot;
        state.setValue(new State("Loading…","Loading "+page+"…",true,true,baseline));
        worker.execute(()->{
            RootSession.Result result;
            try {
                result=session.discoverPage(baseline,page);
                if (result.snapshot!=null) reconcileHistory(result.snapshot);
                android.util.Log.i("HydraPerf",result.detail);
                diagnosticLog.add(result.detail);
            } catch (RuntimeException e) {
                session.close();
                result=new RootSession.Result(RootSession.Status.ERROR,"Page discovery failed.");
            }
            final RootSession.Result loaded=result;
            mainHandler.post(()->{
                if (worker.isShutdown()) return;
                if (loaded.snapshot==null) failedPages.add(page);
                State next=toState(loaded,baseline);
                int removed=0;
                // Discovery can add dependencies, but must not silently discard queued edits
                // on unrelated pages. Rebind only if the target still has its reviewed baseline.
                if (loaded.snapshot!=null && stagedSnapshot==baseline) {
                    java.util.Iterator<java.util.Map.Entry<String,BatchItem>> it=staged.entrySet().iterator();
                    while (it.hasNext()) {
                        String key=it.next().getKey();
                        if (!java.util.Objects.equals(batchValue(baseline,key),batchValue(loaded.snapshot,key))) {
                            it.remove(); removed++;
                        }
                    }
                    stagedSnapshot=loaded.snapshot;
                } else if (!next.connected) clearStaged();
                if (removed>0) next=new State(next.title,next.detail+"\nPending edits changed externally: "+removed,
                        next.busy,next.connected,next.snapshot);
                state.setValue(next);
            });
        });
    }

    /** Fresh read-only preflight of only the pages used by a profile. */
    public boolean prepareProfile(com.hydra.kernelmanager.profiles.TuningProfile profile,
            java.util.function.Consumer<HardwareSnapshot> completed) {
        return prepareProfile(profile,()->true,completed);
    }
    public boolean prepareProfile(com.hydra.kernelmanager.profiles.TuningProfile profile,
            java.util.function.BooleanSupplier stillCurrent,java.util.function.Consumer<HardwareSnapshot> completed) {
        if (profile==null || stillCurrent==null) return false;
        return prepareProfilePages(profile.pages(),profile,stillCurrent,completed);
    }

    /** Read selected categories for creating a profile, even on a fresh launch. */
    public boolean prepareProfilePages(java.util.Set<HardwareSnapshot.Page> requested,
            java.util.function.Consumer<HardwareSnapshot> completed) {
        return prepareProfilePages(requested,null,()->true,completed);
    }
    // Finish the current read, but never start another page for a superseded target.
    // A null snapshot preserves the previous complete state and keeps partial reads out of planning.
    static RootSession.Result discoverProfilePages(HardwareSnapshot baseline,
            Iterable<HardwareSnapshot.Page> pages,java.util.function.BooleanSupplier stillCurrent,
            java.util.function.BiFunction<HardwareSnapshot,HardwareSnapshot.Page,RootSession.Result> discover){
        RootSession.Result result=new RootSession.Result(RootSession.Status.CONNECTED,"Profile ready.",baseline);
        for(HardwareSnapshot.Page page:pages){
            if(!stillCurrent.getAsBoolean())return cancelledPreflight();
            result=discover.apply(result.snapshot,page);
            if(result.snapshot==null || result.status!=RootSession.Status.CONNECTED)return result;
        }
        return stillCurrent.getAsBoolean()?result:cancelledPreflight();
    }
    private static RootSession.Result cancelledPreflight(){
        return new RootSession.Result(RootSession.Status.CONNECTED,"Obsolete profile discovery cancelled.");
    }
    private boolean prepareProfilePages(java.util.Set<HardwareSnapshot.Page> requested,
            com.hydra.kernelmanager.profiles.TuningProfile profile,java.util.function.BooleanSupplier stillCurrent,
            java.util.function.Consumer<HardwareSnapshot> completed){
        if (requested==null || requested.isEmpty() || requested.contains(null)) return false;
        final java.util.EnumSet<HardwareSnapshot.Page> pages=java.util.EnumSet.copyOf(requested);
        if (pages.contains(HardwareSnapshot.Page.ADVANCED) || pages.contains(HardwareSnapshot.Page.ZRAM))
            return false;
        if (pages.contains(HardwareSnapshot.Page.GOVERNOR)) pages.remove(HardwareSnapshot.Page.CPU);
        State before=state.getValue();
        if (completed==null || before==null || before.busy || !before.connected ||
                before.snapshot==null || worker.isShutdown() || !stagedItems().isEmpty() || hasPendingCoreEdits()) return false;
        state.setValue(new State("Loading profile…","Checking saved settings…",true,true,before.snapshot));
        worker.execute(()->{
            RootSession.Result result;
            HardwareSnapshot baseline=before.snapshot;
            try {
                result=!stillCurrent.getAsBoolean()?cancelledPreflight():
                        profile==null||!automaticMode?null:session.refreshProfileLive(baseline,profile,automaticCpuDrift&&!bootMode);
                if(result!=null)android.util.Log.i("HydraPerf","Profile / "+result.detail);
                else {
                    result=discoverProfilePages(baseline,pages,stillCurrent,(previous,page)->{
                        RootSession.Result read=session.discoverPage(previous,page);
                        android.util.Log.i("HydraPerf","Profile / "+read.detail);
                        return read;
                    });
                    if(result.status==RootSession.Status.CONNECTED && result.snapshot==null)
                        android.util.Log.i("HydraPerf","Profile / "+result.detail);
                }
                if(!automaticMode && profile!=null && result.status==RootSession.Status.CONNECTED && result.snapshot!=null){
                    result=session.refreshManualWaltProfile(result.snapshot,profile);
                    android.util.Log.i("HydraPerf","Profile / "+result.detail);
                }
                if (result.snapshot!=null) reconcileHistory(result.snapshot);
            } catch (RuntimeException e) {
                session.close();
                result=new RootSession.Result(RootSession.Status.ERROR,"Profile preflight failed.");
            }
            final RootSession.Result checked=result;
            mainHandler.post(()->{
                if (worker.isShutdown()) return;
                // A failed read is not a reviewable snapshot.
                State next=toState(checked,checked.snapshot==null?before.snapshot:null);
                state.setValue(next);
                completed.accept(checked.snapshot);
            });
        });
        return true;
    }

    /** A manual app launch verifies the entire saved profile, including unchanged entries. */
    public boolean verifyProfileForLaunch(com.hydra.kernelmanager.profiles.TuningProfile profile,
            java.util.function.Consumer<Boolean> completed) {
        return verifyProfileForLaunch(profile,()->true,completed);
    }
    public boolean verifyProfileForLaunch(com.hydra.kernelmanager.profiles.TuningProfile profile,
            java.util.function.BooleanSupplier stillCurrent,java.util.function.Consumer<Boolean> completed) {
        return verifyProfile(profile,"",stillCurrent,completed);
    }
    public boolean verifyBootProfile(com.hydra.kernelmanager.profiles.TuningProfile profile,String mask,
            java.util.function.BooleanSupplier stillCurrent,java.util.function.Consumer<Boolean> completed){
        return bootMode && mask!=null && verifyProfile(profile,mask,stillCurrent,completed);
    }
    private boolean verifyProfile(com.hydra.kernelmanager.profiles.TuningProfile profile,String bootMask,
            java.util.function.BooleanSupplier stillCurrent,java.util.function.Consumer<Boolean> completed){
        State before=state.getValue();
        if (profile==null || completed==null || before==null || before.busy || !before.connected ||
                before.snapshot==null || worker.isShutdown() || !stagedItems().isEmpty() || hasPendingCoreEdits()) return false;
        automaticCpuDrift=false;automaticCpusetDrift=false;automaticWaltConflict=false;
        final boolean automatic=automaticMode;
        java.util.Map<String,String> expected=ProfilePlanner.launchExpected(before.snapshot,profile,automaticMode);
        if (expected==null) return false;
        state.setValue(new State("Checking profile…","Verifying all app profile settings…",true,true,before.snapshot));
        worker.execute(()->{
            RootSession.Result result;
            try {
                result=session.verifyBatchValues(before.snapshot,expected,automatic,stillCurrent,!bootMode);
                if(!bootMask.isEmpty() && result.status==RootSession.Status.CONNECTED && result.snapshot!=null){
                    // One fresh, read-only probe. Never reapply a mask overridden by the vendor.
                    result=RootSession.checkedBootMask(session.probeCoreControl(result.snapshot),bootMask);
                }
            }
            catch(RuntimeException e) {
                session.close();
                result=new RootSession.Result(RootSession.Status.ERROR,"Profile verification failed.");
            }
            final RootSession.Result checked=result;
            mainHandler.post(()->{
                if (worker.isShutdown()) return;
                boolean connected=checked.status==RootSession.Status.CONNECTED;
                boolean success=connected && checked.snapshot!=null;
                automaticCpuDrift=automaticMode && connected && checked.cpuLimitDrift;
                automaticCpusetDrift=automaticMode && connected && checked.cpusetDrift;
                automaticWaltConflict=automaticMode && connected && checked.waltDrift;
                launchDrift=automaticCpuDrift?checked.driftTargets:java.util.Collections.emptyMap();
                boolean obsolete=automatic && !stillCurrent.getAsBoolean();
                String outcome=!connected?"disconnected":obsolete?"superseded":success?"passed":
                        automaticWaltConflict&&automaticCpuDrift?"CPU and WALT drift":
                        automaticWaltConflict?"WALT drift":automaticCpuDrift?"CPU drift":"failed";
                android.util.Log.i("HydraProfiles","App launch verification: "+outcome+" — "+checked.detail);
                if(automaticCpuDrift || automaticCpusetDrift || automaticWaltConflict)for(String key:expected.keySet())invalidateBatchHistory(key);
                // Final verification is read-only. An obsolete mismatch cannot
                // be fatal. Unknown failures still force discovery.
                HardwareSnapshot next=bootMode&&automaticCpuDrift?HardwareSnapshot.empty():retrySnapshot(before.snapshot,checked,automaticCpuDrift,automaticCpusetDrift,automaticWaltConflict);
                state.setValue(new State(connected?"Connected":"Root disconnected",checked.detail,false,
                        connected,obsolete && connected && next==null?HardwareSnapshot.empty():next));
                completed.accept(success && !obsolete);
            });
        });
        return true;
    }

    public void test() { submit("Testing…", session::test); }
    public void scan() { if(hasPendingCoreEdits())return; failedPages.clear(); submit("Scanning…", session::scan, false); }

    private volatile String supportInventory="Not collected. Use Collect full diagnostics.";
    public String supportInventory(){return supportInventory;}
    /** Explicit user action only; no new worker, periodic scan or tuning write. */
    public void collectSupportDiagnostics(){
        State current=state.getValue();
        if(current==null||current.busy||!current.connected||automaticMode||batchRunning
                ||worker.isShutdown()||!stagedItems().isEmpty())return;
        failedPages.clear();
        supportInventory="Collection started; no inventory available yet.";
        submit("Collecting diagnostics…",()->{
            RootSession.Result inventory=session.supportInventory();
            supportInventory=inventory.detail;
            if(inventory.status!=RootSession.Status.CONNECTED)
                return new RootSession.Result(inventory.status,"Support inventory interrupted; export available evidence.");
            RootSession.Result scan=session.scan();
            return new RootSession.Result(scan.status,"Support diagnostics: "+scan.detail,scan.snapshot);
        },false);
    }

    private volatile com.hydra.kernelmanager.hardware.ThermalProfiles thermalProfiles;
    public com.hydra.kernelmanager.hardware.ThermalProfiles thermalProfiles(){return thermalProfiles;}
    public boolean inspectThermalProfiles(HardwareSnapshot snapshot){
        if(!coreControlReady(snapshot))return false;
        submit("Reading thermal profiles…",()->{
            RootSession.Result result=session.scanThermalProfiles();
            thermalProfiles=result.snapshot==null?null:com.hydra.kernelmanager.hardware.ThermalProfiles.from(result.snapshot);
            return new RootSession.Result(result.status,"Thermal profiles: "+result.detail,null);
        });
        return true;
    }
    public boolean selectThermalProfile(HardwareSnapshot snapshot,com.hydra.kernelmanager.hardware.ThermalProfiles reviewed,String target){
        if(!coreControlReady(snapshot)||reviewed==null||reviewed!=thermalProfiles||!reviewed.canSelect(target))return false;
        failedPages.clear();
        submit("Changing thermal profile…",()->{
            RootSession.Result result=session.changeThermalProfile(reviewed,target);
            thermalProfiles=result.snapshot==null?null:com.hydra.kernelmanager.hardware.ThermalProfiles.from(result.snapshot);
            // A manufacturer profile may alter multiple limits. Invalidate cached controls
            // and restore ownership, even if the write outcome is uncertain.
            restoreHistory.invalidateTopology();schedulingRestoreHistory.invalidateTopology();schedutilUndo=null;
            return new RootSession.Result(result.status,result.detail.startsWith("Thermal profiles:")?result.detail:"Thermal profiles: "+result.detail,
                    result.status==RootSession.Status.CONNECTED?HardwareSnapshot.empty():null);
        },false);
        return true;
    }

    private final java.util.Map<String,CpuRestoreHistory.Entry> extraHistory=new java.util.concurrent.ConcurrentHashMap<>();
    public CpuRestoreHistory.Entry extraOriginal(String id){return extraHistory.get(id);}
    public boolean refreshExtras(HardwareSnapshot snapshot){
        if(!coreControlReady(snapshot))return false;
        submit("Refreshing Extras…",()->session.discoverPage(snapshot,HardwareSnapshot.Page.EXTRAS));return true;
    }
    public boolean changeExtra(HardwareSnapshot snapshot,String id,String expected,String requested){
        com.hydra.kernelmanager.hardware.ExtraControls.Spec spec=com.hydra.kernelmanager.hardware.ExtraControls.find(id);
        HardwareSnapshot.Device node=com.hydra.kernelmanager.hardware.ExtraControls.observed(snapshot,spec);
        State current=currentState();
        if(current==null||current.busy||!current.connected||current.snapshot!=snapshot||worker.isShutdown()
                ||(automaticMode&&(!batchRunning||!dispatching||!(bootMode?com.hydra.kernelmanager.hardware.ExtraControls.bootKey(com.hydra.kernelmanager.hardware.ExtraControls.BASE+"/"+id)
                :com.hydra.kernelmanager.hardware.ExtraControls.automaticKey(com.hydra.kernelmanager.hardware.ExtraControls.BASE+"/"+id))))
                ||(!batchRunning&&!stagedItems().isEmpty())
                ||!com.hydra.kernelmanager.hardware.ExtraControls.editable(spec,node)
                ||!expected.equals(com.hydra.kernelmanager.hardware.ExtraControls.current(node))
                ||!com.hydra.kernelmanager.hardware.ExtraControls.valid(spec,node,requested)||expected.equals(requested))return false;
        final boolean auto=automaticMode;
        submit("Changing "+spec.label+"…",()->{
            RootSession.Result result=session.changeExtra(snapshot,id,expected,requested);
            if(auto)return result; // Normal is owned by the durable automatic session, not manual history.
            if(result.detail.startsWith("Extras / "+id+": APPLIED")){
                CpuRestoreHistory.Entry old=extraHistory.get(id);
                String original=old!=null&&old.canRestore(expected)?old.original:expected;
                if(original.equals(requested))extraHistory.remove(id);
                else extraHistory.put(id,new CpuRestoreHistory.Entry(original,requested,false));
            }else if(!result.detail.startsWith("Extras / "+id+": REJECTED")){
                extraHistory.remove(id);
            }
            return result;
        },false);
        return true;
    }

    /** Explicit, read-only verification. Reuse the normal governor discovery
     * and reconciliation paths; never start background monitoring or reapply. */
    public boolean checkCpuOverrides(HardwareSnapshot snapshot){
        if(!coreControlReady(snapshot)||!restoreHistory.hasTrackedSettings())return false;
        submit("Checking CPU settings…",()->{
            RootSession.Result fresh=session.discoverPage(snapshot,HardwareSnapshot.Page.GOVERNOR);
            String report=restoreHistory.verificationReport(fresh.snapshot);
            android.util.Log.i("HydraCpuOverride",report);
            return new RootSession.Result(fresh.status,report+"\n"+fresh.detail,fresh.snapshot);
        });
        return true;
    }

    /** Only the current log dialog should see this check finish. */
    public static Runnable observeCpuCheck(androidx.lifecycle.LifecycleOwner owner,LiveData<State> states,Runnable refresh){
        androidx.lifecycle.Observer<State> observer=new androidx.lifecycle.Observer<State>(){
            @Override public void onChanged(State value){
                if(value==null||value.busy)return;
                states.removeObserver(this);
                refresh.run();
            }
        };
        states.observe(owner,observer);
        return ()->states.removeObserver(observer);
    }

    private boolean coreOperationReady(HardwareSnapshot snapshot){
        State current=state.getValue();
        return current!=null&&current.connected&&!current.busy&&snapshot!=null&&current.snapshot==snapshot
                &&!automaticMode&&!batchRunning&&!worker.isShutdown()&&stagedItems().isEmpty();
    }
    private boolean coreControlReady(HardwareSnapshot snapshot){
        return coreOperationReady(snapshot)&&!hasPendingCoreEdits();
    }
    public boolean stageCoreMask(HardwareSnapshot snapshot,java.util.Collection<Integer> desired){
        return coreOperationReady(snapshot)&&coreEdits.stage(snapshot,desired);
    }
    public void discardCoreEdits(){coreEdits.discard();}
    /** Auto-load only once per snapshot lifecycle and only on the manual CPU page. */
    public void ensureCoreControl(){
        State current=state.getValue();
        if(current==null||!coreControlReady(current.snapshot)||!current.snapshot.loaded(HardwareSnapshot.Page.CPU)
                ||CpusetTransaction.find(current.snapshot,CpuHotplugTransaction.INFO)!=null)return;
        HardwareSnapshot snapshot=current.snapshot;
        submit("Discovering CPU cores…",()->session.probeCoreControl(snapshot),false);
    }
    public boolean applyReviewedCoreMask(HardwareSnapshot snapshot,java.util.Collection<Integer> desired,boolean restore){
        if(!coreOperationReady(snapshot)||!coreEdits.submit(snapshot,desired,restore))return false;
        if(!dispatchCoreMask(snapshot,desired)){coreEdits.cancelSubmission();return false;}
        return true;
    }
    public boolean loadCoreControl(HardwareSnapshot snapshot){
        if(!coreControlReady(snapshot))return false;
        failedPages.clear();
        submit("Loading cores…",()->{
            RootSession.Result result=session.scanCoreControl(snapshot);
            CpuHotplugTransaction.Topology old=CpuHotplugTransaction.inspect(snapshot);
            if(old!=null&&!old.sameTopology(CpuHotplugTransaction.inspect(result.snapshot))){
                restoreHistory.invalidateTopology();schedulingRestoreHistory.invalidateTopology();schedutilUndo=null;
            }
            return result;
        },false);
        return true;
    }
    public boolean changeCores(HardwareSnapshot snapshot,java.util.List<Integer> cpus,boolean enable){
        if(!coreControlReady(snapshot)||!CpuHotplugTransaction.validRequest(CpuHotplugTransaction.inspect(snapshot),cpus,enable))return false;
        final java.util.List<Integer> requested=new java.util.ArrayList<>(cpus);
        failedPages.clear();
        submit("Changing CPU cores…",()->{
            try{
                return session.changeCores(snapshot,requested,enable);
            }finally{
                // A hotplug attempt may destroy/recreate policy and cpuset ownership.
                restoreHistory.invalidateTopology();
                schedulingRestoreHistory.invalidateTopology();
                schedutilUndo=null;
            }
        },false);
        return true;
    }
    /** Boot-only consent. Re-probe independently before and after changing core state. */
    public boolean applyBootCores(String mask,java.util.function.BooleanSupplier authorized,
            java.util.function.Consumer<Boolean> completed){
        State before=state.getValue();
        if(!bootMode || batchRunning || before==null || before.busy || !before.connected ||
                before.snapshot==null || worker.isShutdown() || !authorized.getAsBoolean())return false;
        state.setValue(new State("Applying…","Checking boot cores",true,true,before.snapshot));
        worker.execute(()->{
            boolean connected=false;
            HardwareSnapshot refreshed=null;
            try{
                RootSession.Result scan=session.scanCoreControl(before.snapshot);
                connected=scan.status==RootSession.Status.CONNECTED;
                CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(scan.snapshot);
                java.util.List<Integer> desired=CpuHotplugTransaction.bootTarget(live,mask);
                if(scan.status==RootSession.Status.CONNECTED && desired!=null && authorized.getAsBoolean()){
                    boolean changed=!live.online.equals(desired);
                    if(changed){
                        restoreHistory.invalidateTopology();
                        schedulingRestoreHistory.invalidateTopology();
                        schedutilUndo=null;
                        scan=session.changeCoreMask(scan.snapshot,desired,authorized);
                        connected=scan.status==RootSession.Status.CONNECTED;
                    }
                    CpuHotplugTransaction.Topology after=CpuHotplugTransaction.inspect(scan.snapshot);
                    boolean ok=connected && after!=null && live.present.equals(after.present)
                            && desired.equals(after.online) && (!changed||scan.detail.startsWith("CPU hotplug / cores: APPLIED"));
                    if(ok)refreshed=scan.snapshot;
                    diagnosticLog.add(scan.detail);
                }
            }catch(RuntimeException e){connected=false;diagnosticLog.add("Boot CPU mask verification failed.");}
            final HardwareSnapshot result=refreshed;
            final boolean online=connected;
            mainHandler.post(()->{
                boolean verified=result!=null && authorized.getAsBoolean();
                state.setValue(new State(online?"Connected":"Disconnected",verified?"Boot CPU mask verified":"Boot CPU mask unavailable",
                        false,online,result));
                completed.accept(verified);
            });
        });
        return true;
    }

    /** Manual hotplug batch, isolated from policy edits and automatic profiles. */
    public boolean changeCoreMask(HardwareSnapshot snapshot,java.util.Collection<Integer> desired){
        return coreControlReady(snapshot)&&dispatchCoreMask(snapshot,desired);
    }
    private boolean dispatchCoreMask(HardwareSnapshot snapshot,java.util.Collection<Integer> desired){
        if(!coreOperationReady(snapshot))return false;
        final java.util.Set<Integer> target=new java.util.TreeSet<>(desired);
        java.util.Map<Integer,Boolean> plan=CpuHotplugTransaction.plan(CpuHotplugTransaction.inspect(snapshot),target);
        if(plan==null||plan.isEmpty())return false;
        failedPages.clear();
        submit("Changing CPU cores…",()->{
            try{return session.changeCoreMask(snapshot,target);}
            finally{
                restoreHistory.invalidateTopology();
                schedulingRestoreHistory.invalidateTopology();
                schedutilUndo=null;
            }
        },false);
        return true;
    }
    public boolean changeCpuBoost(HardwareSnapshot snapshot,String path,String expected,String target){
        if(!coreControlReady(snapshot)||!com.hydra.kernelmanager.hardware.CpuBoost.writableSwitch(snapshot,path)
                ||!expected.equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(snapshot,path)))return false;
        submit("Changing CPU boost…",()->session.changeCpuBoost(snapshot,path,expected,target),false);
        return true;
    }
    /** Manual, single-policy write. A stale dialog cannot submit against a newer snapshot. */
    public boolean applyCpuLimit(HardwareSnapshot expectedSnapshot, int policy,
            CpuLimitTransaction.Limit limit, long expected, long requested) {
        return applyCpuLimit(expectedSnapshot,policy,limit,expected,requested,true);
    }

    private boolean applyCpuLimit(HardwareSnapshot expectedSnapshot,int policy,
            CpuLimitTransaction.Limit limit,long expected,long requested,boolean manualRetry) {
        State current = currentState();
        if (current == null || !current.connected || current.busy || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot) return false;
        CpuRestoreHistory.Field field = limit == CpuLimitTransaction.Limit.MIN ?
                CpuRestoreHistory.Field.MIN : CpuRestoreHistory.Field.MAX;
        final boolean automatic=automaticMode && batchRunning;
        final java.util.function.BooleanSupplier stillCurrent=automatic?automaticBatchCurrent:()->true;
        String prefix = "CPU policy" + policy + " / " + limit.name() + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                CpuLimitTransaction.Result result = session.cpuLimit(policy, limit, expected, requested, false,automatic,stillCurrent,
                        manualRetry && !automatic ? expectedSnapshot : null);
                if(!automatic && manualRetry && result.status==CpuLimitTransaction.Status.UNCHANGED)
                    verifiedManualCpuKey=GovernorTunableTransaction.ROOT+"policy"+policy+"/"+limit.node;
                if(automatic && result.status==CpuLimitTransaction.Status.UNCHANGED) automaticCpuUnchanged=true;
                if(automatic && result.retryableBeforeWrite) automaticCpuStale=true;
                if(automatic && result.knownUnchangedAfterWrite && !result.acceptedPending) automaticCpuUnchangedConflict=true;
                restoreHistory.record(policy, field, result.status, Long.toString(result.original),
                        Long.toString(result.requested), Long.toString(result.observed));
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraCpuWrite", detail+" expected="+expected+" requested="+requested+" original="+result.original+" observed="+result.observed);
                // Read actual kernel state after every attempt, never update from the requested value.
                RootSession.Result refreshed = session.refresh(current.snapshot,"CPU",GovernorTunableTransaction.ROOT+"policy"+policy);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot = refreshed.snapshot;
                reconcileHistory(snapshot);
                if (snapshot == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (snapshot != null) {
                    for (HardwareSnapshot.Device d : snapshot.cpu) {
                        if (d.path.endsWith("/policy" + policy)) {
                            android.util.Log.i("HydraCpuWrite", "After scan: policy" + policy
                                    + " min=" + d.value("scaling_min_freq")
                                    + " max=" + d.value("scaling_max_freq"));
                            String after = d.value(limit == CpuLimitTransaction.Limit.MIN ?
                                    "scaling_min_freq" : "scaling_max_freq");
                            if (result.status == CpuLimitTransaction.Status.APPLIED &&
                                    !Long.toString(requested).equals(after))
                                detail += "\nFrequency limit changed again after verification: " + after + " kHz.";
                        }
                    }
                }
                String cpuNotice=null;
                if(!automatic && connected && snapshot!=null){
                    String base=GovernorTunableTransaction.ROOT+"policy"+policy;
                    String target=base+"/"+limit.node;
                    cpuNotice=cpuNotes.record(snapshot,target,result,android.os.SystemClock.elapsedRealtime());
                    if(cpuNotice!=null){
                        if(manualProfileBatch)manualCpuConstraintKey=target;
                        detail=prefix+cpuNotice+"\n"+detail.substring(prefix.length());
                    }
                }
                if(automatic && result.acceptedPending){
                    String base=GovernorTunableTransaction.ROOT+"policy"+policy;
                    String target=base+"/"+limit.node;
                    String companion=base+"/"+(limit==CpuLimitTransaction.Limit.MIN?"scaling_max_freq":"scaling_min_freq");
                    String observed=batchValue(snapshot,target),other=batchValue(snapshot,companion);
                    boolean stable=connected && snapshot!=null && Long.toString(result.pendingCompanion).equals(other)
                            && (Long.toString(result.original).equals(observed)||Long.toString(requested).equals(observed));
                    if(stable){
                        automaticCpuPendingStep=true;
                        restoreHistory.invalidate(policy,field);
                        detail+="\nAccepted CPU write; pending effective verification.";
                    }else{
                        snapshot=null;
                        detail+="\nPending CPU write could not be reconciled safely; scan required.";
                    }
                }
                if(automatic && result.verifiedCompanionDrift){
                    String base=GovernorTunableTransaction.ROOT+"policy"+policy;
                    if(connected && snapshot!=null && coherentCpuRefresh(snapshot,base)){
                        automaticCpuDrift=true;
                        restoreHistory.invalidate(policy,CpuRestoreHistory.Field.MIN);
                        restoreHistory.invalidate(policy,CpuRestoreHistory.Field.MAX);
                        detail+="\nCoherent CPU companion drift; fresh profile replan required.";
                    }else{
                        snapshot=null;
                        detail+="\nRefresh failed: CPU companion drift could not be reconciled safely.";
                    }
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    // Require a separate explicit scan before another write.
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot,null,cpuNotice));
            } catch (RuntimeException e) {
                restoreHistory.invalidate(policy, field);
                session.close();
                publish(new State("Root error", prefix +
                        "Outcome unknown: " + e.getClass().getSimpleName() +
                        ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    static boolean coherentCpuRefresh(HardwareSnapshot snapshot,String base){
        if(snapshot==null)return false;
        for(HardwareSnapshot.Device d:snapshot.cpu){
            if(base.equals(d.path))return CpuLimitTransaction.coherentBounds(
                    d.value("cpuinfo_min_freq"),d.value("cpuinfo_max_freq"),
                    com.hydra.kernelmanager.hardware.CpuBoost.eligibleTable(d),d.value("scaling_min_freq"),d.value("scaling_max_freq"));
        }
        return false;
    }

    static boolean verifiedUnchangedCpuConstraint(CpuLimitTransaction.Result result,String target,String companion){
        return result.status==CpuLimitTransaction.Status.REJECTED && result.knownUnchangedAfterWrite
                && !result.acceptedPending && result.pendingCompanion>0 && result.original>0
                && result.original!=result.requested && result.original==result.observed
                && Long.toString(result.original).equals(target)
                && Long.toString(result.pendingCompanion).equals(companion);
    }

    /** Manual staged legacy edits only. The reviewed identity is captured by the picker. */
    public boolean applyLegacyCpu(HardwareSnapshot snapshot,HardwareSnapshot.Device reviewed,String node,String expected,String requested){
        State current=currentState();
        if(!batchRunning || !dispatching || current==null || !current.connected || current.busy
                || current.snapshot!=snapshot || snapshot==null || worker.isShutdown() || reviewed==null)return false;
        String path=reviewed.path;
        HardwareSnapshot.Device live=com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(snapshot,path);
        if(!com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.sameIdentity(reviewed,live)
                || !com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.sameIdentity(batchLegacyIdentities.get(path),live)
                || ("scaling_governor".equals(node) && !expected.equals(live.value(node))))return false;
        boolean governor="scaling_governor".equals(node);
        if(!governor && !"scaling_min_freq".equals(node) && !"scaling_max_freq".equals(node))return false;
        final long from,to;
        try{from=governor?0:Long.parseLong(expected);to=governor?0:Long.parseLong(requested);}
        catch(NumberFormatException e){return false;}
        String prefix="Legacy CPU / "+path+" / "+node+": ";
        beginStep(new State("Applying…",prefix+"Validating and writing…",true,true,snapshot));
        worker.execute(()->{
            try{
                CpuLimitTransaction.Status status;
                CpuLimitTransaction.Result frequency=null;
                String message;
                if(governor){
                    CpuGovernorTransaction.Result r=session.legacyCpuGovernor(snapshot,path,expected,requested);
                    status=r.status;message=r.detail;
                }else{
                    CpuLimitTransaction.Result r=session.legacyCpuLimit(snapshot,path,"scaling_min_freq".equals(node)
                            ?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX,from,to);
                    status=r.status;message=r.detail;
                    frequency=r;
                    if(status==CpuLimitTransaction.Status.UNCHANGED)verifiedManualCpuKey=path+"/"+node;
                }
                String detail=prefix+status+" — "+message;
                RootSession.Result refreshed=session.discoverPage(snapshot,HardwareSnapshot.Page.CPU);
                boolean connected=refreshed.status==RootSession.Status.CONNECTED;
                HardwareSnapshot fresh=refreshed.snapshot;
                HardwareSnapshot.Device after=com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(fresh,path);
                if(!com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.sameIdentity(reviewed,after)){
                    fresh=null;detail+="\nRefresh failed: Legacy policy identity changed or became unavailable.";
                }else if(status==CpuLimitTransaction.Status.APPLIED && !requested.equals(after.value(node))){
                    detail+="\nLegacy value changed after verification.";
                }
                if(status==CpuLimitTransaction.Status.UNCERTAIN)fresh=null;
                detail+="\n"+refreshed.detail;
                String cpuNotice=frequency!=null && connected && fresh!=null
                        ?cpuNotes.record(fresh,path+"/"+node,frequency,android.os.SystemClock.elapsedRealtime()):null;
                if(cpuNotice!=null)detail=prefix+cpuNotice+"\n"+detail.substring(prefix.length());
                android.util.Log.i("HydraLegacyCpu",detail);
                reconcileHistory(fresh);
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,fresh,null,cpuNotice));
            }catch(RuntimeException e){
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown; reconnect and scan.",false,false,null));
            }
        });
        return true;
    }

    public boolean applyCpuGovernor(HardwareSnapshot expectedSnapshot, int policy, String expected, String requested) {
        State current = currentState();
        if (current == null || !current.connected || current.busy || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot) return false;
        String prefix = "CPU policy" + policy + " / Governor: ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                CpuGovernorTransaction.Result result = session.cpuGovernor(policy, expected, requested);
                restoreHistory.record(policy, CpuRestoreHistory.Field.GOVERNOR, result.status,
                        result.original, result.requested, result.observed);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraCpuGovernor", detail);
                RootSession.Result refreshed = session.refresh(current.snapshot,"WALT",null);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot = refreshed.snapshot;
                reconcileHistory(snapshot);
                if (snapshot == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (snapshot != null) {
                    for (HardwareSnapshot.Device d : snapshot.cpu) {
                        if (d.path.endsWith("/policy" + policy)) {
                            String after = d.value("scaling_governor");
                            android.util.Log.i("HydraCpuGovernor", "After scan: policy" + policy
                                    + " governor=" + after + " min=" + d.value("scaling_min_freq")
                                    + " max=" + d.value("scaling_max_freq"));
                            if (result.status == CpuLimitTransaction.Status.APPLIED && !requested.equals(after))
                                detail += "\nGovernor changed again after verification: " + after;
                        }
                    }
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                restoreHistory.invalidate(policy, CpuRestoreHistory.Field.GOVERNOR);
                session.close();
                publish(new State("Root error", prefix + "Outcome unknown: "
                        + e.getClass().getSimpleName() + ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    public CpuRestoreHistory.Entry originalGpuValue(CpuRestoreHistory.Field field) {
        return gpuRestoreHistory.get(field);
    }

    public boolean restoreGpuValue(HardwareSnapshot snapshot, CpuRestoreHistory.Field field,
            CpuRestoreHistory.Entry expectedEntry) {
        State current = currentState();
        if (field == null || current == null || !current.connected || current.busy ||
                snapshot == null || current.snapshot != snapshot || worker.isShutdown()) return false;
        CpuRestoreHistory.Entry entry = gpuRestoreHistory.get(field);
        if (entry == null || entry != expectedEntry) return false;
        for (HardwareSnapshot.Device d : snapshot.gpu) {
            if (!GpuRestoreHistory.eligible(d, field, entry)) continue;
            if (field == CpuRestoreHistory.Field.GOVERNOR)
                return applyGpuGovernor(snapshot, entry.lastApplied, entry.original);
            try {
                return applyGpuLimit(snapshot, field == CpuRestoreHistory.Field.MIN ?
                        GpuLimitTransaction.Limit.MIN : GpuLimitTransaction.Limit.MAX,
                        Long.parseLong(entry.lastApplied), Long.parseLong(entry.original));
            } catch (NumberFormatException e) { return false; }
        }
        return false;
    }

    private static final class SchedutilUndo {
        final HardwareSnapshot snapshot;
        final String path,previous;
        SchedutilUndo(HardwareSnapshot snapshot,String path,String previous){
            this.snapshot=snapshot;this.path=path;this.previous=previous;
        }
    }
    private volatile SchedutilUndo schedutilUndo;
    public String previousSchedutilRate(HardwareSnapshot snapshot,String path){
        SchedutilUndo entry=schedutilUndo;
        if(entry==null||snapshot==null||entry.snapshot!=snapshot||!entry.path.equals(path))return null;
        com.hydra.kernelmanager.hardware.SchedutilCatalog.Candidate candidate=
                com.hydra.kernelmanager.hardware.SchedutilCatalog.find(snapshot,path);
        return candidate!=null&&candidate.eligible&&!entry.previous.equals(candidate.rate)?entry.previous:null;
    }
    boolean applyProfileSchedutil(HardwareSnapshot current,HardwareSnapshot reviewed,String path,String expected,String requested){
        com.hydra.kernelmanager.hardware.SchedutilCatalog.Candidate c=
                com.hydra.kernelmanager.hardware.SchedutilCatalog.find(current,path);
        if(!batchRunning || !dispatching || !com.hydra.kernelmanager.hardware.SchedutilCatalog.profileEligible(current,path)
                || c==null || !expected.equals(c.rate)
                || !SchedutilTransaction.sameProfileScope(reviewed,current,path))return false;
        return applySchedutilRate(current,path,requested,true,true);
    }
    public boolean applyStagedSchedutil(HardwareSnapshot current,HardwareSnapshot reviewed,String path,String expected,String requested){
        if(!batchRunning || !dispatching || automaticMode || !SchedutilTransaction.sameManualScope(reviewed,current,path)
                || !com.hydra.kernelmanager.hardware.SchedutilCatalog.validRate(requested))return false;
        com.hydra.kernelmanager.hardware.SchedutilCatalog.Candidate c=
                com.hydra.kernelmanager.hardware.SchedutilCatalog.find(current,path);
        if(c==null || !c.rate.equals(expected))return false;
        return applySchedutilRate(current,path,requested,true,true);
    }
    public boolean applySchedutilRate(HardwareSnapshot expected,String path,String requested,boolean restore){
        return applySchedutilRate(expected,path,requested,restore,false);
    }
    private boolean applySchedutilRate(HardwareSnapshot expected,String path,String requested,boolean restore,boolean profile){
        State current=currentState();
        if((profile?(!batchRunning||!dispatching):(automaticMode||batchRunning||dispatching))
                ||current==null||!current.connected||current.busy
                ||expected==null||current.snapshot!=expected||worker.isShutdown()||(!profile&&!stagedItems().isEmpty())
                ||!com.hydra.kernelmanager.hardware.SchedutilCatalog.validRate(requested))return false;
        com.hydra.kernelmanager.hardware.SchedutilCatalog.Candidate candidate=
                com.hydra.kernelmanager.hardware.SchedutilCatalog.find(expected,path);
        if(candidate==null||!candidate.eligible||requested.equals(candidate.rate)
                ||(!profile&&(restore?!requested.equals(previousSchedutilRate(expected,path)):
                    !com.hydra.kernelmanager.hardware.SchedutilCatalog.choices(candidate).contains(requested))))return false;
        schedutilUndo=null;
        String prefix="Schedutil / "+path+": ";
        beginStep(new State("Applying…",prefix+"Validating shared or policy-local scope…",true,true,expected));
        worker.execute(()->{
            try{
                SchedutilTransaction.Result result=session.schedutil(expected,path,requested,restore);
                HardwareSnapshot snapshot=result.snapshot;
                boolean connected=session.isAlive();
                if(!connected||result.status==CpuLimitTransaction.Status.UNCERTAIN)snapshot=null;
                if(snapshot!=null&&result.status==CpuLimitTransaction.Status.APPLIED)
                    schedutilUndo=new SchedutilUndo(snapshot,path,result.original);
                String detail=prefix+result.status+" — "+result.detail
                        +"\nOriginal="+result.original+" requested="+requested+" observed="+result.observed+" µs";
                if(snapshot==null)detail+="\nRefresh failed or outcome uncertain; scan hardware before editing.";
                reconcileHistory(snapshot);
                android.util.Log.i("HydraSchedutil",detail);
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,snapshot));
            }catch(RuntimeException e){
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown. Reconnect and scan.",false,false));
            }
        });
        return true;
    }

    private volatile StandardGpuTransaction.Undo standardGpuUndo;

    /** An undo belongs to one manual write and its verified snapshot only. */
    public StandardGpuTransaction.Undo standardGpuUndo(HardwareSnapshot snapshot){
        StandardGpuTransaction.Undo undo=standardGpuUndo;
        return undo!=null && undo.available(snapshot)?undo:null;
    }

    /** Profile writes use the same typed transaction and fresh identity guard. */
    boolean applyProfileStandardGpu(HardwareSnapshot current,HardwareSnapshot reviewed,String path,
            StandardGpuTransaction.Field field,String expected,String requested){
        if(!batchRunning||!dispatching
                || (automaticMode && !StandardGpuTransaction.automaticLimit(current,path,field))
                || !StandardGpuTransaction.sameProfileScope(reviewed,current,path)
                || !expected.equals(StandardGpuTransaction.current(current,field)))return false;
        return applyStandardGpu(current,field,requested,true);
    }
    public boolean applyStandardGpu(HardwareSnapshot expectedSnapshot,StandardGpuTransaction.Field field,String requested){
        return applyStandardGpu(expectedSnapshot,field,requested,false);
    }
    private boolean applyStandardGpu(HardwareSnapshot expectedSnapshot,StandardGpuTransaction.Field field,String requested,boolean profile){
        State current=currentState();
        if(profile?(!batchRunning||!dispatching):(automaticMode||batchRunning||dispatching))return false;
        if(current==null||!current.connected||current.busy
                ||expectedSnapshot==null||current.snapshot!=expectedSnapshot||worker.isShutdown()
                ||(!profile&&!stagedItems().isEmpty())||field==null||requested==null
                ||!StandardGpuTransaction.choices(expectedSnapshot,field).contains(requested)
                ||requested.equals(StandardGpuTransaction.current(expectedSnapshot,field)))return false;
        standardGpuUndo=null;
        String prefix="GPU Devfreq / "+field.name()+": ";
        beginStep(new State("Applying…",prefix+"Validating and writing experimental control…",true,true,current.snapshot));
        worker.execute(()->{
            try{
                long start=System.nanoTime(),commands=session.commandCount();
                StandardGpuTransaction.Result result=session.standardGpu(expectedSnapshot,field,requested,false);
                String detail=prefix+result.status+" — "+result.detail
                        +"\nOriginal="+result.original+" requested="+result.requested+" observed="+result.observed;
                RootSession.Result refreshed=session.discoverPage(current.snapshot,HardwareSnapshot.Page.GPU);
                boolean connected=refreshed.status==RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot=refreshed.snapshot;
                detail+="\n"+refreshed.detail+"\nTotal operation: "+
                        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)
                        +" ms; "+(session.commandCount()-commands)+" shell requests.";
                if(snapshot==null)detail+="\nRefresh failed: scan hardware before another write.";
                if(result.status==CpuLimitTransaction.Status.APPLIED&&snapshot!=null
                        &&!StandardGpuTransaction.confirms(expectedSnapshot,snapshot,field,requested)){
                    detail+="\nGPU value changed after verification or became unavailable.";
                    snapshot=null;
                }
                if(result.status==CpuLimitTransaction.Status.UNCERTAIN){
                    snapshot=null;
                    detail+="\nScan hardware manually before making another change. No automatic retry or rollback.";
                }
                if(!profile && connected && snapshot!=null && result.status==CpuLimitTransaction.Status.APPLIED)
                    standardGpuUndo=new StandardGpuTransaction.Undo(snapshot,field,result.original);
                reconcileHistory(snapshot);
                android.util.Log.i("HydraGpuWrite",detail);
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,snapshot));
            }catch(RuntimeException e){
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown: "+e.getClass().getSimpleName()
                        +". Reconnect and scan before further changes.",false,false));
            }
        });
        return true;
    }

    static boolean confirmedGpuConstraint(GpuLimitTransaction.Result result, HardwareSnapshot refreshed,
            boolean connected, boolean automatic) {
        // Keep the display usable only when two reads agree. Batch failure and
        // uncertain restore ownership are independent of the visible snapshot.
        GpuLimitTransaction.Capabilities pair = result.readback;
        if (automatic || !connected || refreshed == null || pair == null || !pair.supported()
                || result.observed == result.requested) return false;
        for (HardwareSnapshot.Device device : refreshed.gpu) {
            if (!GpuLimitTransaction.PATH.equals(device.path)) continue;
            GpuLimitTransaction.Capabilities fresh = GpuLimitTransaction.inspect(device);
            return fresh.supported() && fresh.min == pair.min && fresh.max == pair.max
                    && fresh.steps.equals(pair.steps);
        }
        return false;
    }

    public boolean applyGpuLimit(HardwareSnapshot expectedSnapshot, GpuLimitTransaction.Limit limit,
            long expected, long requested) {
        State current = currentState();
        if (limit == null || current == null || !current.connected || current.busy || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot) return false;
        if (batchGpuWarningRequired(expectedSnapshot,requested)) return false;
        boolean eligible = false;
        for (HardwareSnapshot.Device device : current.snapshot.gpu) {
            GpuLimitTransaction.Capabilities caps = GpuLimitTransaction.inspect(device);
            if (caps.canEdit(limit) && (limit == GpuLimitTransaction.Limit.MIN ? caps.min : caps.max) == expected
                    && requested != expected && caps.choices(limit).contains(requested)) {
                eligible = true;
                break;
            }
        }
        if (!eligible) return false;
        final boolean automatic = automaticMode;
        String prefix = "GPU KGSL / " + limit.name() + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                GpuLimitTransaction.Result result = session.gpuLimit(limit, expected, requested, false);
                gpuRestoreHistory.record(limit, result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraGpuWrite", detail);
                RootSession.Result refreshed = session.refresh(current.snapshot,"GPU",null);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot = refreshed.snapshot;
                reconcileHistory(snapshot);
                if (snapshot == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (snapshot != null) {
                    boolean found = false;
                    for (HardwareSnapshot.Device device : snapshot.gpu) {
                        if (!GpuLimitTransaction.PATH.equals(device.path)) continue;
                        found = true;
                        String after = device.value(limit == GpuLimitTransaction.Limit.MIN ? "min_freq" : "max_freq");
                        android.util.Log.i("HydraGpuWrite", "After scan: min=" + device.value("min_freq")
                                + " max=" + device.value("max_freq"));
                        if (result.status == CpuLimitTransaction.Status.APPLIED && !Long.toString(requested).equals(after))
                            detail += "\nGPU limit changed or became unavailable after verification: " + after;
                    }
                    if (!found) detail += "\nGPU interface no longer present in refreshed snapshot.";
                }
                boolean constrained = confirmedGpuConstraint(result,snapshot,connected,automatic);
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN && !constrained) {
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                String notice = null;
                if (constrained) {
                    String value = com.hydra.kernelmanager.hardware.HardwarePresentation.frequency(
                            Long.toString(result.observed), 1000000);
                    notice = "GPU " + (limit == GpuLimitTransaction.Limit.MAX ? "max" : "min")
                            + " is " + value + ". " + (result.status == CpuLimitTransaction.Status.REJECTED
                            ? "Request rejected." : "Requested limit may take effect later.");
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot, notice));
            } catch (RuntimeException e) {
                gpuRestoreHistory.invalidate(GpuRestoreHistory.field(limit));
                session.close();
                publish(new State("Root error", prefix + "Outcome unknown: "
                        + e.getClass().getSimpleName() + ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    public boolean applyGpuGovernor(HardwareSnapshot expectedSnapshot, String expected, String requested) {
        State current = currentState();
        if (current == null || !current.connected || current.busy || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot
                || !CpuGovernorTransaction.validName(expected) || !CpuGovernorTransaction.validName(requested)
                || expected.equals(requested)) return false;
        boolean eligible = false;
        for (HardwareSnapshot.Device d : current.snapshot.gpu) {
            if (GpuGovernorTransaction.canEdit(d) && expected.equals(d.value("governor"))
                    && GpuGovernorTransaction.choices(d).contains(requested)) {
                eligible = true;
                break;
            }
        }
        if (!eligible) return false;
        String prefix = "GPU KGSL / Governor: ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                CpuGovernorTransaction.Result result = session.gpuGovernor(expected, requested);
                gpuRestoreHistory.recordGovernor(result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraGpuGovernor", detail);
                RootSession.Result refreshed = session.refresh(current.snapshot,"GPU",null);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot = refreshed.snapshot;
                reconcileHistory(snapshot);
                if (snapshot == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (snapshot != null) {
                    boolean found = false;
                    for (HardwareSnapshot.Device d : snapshot.gpu) {
                        if (!GpuLimitTransaction.PATH.equals(d.path)) continue;
                        found = true;
                        String after = d.value("governor");
                        android.util.Log.i("HydraGpuGovernor", "After scan: governor=" + after
                                + " min=" + d.value("min_freq") + " max=" + d.value("max_freq"));
                        if (result.status == CpuLimitTransaction.Status.APPLIED && !requested.equals(after))
                            detail += "\nGovernor changed or became unavailable after verification: " + after;
                    }
                    if (!found) detail += "\nGPU interface no longer present in refreshed snapshot.";
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                gpuRestoreHistory.invalidate(CpuRestoreHistory.Field.GOVERNOR);
                session.close();
                publish(new State("Root error", prefix + "Outcome unknown: "
                        + e.getClass().getSimpleName() + ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    /** K4.2: only VM controls are exposed; storage UI follows in K4.3. */
    public CpuRestoreHistory.Entry originalSystemValue(String base, SystemTuningTransaction.Setting setting) {
        return systemRestoreHistory.get(base, setting);
    }

    public boolean restoreSystemValue(HardwareSnapshot snapshot, String base, SystemTuningTransaction.Setting setting,
            CpuRestoreHistory.Entry expectedEntry) {
        State current = currentState();
        if (current == null || current.busy || !current.connected || worker.isShutdown()
                || snapshot == null || current.snapshot != snapshot || !SystemTuningTransaction.validBase(setting, base))
            return false;
        CpuRestoreHistory.Entry entry = systemRestoreHistory.get(base, setting);
        if (entry == null || entry != expectedEntry ||
                !SystemRestoreHistory.eligible(SystemRestoreHistory.find(snapshot, base), setting, entry)) return false;
        return setting.storage
                ? applyStorageSetting(snapshot, base, setting, entry.lastApplied, entry.original, true)
                : applyMemorySetting(snapshot, setting, entry.lastApplied, entry.original);
    }

    public boolean applyMemorySetting(HardwareSnapshot expectedSnapshot, SystemTuningTransaction.Setting setting,
            String expected, String requested) {
        State current = currentState();
        if (setting == null || setting.storage || current == null || current.busy || !current.connected
                || worker.isShutdown() || current.snapshot == null || current.snapshot != expectedSnapshot
                || !SystemTuningTransaction.validValue(setting, expected)
                || !SystemTuningTransaction.validValue(setting, requested)
                || expected.equals(requested)) return false;
        if(setting.advancedVm() && (automaticMode || manualProfileBatch))return false;
        boolean eligible = false;
        for (HardwareSnapshot.Device d : current.snapshot.memory) {
            if (SystemTuningTransaction.VM.equals(d.path) && expected.equals(d.value(setting.node))
                    && SystemTuningTransaction.canSetMemory(d, setting,requested)) {
                eligible = true;
                break;
            }
        }
        if (!eligible) return false;
        String prefix = "Memory / " + setting.node + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                SystemTuningTransaction.Result result = session.systemTuning(
                        SystemTuningTransaction.VM, setting, expected, requested, false);
                systemRestoreHistory.record(SystemTuningTransaction.VM, setting, result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraMemoryWrite", detail);
                RootSession.Result refreshed = session.refresh(current.snapshot,setting.advancedVm()?"VM_ADVANCED":"VM",null);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot = refreshed.snapshot;
                reconcileHistory(snapshot);
                if (snapshot == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (snapshot != null) {
                    String after = "Unavailable";
                    for (HardwareSnapshot.Device d : snapshot.memory) {
                        if (!SystemTuningTransaction.VM.equals(d.path)) continue;
                        after = d.value(setting.node);
                        android.util.Log.i("HydraMemoryWrite", "After scan: " + setting.node + "=" + after
                                + " dirty_ratio=" + d.value("dirty_ratio")
                                + " dirty_background_ratio=" + d.value("dirty_background_ratio")
                                + " dirty_bytes=" + d.value("dirty_bytes")
                                + " dirty_background_bytes=" + d.value("dirty_background_bytes"));
                        break;
                    }
                    if (result.status == CpuLimitTransaction.Status.APPLIED && !requested.equals(after))
                        detail += "\nValue changed or became unavailable after verification: " + after;
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                publish(new State(connected ? "Connected" : "Root disconnected", detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                systemRestoreHistory.invalidateAffected(SystemTuningTransaction.VM, setting);
                session.close();
                publish(new State("Root error", prefix + "Outcome unknown: "
                        + e.getClass().getSimpleName() + ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    public boolean applyStorageSetting(HardwareSnapshot expectedSnapshot, String queue,
            SystemTuningTransaction.Setting setting, String expected, String requested) {
        return applyStorageSetting(expectedSnapshot, queue, setting, expected, requested, false);
    }

    boolean applyProfileStorage(HardwareSnapshot snapshot,String queue,SystemTuningTransaction.Setting setting,
            String expected,String requested) {
        return applyStorageSetting(snapshot,queue,setting,expected,requested,true);
    }

    private boolean applyStorageSetting(HardwareSnapshot expectedSnapshot, String queue,
            SystemTuningTransaction.Setting setting, String expected, String requested, boolean restoring) {
        State current = currentState();
        if (setting == null || !setting.storage || !SystemTuningTransaction.supportedQueue(queue)
                || current == null || current.busy || !current.connected || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot
                || !SystemTuningTransaction.validValue(setting, expected)
                || !SystemTuningTransaction.validValue(setting, requested)
                || expected.equals(requested)) return false;
        if(setting.experimentalQueue() && (automaticMode || manualProfileBatch || !stagedItems().isEmpty()))return false;
        if(setting.schedulerTunable() && !(batchRunning && dispatching))return false;
        boolean eligible = false;
        for (HardwareSnapshot.Device d : current.snapshot.storage) {
            if (queue.equals(d.path) && expected.equals(SystemTuningTransaction.currentValue(d, setting))
                    && (SystemTuningTransaction.storageChoices(d, setting).contains(requested)
                    || ((setting == SystemTuningTransaction.Setting.READ_AHEAD || setting==SystemTuningTransaction.Setting.NR_REQUESTS
                        || setting.schedulerTunable()) && SystemTuningTransaction.canEdit(d, setting)))) {
                eligible = true;
                break;
            }
        }
        if (!eligible) return false;
        HardwareSnapshot.Device reviewedDevice=SystemRestoreHistory.find(current.snapshot,queue);
        String reviewedScheduler=SystemTuningTransaction.scheduler(reviewedDevice.value("scheduler")).current;
        if(setting.experimentalQueue() && reviewedScheduler==null)return false;
        String prefix = "Storage / " + queue + " / " + setting.node + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                SystemTuningTransaction.Result result = session.systemTuning(queue, setting, expected, requested, false,reviewedScheduler);
                systemRestoreHistory.record(queue, setting, result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraStorageWrite", detail);
                RootSession.Result refreshed = automaticMode && !bootMode && result.status==CpuLimitTransaction.Status.APPLIED
                        ?session.refreshVerifiedAutomaticStorage(current.snapshot,queue,setting,requested)
                        :session.refresh(current.snapshot,"IO",queue);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot = refreshed.snapshot;
                reconcileHistory(snapshot);
                if (snapshot == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (snapshot != null) {
                    String after = null;
                    for (HardwareSnapshot.Device d : snapshot.storage) {
                        if (!queue.equals(d.path)) continue;
                        after = SystemTuningTransaction.currentValue(d, setting);
                        android.util.Log.i("HydraStorageWrite", "After scan: " + queue
                                + " scheduler=" + d.value("scheduler") + " read_ahead_kb=" + d.value("read_ahead_kb"));
                        break;
                    }
                    if (result.status == CpuLimitTransaction.Status.APPLIED && !requested.equals(after))
                        detail += "\nValue changed or became unavailable after verification: " + after;
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                publish(new State(connected ? "Connected" : "Root disconnected", detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                systemRestoreHistory.invalidateAffected(queue, setting);
                session.close();
                publish(new State("Root error", prefix + "Outcome unknown: "
                        + e.getClass().getSimpleName() + ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    /** A boot request already owns automatic mode. Manual requests must still match the UI. */
    public boolean changeSwap(HardwareSnapshot reviewed,ZramSwap.Target target,
            java.util.function.BooleanSupplier authorized,java.util.function.Consumer<ZramSwap.Result> done) {
        State before=state.getValue();
        if (target==null || authorized==null || done==null || before==null || before.busy ||
                !before.connected || batchRunning || worker.isShutdown() || hasPendingCoreEdits() ||
                !stagedItems().isEmpty() || automaticMode!=(reviewed==null) ||
                (reviewed!=null && before.snapshot!=reviewed)) return false;
        String prefix="ZRAM / "+target.path+": ";
        state.setValue(new State("Checking ZRAM…",prefix+"Checking swap and memory…",true,true,before.snapshot));
        worker.execute(()->{
            ZramSwap.Result result;
            HardwareSnapshot snapshot=null;
            boolean connected=false;
            try {
                result=session.changeSwap(reviewed,target,authorized);
                RootSession.Result refreshed=session.discoverPage(
                        before.snapshot==null?HardwareSnapshot.empty():before.snapshot,HardwareSnapshot.Page.ZRAM);
                connected=refreshed.status==RootSession.Status.CONNECTED;
                snapshot=refreshed.snapshot;
                if (snapshot!=null) reconcileHistory(snapshot);
                if (result.success && (!connected || !ZramSwap.matches(snapshot,target)))
                    result=new ZramSwap.Result(false,result.attempted,"Final ZRAM verification failed. Refresh before retrying.");
            } catch (RuntimeException e) {
                session.close();
                connected=false;
                snapshot=null;
                result=new ZramSwap.Result(false,true,"Outcome unknown. Reconnect and check swap.");
            }
            String detail=prefix+(result.success?"APPLIED":result.attempted?"UNCERTAIN":"REJECTED")+" — "+result.detail;
            android.util.Log.i("HydraZramWrite",detail);
            diagnosticLog.add(detail);
            State next=new State(connected?"Connected":"Root disconnected",detail,false,connected,snapshot);
            ZramSwap.Result outcome=result;
            mainHandler.post(()->{
                state.setValue(next);
                done.accept(outcome);
            });
        });
        return true;
    }

    public boolean configureZram(HardwareSnapshot expectedSnapshot, String path,
            ZramTransaction.Setting setting, String expected, String requested) {
        if (automaticMode) return false;
        State current = currentState();
        if (current == null || current.busy || !current.connected || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot
                || !ZramTransaction.validPath(path) || !ZramTransaction.validRequest(setting, requested)
                || expected == null || expected.equals(requested)) return false;
        boolean eligible = false;
        for (HardwareSnapshot.Device d : current.snapshot.memory) {
            if (path.equals(d.path) && expected.equals(ZramTransaction.current(d, setting))
                    && ZramTransaction.choices(current.snapshot, d, setting).contains(requested)) {
                eligible = true;
                break;
            }
        }
        if (!eligible) return false;
        String prefix = "ZRAM / " + path + " / " + setting.node + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                SystemTuningTransaction.Result result = session.configureZram(path, setting, expected, requested);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraZramWrite", detail);
                RootSession.Result refreshed = session.refresh(current.snapshot,"ZRAM",null);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot snapshot = refreshed.snapshot;
                reconcileHistory(snapshot);
                if (snapshot == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (snapshot != null && result.status == CpuLimitTransaction.Status.APPLIED) {
                    String after = null;
                    for (HardwareSnapshot.Device d : snapshot.memory)
                        if (path.equals(d.path)) { after = ZramTransaction.current(d, setting); break; }
                    if (!requested.equals(after) || ZramTransaction.swapState(path,ZramTransaction.swapTable(snapshot))
                            != ZramTransaction.SwapState.INACTIVE)
                        detail += "\nZRAM value or swap state changed after verification.";
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                publish(new State(connected ? "Connected" : "Root disconnected", detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                session.close();
                publish(new State("Root error", prefix + "Outcome unknown: "
                        + e.getClass().getSimpleName() + ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    public CpuRestoreHistory.Entry originalSchedulingValue(String path,SchedulingRestoreHistory.Field field) {
        return schedulingRestoreHistory.get(path,field);
    }

    // A preceding restore can reset another WALT value. Recognition of the
    // original allows only a no-write check, never ownership of a new value.
    static boolean alreadyRestoredWalt(HardwareSnapshot snapshot,String path,SchedulingRestoreHistory.Field field,
            CpuRestoreHistory.Entry reviewed,CpuRestoreHistory.Entry current){
        return field!=null && field.walt!=null && reviewed!=null && !reviewed.uncertain && current!=null
                && reviewed.original.equals(current.original) && reviewed.lastApplied.equals(current.lastApplied)
                && coherentWaltValue(snapshot,path,field.walt,reviewed.original);
    }

    public boolean restoreSchedulingValue(HardwareSnapshot snapshot,String path,SchedulingRestoreHistory.Field field,
            CpuRestoreHistory.Entry expectedEntry) {
        State current=currentState();
        if (current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || !SchedulingRestoreHistory.supported(path,field))
            return false;
        CpuRestoreHistory.Entry entry=schedulingRestoreHistory.get(path,field);
        HardwareSnapshot.Device group=CpusetTransaction.find(snapshot,path);
        if(restoreBatch && dispatching && alreadyRestoredWalt(snapshot,path,field,expectedEntry,entry))
            return applyGovernorTunable(snapshot,path,field.walt,entry.original,entry.original,true);
        if (entry==null || entry!=expectedEntry || !SchedulingRestoreHistory.eligible(snapshot,group,field,entry)){
            if(restoreBatch && dispatching && field.walt!=null)
                batchLog.append("Restore stopped: WALT ownership, access or compatibility changed at ")
                        .append(path).append('/').append(field.node).append(" observed=")
                        .append(SchedulingRestoreHistory.current(group,field)).append('\n');
            return false;
        }
        if (field==SchedulingRestoreHistory.Field.CPUSET)
            return applyCpuset(snapshot,path,entry.lastApplied,entry.original);
        if (field.clamp!=null)
            return writeUclamp(snapshot,path,field.clamp,entry.lastApplied,
                    SchedulingRestoreHistory.companion(group,field),entry.original);
        return applyGovernorTunable(snapshot,path,field.walt,entry.lastApplied,entry.original,true);
    }

    public boolean applyCpuset(HardwareSnapshot snapshot, String path, String expected, String requested) {
        State current = currentState();
        if (current == null || current.busy || !current.connected || worker.isShutdown()
                || snapshot == null || current.snapshot != snapshot || !CpusetTransaction.supported(path)
                || !CpusetTransaction.validMask(expected) || expected.equals(requested)) return false;
        HardwareSnapshot.Device group = CpusetTransaction.find(snapshot,path);
        java.util.List<Integer> allowed = CpusetTransaction.allowed(snapshot,group);
        if (group == null || !expected.equals(CpusetTransaction.normalize(group.value(CpusetTransaction.node(path))))
                || !CpusetTransaction.permits(path,allowed,requested)) return false;
        final boolean automatic=automaticMode && batchRunning;
        final java.util.function.BooleanSupplier stillCurrent=automatic?automaticBatchCurrent:()->true;
        String prefix = "Cpuset / " + path + ": ";
        beginStep(new State("Applying…",prefix+"Validating and writing…",true,true,snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                SystemTuningTransaction.Result result = session.applyCpuset(path,expected,requested,allowed,automatic,stillCurrent,
                        automatic&&CpusetTransaction.unified(path)?group.value("group_identity"):null);
                schedulingRestoreHistory.record(path,SchedulingRestoreHistory.Field.CPUSET,result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraCpusetWrite",detail);
                RootSession.Result refreshed = automatic && !CpusetTransaction.unified(path) && result.status==CpuLimitTransaction.Status.APPLIED
                        ?session.refreshVerifiedAutomaticCpuset(snapshot,path,requested)
                        :session.refresh(snapshot,"CPUSET",path);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot next = refreshed.snapshot;
                reconcileHistory(next);
                if (next == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (next != null && result.status == CpuLimitTransaction.Status.APPLIED) {
                    HardwareSnapshot.Device d = CpusetTransaction.find(next,path);
                    if (d == null || !requested.equals(CpusetTransaction.normalize(d.value(CpusetTransaction.node(path))))
                            || !requested.equals(CpusetTransaction.normalize(d.value(CpusetTransaction.effectiveNode(path)))))
                        detail += "\nCpuset changed after verification.";
                }
                if(automatic && result.retryableCpusetConflict && connected && coherentCpusetRefresh(next,path,requested,allowed)){
                    automaticCpusetDrift=true;
                    schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.CPUSET);
                    detail+="\nCoherent automatic cpuset conflict; fresh replan required.";
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    next = null;
                    detail += "\nScan manually before making another change.";
                }
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,next));
            } catch (RuntimeException e) {
                schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.CPUSET);
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown. Reconnect and scan.",false,false));
            }
        });
        return true;
    }

    public boolean applyUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested) {
        String checkedCompanion=companion;
        if (dispatching && batchRunning && setting!=null) {
            UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN
                    ?UclampTransaction.Setting.MAX:UclampTransaction.Setting.MIN;
            String key=path+"/"+other.node;
            String actual=batchValue(snapshot,key);
            if (!java.util.Objects.equals(actual,companion)) {
                boolean reviewed=false;
                for (int i=0;i<batchIndex;i++) {
                    BatchItem previous=batchItems.get(i);
                    if (key.equals(previous.key) && previous.requested.equals(actual)) { reviewed=true; break; }
                }
                if (!reviewed) return false;
                checkedCompanion=actual;
            }
        }
        return writeUclamp(snapshot,path,setting,expected,checkedCompanion,requested);
    }

    private boolean writeUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested) {
        State current=currentState();
        if (current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || !UclampTransaction.supported(path)
                || !UclampTransaction.permits(setting,expected,companion,requested) || expected.equals(requested)) return false;
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN
                ? UclampTransaction.Setting.MAX : UclampTransaction.Setting.MIN;
        if (d==null || !expected.equals(UclampTransaction.normalize(setting,d.value(setting.node)))
                || !companion.equals(UclampTransaction.normalize(other,d.value(other.node)))
                || !UclampTransaction.editable(d,setting)) return false;
        final boolean automatic=automaticMode && batchRunning;
        String prefix="Uclamp / "+path+" / "+setting.node+": ";
        beginStep(new State("Applying…",prefix+"Validating and writing…",true,true,snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                SystemTuningTransaction.Result result=session.applyUclamp(path,setting,expected,companion,requested,
                        automatic&&com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(path)?d.value("group_identity"):null);
                schedulingRestoreHistory.record(path,SchedulingRestoreHistory.Field.of(setting),result);
                String detail=prefix+result.status+" — "+result.detail;
                android.util.Log.i("HydraUclampWrite",detail);
                RootSession.Result refreshed=automatic && !com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(path) && result.status==CpuLimitTransaction.Status.APPLIED
                        ?session.refreshVerifiedAutomaticUclamp(snapshot,path,setting,requested,companion)
                        :session.refresh(snapshot,"UCLAMP",path);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected=refreshed.status==RootSession.Status.CONNECTED;
                HardwareSnapshot next=refreshed.snapshot;
                reconcileHistory(next);
                if (next==null) detail+="\nRefresh failed: "+refreshed.detail;
                if (next!=null && result.status==CpuLimitTransaction.Status.APPLIED) {
                    HardwareSnapshot.Device group=CpusetTransaction.find(next,path);
                    if (group==null || !requested.equals(UclampTransaction.normalize(setting,group.value(setting.node)))
                            || !companion.equals(UclampTransaction.normalize(other,group.value(other.node)))) {
                        schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.of(setting));
                        detail+="\nClamp state changed after verification.";
                    }
                }
                if (result.status==CpuLimitTransaction.Status.UNCERTAIN) {
                    next=null;
                    detail+="\nScan manually before making another change.";
                }
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,next));
            } catch (RuntimeException e) {
                schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.of(setting));
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown. Reconnect and scan.",false,false));
            }
        });
        return true;
    }

    public boolean applyGovernorTunable(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,
            String expected,String requested) {
        return applyGovernorTunable(snapshot,path,setting,expected,requested,false);
    }

    enum WaltDispatch { READY, VERIFY_ONLY, REPLAN, BLOCKED }
    // Earlier batch steps may have refreshed this node since ProfilePlanner captured it.
    // Never substitute a new expected value into a previously reviewed write.
    static WaltDispatch automaticWaltDispatch(HardwareSnapshot snapshot,String path,
            GovernorTunableTransaction.Setting setting,String expected,String requested){
        HardwareSnapshot.Device device=CpusetTransaction.find(snapshot,path);
        if(device==null || setting==null || !GovernorTunableTransaction.valid(setting,expected)
                || !GovernorTunableTransaction.canRestore(snapshot,device,setting,requested))
            return WaltDispatch.BLOCKED;
        if(requested.equals(device.value(setting.node)))return WaltDispatch.VERIFY_ONLY;
        return expected.equals(device.value(setting.node)) ? WaltDispatch.READY : WaltDispatch.REPLAN;
    }
    // Only a later, explicitly planned item can absorb a peer change.
    // Its own dispatch still performs live no-write verification and the final
    // batch read-back still covers it. Unmanaged or earlier peers must replan.
    static boolean pendingWaltMatch(java.util.List<BatchItem> items,int current,HardwareSnapshot next,
            String path,GovernorTunableTransaction.Setting setting){
        String key=path+"/"+setting.node;
        for(int i=current+1;i<items.size();i++){
            BatchItem item=items.get(i);
            if(key.equals(item.key))return coherentWaltValue(next,path,setting,item.requested);
        }
        return false;
    }
    private boolean automaticWaltBlocked;
    public boolean hasAutomaticWaltBlock(){return automaticWaltBlocked;}

    boolean applyProfileTunable(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,
            String expected,String requested) {
        if(automaticMode && !bootMode && batchRunning && dispatching){
            WaltDispatch decision=automaticWaltDispatch(snapshot,path,setting,expected,requested);
            // Equal expected and requested values force the typed transaction down its
            // no-write path. If live state drifted again, it must reject or replan.
            if(decision==WaltDispatch.VERIFY_ONLY)
                return applyGovernorTunable(snapshot,path,setting,requested,requested,true);
            if(decision!=WaltDispatch.READY){
                automaticWaltConflict=decision==WaltDispatch.REPLAN;
                automaticWaltBlocked=decision==WaltDispatch.BLOCKED;
                automaticPendingVerification=!pendingCpuTargets.isEmpty();
                android.util.Log.i("HydraWaltWrite","Preflight "+decision+" "+path+"/"+setting.node
                        +" expected="+expected+" observed="+batchValue(snapshot,path+"/"+setting.node)+" target="+requested);
                batchLog.append("WALT preflight ").append(decision).append(" ").append(path)
                        .append('/').append(setting.node).append(" expected=").append(expected)
                        .append(" observed=").append(batchValue(snapshot,path+"/"+setting.node))
                        .append(" target=").append(requested).append('\n');
                return false;
            }
        }
        return applyGovernorTunable(snapshot,path,setting,expected,requested,true);
    }

    private boolean applyGovernorTunable(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,
            String expected,String requested,boolean restoring) {
        State current=currentState();
        final boolean manual=manualProfileBatch && batchRunning && dispatching && !automaticMode && restoring;
        final boolean verifyOnly=(automaticMode || restoreBatch) && !bootMode && batchRunning && dispatching && restoring
                && java.util.Objects.equals(expected,requested);
        if (current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || !GovernorTunableTransaction.supported(path)
                || !GovernorTunableTransaction.valid(setting,expected) || !GovernorTunableTransaction.valid(setting,requested)
                || (!manual && !verifyOnly && expected.equals(requested))) return false;
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        if (d==null || !expected.equals(d.value(setting.node))
                || !(GovernorTunableTransaction.choices(snapshot,d,setting).contains(requested)
                        || ((restoring || !GovernorTunableTransaction.frequency(setting))
                            && GovernorTunableTransaction.canRestore(snapshot,d,setting,requested)))) return false;
        final boolean automatic=automaticMode && batchRunning;
        final java.util.function.BooleanSupplier stillCurrent=automatic?automaticBatchCurrent:()->true;
        final java.util.List<BatchItem> planned=(automatic || restoreBatch) && !bootMode?batchItems:null;
        final int currentIndex=batchIndex;
        final java.util.Set<String> priorWaltKeys=new java.util.LinkedHashSet<>();
        if(manual)for(int i=0;i<batchIndex;i++){
            String key=batchItems.get(i).key;
            if(manualWaltSetting(key)!=null&&!skippedManualTargets.contains(key))priorWaltKeys.add(key);
        }
        String prefix="WALT / "+path+" / "+setting.node+": ";
        beginStep(new State("Applying…",prefix+"Validating and writing…",true,true,snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                SystemTuningTransaction.Result result=session.applyGovernorTunable(path,setting,expected,requested,stillCurrent);
                schedulingRestoreHistory.record(path,SchedulingRestoreHistory.Field.of(setting),result);
                String detail=prefix+result.status+" — "+result.detail;
                RootSession.Result refreshed=automatic && (result.status==CpuLimitTransaction.Status.APPLIED
                        || (verifyOnly && result.status==CpuLimitTransaction.Status.UNCHANGED))
                        ?session.refreshVerifiedAutomaticGovernor(snapshot,path,setting,requested)
                        :automatic?session.refresh(snapshot,"WALT_TUNABLE",null):session.refreshManualWalt(snapshot,path,setting,priorWaltKeys);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected=refreshed.status==RootSession.Status.CONNECTED;
                HardwareSnapshot next=refreshed.snapshot;
                reconcileHistory(next);
                if (next==null) detail+="\nRefresh failed: "+refreshed.detail;
                if ((automatic||manual) && connected && recoverableWaltStale(next,path,setting,expected,requested,result)) {
                    if(automatic)automaticWaltConflict=true;
                    else manualWaltRetryKey=path+"/"+setting.node;
                    schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.of(setting));
                    android.util.Log.i("HydraWaltWrite","Pre-write conflict "+path+"/"+setting.node+
                            " expected="+expected+" observed="+result.observed+" target="+requested+
                            " refreshed="+batchValue(next,path+"/"+setting.node));
                    detail+="\nCoherent WALT pre-write conflict: expected="+expected+
                            " live="+result.observed+" requested="+requested+
                            "; fresh profile replan required.";
                }
                if(connected && result.status==CpuLimitTransaction.Status.UNCHANGED
                        && requested.equals(result.observed) && coherentWaltValue(next,path,setting,requested)){
                    verifiedWaltUnchangedKey=path+"/"+setting.node;
                    if(manual)manualWaltVerifiedKey=verifiedWaltUnchangedKey;
                    detail+="\nWALT target already satisfied; verified without writing.";
                }else if((automatic||manual) && connected && result.status==CpuLimitTransaction.Status.UNCHANGED
                        && requested.equals(result.observed) && next!=null){
                    String live=batchValue(next,path+"/"+setting.node);
                    HardwareSnapshot.Device refreshedDevice=CpusetTransaction.find(next,path);
                    if(!requested.equals(live) && coherentWaltValue(next,path,setting,live)
                            && GovernorTunableTransaction.canRestore(next,refreshedDevice,setting,requested)){
                        if(automatic)automaticWaltConflict=true;
                        else manualWaltRetryKey=path+"/"+setting.node;
                        detail+="\nWALT value changed after no-write verification; fresh replan required.";
                    }
                }
                if (next!=null && result.status==CpuLimitTransaction.Status.APPLIED) {
                    boolean coherentPeers=true, changedPeer=false, allPending=true;
                    if (!ProfileLiveNodes.governorWriteStillValid(next,path,setting,requested)) {
                        schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.of(setting));
                        detail+="\nTunable changed after verification.";
                    }
                    for (HardwareSnapshot.Device previous:snapshot.scheduling) {
                        if (path.equals(previous.path) || !GovernorTunableTransaction.supported(previous.path)
                                || !previous.fields.containsKey(setting.node)) continue;
                        HardwareSnapshot.Device after=CpusetTransaction.find(next,previous.path);
                        if (after==null || !previous.value(setting.node).equals(after.value(setting.node))) {
                            changedPeer=true;
                            coherentPeers &= after!=null && coherentWaltValue(next,previous.path,setting,after.value(setting.node));
                            schedulingRestoreHistory.invalidateWaltField(SchedulingRestoreHistory.Field.of(setting));
                            android.util.Log.i("HydraWaltWrite","Peer drift after "+path+"/"+setting.node+
                                    " target="+requested+" peer="+previous.path+" before="+previous.value(setting.node)+
                                    " after="+(after==null?"unavailable":after.value(setting.node)));
                            boolean matches=planned!=null && after!=null && stillCurrent.getAsBoolean()
                                    && pendingWaltMatch(planned,currentIndex,next,previous.path,setting);
                            allPending &= matches;
                            if(matches)detail+="\nPeer matches pending target; verify before continuing: "+previous.path;
                            else detail+="\nAnother policy changed or became unavailable: "+previous.path
                                    +" (restoration blocked for this field)";
                        }
                    }
                    if(manual && connected && coherentPeers && coherentWaltValue(next,path,setting,requested)){
                        manualWaltVerifiedKey=path+"/"+setting.node;
                        if(changedPeer)detail+="\nCoherent manual WALT peer change; revalidate remaining selected settings.";
                    }
                    if (automatic && connected && changedPeer && !allPending && coherentPeers
                            && coherentWaltValue(next,path,setting,requested)) {
                        automaticWaltConflict=true;
                        detail+="\nCoherent WALT peer change; fresh profile replan required.";
                    }
                }
                if (result.status==CpuLimitTransaction.Status.UNCERTAIN) {
                    next=null;
                    detail+="\nScan manually before making another change.";
                }
                android.util.Log.i("HydraWaltWrite",detail);
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,next));
            } catch (RuntimeException e) {
                schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.of(setting));
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown. Reconnect and scan.",false,false));
            }
        });
        return true;
    }

    public void disconnect() {
        if(automaticMode || hasPendingCoreEdits()) return;
        extraHistory.clear();
        recordingDisconnected=true;
        submit("Disconnecting…", () -> {
            session.close();
            return new RootSession.Result(RootSession.Status.DISCONNECTED, "Root session closed.");
        });
    }

    private void reconcileHistory(HardwareSnapshot snapshot) {
        if (snapshot == null) return;
        if(snapshot.loaded(HardwareSnapshot.Page.EXTRAS))extraHistory.entrySet().removeIf(entry->{
            com.hydra.kernelmanager.hardware.ExtraControls.Spec spec=com.hydra.kernelmanager.hardware.ExtraControls.find(entry.getKey());
            return !entry.getValue().canRestore(com.hydra.kernelmanager.hardware.ExtraControls.current(
                    com.hydra.kernelmanager.hardware.ExtraControls.observed(snapshot,spec)));
        });
        gpuRestoreHistory.observe(snapshot);
        systemRestoreHistory.observe(snapshot);
        schedulingRestoreHistory.observe(snapshot);
        restoreHistory.observePolicies(snapshot);
        String prefix = "/sys/devices/system/cpu/cpufreq/policy";
        for (HardwareSnapshot.Device d : snapshot.cpu) {
            if (!d.path.startsWith(prefix)) continue;
            String suffix = d.path.substring(prefix.length());
            if (!suffix.matches("0|[1-9][0-9]*")) continue;
            try {
                int policy = Integer.parseInt(suffix);
                observeCpuDrift(policy,CpuRestoreHistory.Field.MIN,d.value("scaling_min_freq"));
                observeCpuDrift(policy,CpuRestoreHistory.Field.MAX,d.value("scaling_max_freq"));
                observeCpuDrift(policy,CpuRestoreHistory.Field.GOVERNOR,d.value("scaling_governor"));
            } catch (NumberFormatException ignored) {}
        }
    }

    private void observeCpuDrift(int policy,CpuRestoreHistory.Field field,String observed){
        String drift=restoreHistory.observe(policy,field,observed);
        if(drift!=null){
            android.util.Log.i("HydraCpuOverride",drift);
            diagnosticLog.add(drift);
        }
    }

    private void submit(String title, Operation operation) {
        submit(title, operation, true);
    }

    private void submit(String title, Operation operation, boolean retainPreviousSnapshot) {
        State current = currentState();
        if (current == null || current.busy || worker.isShutdown()) return;
        beginStep(new State(title, "Working on the root worker.", true, current.connected, current.snapshot));
        worker.execute(() -> {
            try {
                long started=System.nanoTime(), commands=session.commandCount();
                RootSession.Result result = operation.run();
                android.util.Log.i("HydraPerf",title+" "+
                        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)+" ms; "+
                        (session.commandCount()-commands)+" shell requests");
                reconcileHistory(result.snapshot);
                publish(toState(result, retainPreviousSnapshot ? current.snapshot : null));
            } catch (RuntimeException e) {
                session.close();
                publish(new State("Root error", e.getClass().getSimpleName(), false, false));
            }
        });
    }

    private static State toState(RootSession.Result result, HardwareSnapshot previous) {
        String title;
        switch (result.status) {
            case CONNECTED: title = "Connected"; break;
            case UNAVAILABLE: title = "Root unavailable"; break;
            case DENIED_OR_EXITED: title = "Root not granted / shell closed"; break;
            case TIMEOUT: title = "Timed out"; break;
            case ERROR: title = "Root error"; break;
            default: title = "Not connected";
        }
        boolean connected = result.status == RootSession.Status.CONNECTED;
        return new State(title, result.detail, false, connected,
                connected ? (result.snapshot != null ? result.snapshot : previous) : null);
    }

    @Override protected void onCleared() {
        worker.shutdown();
        // Never wait for a root permission prompt or process teardown on the UI thread.
        Thread cleanup = new Thread(()->{
            // Wait for the serialized worker to finish before closing the root session.
            try {
                while (!worker.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) {}
            } catch(InterruptedException e) { Thread.currentThread().interrupt(); return; }
            session.close();
        }, "HydraRootCleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    private interface Operation { RootSession.Result run(); }
}
