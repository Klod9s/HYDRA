// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import androidx.lifecycle.LiveData;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** UI-scoped owner; survives Activity recreation but not final Activity destruction. */
public final class RootController extends ViewModel {
    public static final class State {
        public final String title, detail;
        public final boolean busy, connected;
        public final HardwareSnapshot snapshot;
        State(String title, String detail, boolean busy, boolean connected) {
            this(title, detail, busy, connected, null);
        }
        State(String title, String detail, boolean busy, boolean connected, HardwareSnapshot snapshot) {
            this.title = title; this.detail = detail; this.busy = busy; this.connected = connected;
            this.snapshot = snapshot;
        }
    }

    private final RootSession session = new RootSession();
    private RecoveryStore recoveryStore;
    private RecoveryJournal recovery;
    /** Activity provides application context before root startup. */
    public void initializeRecovery(android.content.Context context) {
        if (recovery!=null) return;
        recoveryStore=new RecoveryStore(context);
        recovery=new RecoveryJournal(recoveryStore);
    }
    public java.util.List<RecoveryJournal.Entry> recoveryEntries() {
        return recovery==null?java.util.Collections.emptyList():recovery.entries();
    }
    public boolean recoveryReady() { return recovery!=null && recovery.ready(); }
    public boolean recoveryBlocked() { return recovery!=null && recovery.hasBlocked(); }

