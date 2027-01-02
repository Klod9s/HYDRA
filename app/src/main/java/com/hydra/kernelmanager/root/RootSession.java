// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.CpuBoost;
import com.hydra.kernelmanager.hardware.DiscoveryCommands;
import com.hydra.kernelmanager.hardware.ExtraControls;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One persistent su process, used serially by a background worker.
 * Fixed discovery commands and a typed CPU limit transaction; no arbitrary shell API.
 */
public final class RootSession implements AutoCloseable {
    interface ProcessFactory { Process start() throws IOException; }
    public enum Status { CONNECTED, UNAVAILABLE, DENIED_OR_EXITED, TIMEOUT, ERROR, DISCONNECTED }
    public static final class Result {
        public final Status status;
        public final String detail;
        public final HardwareSnapshot snapshot;
        // Read-back completed, with only valid CPU frequency limit mismatches.
        final boolean cpuLimitDrift;
        final java.util.Map<String,String> driftTargets;
        final boolean cpusetDrift;
        final boolean waltDrift;
        Result(Status status, String detail) { this(status, detail, null); }
        Result(Status status, String detail, HardwareSnapshot snapshot) {
            this(status,detail,snapshot,false);
        }
        Result(Status status, String detail, HardwareSnapshot snapshot,boolean cpuLimitDrift) {
            this(status,detail,snapshot,cpuLimitDrift,false);
        }
        Result(Status status,String detail,HardwareSnapshot snapshot,boolean cpuLimitDrift,boolean cpusetDrift){
            this(status,detail,snapshot,cpuLimitDrift,cpusetDrift,false);
        }
        Result(Status status,String detail,HardwareSnapshot snapshot,boolean cpuLimitDrift,boolean cpusetDrift,boolean waltDrift){
            this(status,detail,snapshot,cpuLimitDrift,cpusetDrift,waltDrift,java.util.Collections.emptyMap());
        }
        private Result(Status status,String detail,HardwareSnapshot snapshot,boolean cpuLimitDrift,boolean cpusetDrift,
                       boolean waltDrift,java.util.Map<String,String> driftTargets){
            this.driftTargets=driftTargets;
            this.status=status;this.detail=detail;this.snapshot=snapshot;
            this.cpuLimitDrift=cpuLimitDrift;this.cpusetDrift=cpusetDrift;this.waltDrift=waltDrift;
        }
    }

    private static final int MAX_LINES = 128, MAX_CHARS = 16384;
    // Allow two companion readbacks per typed setting; shell batches stay bounded.
    static final int MAX_VERIFICATION_NODES = TuningProfile.MAX_SETTINGS * 3;
    private final ProcessFactory factory;
    private final boolean allowDirect;
    private boolean directRoot(){return allowDirect && android.os.Process.myUid()==0;}
    private boolean directReadDisabled;
    private int directReadFailures;
    boolean isAlive(){Process p=process;return p!=null && p.isAlive();}
    private String discoveryApk;
    private ManualDiscoveryClient manualClient;
    private boolean manualTransportUnavailable;
    private volatile boolean manualDiscoveryVisible=true;

    void setManualDiscoveryVisible(boolean visible){manualDiscoveryVisible=visible;}
    synchronized void closeManualDiscovery(){
        if(manualClient!=null){manualClient.close();manualClient=null;}
    }
    private final java.util.EnumSet<ManualGovernorDiscovery.Mode> unavailableDiscovery=
            java.util.EnumSet.noneOf(ManualGovernorDiscovery.Mode.class);

    synchronized void configureManualDiscovery(String installedApk){
        if(process!=null)throw new IllegalStateException("Root session already started");
        discoveryApk=ManualGovernorDiscovery.validApk(installedApk)?installedApk:null;
        unavailableDiscovery.clear();
    }

    /** Called only on the serialized root worker, after shell UID verification.
     * Cold CPU-only visits keep the faster shell path. Governor visits may
     * establish a reusable channel; warm scans never spawn another JVM. */
    private HardwareSnapshot manualDiscovery(ManualGovernorDiscovery.Mode mode){
        if(directRoot() || discoveryApk==null || !manualDiscoveryVisible
                || manualTransportUnavailable || unavailableDiscovery.contains(mode))return null;
        if(manualClient!=null && !manualClient.alive())closeManualDiscovery();
        boolean cold=manualClient==null;
        if(cold && mode==ManualGovernorDiscovery.Mode.CPU)return null;
        long start=System.nanoTime();
        try{
            if(cold)manualClient=new ManualDiscoveryClient(discoveryApk);
            HardwareSnapshot result=manualClient.scan(mode);
            if(result==null){
                unavailableDiscovery.add(mode);
                if(cold)closeManualDiscovery();
                android.util.Log.i("HydraPerf","Manual "+mode+" unsupported; shell fallback");
                return null;
            }
            android.util.Log.i("HydraPerf","Manual "+mode+" helper "+(cold?"cold":"warm")+": "+
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; 1 helper request");
            if(!manualDiscoveryVisible)closeManualDiscovery();
            return result;
        }catch(IOException | RuntimeException failure){
            closeManualDiscovery();
            if(cold)manualTransportUnavailable=true;
            android.util.Log.i("HydraPerf","Manual discovery transport unavailable; shell fallback: "+
                    failure.getClass().getSimpleName());
            return null;
        }
    }
    private final java.util.Set<String> shellWritePaths=new java.util.HashSet<>();
    private final long connectMs, commandMs;
    private volatile Process process;
    private long commandCount;
    synchronized long commandCount() { return commandCount; }
    private BufferedWriter writer;
    private Thread reader, stderrReader;
    private ArrayBlockingQueue<Event> events;

    public RootSession() {
        this(() -> new ProcessBuilder(android.os.Process.myUid()==0?"/system/bin/sh":"su").start(), 30000, 3000,true);
    }

    RootSession(ProcessFactory factory, long connectMs, long commandMs) {
        this(factory,connectMs,commandMs,false);
    }
    private RootSession(ProcessFactory factory,long connectMs,long commandMs,boolean allowDirect){
        this.allowDirect=allowDirect;
        this.factory = factory;
        this.connectMs = connectMs;
        this.commandMs = commandMs;
    }

    public synchronized Result connect() {
        if (process != null && process.isAlive()) return verify(commandMs);
        close();
        try {
            process = factory.start();
            writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            events = new ArrayBlockingQueue<>(MAX_LINES);
            final Process current = process;
            final ArrayBlockingQueue<Event> queue = events;
            reader = new Thread(() -> readOutput(current, queue), "HydraRootReader");
            reader.setDaemon(true);
            reader.start();
            stderrReader = new Thread(() -> drainErrors(current), "HydraRootStderr");
            stderrReader.setDaemon(true);
            stderrReader.start();
            return verify(connectMs);
        } catch (IOException | RuntimeException e) {
            close();
            return new Result(Status.UNAVAILABLE, "Unable to start su: " + e.getClass().getSimpleName());
        }
    }

    private Result verify(long timeout) {
        if (directRoot()) return new Result(Status.CONNECTED, "Verified UID 0");
        try {
            Reply reply = execute("id -u", timeout);
            if (reply.code == 0 && "0".equals(reply.output.trim())) {
                return new Result(Status.CONNECTED, "Verified UID 0");
            }
            close();
            return new Result(Status.DENIED_OR_EXITED, "su did not return UID 0.");
        } catch (Failure e) {
            return fail(e);
        }
    }


    /** Verify identity again and read the kernel release; never launches su implicitly. */
    public synchronized Result test() {
        if (process == null || !process.isAlive()) {
            close();
            return new Result(Status.DISCONNECTED, "Connect to root first.");
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED) return verified;
        try {
            Reply reply = execute("uname -r", commandMs);
            if (reply.code != 0 || reply.output.trim().isEmpty()) {
                close();
                return new Result(Status.ERROR, "Kernel release query failed.");
            }
            return new Result(Status.CONNECTED, "UID: 0\nKernel: " + reply.output.trim());
        } catch (Failure e) {
            return fail(e);
        }
    }

    /** Explicit support inventory, isolated from normal hardware discovery.
     * Keep successful earlier sections if a later shell command fails. */
    synchronized Result supportInventory(){
        if(process==null||!process.isAlive()){
            close();return new Result(Status.DISCONNECTED,"Connect to root first.");
        }
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)return verified;
        StringBuilder report=new StringBuilder("Collected epoch ms: ").append(System.currentTimeMillis())
                .append("\nRoot identity: UID 0\nAccess flags are advisory. Unknown files are not read.\n");
        try{
            Reply props=execute(SupportInventory.PROPERTIES,5000);
            report.append("\n[PLATFORM PROPERTIES]\n").append(props.output);
            if(props.code!=0)report.append("[property query failed]\n");
            for(int i=0;i<SupportInventory.count();i++){
                report.append("\n[").append(SupportInventory.title(i)).append("]\n");
                Reply reply=execute(SupportInventory.command(i),5000);
                report.append(reply.output);
                if(reply.code!=0)report.append("[section query failed: ").append(reply.code).append("]\n");
            }
            appendManualGpuDiagnostics(report);
            return new Result(Status.CONNECTED,report.toString());
        }catch(Failure e){
            Result failure=fail(e);
            report.append("\n[Inventory interrupted] ").append(failure.detail);
            return new Result(failure.status,report.toString());
        }
    }

    private void appendManualGpuDiagnostics(StringBuilder report) throws Failure {
        report.append("\n[MANUAL GPU DIAGNOSTICS]\nRaw driver values at collection time. ")
                .append("Indices and units are driver-specific. Access does not establish support.\n");
        Reply probe=execute(ManualGpuDiagnostics.probe(),5000);
        if(probe.code!=0){
            report.append("[GPU interface probe failed]\n");
            return;
        }
        java.util.List<String> available=java.util.Arrays.asList(probe.output.split("\\n"));
        for(ManualGpuDiagnostics.Source source:ManualGpuDiagnostics.Source.values()){
            if(!available.contains(source.name())){
                report.append(source.directory).append(" [missing or inaccessible]\n");
                continue;
            }
            for(int i=0;i<source.count();i++){
                Reply reply=execute(source.command(i),5000);
                report.append(reply.output);
                if(reply.code!=0)report.append("[GPU query failed: ").append(reply.code).append("]\n");
            }
        }
    }

    public synchronized Result scan() {
        if (process == null || !process.isAlive()) {
            close();
            return new Result(Status.DISCONNECTED, "Connect to root first.");
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED) return verified;
        try {
            Reply cpu = execute(DiscoveryCommands.CPU, 5000);
            Reply gpu = execute(DiscoveryCommands.GPU, 5000);
            Reply system = execute(DiscoveryCommands.SYSTEM, 5000);
            if (cpu.code != 0 || gpu.code != 0 || system.code != 0)
                return new Result(Status.CONNECTED, "Scan failed; scan again before editing.");
            java.util.List<String> outputs = new java.util.ArrayList<>();
            outputs.add(cpu.output); outputs.add(gpu.output); outputs.add(system.output);
            for (String command : DiscoveryCommands.schedulingBatches()) {
                Reply scheduling = execute(command, 5000);
                if (scheduling.code != 0)
                    return new Result(Status.CONNECTED, "Scheduling scan failed; scan again before editing.");
                outputs.add(scheduling.output);
            }
            for(String command:com.hydra.kernelmanager.hardware.ExtraControls.discovery()){
                Reply extras=execute(command,5000);
                if(extras.code!=0)return new Result(Status.CONNECTED,"Extras scan failed; scan again.");
                outputs.add(extras.output);
            }
            HardwareSnapshot snapshot = HardwareSnapshot.parse(outputs.toArray(new String[0]));
            return new Result(Status.CONNECTED, "Hardware scan complete.", snapshot);
        } catch (Failure e) {
            return fail(e);
        }
    }

    private HardwareSnapshot readCoreInfo() throws Failure,IOException {
        Reply reply=execute(DiscoveryCommands.CORE_CONTROL,5000);
        if(reply.code!=0)throw new IOException("Core discovery failed");
        HardwareSnapshot result=HardwareSnapshot.parse(reply.output);
        if(CpuHotplugTransaction.inspect(result)==null)throw new IOException("Inconsistent CPU topology");
        return result;
    }
    static Result checkedBootMask(Result fresh,String expected){
        if(fresh.status!=Status.CONNECTED || fresh.snapshot==null)return fresh;
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(fresh.snapshot);
        if(live==null || !live.online.equals(CpuHotplugTransaction.bootTarget(live,expected)))
            return new Result(Status.CONNECTED,"Final boot CPU mask verification failed.");
        return fresh;
    }
    /** One optional UI discovery, independent of automatic profile discovery. */
    synchronized Result probeCoreControl(HardwareSnapshot previous){
        if(previous==null)return new Result(Status.CONNECTED,"Core discovery requires a snapshot.");
        if(process==null||!process.isAlive()){
            close();return new Result(Status.DISCONNECTED,"Connect to root first.");
        }
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)return verified;
        try{
            HardwareSnapshot core;
            try{core=readCoreInfo();}
            catch(IOException unsupported){core=HardwareSnapshot.empty();}
            return new Result(Status.CONNECTED,"CPU core controls discovered.",previous.withCoreProbe(core));
        }catch(Failure e){return fail(e);}
    }
    /** Refresh the CPU control surface without rescanning unrelated hardware.
     * If topology changes during the read, do not publish any stale controls.
     */
    public synchronized Result scanCoreControl(HardwareSnapshot previous){
        if(previous==null)return new Result(Status.CONNECTED,"Core refresh requires a snapshot.");
        if(process==null||!process.isAlive()){
            close();return new Result(Status.DISCONNECTED,"Connect to root first.");
        }
        long started=System.nanoTime(),commands=commandCount;
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)return verified;
        try{
            CpuHotplugTransaction.Topology initial=CpuHotplugTransaction.inspect(readCoreInfo());
            java.util.List<String> outputs=new java.util.ArrayList<>();
            for(String command:DiscoveryCommands.coreRefreshBatches()){
                Reply reply=execute(command,5000);
                if(reply.code!=0)return new Result(Status.CONNECTED,"Core refresh failed; scan again before editing.");
                outputs.add(reply.output);
            }
            Reply finalCore=execute(DiscoveryCommands.CORE_CONTROL,5000);
            if(finalCore.code!=0)return new Result(Status.CONNECTED,"Core refresh failed; scan again before editing.");
            outputs.add(finalCore.output);
            HardwareSnapshot fresh=HardwareSnapshot.parse(outputs.toArray(new String[0]));
            if(!CpuHotplugTransaction.coherentRefresh(fresh,initial))
                return new Result(Status.CONNECTED,"Topology changed during core refresh; scan again before editing.");
            String detail="Targeted core refresh: "+TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)
                    +" ms; "+(commandCount-commands)+" shell requests.";
            android.util.Log.i("HydraCpuHotplug",detail);
            return new Result(Status.CONNECTED,detail,previous.afterCoreControlRefresh(fresh));
        }catch(Failure e){return fail(e);}
        catch(IOException e){return new Result(Status.CONNECTED,"Core refresh failed: "+e.getMessage());}
    }

    // Validate the entire visible Android v1 Cpuset hierarchy, not only the
    // editable groups. Unknown layouts and enabled v2 cpusets fail closed.
    private boolean safeOffline(CpuHotplugTransaction.Topology topology,int cpu) throws Failure {
        // Filter the potentially large mount table before returning it through the bounded shell.
        Reply mount=execute("(test -r /proc/self/mountinfo || exit 1; "+
                "while IFS= read -r line; do case \"$line\" in *' - cgroup '*|*' - cgroup2 '*) "+
                "printf '%s\\n' \"$line\";; esac; done < /proc/self/mountinfo)",commandMs);
        int flags=mount.code==0?CpuHotplugTransaction.cpusetMounts(mount.output):-1;
        if(flags<0)return false;
        String v2=(flags&2)!=0
                ? "test -r /sys/fs/cgroup/cgroup.subtree_control || exit 1; "+
                  "v=$(/system/bin/cat /sys/fs/cgroup/cgroup.subtree_control) || exit 1; "+
                  "case \" $v \" in *' cpuset '*) exit 1;; esac; "
                : "";
        String command="("+v2+
                "dirs=$(/system/bin/find /dev/cpuset -xdev -type d 2>/dev/null) || exit 1; "+
                "printf '%s\\n' \"$dirs\" | (count=0; while IFS= read -r d; do "+
                "[ -n \"$d\" ] || exit 1; count=$((count+1)); [ \"$count\" -le 512 ] || exit 1; "+
                "if [ -f \"$d/cpus\" ]; then p=\"$d/cpus\"; elif [ -f \"$d/cpuset.cpus\" ]; then p=\"$d/cpuset.cpus\"; else exit 1; fi; "+
                "printf 'G\\n'; v=$(/system/bin/cat \"$p\") || exit 1; "+
                "if [ -n \"$v\" ]; then printf 'M\\t%s\\n' \"$v\"; else "+
                "tasks=$(/system/bin/cat \"$d/tasks\") || exit 1; [ -z \"$tasks\" ] || exit 1; fi; "+
                "for f in effective_cpus cpuset.effective_cpus cpuset.cpus.effective; do "+
                "[ -f \"$d/$f\" ] || continue; v=$(/system/bin/cat \"$d/$f\") || exit 1; "+
                "if [ -n \"$v\" ]; then printf 'M\\t%s\\n' \"$v\"; else "+
                "tasks=$(/system/bin/cat \"$d/tasks\") || exit 1; [ -z \"$tasks\" ] || exit 1; fi; done; "+
                "done))";
        Reply masks=execute(command,5000);
        return masks.code==0&&CpuHotplugTransaction.safeMasks(masks.output,
                CpuHotplugTransaction.expectedAfter(topology,cpu,false));
    }

    /** One serialized manual operation. Never retry an uncertain write. */
    public synchronized Result changeCores(HardwareSnapshot reviewed,java.util.List<Integer> cpus,boolean enable){
        CpuHotplugTransaction.Topology expected=CpuHotplugTransaction.inspect(reviewed);
        if(!CpuHotplugTransaction.validRequest(expected,cpus,enable))
            return new Result(Status.CONNECTED,"CPU hotplug / cores: REJECTED — Unsupported request.",reviewed);
        java.util.Set<Integer> desired=new java.util.TreeSet<>(expected.online);
        if(enable)desired.addAll(cpus);else desired.removeAll(cpus);
        return changeCoreMask(reviewed,desired);
    }
    public synchronized Result changeCoreMask(HardwareSnapshot reviewed,java.util.Collection<Integer> desired){
        return changeCoreMask(reviewed,desired,()->true);
    }
    synchronized Result changeCoreMask(HardwareSnapshot reviewed,java.util.Collection<Integer> desired,
            java.util.function.BooleanSupplier authorized){
        CpuHotplugTransaction.Topology expected=CpuHotplugTransaction.inspect(reviewed);
        java.util.Map<Integer,Boolean> plan=CpuHotplugTransaction.plan(expected,desired);
        if(plan==null||plan.isEmpty())
            return new Result(Status.CONNECTED,"CPU hotplug / cores: REJECTED — Unsupported or empty request.",reviewed);
        if(process==null||!process.isAlive()){
            close();return new Result(Status.DISCONNECTED,"Connect to root first.");
        }
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)return verified;
        long started=System.nanoTime(),commands=commandCount;
        int applied=0;
        boolean attempted=false;
        String reason="";
        CpuHotplugTransaction.Topology last=null;
        try{
            for(java.util.Map.Entry<Integer,Boolean> step:plan.entrySet()){
                int cpu=step.getKey();
                boolean enable=step.getValue();
                CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(readCoreInfo());
                if(!expected.sameTopology(live)||!CpuHotplugTransaction.validRequest(live,
                        java.util.Collections.singletonList(cpu),enable)){
                    reason="Topology changed or core is not writable.";break;
                }
                if(!enable&&!safeOffline(live,cpu)){
                    reason="Cpuset dependency or unsupported cgroup layout blocks offlining.";break;
                }
                // Check topology again after the dependency probe.
                CpuHotplugTransaction.Topology fresh=CpuHotplugTransaction.inspect(readCoreInfo());
                if(!live.sameTopology(fresh)||!fresh.canToggle(cpu)){
                    reason="Topology changed during validation.";break;
                }
                if(!enable&&!safeOffline(fresh,cpu)){
                    reason="Cpuset dependencies changed during validation.";break;
                }
                String path=CpuHotplugTransaction.ROOT+"/cpu"+cpu+"/online";
                String before=enable?"0":"1",target=enable?"1":"0";
                // Linux emits canonical cpulists; compare against the exact reviewed set.
                String online=CpusetTransaction.canonical(fresh.online),present=CpusetTransaction.canonical(fresh.present);
                String guard="(test \"$(/system/bin/cat '"+CpuHotplugTransaction.ROOT+"/online')\" = '"+online+
                        "' && test \"$(/system/bin/cat '"+CpuHotplugTransaction.ROOT+"/present')\" = '"+present+
                        "' && test \"$(/system/bin/cat '"+path+"')\" = '"+before+
                        "' && test -w '"+path+"' && printf '%s\\n' '"+target+"' > '"+path+"')";
                if(!authorized.getAsBoolean()){reason="Authorization changed.";break;}
                attempted=true;
                Reply write=execute(guard,5000);
                last=CpuHotplugTransaction.inspect(readCoreInfo());
                if(write.code!=0||last==null||!last.canToggle(cpu)||!fresh.present.equals(last.present)
                        ||!CpuHotplugTransaction.expectedAfter(fresh,cpu,enable).equals(last.online)){
                    reason="Write rejected or effective topology differs; no retry.";break;
                }
                applied++;expected=last;
                android.util.Log.i("HydraCpuHotplug","Verified CPU"+cpu+" online="+target+" mask="+CpusetTransaction.canonical(last.online));
            }
        }catch(Failure e){
            Result failed=fail(e);
            String detail="CPU hotplug / cores: "+(attempted?"UNCERTAIN":"REJECTED")+" — "+applied+"/"+plan.size()+" verified. "+failed.detail;
            android.util.Log.w("HydraCpuHotplug",detail);
            return new Result(failed.status,detail);
        }
        catch(IOException e){reason=e.getMessage();}
        // Rediscover policy and Cpuset dependencies. Invalidate other scheduling
        // pages until they are opened again; never retry or compensate a write.
        android.util.Log.i("HydraCpuHotplug","Validation and write: "+
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)+" ms; "+
                (commandCount-commands)+" shell requests.");
        Result scan=scanCoreControl(reviewed);
        String outcome=applied==plan.size()?"APPLIED":attempted?"UNCERTAIN":"REJECTED";
        CpuHotplugTransaction.Topology scanned=CpuHotplugTransaction.inspect(scan.snapshot);
        if("APPLIED".equals(outcome)&&(last==null||!last.sameTopology(scanned))){
            outcome="UNCERTAIN";reason="Topology changed after verification or refresh failed.";
        }
        String summary="CPU hotplug / cores: "+outcome+" — "+applied+"/"+plan.size()+" verified. "+reason;
        String detail=summary+"\n"+scan.detail;
        android.util.Log.i("HydraCpuHotplug",summary);
        return new Result(scan.status,detail,scanned==null?null:scan.snapshot);
    }

    /** Explicit standard CPUFreq boost toggle, never used by profiles or boot. */
    public synchronized Result changeCpuBoost(HardwareSnapshot reviewed,String path,String expected,String target){
        if((com.hydra.kernelmanager.hardware.CpuBoost.ROOT+"/boost").equals(path)
                &&"1".equals(expected)&&"0".equals(target))return disableGlobalBoost(reviewed);
        return changeCpuBoostSingle(reviewed,path,expected,target);
    }

    private Result disableGlobalBoost(HardwareSnapshot reviewed){
        final String global=com.hydra.kernelmanager.hardware.CpuBoost.ROOT+"/boost";
        final String prefix="CPU boost / "+global+": ";
        if(reviewed==null||!"1".equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(reviewed,global)))
            return new Result(Status.CONNECTED,prefix+"REJECTED — stale request.",reviewed);
        Result read=discoverPage(reviewed,HardwareSnapshot.Page.GOVERNOR);
        if(read.snapshot==null)return read;
        HardwareSnapshot live=read.snapshot;
        java.util.Set<String> paths=new java.util.TreeSet<>(),beforePaths=new java.util.TreeSet<>();
        for(HardwareSnapshot.Device d:reviewed.cpu)beforePaths.add(d.path);
        for(HardwareSnapshot.Device d:live.cpu)paths.add(d.path);
        com.hydra.kernelmanager.hardware.CpuBoost.DisablePlan plan=com.hydra.kernelmanager.hardware.CpuBoost.planGlobalDisable(live);
        String blocked=!paths.equals(beforePaths)?"CPU policy topology changed":
                !"1".equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(live,global))?"Global boost state changed":
                !com.hydra.kernelmanager.hardware.CpuBoost.writableSwitch(live,global)?"Global boost not writable":plan.error;
        if(blocked!=null){
            String detail=prefix+"REJECTED — "+blocked;
            android.util.Log.w("HydraCpuBoost",detail);
            return new Result(Status.CONNECTED,detail,live);
        }
        java.util.Map<String,Long> caps=plan.caps;
        android.util.Log.i("HydraCpuBoost","Global disable plan: "+caps);
        java.util.Map<String,String> expectedMax=new java.util.LinkedHashMap<>();
        for(HardwareSnapshot.Device d:live.cpu)if(com.hydra.kernelmanager.hardware.CpuBoost.modern(d.path))
            expectedMax.put(d.path,caps.containsKey(d.path)?Long.toString(caps.get(d.path)):d.value("scaling_max_freq"));
        StringBuilder trace=new StringBuilder();
        for(HardwareSnapshot.Device d:live.cpu){
            Long cap=caps.get(d.path);
            if(cap==null)continue;
            int policy=Integer.parseInt(d.path.substring(d.path.lastIndexOf("policy")+6));
            long expected=Long.parseLong(d.value("scaling_max_freq"));
            CpuLimitTransaction.Result result=cpuLimit(policy,CpuLimitTransaction.Limit.MAX,expected,cap,false);
            trace.append("\n").append(d.path).append(" MAX ").append(expected).append(" → ").append(cap).append(": ").append(result.status).append(" — ").append(result.detail);
            android.util.Log.i("HydraCpuBoost",d.path+" MAX "+expected+" → "+cap+": "+result.status+" observed="+result.observed);
            if(result.status!=CpuLimitTransaction.Status.APPLIED&&result.status!=CpuLimitTransaction.Status.UNCHANGED)
                return finishGlobalBoost(live,prefix+"STOPPED — Could not lower maximum safely.",trace);
        }
        read=discoverPage(live,HardwareSnapshot.Page.GOVERNOR);
        if(read.snapshot==null)return new Result(read.status,prefix+"UNCERTAIN — Refresh failed."+trace);
        live=read.snapshot;
        for(HardwareSnapshot.Device d:live.cpu) {
            if(!com.hydra.kernelmanager.hardware.CpuBoost.modern(d.path))continue;
            String policy=d.path+"/boost";
            String state=com.hydra.kernelmanager.hardware.CpuBoost.switchValue(live,policy);
            if("0".equals(state))continue;
            boolean absent=false;
            for(HardwareSnapshot.Device latest:live.cpu)if(latest.path.equals(d.path))
                absent=com.hydra.kernelmanager.hardware.CpuBoost.ABSENT.equals(latest.value("boost"));
            if(absent)continue;
            if(!"1".equals(state)||!com.hydra.kernelmanager.hardware.CpuBoost.writableSwitch(live,policy))
                return finishGlobalBoost(live,prefix+"STOPPED — Policy boost unavailable.",trace);
            Result step=changeCpuBoostSingle(live,policy,"1","0");
            trace.append("\n").append(step.detail);
            if(step.snapshot==null)return new Result(step.status,prefix+"UNCERTAIN — Policy refresh failed."+trace);
            live=step.snapshot;
            if(!"0".equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(live,policy)))
                return finishGlobalBoost(live,prefix+"STOPPED — Policy boost not disabled.",trace);
        }
        if("1".equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(live,global))){
            Result step=changeCpuBoostSingle(live,global,"1","0");
            trace.append("\n").append(step.detail);
            if(step.snapshot==null)return new Result(step.status,prefix+"UNCERTAIN — Global refresh failed."+trace);
            live=step.snapshot;
        }
        boolean applied="0".equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(live,global))
                &&com.hydra.kernelmanager.hardware.CpuBoost.safeDisable(live,global);
        java.util.Set<String> finalPaths=new java.util.TreeSet<>();
        for(HardwareSnapshot.Device d:live.cpu){
            finalPaths.add(d.path);
            if(!com.hydra.kernelmanager.hardware.CpuBoost.modern(d.path))continue;
            String state=d.value("boost");
            if(!"0".equals(state)&&!com.hydra.kernelmanager.hardware.CpuBoost.ABSENT.equals(state))applied=false;
            if(!d.value("scaling_max_freq").equals(expectedMax.get(d.path))){
                applied=false;
                trace.append("\n").append(d.path).append(" MAX expected ").append(expectedMax.get(d.path))
                        .append(", observed ").append(d.value("scaling_max_freq"));
            }
        }
        applied=applied&&paths.equals(finalPaths);
        String detail=prefix+(applied?"APPLIED — Global and policy boost disabled; limits verified.":"UNCERTAIN — Final limits or switches changed; no retry.")+trace;
        android.util.Log.i("HydraCpuBoost",detail);
        return new Result(Status.CONNECTED,detail,live);
    }

    private Result finishGlobalBoost(HardwareSnapshot live,String detail,StringBuilder trace){
        Result refreshed=discoverPage(live,HardwareSnapshot.Page.GOVERNOR);
        String report=detail+" Completed changes are retained; no automatic rollback."+trace+"\n"+refreshed.detail;
        android.util.Log.i("HydraCpuBoost",report);
        return new Result(refreshed.status,report,refreshed.snapshot);
    }

    private Result changeCpuBoostSingle(HardwareSnapshot reviewed,String path,String expected,String target){
        final String prefix="CPU boost / "+path+": ";
        if(reviewed==null||!com.hydra.kernelmanager.hardware.CpuBoost.switchPath(path)
                ||!("0".equals(expected)||"1".equals(expected))
                ||!("0".equals(target)||"1".equals(target))||expected.equals(target)
                ||!expected.equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(reviewed,path)))
            return new Result(Status.CONNECTED,prefix+"REJECTED — Invalid request.",reviewed);
        if(process==null||!process.isAlive()){close();return new Result(Status.DISCONNECTED,prefix+"REJECTED — Connect to root first.");}
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)return verified;
        boolean attempted=false;
        try{
            Reply before=execute(DiscoveryCommands.CPU,5000);
            if(before.code!=0)return new Result(Status.CONNECTED,prefix+"REJECTED — CPU discovery failed.");
            HardwareSnapshot live=HardwareSnapshot.parse(before.output);
            HardwareSnapshot merged=reviewed.loadedPage(HardwareSnapshot.Page.CPU,live);
            java.util.Set<String> reviewedPaths=new java.util.TreeSet<>(),livePaths=new java.util.TreeSet<>();
            for(HardwareSnapshot.Device device:reviewed.cpu)reviewedPaths.add(device.path);
            for(HardwareSnapshot.Device device:live.cpu)livePaths.add(device.path);
            if(!reviewedPaths.equals(livePaths)||!com.hydra.kernelmanager.hardware.CpuBoost.writableSwitch(live,path)
                    ||!expected.equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(live,path)))
                return new Result(Status.CONNECTED,prefix+"REJECTED — Boost state or policy topology changed. Refresh and review.");
            if("0".equals(target)&&!com.hydra.kernelmanager.hardware.CpuBoost.safeDisable(live,path))
                return new Result(Status.CONNECTED,prefix+"REJECTED — Select ordinary supported minimum and maximum frequencies before disabling boost.",merged);
            StringBuilder guard=new StringBuilder("(test -f '").append(path).append("' && test -w '").append(path)
                    .append("' && test \"$(/system/bin/cat '").append(path).append("')\" = '").append(expected).append("'");
            // Recheck reviewed limits at the actual write boundary; do not rewrite them.
            if("0".equals(target))for(HardwareSnapshot.Device device:live.cpu){
                if(!com.hydra.kernelmanager.hardware.CpuBoost.modern(device.path)
                        ||(!path.equals(com.hydra.kernelmanager.hardware.CpuBoost.ROOT+"/boost")&&!path.equals(device.path+"/boost")))continue;
                for(String field:new String[]{"scaling_min_freq","scaling_max_freq"}){
                    String value=device.value(field);
                    if(!value.matches("[0-9]{1,12}"))return new Result(Status.CONNECTED,prefix+"REJECTED — Invalid frequency limit.",merged);
                    guard.append(" && test \"$(/system/bin/cat '").append(device.path).append('/').append(field)
                            .append("')\" = '").append(value).append("'");
                }
            }
            guard.append(" && printf '%s\\n' '").append(target).append("' > '").append(path).append("')");
            attempted=true;
            Reply write=execute(guard.toString(),5000);
            Result after=discoverPage(merged,HardwareSnapshot.Page.GOVERNOR);
            boolean applied=write.code==0&&after.snapshot!=null
                    &&target.equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(after.snapshot,path));
            String detail=prefix+(applied?"APPLIED — Verified boost state.":"UNCERTAIN — Write or read-back failed; no retry.");
            android.util.Log.i("HydraCpuBoost",detail);
            return new Result(after.status,detail+"\n"+after.detail,after.snapshot);
        }catch(Failure failure){
            Result failed=fail(failure);
            return new Result(failed.status,prefix+(attempted?"UNCERTAIN — ":"REJECTED — ")+failed.detail);
        }
    }

    /** Explicit, bounded read of manufacturer/firmware profile metadata. */
    public synchronized Result scanThermalProfiles(){
        if(process==null||!process.isAlive()){close();return new Result(Status.DISCONNECTED,"Thermal profiles: root disconnected.");}
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)return verified;
        try{
            Reply reply=execute(com.hydra.kernelmanager.hardware.ThermalProfiles.DISCOVERY,5000);
            if(reply.code!=0)return new Result(Status.CONNECTED,"Thermal profiles: discovery failed.");
            HardwareSnapshot raw=HardwareSnapshot.parse(reply.output);
            return new Result(Status.CONNECTED,com.hydra.kernelmanager.hardware.ThermalProfiles.from(raw).report(),raw);
        }catch(Failure e){return fail(e);}
    }

    public synchronized Result changeThermalProfile(com.hydra.kernelmanager.hardware.ThermalProfiles reviewed,String target){
        final String prefix="Thermal profiles: ";
        if(reviewed==null||!reviewed.canSelect(target))return new Result(Status.CONNECTED,prefix+"REJECTED — invalid selection.");
        Result before=scanThermalProfiles();
        if(before.status!=Status.CONNECTED||before.snapshot==null)return before;
        com.hydra.kernelmanager.hardware.ThermalProfiles live=com.hydra.kernelmanager.hardware.ThermalProfiles.from(before.snapshot);
        if(!reviewed.current.equals(live.current)||!reviewed.choices.equals(live.choices)||!live.canSelect(target))
            return new Result(Status.CONNECTED,prefix+"REJECTED — profile changed; review again.\n"+live.report(),before.snapshot);
        String path=com.hydra.kernelmanager.hardware.ThermalProfiles.NODE;
        // Both values are constrained to known names by canSelect. Check live state and advertised
        // choices again at the write boundary; let the firmware enforce its own limits.
        String command="test -f '"+path+"' && test -w '"+path+"' && test \"$(cat '"+path+"')\" = '"+live.current+"' && "+
                "found=no; for v in $(cat '"+path+"_choices'); do [ \"$v\" = '"+target+"' ] && found=yes; done; "+
                "test \"$found\" = yes && printf '%s\\n' '"+target+"' > '"+path+"'";
        // Group the choice loop so no write can occur after a failed initial guard.
        command=command.replace("&& found=no;", "&& (found=no;")+")";
        try{
            Reply write=execute(command,5000);
            Result after=scanThermalProfiles();
            boolean applied=write.code==0&&after.snapshot!=null&&target.equals(com.hydra.kernelmanager.hardware.ThermalProfiles.from(after.snapshot).current);
            return new Result(after.status,prefix+(applied?"APPLIED — verified named profile.":"UNCERTAIN — refresh; no retry.")+"\n"+after.detail,after.snapshot);
        }catch(Failure e){Result failed=fail(e);return new Result(failed.status,prefix+"UNCERTAIN — "+failed.detail);}
    }

    /** Refresh one catalog control without scanning unrelated Extras or marking a full page fresh. */
    private Result refreshExtra(HardwareSnapshot previous,com.hydra.kernelmanager.hardware.ExtraControls.Spec spec){
        return refreshExtras(previous,java.util.Collections.singleton(ExtraControls.BASE+"/"+spec.id));
    }

    /** One catalog batch for up to 18 selected controls, including access and TCP choices.
     * Replace each requested entry even if it disappeared. Never trust a stale value. */
    private Result refreshExtras(HardwareSnapshot previous,java.util.Set<String> keys){
        try{
            String[] commands=ExtraControls.discoveryForKeys(keys);
            if(commands.length==0)return new Result(Status.CONNECTED,"Invalid Extras refresh.");
            String[] outputs=new String[commands.length];
            for(int i=0;i<commands.length;i++){
                Reply reply=execute(commands[i],5000);
                if(reply.code!=0)return new Result(Status.CONNECTED,"Extras refresh failed.");
                outputs[i]=reply.output;
            }
            HardwareSnapshot fresh=HardwareSnapshot.parse(outputs);
            for(String key:keys)if(ExtraControls.forKey(key)!=null)
                previous=previous.refreshed(fresh,"EXTRA",key);
            return new Result(Status.CONNECTED,"Targeted Extras read",previous);
        }catch(Failure e){return fail(e);}
    }

    /** Explicit, serial, capability-gated Extras write; no retries or boot persistence. */
    public synchronized Result changeExtra(HardwareSnapshot reviewed,String id,String expected,String requested){
        final String prefix="Extras / "+id+": ";
        com.hydra.kernelmanager.hardware.ExtraControls.Spec spec=com.hydra.kernelmanager.hardware.ExtraControls.find(id);
        if(spec==null||reviewed==null)return new Result(Status.CONNECTED,prefix+"REJECTED — invalid control.",reviewed);
        if(process==null||!process.isAlive()){
            close();return new Result(Status.DISCONNECTED,"Connect to root first.");
        }
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)return verified;
        Result before=refreshExtra(reviewed,spec);
        if(before.snapshot==null)return new Result(before.status,prefix+"REJECTED — discovery failed. "+before.detail);
        HardwareSnapshot.Device live=com.hydra.kernelmanager.hardware.ExtraControls.observed(before.snapshot,spec);
        String command=com.hydra.kernelmanager.hardware.ExtraControls.guardedWrite(spec,live,expected,requested);
        if(command==null)return new Result(Status.CONNECTED,prefix+"REJECTED — capability or live value changed.",before.snapshot);
        try{
            Reply write=execute(command,5000);
            Result after=refreshExtra(before.snapshot,spec);
            String actual=com.hydra.kernelmanager.hardware.ExtraControls.current(
                    com.hydra.kernelmanager.hardware.ExtraControls.observed(after.snapshot,spec));
            boolean success=write.code==0&&requested.equals(actual);
            String detail=prefix+(success?"APPLIED":"UNCERTAIN")+" — "+expected+" → "+requested+"; observed "+actual;
            android.util.Log.i("HydraExtras",detail);
            return new Result(after.status,detail,after.snapshot);
        }catch(Failure ex){
            Result failed=fail(ex);
            return new Result(failed.status,prefix+"UNCERTAIN — "+failed.detail);
        }
    }

    /** First visit discovery. Successful empty results still count as loaded. */
    public synchronized Result discoverPage(HardwareSnapshot previous,HardwareSnapshot.Page page) {
        if (previous==null || page==null) return new Result(Status.CONNECTED,"Discovery page unavailable.");
        if (process==null || !process.isAlive()) {
            close(); return new Result(Status.DISCONNECTED,"Connect to root first.");
        }
        long start=System.nanoTime(), commands=commandCount;
        Result verified=verify(commandMs);
        if (verified.status!=Status.CONNECTED) return verified;
        if(directRoot() && !directReadDisabled &&
                (page==HardwareSnapshot.Page.CPU || page==HardwareSnapshot.Page.GOVERNOR || page==HardwareSnapshot.Page.STORAGE)){
            try{
                HardwareSnapshot fresh=page==HardwareSnapshot.Page.STORAGE
                        ?DirectQueueRefresh.scan(DirectGovernorDiscovery.FILES)
                        :DirectGovernorDiscovery.scan(DirectGovernorDiscovery.FILES,
                        page==HardwareSnapshot.Page.GOVERNOR);
                HardwareSnapshot merged=previous.loadedPage(page,fresh);
                return new Result(Status.CONNECTED,"Loaded "+page+": "+
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+
                        (commandCount-commands)+" shell requests. Direct discovery",merged);
            }catch(IOException | RuntimeException ex){
                android.util.Log.i("HydraPerf","Direct "+page+" discovery fallback: "+ex.getClass().getSimpleName()+" / "+shortOutput(ex.getMessage()));
            }
        }
        try {
            if(page==HardwareSnapshot.Page.CPU || page==HardwareSnapshot.Page.GOVERNOR){
                HardwareSnapshot fast=manualDiscovery(page==HardwareSnapshot.Page.CPU
                        ?ManualGovernorDiscovery.Mode.CPU:ManualGovernorDiscovery.Mode.GOVERNOR);
                if(fast!=null)return new Result(Status.CONNECTED,"Loaded "+page+": "+
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+
                        (commandCount-commands)+" shell requests. Manual direct discovery",
                        previous.loadedPage(page,fast));
            }
            java.util.List<String> outputs=new java.util.ArrayList<>();
            int batch=0;
            StringBuilder batchTimes=new StringBuilder();
            for (String command:DiscoveryCommands.pageBatches(page)) {
                long batchStart=System.nanoTime();
                Reply reply=execute(command,5000);
                // Keep this Android-independent; emit component timings in the returned detail.
                batchTimes.append(++batch).append('=')
                        .append(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-batchStart)).append("ms ");
                if (reply.code!=0) return new Result(Status.CONNECTED,"Could not load "+page+". Retry.");
                outputs.add(reply.output);
            }
            HardwareSnapshot merged=previous.loadedPage(page,HardwareSnapshot.parse(outputs.toArray(new String[0])));
            return new Result(Status.CONNECTED,"Loaded "+page+": "+
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+
                    (commandCount-commands)+" shell requests. Batches: "+batchTimes,merged);
        } catch (Failure e) { return fail(e); }
    }

    /** Automatic profiles can reuse discovered device topology, reading live typed nodes only. */
    synchronized Result refreshProfileLive(HardwareSnapshot previous,com.hydra.kernelmanager.profiles.TuningProfile profile,boolean checkCpu){
        if(!directRoot() || previous==null || profile==null)return null;
        java.util.Set<String> nodes=ProfileLiveNodes.forProfile(previous,profile);
        if(nodes==null)return null;
        if(checkCpu){
            // Only on drift. Missing or replaced policies require full discovery.
            try{
                for(HardwareSnapshot.Device cpu:previous.cpu){
                    String path=cpu.path;
                    if(!nodes.contains(path+"/scaling_min_freq"))continue;
                    String[] fields=readTransactionNodes(path+"/related_cpus",path+"/scaling_driver",
                            path+"/cpuinfo_min_freq",path+"/cpuinfo_max_freq");
                    if(!sameCpuPolicy(previous,path,Long.parseLong(fields[2]),Long.parseLong(fields[3]),fields[0],fields[1]))return null;
                }
            }catch(IOException | RuntimeException unavailable){return null;}
        }
        boolean extras=profile.values.keySet().stream().anyMatch(k->ExtraControls.forKey(k)!=null);
        if(!extras)return refreshLive(previous,nodes,"Profile live preflight");
        if(process==null || !process.isAlive())return null;
        long start=System.nanoTime(),commands=commandCount;
        if(!nodes.isEmpty()){
            Result raw=refreshLive(previous,nodes,"Profile live preflight");
            if(raw==null || raw.snapshot==null)return null;
            previous=raw.snapshot;
        }
        Result fresh=refreshExtras(previous,profile.values.keySet());
        if(fresh.status!=Status.CONNECTED)return fresh;
        if(fresh.snapshot==null)return null; // Rediscover requested pages on command failure.
        return new Result(Status.CONNECTED,"Profile live preflight with Extras: "+
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms, "+
                (commandCount-commands)+" shell requests.",fresh.snapshot);
    }
    // The typed write has already checked leaf, writability and live topology.
    // Re-read the six mutable fields; on any mismatch use full refresh to
    // re-discover access/leaf status before classifying a possible conflict.
    synchronized Result refreshVerifiedAutomaticCpuset(HardwareSnapshot previous,String path,String requested){
        if(directRoot() && previous!=null){
            Result fast=refreshLive(previous,ProfileLiveNodes.forScope(previous,"PROFILE_CPUSET",path),
                    "Targeted CPUSET live refresh");
            if(fast!=null && fast.snapshot!=null){
                HardwareSnapshot.Device group=CpusetTransaction.find(fast.snapshot,path);
                if(group!=null && requested.equals(CpusetTransaction.normalize(group.value("cpus"))) &&
                        requested.equals(CpusetTransaction.normalize(group.value("effective_cpus"))) &&
                        CpusetTransaction.permits(path,CpusetTransaction.allowed(fast.snapshot,group),requested))
                    return fast;
            }
        }
        return refresh(previous,"CPUSET",path);
    }
    /** Manual review uses the same shell read path as the typed WALT transaction.
     * Cross-check discovery rather than assuming the helper and shell see the
     * same mutable values on every vendor kernel. */
    synchronized Result refreshManualWaltProfile(HardwareSnapshot snapshot,
            com.hydra.kernelmanager.profiles.TuningProfile profile){
        if(snapshot==null||profile==null)return null;
        java.util.Set<String> nodes=ProfileLiveNodes.forManualWaltProfile(snapshot,profile);
        if(nodes==null)return new Result(Status.CONNECTED,"Manual WALT dependencies unavailable.");
        if(nodes.isEmpty())return new Result(Status.CONNECTED,"Profile ready.",snapshot);
        Result live=refreshLive(snapshot,nodes,"Manual WALT profile preflight");
        if(live==null)return new Result(process!=null&&process.isAlive()?Status.CONNECTED:Status.DISCONNECTED,
                "Manual WALT preflight read failed; rescan.");
        logWaltReadDifferences(snapshot,live.snapshot,nodes);
        return live;
    }
    private static void logWaltReadDifferences(HardwareSnapshot before,HardwareSnapshot after,
            java.util.Set<String> nodes){
        for(String key:nodes)if(key.contains("/walt/")){
            String old=RootController.batchValue(before,key),now=RootController.batchValue(after,key);
            if(!java.util.Objects.equals(old,now))
                android.util.Log.i("HydraPerf","Manual WALT discovery/live difference: "+key+
                        " discovered="+old+" live="+now);
        }
    }
    /** Preserve known peer topology but refresh discovery through the fast
     * helper when available. Shell corroboration covers the target and every
     * known peer of that field, even when helper discovery is inconsistent. */
    synchronized Result refreshManualWalt(HardwareSnapshot previous,String path,GovernorTunableTransaction.Setting setting,
            java.util.Set<String> priorKeys){
        java.util.Set<String> priorNodes=ProfileLiveNodes.manualWaltVerificationNodes(previous,path,setting,priorKeys);
        Result discovered=refresh(previous,"WALT_TUNABLE",null);
        if(discovered.status!=Status.CONNECTED||discovered.snapshot==null)return discovered;
        java.util.Set<String> nodes=ProfileLiveNodes.manualWaltVerificationNodes(discovered.snapshot,path,setting,priorKeys);
        if(nodes==null || (priorNodes!=null&&!nodes.containsAll(priorNodes))){
            // The helper's discovery may omit fields on some kernels. Retry
            // discovery only, not the write, using the original shell scan.
            discovered=refresh(previous,"WALT_TUNABLE",null,false);
            if(discovered.status!=Status.CONNECTED||discovered.snapshot==null)return discovered;
            nodes=ProfileLiveNodes.manualWaltVerificationNodes(discovered.snapshot,path,setting,priorKeys);
            if(nodes==null || (priorNodes!=null&&!nodes.containsAll(priorNodes)))
                return new Result(Status.CONNECTED,"Manual WALT target or peer dependencies unavailable; rescan.");
        }
        Result live=refreshLive(discovered.snapshot,nodes,"Manual WALT peer read-back");
        if(live==null)return new Result(process!=null&&process.isAlive()?Status.CONNECTED:Status.DISCONNECTED,
                "Manual WALT peer read-back failed; rescan.");
        logWaltReadDifferences(discovered.snapshot,live.snapshot,nodes);
        return new Result(Status.CONNECTED,discovered.detail+"\n"+live.detail,live.snapshot);
    }
    // Only after a successful automatic typed transaction.
    synchronized Result refreshVerifiedAutomaticGovernor(HardwareSnapshot previous,String path,
            GovernorTunableTransaction.Setting setting,String requested){
        if(directRoot() && previous!=null){
            Result fast=refreshLive(previous,ProfileLiveNodes.afterGovernorWrite(previous,path,setting),
                    "Targeted WALT_TUNABLE live refresh");
            if(fast!=null && fast.snapshot!=null &&
                    ProfileLiveNodes.governorWriteStillValid(fast.snapshot,path,setting,requested))
                return fast; // Controller still compares every peer's actual value.
            android.util.Log.i("HydraPerf","WALT live refresh requires rediscovery: "+
                    (fast==null?"live read unavailable":"target or dependency drift"));
        }
        return refresh(previous,"WALT_TUNABLE",null);
    }
    synchronized Result refreshVerifiedAutomaticStorage(HardwareSnapshot previous,String queue,
            SystemTuningTransaction.Setting setting,String target){
        if(directRoot() && !directReadDisabled && process!=null && process.isAlive()){
            long start=System.nanoTime();
            try{
                HardwareSnapshot next=DirectQueueRefresh.read(DirectGovernorDiscovery.FILES,previous,queue,setting,target);
                if(next!=null && process.isAlive())return new Result(Status.CONNECTED,
                        "Direct queue verification: "+TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms",next);
            }catch(IOException | RuntimeException unavailable){
                // Fall through to the existing shell discovery on restricted kernels.
            }
            android.util.Log.i("HydraPerf","Queue verification requires shell refresh: "+queue);
        }
        return refresh(previous,"IO",queue);
    }
    synchronized Result refreshVerifiedAutomaticUclamp(HardwareSnapshot previous,String path,
            UclampTransaction.Setting setting,String requested,String companion){
        if(directRoot() && previous!=null){
            Result fast=refreshLive(previous,ProfileLiveNodes.forScope(previous,"PROFILE_UCLAMP",path),
                    "Targeted UCLAMP live refresh");
            if(fast!=null && fast.snapshot!=null &&
                    ProfileLiveNodes.clampWriteStillValid(fast.snapshot,path,setting,requested,companion))
                return fast;
        }
        return refresh(previous,"UCLAMP",path);
    }
    private Result refreshLive(HardwareSnapshot previous,java.util.Set<String> nodes,String label){
        if(nodes==null || nodes.isEmpty() || process==null || !process.isAlive())return null;
        long start=System.nanoTime(),commands=commandCount;
        try{
            java.util.List<String> keys=new java.util.ArrayList<>(nodes);
            java.util.Map<String,String> values=new java.util.LinkedHashMap<>();
            for(int i=0;i<keys.size();i+=16){
                String[] paths=keys.subList(i,Math.min(i+16,keys.size())).toArray(new String[0]);
                String[] raw=readTransactionNodes(paths);
                for(int j=0;j<paths.length;j++)values.put(paths[j],raw[j]);
            }
            return new Result(Status.CONNECTED,label+": "+keys.size()+" nodes, "+
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+
                    (commandCount-commands)+" shell requests.",previous.withLiveFields(values));
        }catch(IOException | RuntimeException ex){
            return null; // Full discovery remains the compatibility path.
        }
    }

    /** Refresh only affected interfaces. Unrelated values retain their original scan age. */
    public synchronized Result refresh(HardwareSnapshot previous,String scope,String path) {
        return refresh(previous,scope,path,true);
    }
    private Result refresh(HardwareSnapshot previous,String scope,String path,boolean allowManualHelper) {
        if (previous==null) return new Result(Status.CONNECTED,"No baseline snapshot; scan first.");
        boolean advancedVm="VM_ADVANCED".equals(scope);
        if(advancedVm)scope="VM"; // Refresh optional VM fields only for explicit advanced writes.
        if(directRoot()&&!advancedVm){
            Result fast=refreshLive(previous,ProfileLiveNodes.forScope(previous,scope,path),"Targeted "+scope+" live refresh");
            if(fast!=null)return fast;
        }
        if (process==null || !process.isAlive()) {
            close(); return new Result(Status.DISCONNECTED,"Connect to root first.");
        }
        long start=System.nanoTime(), commands=commandCount;
        Result verified=verify(commandMs);
        if (verified.status!=Status.CONNECTED) return verified;
        if(("WALT".equals(scope) || "WALT_TUNABLE".equals(scope)) && directRoot() && !directReadDisabled){
            try{
                boolean switching="WALT".equals(scope);
                HardwareSnapshot fresh=switching?DirectGovernorDiscovery.scanAfterSwitch(DirectGovernorDiscovery.FILES)
                        :DirectGovernorDiscovery.scan(DirectGovernorDiscovery.FILES,true);
                HardwareSnapshot merged=previous.refreshed(fresh,scope,path);
                // Full governor discovery has already been performed, even
                // when switching from the CPU page before visiting Governor.
                if(switching)merged=merged.loadedPage(HardwareSnapshot.Page.GOVERNOR,fresh);
                return new Result(Status.CONNECTED,"Targeted "+scope+" refresh: "+
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+
                        (commandCount-commands)+" shell requests. Direct governor rediscovery",merged);
            }catch(IOException | RuntimeException ex){
                android.util.Log.i("HydraPerf","Direct "+scope+" refresh fallback: "+
                        ex.getClass().getSimpleName()+" / "+shortOutput(ex.getMessage()));
            }
        }
        try {
            if(allowManualHelper && ("WALT".equals(scope)||"WALT_TUNABLE".equals(scope))){
                boolean switching="WALT".equals(scope);
                HardwareSnapshot fast=manualDiscovery(switching?ManualGovernorDiscovery.Mode.SWITCH:ManualGovernorDiscovery.Mode.GOVERNOR);
                if(fast!=null){
                    HardwareSnapshot merged=previous.refreshed(fast,scope,path);
                    if(switching)merged=merged.loadedPage(HardwareSnapshot.Page.GOVERNOR,fast);
                    return new Result(Status.CONNECTED,"Targeted "+scope+" refresh: "+
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+
                        (commandCount-commands)+" shell requests. Manual direct governor rediscovery",merged);
                }
            }
            java.util.List<String> outputs=new java.util.ArrayList<>();
            for (String command:DiscoveryCommands.refreshBatches(scope,path)) {
                Reply reply=execute(command,5000);
                if (reply.code!=0) return new Result(Status.CONNECTED,"Targeted "+scope+" refresh failed.");
                outputs.add(reply.output);
            }
            HardwareSnapshot fresh=HardwareSnapshot.parse(outputs.toArray(new String[0]));
            HardwareSnapshot merged=previous.refreshed(fresh,scope,path);
            if("WALT".equals(scope))merged=merged.loadedPage(HardwareSnapshot.Page.GOVERNOR,fresh);
            return new Result(Status.CONNECTED,"Targeted "+scope+" refresh: "+
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+(commandCount-commands)+" shell requests.",merged);
        } catch (Failure e) {
            return fail(e);
        }
    }

    /**
     * Manual CPU frequency transaction; callers must explicitly request a write.
     * The caller must run this on the same serialized root worker as scans.
     */
    public synchronized CpuLimitTransaction.Result cpuLimit(int policy, CpuLimitTransaction.Limit limit,
            long expected, long requested, boolean dryRun) {
        return cpuLimit(policy,limit,expected,requested,dryRun,false);
    }

    synchronized CpuLimitTransaction.Result cpuLimit(int policy, CpuLimitTransaction.Limit limit,
            long expected, long requested, boolean dryRun,boolean automatic) {
        return cpuLimit(policy,limit,expected,requested,dryRun,automatic,()->true);
    }

    synchronized CpuLimitTransaction.Result cpuLimit(int policy, CpuLimitTransaction.Limit limit,
            long expected, long requested, boolean dryRun,boolean automatic,java.util.function.BooleanSupplier stillCurrent) {
        return cpuLimit(policy,limit,expected,requested,dryRun,automatic,stillCurrent,null);
    }

    static boolean sameCpuPolicy(HardwareSnapshot reviewed,String path,long min,long max,String cpus,String driver){
        if(reviewed==null || !cpus.trim().matches("[0-9]+([ ,\\-]+[0-9]+)*")
                || driver.trim().isEmpty() || "Unavailable".equals(driver.trim()))return false;
        for(HardwareSnapshot.Device d:reviewed.cpu)if(path.equals(d.path)){
            return d.value("related_cpus").trim().equals(cpus.trim())
                    && d.value("scaling_driver").trim().equals(driver.trim())
                    && Long.toString(min).equals(d.value("cpuinfo_min_freq"))
                    && Long.toString(max).equals(d.value("cpuinfo_max_freq"));
        }
        return false;
    }

    synchronized CpuLimitTransaction.Result cpuLimit(int policy,CpuLimitTransaction.Limit limit,
            long expected,long requested,boolean dryRun,boolean automatic,java.util.function.BooleanSupplier stillCurrent,
            HardwareSnapshot manualReview) {
        if (process == null || !process.isAlive()) {
            close();
            return new CpuLimitTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", -1, requested, -1);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new CpuLimitTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, -1, requested, -1);
        StringBuilder trace = new StringBuilder();
        CpuLimitTransaction.Result result = CpuLimitTransaction.run(new CpuLimitTransaction.Io() {
            @Override public boolean reviewDrift(String path,long min,long max)throws IOException{
                if(manualReview==null || automatic || dryRun)return false;
                String[] identity=readTransactionNodes(path+"/related_cpus",path+"/scaling_driver");
                boolean matches=sameCpuPolicy(manualReview,path,min,max,identity[0],identity[1]);
                trace.append(matches?"\nManual CPU conflict. Rechecking live limits once.":"\nCPU identity changed or unavailable. Rescan.");
                return matches;
            }
            @Override public String[] readCpuFrequencyPhase(String policy,String... required)throws IOException{
                return readTransactionNodes(com.hydra.kernelmanager.hardware.CpuBoost.appendPaths(policy,required));
            }
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String path) throws IOException {
                Reply reply = transactionCommand("cat '" + path + "'");
                if (reply.code != 0) {
                    trace.append("\nRead failed: ").append(path).append(" exit=")
                            .append(reply.code).append(" output=").append(shortOutput(reply.output));
                    throw new IOException("Kernel read rejected.");
                }
                return reply.output.trim();
            }

            @Override public boolean write(String path, long value) throws IOException {
                trace.append("\nWrite ").append(path).append(" = ").append(value);
                try {
                    if(tryDirectWrite(path,Long.toString(value),trace))return true;
                    Reply reply = transactionCommand("printf '%s\\n' '" + value + "' > '" + path + "'");
                    trace.append("\nShell exit=").append(reply.code)
                            .append(" output=").append(shortOutput(reply.output));
                    if (reply.code != 0) {
                        try {
                            Reply access = transactionCommand("id; id -Z; getenforce; ls -lZ '" + path
                                    + "'; if [ -w '" + path + "' ]; then echo writable=yes; else echo writable=no; fi");
                            trace.append("\nAccess context: ").append(shortOutput(access.output));
                        } catch (IOException e) {
                            trace.append("\nAccess probe failed: ").append(shortOutput(e.getMessage()));
                        }
                    }
                    return reply.code == 0;
                } catch (IOException e) {
                    trace.append("\nTransport failure: ").append(shortOutput(e.getMessage()));
                    throw e;
                }
            }
        }, policy, limit, expected, requested, dryRun,automatic,stillCurrent);
        trace.append("\nOriginal=").append(result.original)
                .append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed).append(" kHz");
        return result.withTrace(trace.toString());
    }

    // Legacy profiles retain their own paths and revalidate policy ownership.
    private LegacyCpuTransaction.Access legacyAccess(HardwareSnapshot snapshot){
        return new LegacyCpuTransaction.Access(){
            @Override public HardwareSnapshot discover()throws IOException{
                Result result=discoverPage(snapshot,HardwareSnapshot.Page.CPU);
                if(result.status!=Status.CONNECTED || result.snapshot==null)throw new IOException(result.detail);
                return result.snapshot;
            }
            @Override public String read(String path)throws IOException{return readTransactionNodes(path)[0];}
            @Override public String[] readMany(String... paths)throws IOException{return readTransactionNodes(paths);}
            @Override public boolean write(String path,String value)throws IOException{
                if(!validDirectWriteValue(path,value))throw new IOException("Invalid legacy value.");
                // Shell path also works with older per-core sysfs implementations.
                return transactionCommand("printf '%s\\n' '"+value+"' > '"+path+"'").code==0;
            }
        };
    }
    synchronized CpuLimitTransaction.Result legacyCpuLimit(HardwareSnapshot snapshot,String path,
            CpuLimitTransaction.Limit limit,long expected,long requested){
        return LegacyCpuTransaction.limit(legacyAccess(snapshot),snapshot,path,limit,expected,requested);
    }
    synchronized CpuGovernorTransaction.Result legacyCpuGovernor(HardwareSnapshot snapshot,String path,
            String expected,String requested){
        return LegacyCpuTransaction.governor(legacyAccess(snapshot),snapshot,path,expected,requested);
    }

    public synchronized CpuGovernorTransaction.Result cpuGovernor(int policy, String expected, String requested) {
        if (process == null || !process.isAlive()) {
            close();
            return new CpuGovernorTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", null, requested, null);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new CpuGovernorTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, null, requested, null);
        // Do not start a cold process just for a write. Reuse a visible,
        // already-running helper; no retry if a transmitted write is uncertain.
        if(!directRoot() && manualDiscoveryVisible && manualClient!=null && manualClient.alive()
                && policy>=0 && policy<=999999 && CpuGovernorTransaction.validName(expected)
                && CpuGovernorTransaction.validName(requested)){
            long start=System.nanoTime();
            try{
                CpuGovernorTransaction.Result fast=manualClient.governor(policy,expected,requested);
                if(fast!=null){
                    android.util.Log.i("HydraPerf","Manual governor transaction warm: "+
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; 1 helper request");
                    return fast;
                }
                android.util.Log.i("HydraPerf","Manual governor direct access unavailable before write; shell fallback");
            }catch(IOException | RuntimeException failure){
                closeManualDiscovery();
                return new CpuGovernorTransaction.Result(CpuLimitTransaction.Status.UNCERTAIN,
                        "Manual governor response lost; no write retry. Rescan.",null,requested,null);
            }
        }
        StringBuilder trace = new StringBuilder();
        CpuGovernorTransaction.Result result = CpuGovernorTransaction.run(new CpuGovernorTransaction.Io() {
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String path) throws IOException {
                if(directRoot())return readTransactionNodes(path)[0];
                Reply reply = transactionCommand("cat '" + path + "'");
                if (reply.code != 0) {
                    trace.append("\nRead exit=").append(reply.code).append(" ").append(shortOutput(reply.output));
                    throw new IOException("Kernel read rejected.");
                }
                return reply.output.trim();
            }

            @Override public boolean write(String path, String value) throws IOException {
                if (!CpuGovernorTransaction.validName(value)) throw new IOException("Invalid governor");
                trace.append("\nWrite ").append(path).append(" = ").append(value);
                if(tryDirectWrite(path,value,trace))return true;
                Reply reply = transactionCommand("printf '%s\\n' '" + value + "' > '" + path + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        }, policy, expected, requested);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed);
        return new CpuGovernorTransaction.Result(result.status, result.detail + trace,
                result.original, result.requested, result.observed);
    }

    synchronized SchedutilTransaction.Result schedutil(HardwareSnapshot expected,String path,String requested,boolean restore){
        return SchedutilTransaction.run(new SchedutilTransaction.Io(){
            HardwareSnapshot fresh;
            @Override public HardwareSnapshot discover()throws IOException{
                Result result=discoverPage(expected,HardwareSnapshot.Page.GOVERNOR);
                if(result.status!=Status.CONNECTED||result.snapshot==null)throw new IOException(result.detail);
                fresh=result.snapshot;
                return fresh;
            }
            @Override public boolean writable(String node)throws IOException{
                if(!node.equals(path+"/rate_limit_us"))throw new IOException("Unexpected rate node");
                com.hydra.kernelmanager.hardware.SchedutilCatalog.Candidate candidate=
                        com.hydra.kernelmanager.hardware.SchedutilCatalog.find(fresh,path);
                if(candidate==null)throw new IOException("Missing scope");
                SchedutilTransaction.guardedWriteCommand(fresh,path,candidate.rate,requested);
                return transactionCommand("test -w '"+node+"'").code==0;
            }
            @Override public void write(String node,String value)throws IOException{
                if(!node.equals(path+"/rate_limit_us")||!requested.equals(value))throw new IOException("Unexpected rate request");
                com.hydra.kernelmanager.hardware.SchedutilCatalog.Candidate candidate=
                        com.hydra.kernelmanager.hardware.SchedutilCatalog.find(fresh,path);
                if(candidate==null)throw new IOException("Missing scope");
                if(transactionCommand(SchedutilTransaction.guardedWriteCommand(fresh,path,candidate.rate,value)).code!=0)
                    throw new IOException("Guarded write not confirmed");
            }
        },expected,path,requested,restore);
    }

    /** Standard GPU transaction. Manual and profile callers share the same guarded transport. */
    synchronized StandardGpuTransaction.Result standardGpu(HardwareSnapshot expected,
            StandardGpuTransaction.Field field,String requested,boolean dryRun){
        if(process==null||!process.isAlive()){
            close();
            return new StandardGpuTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.",null,requested,null);
        }
        Result verified=verify(commandMs);
        if(verified.status!=Status.CONNECTED)
            return new StandardGpuTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail,null,requested,null);
        return StandardGpuTransaction.run(new StandardGpuTransaction.Io(){
            HardwareSnapshot fresh;
            @Override public HardwareSnapshot discover() throws IOException{
                try{
                    Reply reply=execute(DiscoveryCommands.GPU,5000);
                    if(reply.code!=0)throw new IOException("GPU discovery rejected");
                    fresh=HardwareSnapshot.parse(reply.output);
                    return fresh;
                }catch(Failure e){
                    close();throw new IOException(e.getMessage(),e);
                }
            }
            @Override public boolean writable(String path)throws IOException{
                // Validate the target against the current candidate before interpolating.
                StandardGpuTransaction.guardedWriteCommand(fresh,field,path,requested);
                return transactionCommand("test -w '"+path+"'").code==0;
            }
            @Override public boolean write(String path,String value)throws IOException{
                String command=StandardGpuTransaction.guardedWriteCommand(fresh,field,path,value);
                Reply reply=transactionCommand(command);
                // A failed store may have partially changed a driver request.
                // Never retry through another transport or claim a clean rollback.
                if(reply.code!=0)throw new IOException("Guarded GPU write not confirmed");
                return true;
            }
        },expected,field,requested,dryRun);
    }

    /** Manual GPU frequency transaction, called on the serialized root worker. */
    public synchronized GpuLimitTransaction.Result gpuLimit(GpuLimitTransaction.Limit limit,
            long expected, long requested, boolean dryRun) {
        if (process == null || !process.isAlive()) {
            close();
            return new GpuLimitTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", -1, requested, -1);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new GpuLimitTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, -1, requested, -1);
        StringBuilder trace = new StringBuilder();
        GpuLimitTransaction.Result result = GpuLimitTransaction.run(new GpuLimitTransaction.Io() {
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String path) throws IOException {
                // Some KGSL versions expose only devfreq. A missing optional node is fine.
                Reply reply = transactionCommand(GpuLimitTransaction.MAX_CLOCK.equals(path)
                        ? "if [ -e '" + path + "' ]; then cat '" + path + "'; fi"
                        : "cat '" + path + "'");
                if (reply.code != 0) {
                    trace.append("\nRead exit=").append(reply.code).append(" ").append(shortOutput(reply.output));
                    throw new IOException("GPU read rejected.");
                }
                return reply.output.trim();
            }

            @Override public boolean writable(String path) throws IOException {
                if(directRoot() && new java.io.File(path).canWrite()){trace.append("\nDirect writable probe passed");return true;}
                Reply reply = transactionCommand("test -w '" + path + "'");
                trace.append("\nWritable probe exit=").append(reply.code);
                return reply.code == 0;
            }

            @Override public boolean write(String path, long value) throws IOException {
                trace.append("\nWrite ").append(path).append(" = ").append(value);
                if(tryDirectWrite(path,Long.toString(value),trace))return true;
                Reply reply = transactionCommand("printf '%s\\n' '" + value + "' > '" + path + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        }, limit, expected, requested, dryRun);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed).append(" Hz");
        return result.withTrace(trace.toString());
    }

    public synchronized CpuGovernorTransaction.Result gpuGovernor(String expected, String requested) {
        if (process == null || !process.isAlive()) {
            close();
            return new CpuGovernorTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", null, requested, null);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new CpuGovernorTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, null, requested, null);
        StringBuilder trace = new StringBuilder();
        CpuGovernorTransaction.Result result = GpuGovernorTransaction.run(new GpuGovernorTransaction.Io() {
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String path) throws IOException {
                if(directRoot())return readTransactionNodes(path)[0];
                Reply reply = transactionCommand("cat '" + path + "'");
                if (reply.code != 0) {
                    trace.append("\nRead exit=").append(reply.code).append(" ").append(shortOutput(reply.output));
                    throw new IOException("GPU governor read rejected.");
                }
                return reply.output.trim();
            }
            @Override public boolean writable(String path) throws IOException {
                if(directRoot() && new java.io.File(path).canWrite()){
                    trace.append("\nDirect writable probe passed");return true;
                }
                Reply reply = transactionCommand("test -w '" + path + "'");
                trace.append("\nWritable probe exit=").append(reply.code);
                return reply.code == 0;
            }
            @Override public boolean write(String path, String value) throws IOException {
                if (!GpuGovernorTransaction.TARGET.equals(path) || !CpuGovernorTransaction.validName(value))
                    throw new IOException("Invalid GPU governor request.");
                trace.append("\nWrite ").append(path).append(" = ").append(value);
                if(tryDirectWrite(path,value,trace))return true;
                Reply reply = transactionCommand("printf '%s\\n' '" + value + "' > '" + path + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        }, expected, requested);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed);
        return new CpuGovernorTransaction.Result(result.status, result.detail + trace,
                result.original, result.requested, result.observed);
    }

    /** Typed backend only; K4.1 does not expose system writes in the UI. */
    public synchronized SystemTuningTransaction.Result systemTuning(String base, SystemTuningTransaction.Setting setting,
            String expected, String requested, boolean dryRun) {
        return systemTuning(base,setting,expected,requested,dryRun,null);
    }
    public synchronized SystemTuningTransaction.Result systemTuning(String base, SystemTuningTransaction.Setting setting,
            String expected, String requested, boolean dryRun,String reviewedScheduler) {
        if (!SystemTuningTransaction.validBase(setting, base)
                || !SystemTuningTransaction.validValue(setting, expected)
                || !SystemTuningTransaction.validValue(setting, requested))
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Unsupported path or value.", null, requested, null);
        if (process == null || !process.isAlive()) {
            close();
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", null, requested, null);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, null, requested, null);
        StringBuilder trace = new StringBuilder();
        trace.append("\nSnapshot expected=").append(expected);
        SystemTuningTransaction.Result result = SystemTuningTransaction.run(new SystemTuningTransaction.Io() {
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String path) throws IOException {
                String value = readTransactionNodes(path)[0];
                trace.append("\nRead ").append(path).append(" = ").append(shortOutput(value));
                return value;
            }
            @Override public boolean writable(String path) throws IOException {
                if(directRoot() && new java.io.File(path).canWrite()){trace.append("\nDirect writable probe passed");return true;}
                Reply reply = transactionCommand("test -w '" + path + "'");
                trace.append("\nWritable probe exit=").append(reply.code);
                return reply.code == 0;
            }
            @Override public boolean write(String path, String value) throws IOException {
                if (!path.equals(base + "/" + setting.node) || !SystemTuningTransaction.validValue(setting, value))
                    throw new IOException("Invalid system request.");
                trace.append("\nWrite ").append(path).append(" = ").append(value);
                if(setting.experimentalQueue()){
                    if(!CpuGovernorTransaction.validName(reviewedScheduler)||"Unavailable".equals(reviewedScheduler))
                        throw new IOException("Missing reviewed scheduler");
                    String guard="case \" $(cat '"+base+"/scheduler' 2>/dev/null) \" in *' ["+reviewedScheduler+"] '*) ;; *) exit 1;; esac; ";
                    if(setting.idleTunable())guard+="test \"$(cat '"+base+"/iosched/strict_guarantees')\" = 0 || exit 1; ";
                    if(setting==SystemTuningTransaction.Setting.BFQ_SLICE_IDLE)
                        guard+="test ! -e '"+base+"/iosched/slice_idle_us' || exit 1; ";
                    Reply reply=transactionCommand("("+guard+"test \"$(cat '"+path+"' 2>/dev/null)\" = '"+expected+
                            "' && test -w '"+path+"' && printf '%s\\n' '"+value+"' > '"+path+"')");
                    trace.append("\nGuarded shell exit=").append(reply.code);
                    return reply.code==0;
                }
                if(setting.advancedVm()){
                    // Explicit global VM edits must not overwrite a value changed since review.
                    String guard=setting==SystemTuningTransaction.Setting.VFS_CACHE_PRESSURE
                            ? "if [ -e /proc/sys/vm/vfs_cache_pressure_denom ]; then test \"$(cat /proc/sys/vm/vfs_cache_pressure_denom 2>/dev/null)\" = 100 || exit 1; fi; "
                            : "";
                    Reply reply=transactionCommand("("+guard+"test \"$(cat '"+path+"' 2>/dev/null)\" = '"+expected+
                            "' && test -w '"+path+"' && printf '%s\\n' '"+value+"' > '"+path+"')");
                    trace.append("\nGuarded shell exit=").append(reply.code);
                    return reply.code==0;
                }
                if(tryDirectWrite(path,value,trace))return true;
                Reply reply = transactionCommand("printf '%s\\n' '" + value + "' > '" + path + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        }, base, setting, expected, requested, dryRun,reviewedScheduler);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed);
        return new SystemTuningTransaction.Result(result.status, result.detail + trace,
                result.original, result.requested, result.observed, result.companionChanged);
    }

    synchronized ZramSwap.Result changeSwap(HardwareSnapshot reviewed, ZramSwap.Target target,
            java.util.function.BooleanSupplier authorized) {
        return ZramSwap.run(new ZramSwap.Io() {
            @Override public HardwareSnapshot read() throws IOException {
                Result fresh=discoverPage(HardwareSnapshot.empty(),HardwareSnapshot.Page.ZRAM);
                if (fresh.status!=Status.CONNECTED || fresh.snapshot==null)
                    throw new IOException("ZRAM discovery failed.");
                return fresh.snapshot;
            }
            @Override public boolean command(String fixed,boolean slow) throws IOException {
                try {
                    // Swapping pages back into RAM can outlast the usual sysfs timeout.
                    Reply reply=execute(fixed,slow?120000:10000);
                    if (reply.code!=0) android.util.Log.w("HydraZramWrite",
                            "Exit "+reply.code+" "+shortOutput(reply.output));
                    return reply.code==0;
                } catch (Failure failure) {
                    close();
                    throw new IOException(failure.getMessage(),failure);
                }
            }
        },reviewed,target,authorized);
    }

    public synchronized SystemTuningTransaction.Result configureZram(String path, ZramTransaction.Setting setting,
            String expected, String requested) {
        if (!ZramTransaction.validPath(path) || !ZramTransaction.validRequest(setting, requested))
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Invalid ZRAM request.", expected, requested, null);
        if (process == null || !process.isAlive()) {
            close();
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", expected, requested, null);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, expected, requested, null);
        StringBuilder trace = new StringBuilder();
        SystemTuningTransaction.Result result = ZramTransaction.run(new ZramTransaction.Io() {
            @Override public String read(String node) throws IOException {
                Reply reply = transactionCommand("/system/bin/cat '" + node + "'");
                if (reply.code != 0) {
                    trace.append("\nRead failed: ").append(node).append(" exit=").append(reply.code);
                    throw new IOException("ZRAM read failed.");
                }
                return reply.output.trim();
            }
            @Override public boolean writable(String node) throws IOException {
                return transactionCommand("test -w '" + node + "'").code == 0;
            }
            @Override public boolean write(String node, String value) throws IOException {
                if (!node.equals(path+"/"+setting.node) || !ZramTransaction.validRequest(setting,value))
                    throw new IOException("Invalid ZRAM write.");
                trace.append("\nWrite ").append(node).append(" = ").append(value);
                Reply reply = transactionCommand("printf '%s\\n' '" + value + "' > '" + node + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        }, path, setting, expected, requested);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed);
        return new SystemTuningTransaction.Result(result.status, result.detail + trace,
                result.original, result.requested, result.observed);
    }

    static String groupGuard(String path,String identity){
        if(identity==null)return "";
        if(!CpusetTransaction.unified(path)||!identity.matches("[0-9]+:[1-9][0-9]*"))return "false && ";
        return "test \"$(stat -c '%d:%i' '"+path+"')\" = '"+identity+"' && ";
    }
    public synchronized SystemTuningTransaction.Result applyCpuset(String path, String expected, String requested,
            java.util.List<Integer> allowed) {
        return applyCpuset(path,expected,requested,allowed,false,()->true,null);
    }
    synchronized SystemTuningTransaction.Result applyCpuset(String path,String expected,String requested,
            java.util.List<Integer> allowed,boolean automatic,java.util.function.BooleanSupplier stillCurrent,String identity){
        if (!CpusetTransaction.supported(path) || !CpusetTransaction.validMask(expected)
                || !CpusetTransaction.permits(path,allowed,requested))
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Invalid cpuset request.", null, requested, null);
        if (process == null || !process.isAlive()) {
            close();
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", null, requested, null);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, null, requested, null);
        final boolean unified=CpusetTransaction.unified(path);
        StringBuilder trace = new StringBuilder();
        SystemTuningTransaction.Result result = CpusetTransaction.run(new CpusetTransaction.Io() {
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String node) throws IOException {
                if(directRoot())return readTransactionNodes(node)[0];
                Reply reply = transactionCommand("/system/bin/cat '" + node + "'");
                if (reply.code != 0) throw new IOException("Cpuset read failed: " + node);
                trace.append("\nRead ").append(node).append(" = ").append(shortOutput(reply.output));
                return reply.output.trim();
            }
            @Override public boolean writable(String node) throws IOException {
                if(directRoot() && new java.io.File(node).canWrite()){
                    trace.append("\nDirect writable probe passed");return true;
                }
                return transactionCommand("test -w '" + node + "'").code == 0;
            }
            @Override public boolean leaf(String group) throws IOException {
                if (!path.equals(group)) return false;
                if(unified)return transactionCommand(com.hydra.kernelmanager.hardware.CgroupV2.cpusetGuard(group)).code==0;
                if(directRoot()){
                    try{
                        java.io.File dir=new java.io.File(group);
                        if(dir.canRead() && dir.canExecute())
                            return DirectGovernorDiscovery.leaf(DirectGovernorDiscovery.FILES,group);
                    }catch(IOException | RuntimeException ex){
                        // A failed or ambiguous probe retains the verified shell check.
                    }
                }
                Reply reply = transactionCommand("(d='" + group + "'; [ -r \"$d\" ] && [ -x \"$d\" ] || exit 1; "
                        + "for child in \"$d/\"* \"$d/\".[!.]* \"$d/\"..?*; do "
                        + "[ ! -d \"$child\" ] || exit 1; done; exit 0)");
                return reply.code == 0;
            }
            @Override public boolean write(String node,String value) throws IOException {
                if (!node.equals(path+"/"+CpusetTransaction.node(path)) || !CpusetTransaction.permits(path,allowed,value))
                    throw new IOException("Invalid cpuset write.");
                trace.append("\nWrite ").append(node).append(" = ").append(value);
                if(!unified&&tryDirectWrite(node,value,trace))return true;
                String guard=unified?com.hydra.kernelmanager.hardware.CgroupV2.cpusetGuard(path)+" && "+groupGuard(path,identity)+"test -w '"+node+"' && ":"";
                Reply reply = transactionCommand(guard+"printf '%s\\n' '" + value + "' > '" + node + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        },path,expected,requested,allowed,automatic,stillCurrent);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed);
        return new SystemTuningTransaction.Result(result.status,result.detail+trace,
                result.original,result.requested,result.observed,result.companionChanged,result.retryableCpusetConflict);
    }

    public synchronized SystemTuningTransaction.Result applyUclamp(String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested) {
        return applyUclamp(path,setting,expected,companion,requested,null);
    }
    synchronized SystemTuningTransaction.Result applyUclamp(String path,UclampTransaction.Setting setting,
            String expected,String companion,String requested,String identity) {
        if (!UclampTransaction.supported(path) || !UclampTransaction.permits(setting,expected,companion,requested))
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Invalid clamp request.", null, requested, null);
        if (process == null || !process.isAlive()) {
            close();
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", null, requested, null);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, null, requested, null);
        final boolean unified=com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(path);
        StringBuilder trace = new StringBuilder();
        SystemTuningTransaction.Result result = UclampTransaction.run(new UclampTransaction.Io() {
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String node) throws IOException {
                if(directRoot())return readTransactionNodes(node)[0];
                Reply reply = transactionCommand("/system/bin/cat '" + node + "'");
                if (reply.code != 0) throw new IOException("Clamp read failed: " + node);
                trace.append("\nRead ").append(node).append(" = ").append(shortOutput(reply.output));
                return reply.output.trim();
            }
            @Override public boolean writable(String node) throws IOException {
                if(directRoot() && new java.io.File(node).canWrite()){
                    trace.append("\nDirect writable probe passed");return true;
                }
                return transactionCommand("test -w '" + node + "'").code == 0;
            }
            @Override public boolean leaf(String group) throws IOException {
                if (!path.equals(group)) return false;
                if(unified)return transactionCommand(com.hydra.kernelmanager.hardware.CgroupV2.clampGuard(group)).code==0;
                if(directRoot()){
                    try{
                        java.io.File dir=new java.io.File(group);
                        if(dir.canRead() && dir.canExecute())
                            return DirectGovernorDiscovery.leaf(DirectGovernorDiscovery.FILES,group);
                    }catch(IOException | RuntimeException ex){
                        // A failed or ambiguous probe retains the verified shell check.
                    }
                }
                Reply reply = transactionCommand("(d='" + group + "'; [ -r \"$d\" ] && [ -x \"$d\" ] || exit 1; "
                        + "for child in \"$d/\"* \"$d/\".[!.]* \"$d/\"..?*; do "
                        + "[ ! -d \"$child\" ] || exit 1; done; exit 0)");
                return reply.code == 0;
            }
            @Override public boolean write(String node,String value) throws IOException {
                if (!node.equals(path+"/"+setting.node) || !UclampTransaction.valid(setting,value))
                    throw new IOException("Invalid clamp write.");
                trace.append("\nWrite ").append(node).append(" = ").append(value);
                if(!unified&&tryDirectWrite(node,value,trace))return true;
                String guard=unified?com.hydra.kernelmanager.hardware.CgroupV2.clampGuard(path)+" && "+groupGuard(path,identity)+"test -w '"+node+"' && ":"";
                Reply reply = transactionCommand(guard+"printf '%s\\n' '" + value + "' > '" + node + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        },path,setting,expected,companion,requested);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed);
        return new SystemTuningTransaction.Result(result.status,result.detail+trace,
                result.original,result.requested,result.observed,result.companionChanged);
    }

    public synchronized SystemTuningTransaction.Result applyGovernorTunable(String path,GovernorTunableTransaction.Setting setting,
            String expected,String requested) {
        return applyGovernorTunable(path,setting,expected,requested,()->true);
    }
    synchronized SystemTuningTransaction.Result applyGovernorTunable(String path,GovernorTunableTransaction.Setting setting,
            String expected,String requested,java.util.function.BooleanSupplier stillCurrent) {
        if (!GovernorTunableTransaction.supported(path) || !GovernorTunableTransaction.valid(setting,expected)
                || !GovernorTunableTransaction.valid(setting,requested))
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Invalid governor tunable request.", null, requested, null);
        if (process == null || !process.isAlive()) {
            close();
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    "Connect to root first.", null, requested, null);
        }
        Result verified = verify(commandMs);
        if (verified.status != Status.CONNECTED)
            return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                    verified.detail, null, requested, null);
        StringBuilder trace = new StringBuilder();
        SystemTuningTransaction.Result result = GovernorTunableTransaction.run(new GovernorTunableTransaction.Io() {
            @Override public String[] readCpuFrequencyPhase(String policy,String... required)throws IOException{
                return readTransactionNodes(com.hydra.kernelmanager.hardware.CpuBoost.appendPaths(policy,required));
            }
            @Override public String[] readMany(String... paths) throws IOException {
                return readTransactionNodes(paths);
            }
            @Override public String read(String node) throws IOException {
                if(directRoot())return readTransactionNodes(node)[0];
                Reply reply = transactionCommand("/system/bin/cat '" + node + "'");
                if (reply.code != 0) throw new IOException("Tunable read failed: " + node);
                trace.append("\nRead ").append(node).append(" = ").append(shortOutput(reply.output));
                return reply.output.trim();
            }
            @Override public boolean writable(String node) throws IOException {
                if(directRoot() && new java.io.File(node).canWrite()){
                    trace.append("\nDirect writable probe passed");return true;
                }
                return transactionCommand("test -w '" + node + "'").code == 0;
            }
            @Override public boolean write(String node,String value) throws IOException {
                if (!node.equals(path+"/"+setting.node) || !GovernorTunableTransaction.valid(setting,value))
                    throw new IOException("Invalid tunable write.");
                trace.append("\nWrite ").append(node).append(" = ").append(value);
                if(tryDirectWrite(node,value,trace))return true;
                Reply reply = transactionCommand("printf '%s\\n' '" + value + "' > '" + node + "'");
                trace.append("\nShell exit=").append(reply.code).append(" output=").append(shortOutput(reply.output));
                return reply.code == 0;
            }
        },path,setting,expected,requested,stillCurrent);
        trace.append("\nOriginal=").append(result.original).append(" requested=").append(result.requested)
                .append(" observed=").append(result.observed);
        return new SystemTuningTransaction.Result(result.status,result.detail+trace,
                result.original,result.requested,result.observed,result.companionChanged,
                result.retryableCpusetConflict,result.retryableWaltConflict);
    }

    private static String shortOutput(String text) {
        if (text == null || text.trim().isEmpty()) return "(empty)";
        String clean = text.trim();
        return clean.length() <= 800 ? clean : clean.substring(0, 800) + "…";
    }

    /** Final batch check: read only reviewed targets and their required companion nodes. */
    synchronized Result verifyLegacyBatch(HardwareSnapshot snapshot,java.util.Map<String,String> expected,
            java.util.Map<String,HardwareSnapshot.Device> identities){
        Result fresh=discoverPage(snapshot,HardwareSnapshot.Page.CPU);
        if(fresh.status!=Status.CONNECTED || fresh.snapshot==null)return fresh;
        if(!legacyIdentitiesMatch(fresh.snapshot,identities))
            return new Result(Status.CONNECTED,"Legacy policy identity changed before final read-back.");
        Result checked=verifyBatchValues(fresh.snapshot,expected,false);
        if(checked.status!=Status.CONNECTED || checked.snapshot==null)return checked;
        Result after=discoverPage(checked.snapshot,HardwareSnapshot.Page.CPU);
        if(after.status!=Status.CONNECTED || after.snapshot==null)return after;
        if(!legacyIdentitiesMatch(after.snapshot,identities))
            return new Result(Status.CONNECTED,"Legacy policy identity changed after final read-back.");
        for(java.util.Map.Entry<String,String> entry:expected.entrySet()){
            int split=entry.getKey().lastIndexOf('/');
            if(split>0 && identities.containsKey(entry.getKey().substring(0,split))
                    && !entry.getValue().equals(RootController.batchValue(after.snapshot,entry.getKey())))
                return new Result(Status.CONNECTED,"Legacy value changed after final read-back: "+entry.getKey());
        }
        return new Result(Status.CONNECTED,checked.detail+" Legacy policy identities verified.",after.snapshot);
    }
    static boolean legacyIdentitiesMatch(HardwareSnapshot snapshot,java.util.Map<String,HardwareSnapshot.Device> identities){
        for(java.util.Map.Entry<String,HardwareSnapshot.Device> e:identities.entrySet())
            if(!com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.sameIdentity(e.getValue(),
                    com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(snapshot,e.getKey())))return false;
        return true;
    }

    synchronized Result verifyBatchValues(HardwareSnapshot snapshot,java.util.Map<String,String> expected) {
        return verifyBatchValues(snapshot,expected,false);
    }
    synchronized Result verifyBatchValues(HardwareSnapshot snapshot,java.util.Map<String,String> expected,boolean automatic) {
        return verifyBatchValues(snapshot,expected,automatic,()->true,automatic);
    }
    static final Result OBSOLETE_CHECK=new Result(Status.CONNECTED,"Obsolete profile read-back cancelled.");
    synchronized Result verifyBatchValues(HardwareSnapshot snapshot,java.util.Map<String,String> expected,boolean automatic,
                                          java.util.function.BooleanSupplier current,boolean allowMixed) {
        return verifyBatchValues(snapshot,expected,automatic,current,allowMixed,null);
    }

    synchronized Result manualCpuPreflight(HardwareSnapshot snapshot,java.util.Map<String,String> limits,
            java.util.List<RootController.BatchItem> items,boolean restore) {
        java.util.Map<String,String> observed=new java.util.LinkedHashMap<>();
        Result initial=verifyBatchValues(snapshot,limits,false,()->true,false,observed);
        if(restore || initial.status!=Status.CONNECTED || !initial.cpuLimitDrift
                || !observed.keySet().equals(limits.keySet()))return initial;
        // A single CPU page refresh must confirm the exact pair seen at preflight.
        Result fresh=discoverPage(snapshot,HardwareSnapshot.Page.CPU);
        if(fresh.status!=Status.CONNECTED || fresh.snapshot==null)return fresh;
        if(!observed.equals(RootController.reviewedCpuLimits(fresh.snapshot,items)))
            return new Result(Status.CONNECTED,initial.detail+" CPU limits moved again during refresh.");
        StringBuilder access=new StringBuilder();
        for(RootController.BatchItem item:items)if(observed.containsKey(item.key)){
            if(!item.key.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})/scaling_(min|max)_freq"))return initial;
            if(access.length()>0)access.append(" && ");
            access.append("test -w '").append(item.key).append("'");
        }
        try{
            if(access.length()==0 || transactionCommand(access.toString()).code!=0)
                return new Result(Status.CONNECTED,"CPU limit write access unavailable.");
        }catch(IOException ex){
            close();
            return new Result(Status.DISCONNECTED,"CPU access check failed.");
        }
        return fresh;
    }

    private Result verifyBatchValues(HardwareSnapshot snapshot,java.util.Map<String,String> expected,boolean automatic,
            java.util.function.BooleanSupplier current,boolean allowMixed,java.util.Map<String,String> preflight) {
        if (snapshot==null || expected==null || expected.isEmpty() || expected.size()>MAX_VERIFICATION_NODES)
            return new Result(Status.CONNECTED,"Invalid final batch verification request.");
        if (process==null || !process.isAlive()) {
            close(); return new Result(Status.DISCONNECTED,"Root disconnected during batch.");
        }
        Result verified=verify(commandMs);
        if (verified.status!=Status.CONNECTED) return verified;
        long start=System.nanoTime(), commands=commandCount;
        java.util.List<String> keys=new java.util.ArrayList<>(expected.keySet());
        StringBuilder mismatches=new StringBuilder();
        boolean cpuOnly=true;
        java.util.Map<String,String> observed=new java.util.LinkedHashMap<>();
        try {
            if(automatic&&!current.getAsBoolean())return OBSOLETE_CHECK;
            // Extras use catalog IDs, not raw kernel paths (Doze uses a command).
            if(keys.stream().anyMatch(key->com.hydra.kernelmanager.hardware.ExtraControls.forKey(key)!=null)){
                Result fresh=refreshExtras(snapshot,expected.keySet());
                if(fresh.status==Status.CONNECTED && fresh.snapshot==null)
                    fresh=discoverPage(snapshot,HardwareSnapshot.Page.EXTRAS);
                if(fresh.status!=Status.CONNECTED||fresh.snapshot==null)return new Result(fresh.status,"Final Extras discovery failed.");
                for(String key:keys)if(com.hydra.kernelmanager.hardware.ExtraControls.forKey(key)!=null){
                    String actual=RootController.batchValue(fresh.snapshot,key);
                    if(!java.util.Objects.equals(expected.get(key),actual))
                        return new Result(Status.CONNECTED,"Final Extras verification mismatch: "+key+" expected="+expected.get(key)+" observed="+actual);
                    observed.put(key,actual);
                }
                snapshot=fresh.snapshot;
            }
            int verifiedCount=keys.size();
            keys.removeIf(key->com.hydra.kernelmanager.hardware.ExtraControls.forKey(key)!=null);
            for (int i=0;i<keys.size();i+=16) {
                if(automatic&&!current.getAsBoolean())return OBSOLETE_CHECK;
                String[] paths=keys.subList(i,Math.min(i+16,keys.size())).toArray(new String[0]);
                String[] values=readTransactionNodes(paths);
                for (int j=0;j<paths.length;j++) {
                    String actual=canonicalBatchValue(paths[j],values[j]);
                    observed.put(paths[j],actual);
                    if (!java.util.Objects.equals(expected.get(paths[j]),actual)) {
                        if(mismatches.length()>0)mismatches.append('\n');
                        mismatches.append("Final batch verification mismatch: ").append(paths[j])
                                .append(" expected=").append(expected.get(paths[j])).append(" observed=").append(actual);
                        cpuOnly &= isCpuLimitDrift(paths[j],expected.get(paths[j]),actual);
                    }
                }
            }
            if(automatic&&!current.getAsBoolean())return OBSOLETE_CHECK;
            if(mismatches.length()>0){
                if(preflight!=null && cpuOnly)preflight.putAll(observed);
                if(automatic&&cpuOnly)return cpuDriftResult(mismatches.toString(),expected,observed);
                if(automatic){
                    Result conflict=finalWaltConflict(snapshot,expected,observed,mismatches.toString(),allowMixed);
                    if(conflict!=null)return conflict;
                }
                // Read-only recovery classification: require matching configured and
                // effective masks and re-discover live leaf/access/topology before retry.
                if(automatic && !cpuOnly && !finalCpusetConflictGroups(expected,observed).isEmpty()){
                    Result fresh=discoverPage(snapshot,HardwareSnapshot.Page.CPUSET);
                    if(fresh.status!=Status.CONNECTED)return fresh;
                    if(fresh.snapshot!=null && coherentFinalCpusetDrift(snapshot,fresh.snapshot,expected,observed))
                        return new Result(Status.CONNECTED,mismatches+"; coherent final cpuset drift, fresh replan required.",null,false,true);
                }
                return new Result(Status.CONNECTED,mismatches+". Scan hardware before editing.",null,cpuOnly);
            }
            // Adapter paths need fresh identity evidence as well as value read-back.
            if(expected.keySet().stream().anyMatch(com.hydra.kernelmanager.profiles.TuningProfile::legacyCpuKey)){
                Result fresh=discoverPage(snapshot,HardwareSnapshot.Page.CPU);
                if(fresh.status!=Status.CONNECTED)return fresh;
                for(String key:expected.keySet())if(com.hydra.kernelmanager.profiles.TuningProfile.legacyCpuKey(key)){
                    String path=key.substring(0,key.lastIndexOf('/'));
                    if(!com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.sameIdentity(
                            com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(snapshot,path),
                            com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(fresh.snapshot,path))
                            || !expected.get(key).equals(RootController.batchValue(fresh.snapshot,key)))
                        return new Result(Status.CONNECTED,"Final legacy CPU identity or value changed; rescan.");
                }
                snapshot=fresh.snapshot;
            }
            if(expected.keySet().stream().anyMatch(com.hydra.kernelmanager.profiles.TuningProfile::standardGpuKey)){
                Result fresh=discoverPage(snapshot,HardwareSnapshot.Page.GPU);
                if(fresh.status!=Status.CONNECTED)return fresh;
                for(String key:expected.keySet())if(com.hydra.kernelmanager.profiles.TuningProfile.standardGpuKey(key)){
                    String path=key.substring(0,key.lastIndexOf('/'));
                    if(!StandardGpuTransaction.sameProfileScope(snapshot,fresh.snapshot,path)
                            || !expected.get(key).equals(RootController.batchValue(fresh.snapshot,key)))
                        return new Result(Status.CONNECTED,"Final generic GPU identity or value changed; rescan.");
                }
                snapshot=fresh.snapshot;
            }
            // Rediscover each unified group once; verify all expected fields against
            // the same fresh group snapshot, including both configured/effective masks.
            java.util.Map<String,Boolean> unifiedGroups=new java.util.LinkedHashMap<>();
            for(String key:expected.keySet()){
                int split=key.lastIndexOf('/');
                if(split<=0)continue;
                String path=key.substring(0,split),node=key.substring(split+1);
                boolean cpuset=CpusetTransaction.unified(path)&&(CpusetTransaction.node(path).equals(node)||CpusetTransaction.effectiveNode(path).equals(node));
                if(!cpuset&&!com.hydra.kernelmanager.profiles.TuningProfile.unifiedClampKey(key))continue;
                unifiedGroups.merge(path,cpuset,(a,b)->a||b);
            }
            for(java.util.Map.Entry<String,Boolean> groupScope:unifiedGroups.entrySet()){
                String path=groupScope.getKey();
                Result fresh=refresh(snapshot,groupScope.getValue()?"CPUSET":"UCLAMP",path);
                if(fresh.status!=Status.CONNECTED)return fresh;
                HardwareSnapshot.Device group=CpusetTransaction.find(fresh.snapshot,path);
                HardwareSnapshot.Device beforeGroup=CpusetTransaction.find(snapshot,path);
                if(fresh.snapshot==null||group==null||beforeGroup==null
                        || (automatic&&!beforeGroup.value("group_identity").equals(group.value("group_identity"))))
                    return new Result(Status.CONNECTED,"Final unified group unavailable or changed; rescan.");
                for(String key:expected.keySet()){
                    if(!key.startsWith(path+"/"))continue;
                    String node=key.substring(path.length()+1);
                    boolean cpuset=CpusetTransaction.node(path).equals(node)||CpusetTransaction.effectiveNode(path).equals(node);
                    UclampTransaction.Setting setting=com.hydra.kernelmanager.profiles.TuningProfile.clamp(node);
                    if(!cpuset&&setting==null)continue;
                    boolean eligible=cpuset?!CpusetTransaction.allowed(fresh.snapshot,group).isEmpty():!UclampTransaction.choices(group,setting).isEmpty();
                    String actual=cpuset?CpusetTransaction.normalize(group.value(node)):RootController.batchValue(fresh.snapshot,key);
                    if(!eligible||!expected.get(key).equals(actual))
                        return new Result(Status.CONNECTED,"Final unified group identity or value changed; rescan.");
                }
                snapshot=fresh.snapshot;
            }
            // Schedutil rate verification also needs fresh topology and scope.
            if(expected.keySet().stream().anyMatch(com.hydra.kernelmanager.hardware.SchedutilCatalog::rateKey)){
                Result fresh=discoverPage(snapshot,HardwareSnapshot.Page.GOVERNOR);
                if(fresh.status!=Status.CONNECTED)return fresh;
                for(String key:expected.keySet())if(com.hydra.kernelmanager.hardware.SchedutilCatalog.rateKey(key)){
                    String path=key.substring(0,key.lastIndexOf('/'));
                    if(fresh.snapshot==null || !SchedutilTransaction.confirms(snapshot,fresh.snapshot,path,expected.get(key)))
                        return new Result(Status.CONNECTED,"Final schedutil scope or rate changed; rescan.");
                }
                snapshot=fresh.snapshot;
            }
            return new Result(Status.CONNECTED,"Final batch read-back: "+verifiedCount+" nodes, "
                    +TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)+" ms; "+(commandCount-commands)+" shell requests.",snapshot);
        } catch (IOException | RuntimeException e) {
            boolean connected=process!=null && process.isAlive();
            return new Result(connected?Status.CONNECTED:Status.DISCONNECTED,"Final batch verification failed: "+e.getMessage());
        }
    }

    static boolean coherentFinalWaltDrift(HardwareSnapshot snapshot,java.util.Map<String,String> expected,
            java.util.Map<String,String> observed){
        return finalWaltConflict(snapshot,expected,observed,"",false)!=null;
    }

    // Classify complete read-backs only. A mixed conflict needs both the CPU
    // settle barrier and the bounded WALT budget. It never verifies a profile.
    static Result finalWaltConflict(HardwareSnapshot snapshot,java.util.Map<String,String> expected,
            java.util.Map<String,String> observed,String detail,boolean allowMixed){
        if(snapshot==null || expected==null || observed==null || !observed.keySet().containsAll(expected.keySet()))return null;
        boolean changed=false;
        java.util.Map<String,String> limits=new java.util.LinkedHashMap<>();
        for(java.util.Map.Entry<String,String> entry:expected.entrySet()){
            String key=entry.getKey(),actual=observed.get(key);
            if(java.util.Objects.equals(entry.getValue(),actual))continue;
            int split=key.lastIndexOf('/');
            if(split<=0)return null;
            String path=key.substring(0,split);
            if(allowMixed && isCpuLimitDrift(key,entry.getValue(),actual)){
                if(!plausibleLimit(snapshot,path,entry.getValue(),actual))return null;
                limits.put(key,entry.getValue());
                continue;
            }
            GovernorTunableTransaction.Setting setting=GovernorTunableTransaction.fromNode(key.substring(split+1));
            if(!GovernorTunableTransaction.supported(path) || setting==null)return null;
            String governor=GovernorTunableTransaction.policyPath(path)+"/scaling_governor";
            if(!"walt".equals(expected.get(governor)) || !"walt".equals(observed.get(governor)))return null;
            HardwareSnapshot.Device device=CpusetTransaction.find(snapshot,path);
            if(!GovernorTunableTransaction.canRestore(snapshot,device,setting,entry.getValue())
                    || !GovernorTunableTransaction.canRestore(snapshot,device,setting,actual))return null;
            changed=true;
        }
        if(!changed)return null;
        boolean mixed=!limits.isEmpty();
        return new Result(Status.CONNECTED,detail+(mixed?"; CPU and WALT drift":"; coherent final WALT drift")
                +", fresh replan required.",null,mixed,false,true,java.util.Collections.unmodifiableMap(limits));
    }

    private static boolean plausibleLimit(HardwareSnapshot snapshot,String path,String requested,String observed){
        for(HardwareSnapshot.Device d:snapshot.cpu)if(path.equals(d.path)){
            try{
                long min=Long.parseLong(d.value("cpuinfo_min_freq")),max=Long.parseLong(d.value("cpuinfo_max_freq"));
                long target=Long.parseLong(requested),live=Long.parseLong(observed);
                return min>0 && min<=target && target<=max && min<=live && live<=max;
            }catch(NumberFormatException unavailable){return false;}
        }
        return false;
    }

    // Only paired cpuset mismatches are eligible. A mixed CPU/GPU/etc. failure
    // or a divergent configured/effective mask must not be treated as this conflict.
    static java.util.Set<String> finalCpusetConflictGroups(java.util.Map<String,String> expected,
            java.util.Map<String,String> observed){
        java.util.Set<String> groups=new java.util.LinkedHashSet<>();
        for(java.util.Map.Entry<String,String> e:expected.entrySet()){
            String key=e.getKey();
            if(java.util.Objects.equals(e.getValue(),observed.get(key)))continue;
            int split=key.lastIndexOf('/');
            if(split<=0)return java.util.Collections.emptySet();
            String path=key.substring(0,split),node=key.substring(split+1);
            if(!CpusetTransaction.supported(path) || !("cpus".equals(node)||"effective_cpus".equals(node)))
                return java.util.Collections.emptySet();
            String target=expected.get(path+"/cpus"),actual=observed.get(path+"/cpus");
            if(!CpusetTransaction.validMask(target) || !CpusetTransaction.validMask(actual)
                    || target.equals(actual) || !target.equals(expected.get(path+"/effective_cpus"))
                    || !actual.equals(observed.get(path+"/effective_cpus")))
                return java.util.Collections.emptySet();
            groups.add(path);
        }
        return groups;
    }
    static boolean coherentFinalCpusetDrift(HardwareSnapshot before,HardwareSnapshot fresh,
            java.util.Map<String,String> expected,java.util.Map<String,String> observed){
        java.util.Set<String> groups=finalCpusetConflictGroups(expected,observed);
        if(before==null || fresh==null || groups.isEmpty())return false;
        for(String path:groups){
            HardwareSnapshot.Device old=CpusetTransaction.find(before,path),now=CpusetTransaction.find(fresh,path);
            java.util.List<Integer> allowed=CpusetTransaction.allowed(fresh,now);
            String actual=observed.get(path+"/cpus"),target=expected.get(path+"/cpus");
            if(now==null || !allowed.equals(CpusetTransaction.allowed(before,old))
                    || !CpusetTransaction.permits(path,allowed,target) || !CpusetTransaction.permits(path,allowed,actual)
                    || !actual.equals(CpusetTransaction.normalize(now.value("cpus")))
                    || !actual.equals(CpusetTransaction.normalize(now.value("effective_cpus"))))return false;
        }
        return true;
    }
    static Result cpuDriftResult(String detail,java.util.Map<String,String> expected,java.util.Map<String,String> observed){
        java.util.Map<String,String> targets=new java.util.LinkedHashMap<>();
        for(String key:expected.keySet()){
            String value=expected.get(key),actual=observed.get(key);
            if(java.util.Objects.equals(value,actual))continue;
            if(!isCpuLimitDrift(key,value,actual))return new Result(Status.CONNECTED,detail);
            targets.put(key,value);
        }
        return new Result(Status.CONNECTED,detail,null,!targets.isEmpty(),false,false,java.util.Collections.unmodifiableMap(targets));
    }
    static boolean isCpuLimitDrift(String path,String expected,String actual) {
        if(path==null || !path.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})/scaling_(min|max)_freq")
                || java.util.Objects.equals(expected,actual))return false;
        return com.hydra.kernelmanager.profiles.TuningProfile.valid(path,expected)
                && com.hydra.kernelmanager.profiles.TuningProfile.valid(path,actual);
    }

    static String canonicalBatchValue(String path,String raw) {
        if (path==null || raw==null) return null;
        int split=path.lastIndexOf('/');
        if (split<=0) return null;
        String base=path.substring(0,split),node=path.substring(split+1);
        if (CpusetTransaction.supported(base) && (CpusetTransaction.node(base).equals(node) || CpusetTransaction.effectiveNode(base).equals(node))) {
            String mask=CpusetTransaction.normalize(raw);
            return mask.isEmpty()?null:mask;
        }
        if (UclampTransaction.supported(base))
            for (UclampTransaction.Setting setting:UclampTransaction.Setting.values())
                if (setting.node.equals(node)) return UclampTransaction.normalize(setting,raw);
        if (SystemTuningTransaction.supportedQueue(base) && "scheduler".equals(node))
            return SystemTuningTransaction.scheduler(raw).current;
        String value=raw.trim();
        return value.isEmpty() || "Unavailable".equals(value)?null:value;
    }

    /** One shell round trip per read phase, with strict positional framing. */
    private String[] readTransactionNodes(String... paths) throws IOException {
        if (paths==null || paths.length==0 || paths.length>16) throw new IOException("Invalid read batch.");
        for(String path:paths)if(!validTransactionPath(path))throw new IOException("Invalid transaction node.");
        if(directRoot() && !directReadDisabled){
            try{
                String[] values=new String[paths.length];
                for(int i=0;i<paths.length;i++){
                    String path=paths[i];
                    if(com.hydra.kernelmanager.hardware.CpuBoost.optionalPath(path)){
                        String node=com.hydra.kernelmanager.hardware.CpuBoost.actualPath(path);
                        try{
                            DirectGovernorDiscovery.Kind kind=DirectGovernorDiscovery.FILES.kind(node);
                            values[i]=kind==DirectGovernorDiscovery.Kind.MISSING?"Absent":
                                    kind==DirectGovernorDiscovery.Kind.REGULAR?readBoostNode(node):CpuBoost.UNKNOWN;
                        }catch(IOException | RuntimeException unavailable){values[i]="Unavailable";}
                    }else values[i]=DirectKernelIo.read(path);
                }
                directReadFailures=0;
                return values;
            }catch(SecurityException ex){
                directReadDisabled=true;
                android.util.Log.i("HydraPerf","Direct kernel reads unavailable; shell fallback: "+ex.getClass().getSimpleName());
            }catch(IOException ex){
                // A read has no side effects; retry the batch via shell, and only disable
                // direct reads after repeated failures rather than one transient ENOENT.
                if(++directReadFailures>=3)directReadDisabled=true;
                android.util.Log.i("HydraPerf","Direct kernel read fallback ("+directReadFailures+"/3): "+ex.getClass().getSimpleName());
            }
        }
        StringBuilder command=new StringBuilder("(");
        for (int i=0;i<paths.length;i++) {
            String path=paths[i];
            if(com.hydra.kernelmanager.hardware.CpuBoost.optionalPath(path)){
                String node=com.hydra.kernelmanager.hardware.CpuBoost.actualPath(path);
                command.append(boostReadCommand(node));
            }else command.append("v=$(/system/bin/cat '").append(path).append("' 2>/dev/null) || exit 1; ");
            command.append("printf '%s\\t%s\\n' '").append(i).append("' \"$v\"; ");
        }
        command.append(")");
        Reply reply=transactionCommand(command.toString());
        if (reply.code!=0) throw new IOException("Batched kernel read failed.");
        return parseReadBatch(reply.output,paths.length);
    }

    static String readBoostNode(String node)throws IOException{
        boolean table=node.endsWith("/"+CpuBoost.TABLE);
        String value=table?DirectKernelIo.readOptionalTable(node):DirectKernelIo.read(node);
        if(value.indexOf('\t')>=0)return CpuBoost.UNKNOWN;
        return value.isEmpty()?CpuBoost.EMPTY:value;
    }

    static String boostReadCommand(String node){
        if(!CpuBoost.optionalPath(node))throw new IllegalArgumentException("Invalid boost node");
        String empty=node.endsWith("/"+CpuBoost.TABLE)?CpuBoost.EMPTY:CpuBoost.UNKNOWN;
        // Keep each optional value on one field even if a vendor node is malformed.
        return "if [ ! -e '"+node+"' ]; then v=Absent; elif v=$(/system/bin/cat '"+node+"' 2>/dev/null); then "+
                "case \"$v\" in *[[:cntrl:]]*) v=Unavailable;; *[![:space:]]*) :;; *) v="+empty+";; esac; "+
                "else v=Unavailable; fi; ";
    }

    static boolean validTransactionPath(String path){
        if(com.hydra.kernelmanager.hardware.GpuAdapterCatalog.standardProfileNode(path))return true;
        return path!=null && path.length()<=256 && path.matches("/(?:sys|proc|dev)/[A-Za-z0-9_./-]+")
                && !path.contains("/../") && !path.endsWith("/..");
    }
    // Typed transactions already validate requests; this is a second, transport-level guard.
    // Only cpuset masks may contain commas, and only utilization clamps may contain decimals.
    static boolean validDirectWriteValue(String path,String value){
        if(!validTransactionPath(path) || value==null)return false;
        int split=path.lastIndexOf('/');
        String base=path.substring(0,split),node=path.substring(split+1);
        if(CpusetTransaction.supported(base) && CpusetTransaction.node(base).equals(node))
            return value.length()<=4096 && CpusetTransaction.validMask(value);
        if(UclampTransaction.supported(base)){
            for(UclampTransaction.Setting setting:UclampTransaction.Setting.values())
                if(setting.node.equals(node))return UclampTransaction.valid(setting,value);
        }
        return value.matches("[A-Za-z0-9_-]{1,64}");
    }
    private boolean tryDirectWrite(String path,String value,StringBuilder trace) throws IOException {
        if(!directRoot() || shellWritePaths.contains(path))return false;
        if(!validDirectWriteValue(path,value))
            throw new IOException("Invalid direct write");
        if(DirectKernelIo.write(path,value)){
            trace.append("\nDirect kernel write completed");
            return true;
        }
        shellWritePaths.add(path);
        trace.append("\nDirect open unavailable; shell fallback");
        return false;
    }

    static String[] parseReadBatch(String output,int count) throws IOException {
        if (output==null || count<1 || count>16) throw new IOException("Invalid read batch response.");
        String[] lines=output.split("\\n",-1), values=new String[count];
        int seen=0;
        for (String line:lines) {
            if (line.isEmpty() && seen==count) continue;
            if (seen>=count || !line.startsWith(seen+"\t"))
                throw new IOException("Malformed read batch response.");
            String value=line.substring(line.indexOf('\t')+1).trim();
            if (value.isEmpty()) throw new IOException("Empty kernel value.");
            values[seen++]=value;
        }
        if (seen!=count) throw new IOException("Incomplete read batch response.");
        return values;
    }

    synchronized String advisorRead(long eventMs) {
        if (!isAlive() || AdvisorRead.remaining(eventMs,android.os.SystemClock.elapsedRealtime())==0) return "";
        try {
            // The caller stops waiting at its deadline. Once sent, drain the reply
            // through its marker under the normal shell timeout before reusing it.
            Reply reply=transactionCommand(AdvisorRead.COMMAND);
            return reply.code==0 && android.os.SystemClock.elapsedRealtime()-eventMs<=3000 ? reply.output : "";
        } catch (IOException unavailable) { return ""; }
    }

    /** Serialized by RootController. Never publish this short-lived shell to UI/profile code. */
    String temporaryRecordingRead(long eventMs) {
        long budget=AdvisorRead.remaining(eventMs,android.os.SystemClock.elapsedRealtime());
        if(budget==0 || isAlive())return "";
        try(RootSession temporary=new RootSession(factory,budget,budget,false)){
            if(temporary.connect().status!=Status.CONNECTED)return "";
            long left=AdvisorRead.remaining(eventMs,android.os.SystemClock.elapsedRealtime());
            if(left==0)return "";
            Reply reply=temporary.execute(AdvisorRead.COMMAND,left);
            return reply.code==0 && android.os.SystemClock.elapsedRealtime()-eventMs<=3000
                    ? reply.output : "";
        }catch(Failure unavailable){return "";}
    }

    private Reply transactionCommand(String command) throws IOException {
        try {
            return execute(command, commandMs);
        } catch (Failure e) {
            close();
            throw new IOException(e.getMessage(), e);
        }
    }

    private Result fail(Failure e) {
        close(); // Never reuse a timed-out or desynchronized stream.
        return new Result(e.status, e.getMessage());
    }

    private Reply execute(String fixedCommand, long timeout) throws Failure {
        commandCount++;
        final String marker = "__HYDRA_" + UUID.randomUUID().toString().replace("-", "") + "__:";
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        try {
            writer.write(fixedCommand + "\nprintf '\\n%s%s\\n' '" + marker + "' \"$?\"\n");
            writer.flush();
            StringBuilder output = new StringBuilder();
            for (;;) {
                long remaining = deadline - System.nanoTime();
                Event event = remaining > 0 ? events.poll(remaining, TimeUnit.NANOSECONDS) : null;
                if (event == null) throw new Failure(Status.TIMEOUT, "Root command timed out. Reconnect to retry.");
                if (event.overLimit) throw new Failure(Status.ERROR, "Root response exceeded the output limit.");
                if (event.line == null) throw new Failure(Status.DENIED_OR_EXITED, "Root shell closed. Permission may have been denied or revoked.");
                String line = event.line;
                if (line.startsWith(marker)) {
                    try {
                        return new Reply(Integer.parseInt(line.substring(marker.length())), output.toString());
                    } catch (NumberFormatException e) {
                        throw new Failure(Status.ERROR, "Invalid shell response.");
                    }
                }
                if (output.length() + line.length() + 1 > MAX_CHARS)
                    throw new Failure(Status.ERROR, "Root response exceeded the output limit.");
                output.append(line).append('\n');
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(Status.DISCONNECTED, "Root operation cancelled.");
        } catch (IOException e) {
            throw new Failure(Status.DENIED_OR_EXITED, "Root shell I/O failed. Reconnect to retry.");
        }
    }

    private static void readOutput(Process process, ArrayBlockingQueue<Event> queue) {
        boolean overLimit = false;
        try (BufferedReader input = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder line = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            readLoop:
            while ((n = input.read(buf)) != -1) {
                for (int i = 0; i < n; i++) {
                    char ch = buf[i];
                    if (ch == '\n') {
                        int end = line.length();
                        if (end > 0 && line.charAt(end - 1) == '\r') line.setLength(end - 1);
                        queue.put(new Event(line.toString()));
                        line.setLength(0);
                    } else {
                        if (line.length() >= MAX_CHARS) { overLimit = true; break readLoop; }
                        line.append(ch);
                    }
                }
            }
        } catch (IOException ignored) {
            // EOF/error is surfaced to the command worker below.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try { queue.put(new Event(null, overLimit)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void drainErrors(Process process) {
        try (java.io.InputStream err = process.getErrorStream()) {
            byte[] buf = new byte[1024];
            while (err.read(buf) != -1) { /* discard stderr without polluting stdout */ }
        } catch (IOException ignored) {}
    }

    @Override public synchronized void close() {
        Process old = process;
        Thread oldReader = reader;
        Thread oldStderr = stderrReader;
        process = null;
        writer = null;
        reader = null;
        stderrReader = null;
        events = null;
        closeManualDiscovery();
        manualTransportUnavailable=false;
        directReadDisabled=false;
        directReadFailures=0;
        unavailableDiscovery.clear();
        if (oldReader != null) oldReader.interrupt();
        if (oldStderr != null) oldStderr.interrupt();
        if (old != null) {
            // Terminate before closing pipes so a blocked reader cannot hold cleanup.
            old.destroyForcibly();
            try { old.getOutputStream().close(); } catch (IOException ignored) {}
            try { old.getInputStream().close(); } catch (IOException ignored) {}
            try { old.getErrorStream().close(); } catch (IOException ignored) {}
        }
    }

    private static final class Event {
        final String line;
        final boolean overLimit;
        Event(String line) { this(line, false); }
        Event(String line, boolean overLimit) { this.line = line; this.overLimit = overLimit; }
    }

    private static final class Reply {
        final int code;
        final String output;
        Reply(int code, String output) { this.code = code; this.output = output; }
    }

    private static final class Failure extends Exception {
        final Status status;
        Failure(Status status, String message) { super(message); this.status = status; }
    }
}