    private boolean journalBegin(String prefix,HardwareSnapshot snapshot,String key,String before,String requested) {
        try {
            if (recovery==null) throw new java.io.IOException("Recovery unavailable");
            recovery.begin(key,before,requested);
            return true;
        } catch(java.io.IOException e) {
            android.util.Log.w("HydraRecovery","Write blocked before dispatch: "+e.getMessage());
            publish(new State("Connected",prefix+"REJECTED — "+e.getMessage()+". No kernel write attempted.",
                    false,true,snapshot));
            return false;
        }
    }
    private boolean journalFinish(String key,CpuLimitTransaction.Status status,boolean companionChanged,
            String detail,HardwareSnapshot snapshot) {
        try {
            boolean safe= !companionChanged && snapshot!=null && !detail.contains("Refresh failed")
                    && !detail.contains("after verification") && !detail.contains("Another policy changed")
                    && !detail.contains("no longer present") && !detail.contains("became unavailable");
            recovery.finish(key,safe && status==CpuLimitTransaction.Status.APPLIED,
                    safe && (status==CpuLimitTransaction.Status.REJECTED || status==CpuLimitTransaction.Status.UNCHANGED
                            || status==CpuLimitTransaction.Status.ROLLED_BACK),snapshot);
            return !recovery.hasBlocked();
        } catch(java.io.IOException | RuntimeException e) {
            android.util.Log.w("HydraRecovery","Journal finalization failed: "+e.getMessage());
            return false;
        }
    }
    private void blockRecovery() {
        if (recovery!=null) try { recovery.blockAll(); }
        catch(java.io.IOException e) { android.util.Log.w("HydraRecovery","Could not mark recovery blocked"); }
    }
    public void forgetRecovery() {
        submit("Clearing recovery…",()->{
            try {
                if (recovery==null) throw new java.io.IOException("Recovery unavailable");
                recovery.forget();
                return new RootSession.Result(RootSession.Status.CONNECTED,"Recovery records forgotten. No kernel settings changed.");
            } catch(java.io.IOException e) {
                return new RootSession.Result(RootSession.Status.CONNECTED,"Could not clear recovery: "+e.getMessage());
            }
        });
    }
    private final CpuRestoreHistory restoreHistory = new CpuRestoreHistory();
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
        if (batchRunning) mainHandler.post(()->advanceBatch(value));
        else state.postValue(value);
    }
    public java.util.List<BatchItem> stagedItems() {
        State current=state.getValue();
        if (current==null || current.snapshot!=stagedSnapshot) { staged.clear(); stagedSnapshot=null; }
        return new java.util.ArrayList<>(staged.values());
    }
    public boolean stage(HardwareSnapshot snapshot,BatchItem item) {
        State current=state.getValue();
        if (current==null || current.busy || !current.connected || snapshot==null
                || current.snapshot!=snapshot || item==null) return false;
        stagedItems();
        if (!staged.containsKey(item.key) && staged.size()>=64) return false;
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
        State current=state.getValue();
        if (current==null || current.busy || !current.connected || current.snapshot!=snapshot || snapshot==null) return false;
        stagedItems();
        staged.remove(key);
        return true;
    }
    public boolean runBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items) {
        return runBatch(snapshot,items,null);
    }

    /** Completion is delivered once, after final verification, on the main thread. */
    public boolean runBatch(HardwareSnapshot snapshot,java.util.List<BatchItem> items,
            java.util.function.Consumer<Boolean> completion) {
        State current=state.getValue();
        if (batchRunning || current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || items==null || items.isEmpty() || items.size()>64) return false;
        java.util.HashSet<String> keys=new java.util.HashSet<>();
        for (BatchItem item:items) if (item==null || !keys.add(item.key)) return false;
        batchItems=new java.util.ArrayList<>(items);
        batchIndex=0; batchApplied=0; batchLog=new StringBuilder(); batchStart=System.nanoTime();
        clearStaged();
        batchCompletion=completion;
        batchRunning=true;
        state.setValue(new State("Applying…","Batch / Validating selected settings…",true,true,snapshot));
        dispatchBatch(current);
        return true;
    }
    private long batchStart;
    private java.util.function.Consumer<Boolean> batchCompletion;
    private void dispatchBatch(State current) {
        if (batchIndex>=batchItems.size()) {
            // One item already passed its transaction read-back and targeted refresh.
            if (batchItems.size()==1) finishBatch(current,true);
            else verifyCompletedBatch(current);
            return;
        }
        BatchItem item=batchItems.get(batchIndex);
        boolean accepted=false;
        stepState=current;
        dispatching=true;
        try { accepted=item.action.run(this,current.snapshot); }
        catch (RuntimeException e) { batchLog.append("Dispatch error: ").append(e.getClass().getSimpleName()).append('\n'); }
        finally { dispatching=false; stepState=null; }
        if (!accepted) {
            batchLog.append(item.description).append("\nNot started: stale or incompatible setting.\n");
            finishBatch(current,false);
        }
    }
    private void advanceBatch(State completed) {
        if (!batchRunning) return;
        BatchItem item=batchItems.get(batchIndex);
        batchLog.append(item.description).append('\n').append(completed.detail).append("\n\n");
        String detail=completed.detail;
        // Each item verifies its live target and refreshes only the affected scope.
        boolean success=completed.connected && completed.snapshot!=null && isVerifiedBatchDetail(detail)
                && item.requested.equals(batchValue(completed.snapshot,item.key))
                && !detail.contains("Refresh failed") && !detail.contains("after verification")
                && !detail.contains("Another policy changed") && !detail.contains("no longer present")
                && !detail.contains("became unavailable");
        if (!success) { batchLog.append("Batch verification failed or refresh did not match the requested value.\n"); finishBatch(completed,false); return; }
        batchApplied++; batchIndex++;
        dispatchBatch(completed);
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
        int split=key.lastIndexOf('/');
        String path=key.substring(0,split),node=key.substring(split+1);
        for (java.util.List<HardwareSnapshot.Device> devices:java.util.Arrays.asList(
                snapshot.cpu,snapshot.gpu,snapshot.memory,snapshot.storage,snapshot.scheduling)) {
            for (HardwareSnapshot.Device d:devices) {
                if (!path.equals(d.path)) continue;
                if (CpusetTransaction.supported(path) && "cpus".equals(node))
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
    public static boolean batchGpuFrequencyAllowed(HardwareSnapshot snapshot,long requested) {
        long ceiling=batchGpuCeiling(snapshot);
        return ceiling>=0 && (ceiling==0 || requested<=ceiling);
    }
    /** An above-ceiling choice is permitted only if that advisory was reviewed and has not changed. */
    public static boolean batchGpuFrequencyReviewed(HardwareSnapshot snapshot,long requested,long reviewedCeiling) {
        long ceiling=batchGpuCeiling(snapshot);
        return ceiling>=0 && (ceiling==0 || requested<=ceiling
                || (reviewedCeiling>0 && reviewedCeiling==ceiling && requested>reviewedCeiling));
    }
    private void verifyCompletedBatch(State current) {
        java.util.Map<String,String> expected=new java.util.LinkedHashMap<>();
        for (BatchItem item:batchItems) {
            if (!item.requested.equals(batchValue(current.snapshot,item.key))) {
                batchLog.append("Earlier target changed during batch: ").append(item.key).append('\n');
                for (BatchItem affected:batchItems) invalidateBatchHistory(affected.key);
                worker.execute(this::blockRecovery);
                finishBatch(new State(current.title,current.detail,false,current.connected,null),false);
                return;
            }
            expected.put(item.key,item.requested);
            int split=item.key.lastIndexOf('/');
            String base=item.key.substring(0,split),node=item.key.substring(split+1);
            if (CpusetTransaction.supported(base) && "cpus".equals(node))
                expected.put(base+"/effective_cpus",item.requested);
            if (UclampTransaction.supported(base)) {
                for (UclampTransaction.Setting setting:UclampTransaction.Setting.values())
                    addBatchCompanion(expected,current.snapshot,base+"/"+setting.node);
            }
            if (GovernorTunableTransaction.supported(base))
                expected.put(GovernorTunableTransaction.policyPath(base)+"/scaling_governor","walt");
            if (node.equals("scaling_min_freq") || node.equals("scaling_max_freq")) {
                addBatchCompanion(expected,current.snapshot,base+"/scaling_min_freq");
                addBatchCompanion(expected,current.snapshot,base+"/scaling_max_freq");
            }
            if (GpuLimitTransaction.PATH.equals(base) && (node.equals("min_freq") || node.equals("max_freq"))) {
                addBatchCompanion(expected,current.snapshot,base+"/min_freq");
                addBatchCompanion(expected,current.snapshot,base+"/max_freq");
            }
            if (SystemTuningTransaction.VM.equals(base) && (node.equals("dirty_ratio") || node.equals("dirty_background_ratio")))
                for (String field:new String[]{"dirty_ratio","dirty_background_ratio","dirty_bytes","dirty_background_bytes"})
                    addBatchCompanion(expected,current.snapshot,base+"/"+field);
        }
        worker.execute(()->{
            RootSession.Result result;
            try { result=session.verifyBatchValues(current.snapshot,expected); }
            catch (RuntimeException e) {
                session.close(); result=new RootSession.Result(RootSession.Status.ERROR,"Final verification error.");
            }
            final RootSession.Result checked=result;
            mainHandler.post(()->{
                if (!batchRunning) return;
                batchLog.append(checked.detail).append('\n');
                if (checked.snapshot==null) {
                    for (BatchItem item:batchItems) invalidateBatchHistory(item.key);
                    worker.execute(this::blockRecovery);
                }
                boolean connected=checked.status==RootSession.Status.CONNECTED;
                finishBatch(new State(connected?"Connected":"Root disconnected",checked.detail,false,connected,checked.snapshot),
                        checked.snapshot!=null && connected);
            });
        });
    }

    private static void addBatchCompanion(java.util.Map<String,String> expected,HardwareSnapshot snapshot,String key) {
        String value=batchValue(snapshot,key);
        if (value!=null && !"Unavailable".equals(value)) expected.putIfAbsent(key,value);
    }

    private void invalidateBatchHistory(String key) {
        int split=key.lastIndexOf('/');
        if (split<=0) return;
        String base=key.substring(0,split),node=key.substring(split+1);
        if (base.startsWith(GovernorTunableTransaction.ROOT+"policy") && base.matches(".*/policy[0-9]+")) {
            try {
                int policy=Integer.parseInt(base.substring(base.lastIndexOf("policy")+6));
                for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values()) restoreHistory.invalidate(policy,field);
            } catch (NumberFormatException ignored) {}
        } else if (GpuLimitTransaction.PATH.equals(base)) {
            for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values()) gpuRestoreHistory.invalidate(field);
        } else {
            for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values())
                if (setting.node.equals(node)) systemRestoreHistory.invalidateAffected(base,setting);
            for (SchedulingRestoreHistory.Field field:SchedulingRestoreHistory.Field.values())
                if (field.node.equals(node) && SchedulingRestoreHistory.supported(base,field))
                    schedulingRestoreHistory.invalidateAffected(base,field);
        }
    }

    private void finishBatch(State current,boolean success) {
        int count=batchItems.size();
        String detail="Batch / "+(success?"APPLIED":"STOPPED")+" — "+batchApplied+"/"+count
                +" settings verified individually. "+(success?"Verified read-back passed.":"Review logs; execution stopped or final read-back failed. No automatic rollback.")
                +"\n\n"+batchLog;
        long elapsed=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-batchStart);
        detail+="\nBatch total: "+elapsed+" ms.";
        android.util.Log.i("HydraPerf","Batch "+batchApplied+"/"+count+" in "+elapsed+" ms");
        java.util.function.Consumer<Boolean> completion=batchCompletion;
        batchCompletion=null;
        batchRunning=false; batchItems=null; batchLog=null;
        state.setValue(new State(current.title,detail,false,current.connected,current.snapshot));
        if (completion!=null) completion.accept(success && current.connected && current.snapshot!=null);
    }

    /** Build a review list only from currently eligible, session-owned originals. */
    public java.util.List<BatchItem> restoreCandidates(HardwareSnapshot snapshot) {
        java.util.List<BatchItem> out=new java.util.ArrayList<>();
        State current=state.getValue();
        if (current==null || current.busy || !current.connected || snapshot==null || current.snapshot!=snapshot) return out;
        for (HardwareSnapshot.Device d:snapshot.cpu) {
            String prefix="/sys/devices/system/cpu/cpufreq/policy";
            if (!d.path.startsWith(prefix)) continue;
            final int policy;
            try { policy=Integer.parseInt(d.path.substring(prefix.length())); } catch(NumberFormatException e) { continue; }
            for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values()) {
                CpuRestoreHistory.Entry e=originalCpuValue(policy,field);
                String node=field==CpuRestoreHistory.Field.MIN?"scaling_min_freq":field==CpuRestoreHistory.Field.MAX?"scaling_max_freq":"scaling_governor";
                if (e==null || !e.canRestore(d.value(node))) continue;
                boolean valid;
                if (field==CpuRestoreHistory.Field.GOVERNOR)
                    valid=CpuGovernorTransaction.available(d.value("scaling_available_governors")).contains(e.original);
                else {
                    try { valid=com.hydra.kernelmanager.hardware.CpuFrequencyChoices.from(d,
                            field==CpuRestoreHistory.Field.MIN?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX)
                            .values.contains(Long.parseLong(e.original)); }
                    catch(NumberFormatException ex) { valid=false; }
                }
                if (valid) out.add(new BatchItem(d.path+"/"+node,"CPU policy "+policy+" / "+field+"\n"+e.lastApplied+" → "+e.original,e.original,
                        (c,s)->c.restoreCpuValue(s,policy,field,e)));
            }
        }
        for (HardwareSnapshot.Device d:snapshot.gpu) {
            if (!GpuLimitTransaction.PATH.equals(d.path)) continue;
            for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values()) {
                CpuRestoreHistory.Entry e=originalGpuValue(field);
                if (!GpuRestoreHistory.eligible(d,field,e)) continue;
                final long reviewedCeiling=batchGpuCeiling(snapshot);
                if (field!=CpuRestoreHistory.Field.GOVERNOR) {
                    try { if (!batchGpuFrequencyReviewed(snapshot,Long.parseLong(e.original),reviewedCeiling)) continue; }
                    catch(NumberFormatException ex) { continue; }
                }
                out.add(new BatchItem(d.path+"/"+GpuRestoreHistory.node(field),"GPU / "+field+"\n"+e.lastApplied+" → "+e.original,e.original,
                        (c,s)->(field==CpuRestoreHistory.Field.GOVERNOR || batchGpuFrequencyReviewed(s,Long.parseLong(e.original),reviewedCeiling)) && c.restoreGpuValue(s,field,e)));
            }
        }
        java.util.List<HardwareSnapshot.Device> system=new java.util.ArrayList<>(snapshot.memory);
        system.addAll(snapshot.storage);
        for (HardwareSnapshot.Device d:system)
            for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values()) {
                CpuRestoreHistory.Entry e=originalSystemValue(d.path,setting);
                if (SystemRestoreHistory.eligible(d,setting,e))
                    out.add(new BatchItem(d.path+"/"+setting.node,d.path+" / "+setting.node+"\n"+e.lastApplied+" → "+e.original,e.original,
                            (c,s)->c.restoreSystemValue(s,d.path,setting,e)));
            }
        for (HardwareSnapshot.Device d:snapshot.scheduling)
            for (SchedulingRestoreHistory.Field field:SchedulingRestoreHistory.Field.values()) {
                CpuRestoreHistory.Entry e=originalSchedulingValue(d.path,field);
                if (SchedulingRestoreHistory.eligible(snapshot,d,field,e))
                    out.add(new BatchItem(d.path+"/"+field.node,d.path+" / "+field.node+"\n"+e.lastApplied+" → "+e.original,e.original,
                            (c,s)->c.restoreSchedulingValue(s,d.path,field,e)));
            }
        return out;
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
                return applyCpuLimit(snapshot, policy, field == CpuRestoreHistory.Field.MIN ?
                        CpuLimitTransaction.Limit.MIN : CpuLimitTransaction.Limit.MAX,
                        Long.parseLong(entry.lastApplied), Long.parseLong(entry.original));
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
        failedPages.clear();
        submit("Connecting…", () -> {
            RootSession.Result connected=session.connect();
            if (connected.status!=RootSession.Status.CONNECTED) return connected;
            try {
                if (recoveryStore==null || recovery==null) throw new java.io.IOException("Recovery unavailable");
                recoveryStore.acquire();
                String notice=recovery.open(session.bootIdentity());
                android.util.Log.i("HydraRecovery",notice+" Entries: "+recovery.entries().size());
                return new RootSession.Result(RootSession.Status.CONNECTED,"Root connected. "+notice,HardwareSnapshot.empty());
            } catch(java.io.IOException e) {
                session.close();
                if (recoveryStore!=null) recoveryStore.close();
                android.util.Log.w("HydraRecovery","Cannot open recovery journal: "+e.getMessage());
                return new RootSession.Result(RootSession.Status.ERROR,"Recovery unavailable: "+e.getMessage()+". No writes allowed.");
            }
        }, false);
    }

    /** On-demand discovery is serialized with writes and never runs a background scan. */
    public void ensurePage(HardwareSnapshot.Page page,boolean retry) {
        State before=state.getValue();
        if (page==null || before==null || before.busy || !before.connected || before.snapshot==null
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
        if (profile==null) return false;
        return prepareProfilePages(profile.pages(),completed);
    }

    /** Read selected categories for creating a profile, even on a fresh launch. */
    public boolean prepareProfilePages(java.util.Set<HardwareSnapshot.Page> requested,
            java.util.function.Consumer<HardwareSnapshot> completed) {
        if (requested==null || requested.isEmpty() || requested.contains(null)) return false;
        final java.util.EnumSet<HardwareSnapshot.Page> pages=java.util.EnumSet.copyOf(requested);
        if (pages.contains(HardwareSnapshot.Page.ADVANCED) || pages.contains(HardwareSnapshot.Page.ZRAM))
            return false;
        if (pages.contains(HardwareSnapshot.Page.GOVERNOR)) pages.remove(HardwareSnapshot.Page.CPU);
        State before=state.getValue();
        if (completed==null || before==null || before.busy || !before.connected ||
                before.snapshot==null || worker.isShutdown() || !stagedItems().isEmpty()) return false;
        state.setValue(new State("Loading profile…","Checking saved settings…",true,true,before.snapshot));
        worker.execute(()->{
            RootSession.Result result;
            HardwareSnapshot baseline=before.snapshot;
            try {
                result=new RootSession.Result(RootSession.Status.CONNECTED,"Profile ready.",baseline);
                for (HardwareSnapshot.Page page:pages) {
                    result=session.discoverPage(baseline,page);
                    android.util.Log.i("HydraPerf","Profile / "+result.detail);
                    if (result.snapshot==null || result.status!=RootSession.Status.CONNECTED) break;
                    baseline=result.snapshot;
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
        State before=state.getValue();
        if (profile==null || completed==null || before==null || before.busy || !before.connected ||
                before.snapshot==null || worker.isShutdown() || !stagedItems().isEmpty()) return false;
        java.util.Map<String,String> expected=ProfilePlanner.launchExpected(before.snapshot,profile);
        if (expected==null) return false;
        state.setValue(new State("Checking profile…","Verifying all app profile settings…",true,true,before.snapshot));
        worker.execute(()->{
            RootSession.Result result;
            try { result=session.verifyBatchValues(before.snapshot,expected); }
            catch(RuntimeException e) {
                session.close();
                result=new RootSession.Result(RootSession.Status.ERROR,"Profile verification failed.");
            }
            final RootSession.Result checked=result;
            mainHandler.post(()->{
                if (worker.isShutdown()) return;
                boolean connected=checked.status==RootSession.Status.CONNECTED;
                boolean success=connected && checked.snapshot!=null;
                android.util.Log.i("HydraProfiles","App launch verification: "+(success?"passed":"failed"));
                state.setValue(new State(connected?"Connected":"Root disconnected",checked.detail,false,
                        connected,checked.snapshot));
                completed.accept(success);
            });
        });
        return true;
    }

    public void test() { submit("Testing…", session::test); }
    public void scan() { failedPages.clear(); submit("Scanning…", session::scan, false); }
    /** Manual, single-policy write. A stale dialog cannot submit against a newer snapshot. */
    public boolean applyCpuLimit(HardwareSnapshot expectedSnapshot, int policy,
            CpuLimitTransaction.Limit limit, long expected, long requested) {
        State current = currentState();
        if (current == null || !current.connected || current.busy || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot) return false;
        CpuRestoreHistory.Field field = limit == CpuLimitTransaction.Limit.MIN ?
                CpuRestoreHistory.Field.MIN : CpuRestoreHistory.Field.MAX;
        String prefix = "CPU policy" + policy + " / " + limit.name() + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                String recoveryKey=GovernorTunableTransaction.ROOT+"policy"+policy+(limit==CpuLimitTransaction.Limit.MIN?"/scaling_min_freq":"/scaling_max_freq");
                if (!journalBegin(prefix,current.snapshot,recoveryKey,Long.toString(expected),Long.toString(requested))) return;
                CpuLimitTransaction.Result result = session.cpuLimit(policy, limit, expected, requested, false);
                restoreHistory.record(policy, field, result.status, Long.toString(result.original),
                        Long.toString(result.requested), Long.toString(result.observed));
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraCpuWrite", detail);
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
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    // Require a separate explicit scan before another write.
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                if (!journalFinish(recoveryKey,result.status,false,detail,snapshot)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    snapshot=null;
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                blockRecovery();
                restoreHistory.invalidate(policy, field);
                session.close();
                publish(new State("Root error", prefix +
                        "Outcome unknown: " + e.getClass().getSimpleName() +
                        ". Reconnect and scan before further changes.", false, false));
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
                String recoveryKey=GovernorTunableTransaction.ROOT+"policy"+policy+"/scaling_governor";
                if (!journalBegin(prefix,current.snapshot,recoveryKey,expected,requested)) return;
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
                if (!journalFinish(recoveryKey,result.status,false,detail,snapshot)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    snapshot=null;
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                blockRecovery();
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

    public boolean applyGpuLimit(HardwareSnapshot expectedSnapshot, GpuLimitTransaction.Limit limit,
            long expected, long requested) {
        State current = currentState();
        if (limit == null || current == null || !current.connected || current.busy || worker.isShutdown()
                || current.snapshot == null || current.snapshot != expectedSnapshot) return false;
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
        String prefix = "GPU KGSL / " + limit.name() + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                String recoveryKey=GpuLimitTransaction.PATH+(limit==GpuLimitTransaction.Limit.MIN?"/min_freq":"/max_freq");
                if (!journalBegin(prefix,current.snapshot,recoveryKey,Long.toString(expected),Long.toString(requested))) return;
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
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    snapshot = null;
                    detail += "\nScan hardware manually before making another change.";
                }
                if (!journalFinish(recoveryKey,result.status,false,detail,snapshot)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    snapshot=null;
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                blockRecovery();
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
                String recoveryKey=GpuLimitTransaction.PATH+"/governor";
                if (!journalBegin(prefix,current.snapshot,recoveryKey,expected,requested)) return;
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
                if (!journalFinish(recoveryKey,result.status,false,detail,snapshot)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    snapshot=null;
                }
                publish(new State(connected ? "Connected" : "Root disconnected",
                        detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                blockRecovery();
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
        boolean eligible = false;
        for (HardwareSnapshot.Device d : current.snapshot.memory) {
            if (SystemTuningTransaction.VM.equals(d.path) && expected.equals(d.value(setting.node))
                    && SystemTuningTransaction.memoryChoices(d, setting).contains(requested)) {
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
                String recoveryKey=SystemTuningTransaction.VM+"/"+setting.node;
                if (!journalBegin(prefix,current.snapshot,recoveryKey,expected,requested)) return;
                SystemTuningTransaction.Result result = session.systemTuning(
                        SystemTuningTransaction.VM, setting, expected, requested, false);
                systemRestoreHistory.record(SystemTuningTransaction.VM, setting, result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraMemoryWrite", detail);
                RootSession.Result refreshed = session.refresh(current.snapshot,"VM",null);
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
                if (!journalFinish(recoveryKey,result.status,result.companionChanged,detail,snapshot)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    snapshot=null;
                }
                publish(new State(connected ? "Connected" : "Root disconnected", detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                blockRecovery();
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
        boolean eligible = false;
        for (HardwareSnapshot.Device d : current.snapshot.storage) {
            if (queue.equals(d.path) && expected.equals(SystemTuningTransaction.currentValue(d, setting))
                    && (SystemTuningTransaction.storageChoices(d, setting).contains(requested)
                    || (restoring && setting == SystemTuningTransaction.Setting.READ_AHEAD
                        && SystemTuningTransaction.canEdit(d, setting)))) {
                eligible = true;
                break;
            }
        }
        if (!eligible) return false;
        String prefix = "Storage / " + queue + " / " + setting.node + ": ";
        beginStep(new State("Applying…", prefix + "Validating and writing…", true, true, current.snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                String recoveryKey=queue+"/"+setting.node;
                if (!journalBegin(prefix,current.snapshot,recoveryKey,expected,requested)) return;
                SystemTuningTransaction.Result result = session.systemTuning(queue, setting, expected, requested, false);
                systemRestoreHistory.record(queue, setting, result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraStorageWrite", detail);
                RootSession.Result refreshed = session.refresh(current.snapshot,"IO",queue);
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
                if (!journalFinish(recoveryKey,result.status,result.companionChanged,detail,snapshot)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    snapshot=null;
                }
                publish(new State(connected ? "Connected" : "Root disconnected", detail, false, connected, snapshot));
            } catch (RuntimeException e) {
                blockRecovery();
                systemRestoreHistory.invalidateAffected(queue, setting);
                session.close();
                publish(new State("Root error", prefix + "Outcome unknown: "
                        + e.getClass().getSimpleName() + ". Reconnect and scan before further changes.", false, false));
            }
        });
        return true;
    }

    public boolean configureZram(HardwareSnapshot expectedSnapshot, String path,
            ZramTransaction.Setting setting, String expected, String requested) {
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
                if (!recoveryReady() || recoveryBlocked()) {
                    publish(new State("Connected",prefix+"REJECTED — Recovery review required. No kernel write attempted.",
                            false,true,current.snapshot)); return;
                }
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

    public boolean restoreSchedulingValue(HardwareSnapshot snapshot,String path,SchedulingRestoreHistory.Field field,
            CpuRestoreHistory.Entry expectedEntry) {
        State current=currentState();
        if (current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || !SchedulingRestoreHistory.supported(path,field))
            return false;
        CpuRestoreHistory.Entry entry=schedulingRestoreHistory.get(path,field);
        HardwareSnapshot.Device group=CpusetTransaction.find(snapshot,path);
        if (entry==null || entry!=expectedEntry || !SchedulingRestoreHistory.eligible(snapshot,group,field,entry))
            return false;
        if (field==SchedulingRestoreHistory.Field.CPUSET)
            return applyCpuset(snapshot,path,entry.lastApplied,entry.original);
        if (field.clamp!=null)
            return applyUclamp(snapshot,path,field.clamp,entry.lastApplied,
                    SchedulingRestoreHistory.companion(group,field),entry.original,true);
        return applyGovernorTunable(snapshot,path,field.walt,entry.lastApplied,entry.original,true);
    }

    public boolean applyCpuset(HardwareSnapshot snapshot, String path, String expected, String requested) {
        State current = currentState();
        if (current == null || current.busy || !current.connected || worker.isShutdown()
                || snapshot == null || current.snapshot != snapshot || !CpusetTransaction.supported(path)
                || !CpusetTransaction.validMask(expected) || expected.equals(requested)) return false;
        HardwareSnapshot.Device group = CpusetTransaction.find(snapshot,path);
        java.util.List<Integer> allowed = CpusetTransaction.allowed(snapshot,group);
        if (group == null || !expected.equals(CpusetTransaction.normalize(group.value("cpus")))
                || !CpusetTransaction.permits(path,allowed,requested)) return false;
        String prefix = "Cpuset / " + path + ": ";
        beginStep(new State("Applying…",prefix+"Validating and writing…",true,true,snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                String recoveryKey=path+"/cpus";
                if (!journalBegin(prefix,snapshot,recoveryKey,expected,requested)) return;
                SystemTuningTransaction.Result result = session.applyCpuset(path,expected,requested,allowed);
                schedulingRestoreHistory.record(path,SchedulingRestoreHistory.Field.CPUSET,result);
                String detail = prefix + result.status + " — " + result.detail;
                android.util.Log.i("HydraCpusetWrite",detail);
                RootSession.Result refreshed = session.refresh(snapshot,"CPUSET",path);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected = refreshed.status == RootSession.Status.CONNECTED;
                HardwareSnapshot next = refreshed.snapshot;
                reconcileHistory(next);
                if (next == null) detail += "\nRefresh failed: " + refreshed.detail;
                if (next != null && result.status == CpuLimitTransaction.Status.APPLIED) {
                    HardwareSnapshot.Device d = CpusetTransaction.find(next,path);
                    if (d == null || !requested.equals(CpusetTransaction.normalize(d.value("cpus")))
                            || !requested.equals(CpusetTransaction.normalize(d.value("effective_cpus"))))
                        detail += "\nCpuset changed after verification.";
                }
                if (result.status == CpuLimitTransaction.Status.UNCERTAIN) {
                    next = null;
                    detail += "\nScan manually before making another change.";
                }
                if (!journalFinish(recoveryKey,result.status,result.companionChanged,detail,next)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    next=null;
                }
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,next));
            } catch (RuntimeException e) {
                blockRecovery();
                schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.CPUSET);
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown. Reconnect and scan.",false,false));
            }
        });
        return true;
    }

    public boolean applyUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested) {
        return applyReviewedUclamp(snapshot,path,setting,expected,companion,requested,false);
    }
    boolean applyProfileUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested) {
        return applyReviewedUclamp(snapshot,path,setting,expected,companion,requested,true);
    }
    private boolean applyReviewedUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested,boolean allowExact) {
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
        return applyUclamp(snapshot,path,setting,expected,checkedCompanion,requested,allowExact);
    }

    private boolean applyUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested,boolean restoring) {
        State current=currentState();
        if (current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || !UclampTransaction.supported(path)
                || !UclampTransaction.permits(setting,expected,companion,requested) || expected.equals(requested)) return false;
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN
                ? UclampTransaction.Setting.MAX : UclampTransaction.Setting.MIN;
        if (d==null || !expected.equals(UclampTransaction.normalize(setting,d.value(setting.node)))
                || !companion.equals(UclampTransaction.normalize(other,d.value(other.node)))
                || !(UclampTransaction.choices(d,setting).contains(requested)
                        || (restoring && !UclampTransaction.choices(d,setting).isEmpty()))) return false;
        String prefix="Uclamp / "+path+" / "+setting.node+": ";
        beginStep(new State("Applying…",prefix+"Validating and writing…",true,true,snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                String recoveryKey=path+"/"+setting.node;
                if (!journalBegin(prefix,snapshot,recoveryKey,expected,requested)) return;
                SystemTuningTransaction.Result result=session.applyUclamp(path,setting,expected,companion,requested);
                schedulingRestoreHistory.record(path,SchedulingRestoreHistory.Field.of(setting),result);
                String detail=prefix+result.status+" — "+result.detail;
                android.util.Log.i("HydraUclampWrite",detail);
                RootSession.Result refreshed=session.refresh(snapshot,"UCLAMP",path);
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
                if (!journalFinish(recoveryKey,result.status,result.companionChanged,detail,next)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    next=null;
                }
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,next));
            } catch (RuntimeException e) {
                blockRecovery();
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

    boolean applyProfileTunable(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,
            String expected,String requested) {
        return applyGovernorTunable(snapshot,path,setting,expected,requested,true);
    }

    private boolean applyGovernorTunable(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,
            String expected,String requested,boolean restoring) {
        State current=currentState();
        if (current==null || current.busy || !current.connected || worker.isShutdown()
                || snapshot==null || current.snapshot!=snapshot || !GovernorTunableTransaction.supported(path)
                || !GovernorTunableTransaction.valid(setting,expected) || !GovernorTunableTransaction.valid(setting,requested)
                || expected.equals(requested)) return false;
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        if (d==null || !expected.equals(d.value(setting.node))
                || !(GovernorTunableTransaction.choices(snapshot,d,setting).contains(requested)
                        || (restoring && GovernorTunableTransaction.canRestore(snapshot,d,setting,requested)))) return false;
        String prefix="WALT / "+path+" / "+setting.node+": ";
        beginStep(new State("Applying…",prefix+"Validating and writing…",true,true,snapshot));
        worker.execute(() -> {
            try {
                long operationStart=System.nanoTime(), commandStart=session.commandCount();
                String recoveryKey=path+"/"+setting.node;
                if (!journalBegin(prefix,snapshot,recoveryKey,expected,requested)) return;
                SystemTuningTransaction.Result result=session.applyGovernorTunable(path,setting,expected,requested);
                schedulingRestoreHistory.record(path,SchedulingRestoreHistory.Field.of(setting),result);
                String detail=prefix+result.status+" — "+result.detail;
                android.util.Log.i("HydraWaltWrite",detail);
                RootSession.Result refreshed=session.refresh(snapshot,"WALT_TUNABLE",null);
                detail += "\n"+refreshed.detail+"\nTotal operation: "+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-operationStart)
                        +" ms; "+(session.commandCount()-commandStart)+" shell requests.";
                android.util.Log.i("HydraPerf",prefix+" "+detail.substring(detail.lastIndexOf("Total operation:")));
                boolean connected=refreshed.status==RootSession.Status.CONNECTED;
                HardwareSnapshot next=refreshed.snapshot;
                reconcileHistory(next);
                if (next==null) detail+="\nRefresh failed: "+refreshed.detail;
                if (next!=null && result.status==CpuLimitTransaction.Status.APPLIED) {
                    HardwareSnapshot.Device group=CpusetTransaction.find(next,path);
                    if (group==null || !requested.equals(group.value(setting.node)))
                        detail+="\nTunable changed after verification.";
                    for (HardwareSnapshot.Device previous:snapshot.scheduling) {
                        if (path.equals(previous.path) || !GovernorTunableTransaction.supported(previous.path)
                                || !previous.fields.containsKey(setting.node)) continue;
                        HardwareSnapshot.Device after=CpusetTransaction.find(next,previous.path);
                        if (after==null || !previous.value(setting.node).equals(after.value(setting.node))) {
                            schedulingRestoreHistory.invalidateWaltField(SchedulingRestoreHistory.Field.of(setting));
                            detail+="\nAnother policy changed or became unavailable: "+previous.path
                                    +" (restoration blocked for this field)";
                        }
                    }
                }
                if (result.status==CpuLimitTransaction.Status.UNCERTAIN) {
                    next=null;
                    detail+="\nScan manually before making another change.";
                }
                android.util.Log.i("HydraWaltWrite",detail);
                if (!journalFinish(recoveryKey,result.status,result.companionChanged,detail,next)) {
                    detail+="\nRecovery review required. Further writes blocked until recovery is resolved.";
                    next=null;
                }
                publish(new State(connected?"Connected":"Root disconnected",detail,false,connected,next));
            } catch (RuntimeException e) {
                blockRecovery();
                schedulingRestoreHistory.invalidateAffected(path,SchedulingRestoreHistory.Field.of(setting));
                session.close();
                publish(new State("Root error",prefix+"Outcome unknown. Reconnect and scan.",false,false));
            }
        });
        return true;
    }

    public void disconnect() {
        submit("Disconnecting…", () -> {
            session.close();
            return new RootSession.Result(RootSession.Status.DISCONNECTED, "Root session closed.");
        });
    }

    private void reconcileHistory(HardwareSnapshot snapshot) {
        if (snapshot == null) return;
        if (recovery!=null) try { recovery.observe(snapshot); }
        catch(java.io.IOException e) { android.util.Log.w("HydraRecovery","Could not persist observed drift"); }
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
                restoreHistory.observe(policy, CpuRestoreHistory.Field.MIN, d.value("scaling_min_freq"));
                restoreHistory.observe(policy, CpuRestoreHistory.Field.MAX, d.value("scaling_max_freq"));
                restoreHistory.observe(policy, CpuRestoreHistory.Field.GOVERNOR, d.value("scaling_governor"));
            } catch (NumberFormatException ignored) {}
        }
    }

    private void submit(String title, Operation operation) {
        submit(title, operation, true);
    }

    private void submit(String title, Operation operation, boolean retainPreviousSnapshot) {
        State current = currentState();
        if (current == null || current.busy || worker.isShutdown()) return;
        state.setValue(new State(title, "Working on the root worker.", true, current.connected, current.snapshot));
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
            // Wait for the serialized worker to finish before releasing the journal owner.
            try {
                while (!worker.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) {}
            } catch(InterruptedException e) { Thread.currentThread().interrupt(); return; }
            session.close();
            if (recoveryStore!=null) recoveryStore.close();
        }, "HydraRootCleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    private interface Operation { RootSession.Result run(); }
}
