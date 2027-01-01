// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.GpuAdapterCatalog;
import com.hydra.kernelmanager.hardware.CpuFrequencyChoices;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import com.hydra.kernelmanager.root.CpuLimitTransaction;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import java.util.*;

/** Read-only trial suggestions. A candidate is not a profile, approval or kernel write.
 * Frequency comparisons convert ONYX MHz to the supported KGSL devfreq Hz.
 */
public final class SessionRecommendations {
    public enum Status { NOT_ELIGIBLE, CHECK_HARDWARE, NO_SUPPORTED_TRIAL, TRIAL_AVAILABLE }
    public enum Direction { LOWER, RAISE }
    public enum Objective {
        BATTERY("Eco"), BALANCED("Balanced"), PERFORMANCE("Performance");
        public final String label;
        Objective(String label){this.label=label;}
    }
    public enum Confidence { LIMITED, MODERATE, STRONG_EVIDENCE }
    public static final class Identity {
        public final String device,deviceWithSoc,fingerprint,kernel;
        public Identity(String device,String deviceWithSoc,String fingerprint,String kernel){
            this.device=device;this.deviceWithSoc=deviceWithSoc;this.fingerprint=fingerprint;this.kernel=kernel;
        }
        public boolean matches(Map<String,String> metadata){
            String recorded=metadata.get("Device");
            return present(recorded)&&(recorded.equals(device)||recorded.equals(deviceWithSoc))
                    &&present(fingerprint)&&fingerprint.equals(metadata.get("Meta Build fingerprint"))
                    &&present(kernel)&&kernel.equals(metadata.get("Meta Kernel"));
        }
        private static boolean present(String s){
            return s!=null&&!s.trim().isEmpty()&&!"unknown".equalsIgnoreCase(s)&&!"unavailable".equalsIgnoreCase(s);
        }
    }
    public static final class Trial {
        public final Direction direction;
        public final String key;
        public final String targetLabel;
        public final Confidence confidence;
        /** Native kernel units: CPU kHz, GPU Hz, uclamp hundredths of a percent. Never a recorded historical limit. */
        public final long expected,requested;
        public final String reason,risk;
        /** The candidate is at or above the recorded peak, not proven savings. */
        public final boolean unusedHeadroom;
        private Trial(Direction direction,long expected,long requested,String reason,String risk,boolean unusedHeadroom){
            this(direction,GpuLimitTransaction.PATH+"/max_freq","GPU",expected,requested,reason,risk,Confidence.MODERATE,unusedHeadroom);
        }
        Trial(Direction direction,String key,String label,long expected,long requested,String reason,String risk,Confidence confidence,boolean unusedHeadroom){
            this.direction=direction;this.expected=expected;this.requested=requested;
            this.key=key;this.targetLabel=label;this.confidence=confidence;
            if(!TuningProfile.valid(key,encoded(requested)))throw new IllegalArgumentException("Unsupported trial");
            this.reason=reason;this.risk=risk;this.unusedHeadroom=unusedHeadroom;
        }
        boolean clamp(){return TuningProfile.page(key)==HardwareSnapshot.Page.UCLAMP;}
        String encoded(long value){
            if(!clamp())return Long.toString(value);
            if(value==10000&&direction==Direction.RAISE)return "max";
            return String.format(Locale.US,"%.2f",value/100.0);
        }
        String display(long value){
            if(clamp())return String.format(Locale.US,"%.2f%%",value/100.0);
            return new java.text.DecimalFormat("#,##0.##",java.text.DecimalFormatSymbols.getInstance(Locale.US)).format(mhz(value))+" MHz";
        }
        public String shortReason(){
            if(clamp())return reason;
            boolean cpu=TuningProfile.page(key)==HardwareSnapshot.Page.CPU;
            if(direction==Direction.RAISE)
                return cpu?"Busy core near its cap during FPS drops; GPU had headroom.":"GPU saturation near its cap during FPS drops.";
            String summary=cpu?"Estimated shared-core workload fits a lower cap.":"Estimated GPU workload fits a lower cap.";
            return unusedHeadroom?summary+" Recorded peak already fits; savings are unverified.":summary;
        }
        public double mhz(long value){return value/(key.startsWith("/sys/devices/system/cpu/")?1000.0:1000000.0);}
    }
    public final Status status;
    public final String message;
    public final List<Trial> trials;
    /** Reasons for individual policies or components without a suggested change. */
    public final List<String> skipped;
    /** First ranked trial, retained for existing single-candidate callers. */
    public final Trial trial;
    private SessionRecommendations(Status status,String message,List<Trial> trials){
        this(status,message,trials,Collections.emptyList());
    }
    private SessionRecommendations(Status status,String message,List<Trial> trials,List<String> skipped){
        this.status=status;this.message=message;
        this.skipped=Collections.unmodifiableList(new ArrayList<>(skipped));
        List<Trial> sorted=new ArrayList<>(trials);
        // Prefer stronger measured evidence, then a smaller relative adjustment.
        // Neither CPU nor GPU gets a fixed priority.
        sorted.sort(Comparator.comparingInt((Trial t)->t.confidence==Confidence.STRONG_EVIDENCE?0:1)
                .thenComparingDouble(t->Math.abs(t.requested-t.expected)/(double)t.expected)
                .thenComparing(t->t.key));
        this.trials=Collections.unmodifiableList(sorted);
        this.trial=sorted.isEmpty()?null:sorted.get(0);
    }
    SessionRecommendations forRecord(KernelRecord record){
        if(!record.present()||trials.isEmpty())return this;
        List<Trial> kept=new ArrayList<>();
        List<String> reasons=new ArrayList<>(skipped);
        for(Trial item:trials){
            String blocker=record.blocker(item.key);
            if(blocker==null&&!record.matches(item.key,item.encoded(item.expected)))
                blocker=item.targetLabel+": Hardware now reports "+item.display(item.expected)+". Refresh and review again.";
            if(blocker==null)kept.add(item);
            else if(!reasons.contains(blocker))reasons.add(blocker);
        }
        if(kept.size()==trials.size())return this;
        return new SessionRecommendations(kept.isEmpty()?Status.NO_SUPPORTED_TRIAL:status,
                kept.isEmpty()?"Check the changed settings under Insufficient evidence before testing limits.":message,kept,reasons);
    }

    /** Hardware order for display, separate from evidence ranking. */
    public List<Trial> displayTrials(){
        List<Trial> ordered=new ArrayList<>(trials);
        ordered.sort(Comparator.comparingInt(SessionRecommendations::policyOrder).thenComparing(t->t.key));
        return Collections.unmodifiableList(ordered);
    }
    /** Group identical explanations within each hardware category, keeping
     * individual targets selectable. Distinct risks or evidence are never merged. */
    public List<List<Trial>> displayGroups(){
        Map<List<Object>,List<Trial>> groups=new LinkedHashMap<>();
        for(Trial item:displayTrials()){
            List<Object> key=Arrays.asList(TuningProfile.page(item.key),item.direction,item.confidence,item.reason,item.risk);
            groups.computeIfAbsent(key,ignored->new ArrayList<>()).add(item);
        }
        List<List<Trial>> result=new ArrayList<>();
        for(List<Trial> group:groups.values())result.add(Collections.unmodifiableList(group));
        return Collections.unmodifiableList(result);
    }
    private static int policyOrder(Trial trial){
        if(TuningProfile.page(trial.key)!=HardwareSnapshot.Page.CPU)return Integer.MAX_VALUE;
        String path=trial.key.substring(0,trial.key.lastIndexOf('/'));
        if(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(path))
            return Integer.parseInt(path.substring("/sys/devices/system/cpu/cpu".length(),path.length()-"/cpufreq".length()));
        return Integer.parseInt(path.substring(path.lastIndexOf("policy")+6));
    }
    static String cpuPolicyLabel(HardwareSnapshot.Device d){
        if(d==null)return "";
        return cpuPolicyName(d)+" (cores "+SchedulingPresentation.policyCores(d.value("related_cpus"))+")";
    }
    static String cpuPolicyName(HardwareSnapshot.Device d){
        return com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(d.path)
                ?"Legacy CPU "+d.path.substring("/sys/devices/system/cpu/cpu".length(),d.path.length()-"/cpufreq".length())
                :"CPU "+d.path.substring(d.path.lastIndexOf('/')+1).replace("policy","policy ");
    }
    private static SessionRecommendations result(Status status,String message){
        return new SessionRecommendations(status,message,Collections.emptyList());
    }
    static boolean has(SessionStatistics stats,SessionFindings.Kind kind){
        for(SessionFindings.Finding finding:stats.findings.findings)if(finding.kind==kind)return true;
        return false;
    }
    private static String pacingMessage(SessionStatistics stats){
        if(stats.lateGapStall&&!stats.severeLatePacing)
            return "A long frame interval coincided with a capture gap. Record another run before lowering CPU or GPU limits.";
        long second=(long)stats.longestFrameSampleSeconds;
        String when=Double.isFinite(stats.longestFrameSampleSeconds)&&second>=0?
                String.format(Locale.US," near %d:%02d",second/60,second%60):"";
        return String.format(Locale.US,
                "Uneven frame pacing. The 1%% low was %.1f FPS and the longest frame took %.0f ms%s. "+
                "Lower CPU or GPU limits could worsen stutters. If you just reduced a limit, compare this run with your previous settings.",
                stats.onePercentLow,stats.longestFrameMs,when);
    }

    private static boolean covered(SessionStatistics.Metric m){return m!=null&&m.coverage>=.80;}
    /** Power describes battery flow, not total device consumption. Eligibility is
     * based on gameplay evidence and thermal/hardware limits, not battery polarity. */
    public static boolean canEvaluateDischarge(SessionStatistics stats){
        return stats!=null&&!stats.sustainedPositivePower
                &&SessionStatistics.coverage(stats.dischargeSeconds,stats.session.durationSeconds)>=.80;
    }
    public static String powerCaveat(SessionStatistics stats){
        if(canEvaluateDischarge(stats))return "";
        if(stats.sustainedPositivePower)
            return "Positive battery power was recorded (possible charging). CPU/GPU tuning is still available, but battery readings cannot establish total power savings. Retest unplugged to measure battery efficiency.";
        return "Insufficient discharge data to verify battery savings. The trial is based on utilization, clocks and FPS, not measured power savings.";
    }
    public static SessionRecommendations assess(SessionStatistics stats,Identity local,HardwareSnapshot hardware){
        return assess(stats,local,hardware,Objective.BALANCED);
    }
    public static SessionRecommendations assess(SessionStatistics stats,Identity local,HardwareSnapshot hardware,Objective objective){
        if(objective==null)objective=Objective.BALANCED;
        return assess(stats,local,hardware,objective,false);
    }
    static SessionRecommendations assess(SessionStatistics stats,Identity local,HardwareSnapshot hardware,Objective objective,boolean optimize){
        return assess(stats,local,hardware,objective,optimize,false);
    }
    static SessionRecommendations assess(SessionStatistics stats,Identity local,HardwareSnapshot hardware,Objective objective,
                                         boolean optimize,boolean incremental){
        if(stats!=null){
            ThermalEvidence heat=stats.thermal;
            if(heat.peak>=4)return result(Status.NOT_ELIGIBLE,ThermalEvidence.COOL);
            if(optimize){
                if((objective!=Objective.BATTERY&&objective!=Objective.BALANCED)||!heat.eligible(stats))
                    return result(Status.NOT_ELIGIBLE,"Thermal trial needs sustained pressure and reliable gameplay readings.");
                if(heat.slowdown(stats)||has(stats,SessionFindings.Kind.FRAME_PACING)
                        ||has(stats,SessionFindings.Kind.FPS_VARIATION)||!has(stats,SessionFindings.Kind.STABLE_RELATIVE_FPS))
                    return result(Status.NOT_ELIGIBLE,"FPS or frame pacing may already be compromised.");
            }else if(objective==Objective.PERFORMANCE){
                if(heat.peak>=3)return result(Status.NOT_ELIGIBLE,ThermalEvidence.SEVERE);
                if(heat.peak==2&&(!heat.reliable(stats)||heat.slowdown(stats)))
                    return result(Status.NOT_ELIGIBLE,"Thermal coverage is limited or FPS fell under heat. Cool the device and retest.");
            }
        }
        if(stats!=null&&!optimize&&stats.session.durationSeconds>=120
                &&!has(stats,SessionFindings.Kind.INSUFFICIENT_DATA)
                &&!has(stats,SessionFindings.Kind.CPU_PRESSURE)&&!has(stats,SessionFindings.Kind.GPU_PRESSURE)
                &&!has(stats,SessionFindings.Kind.THERMAL_PRESSURE)&&!has(stats,SessionFindings.Kind.THERMAL_DEGRADATION)
                &&!has(stats,SessionFindings.Kind.FRAME_PACING)
                &&(has(stats,SessionFindings.Kind.FPS_VARIATION)||(stats.findings.slowSeconds>0&&!has(stats,SessionFindings.Kind.ISOLATED_HITCH))))
            return result(Status.NOT_ELIGIBLE,"FPS dropped without a clear CPU or GPU limit. Keep current settings and retest the same scene.");
        if(stats!=null&&has(stats,SessionFindings.Kind.ISOLATED_HITCH))incremental=true;
        SessionRecommendations gpu=assessGpu(stats,local,hardware,objective,optimize,incremental);
        if(stats==null)return gpu;
        boolean cpuPressure=has(stats,SessionFindings.Kind.CPU_PRESSURE);
        boolean gpuPressure=has(stats,SessionFindings.Kind.GPU_PRESSURE);
        if(cpuPressure&&gpuPressure)return result(Status.NOT_ELIGIBLE,"Both CPU and GPU pressure appear in the recording. Isolate the workload before changing frequency limits.");
        boolean stable=has(stats,SessionFindings.Kind.STABLE_RELATIVE_FPS)
                &&!has(stats,SessionFindings.Kind.FPS_VARIATION)&&!has(stats,SessionFindings.Kind.FRAME_PACING);
        if(!optimize&&objective==Objective.BATTERY&&(cpuPressure||gpuPressure))
            return result(Status.NOT_ELIGIBLE,objective.label+" mode detected performance pressure. Lowering limits may worsen gameplay. Try reducing in-game graphics or FPS first.");
        if(objective==Objective.PERFORMANCE&&!cpuPressure&&!gpuPressure)
            return result(Status.NOT_ELIGIBLE,"Performance objective: no measured CPU or GPU limitation justifies raising a frequency limit.");
        SessionRecommendations cpu=assessCpu(stats,local,hardware,objective,stable,!optimize&&cpuPressure,optimize,incremental);
        if(!optimize&&cpuPressure)return cpu;
        if(!optimize&&gpuPressure)return gpu;
        // Do not hide an eligible component behind another. Complete discovery
        // before exposing the full list, then let users review each trial independently.
        if(gpu.status==Status.CHECK_HARDWARE||cpu.status==Status.CHECK_HARDWARE)
            return result(Status.CHECK_HARDWARE,"Checking relevant CPU and GPU frequency policies.");
        List<Trial> all=new ArrayList<>(cpu.trials);
        all.addAll(gpu.trials);
        if(!all.isEmpty()){
            List<String> skipped=new ArrayList<>(cpu.skipped);
            if(cpu.trials.isEmpty()&&skipped.isEmpty())skipped.add("CPU: "+cpu.message);
            if(gpu.trials.isEmpty())skipped.add("GPU: "+gpu.message);
            return new SessionRecommendations(Status.TRIAL_AVAILABLE,
                    "Experimental trials. Select one or more compatible limits to review.",all,skipped);
        }
        // Explain a shared blocker once. Never infer the cause from a game restart
        // or a high average FPS, and never suppress a supported pressure trial.
        if(!optimize && !cpuPressure && !gpuPressure && objective!=Objective.PERFORMANCE
                && stats.session.durationSeconds>=120 && !has(stats,SessionFindings.Kind.INSUFFICIENT_DATA)
                && !has(stats,SessionFindings.Kind.THERMAL_PRESSURE)
                && !has(stats,SessionFindings.Kind.THERMAL_DEGRADATION)){
            if(has(stats,SessionFindings.Kind.FRAME_PACING))
                return result(Status.NOT_ELIGIBLE,pacingMessage(stats));
            if(!stable)
                return result(Status.NOT_ELIGIBLE,"FPS varied too much to recommend lower CPU or GPU limits. Record comparable gameplay at a steady FPS target.");
        }
        if(cpu.message.equals(gpu.message))return gpu;
        Status status=cpu.status==Status.NO_SUPPORTED_TRIAL||gpu.status==Status.NO_SUPPORTED_TRIAL
                ?Status.NO_SUPPORTED_TRIAL:Status.NOT_ELIGIBLE;
        return new SessionRecommendations(status,"GPU: "+gpu.message+"\nCPU: "+cpu.message,
                Collections.emptyList(),cpu.skipped);
    }
    /** Initial trial cap: 80% utilization at P95 for Eco, 65% at P99
     * for Balanced. Demand is already adjusted for shared-policy tail risk.
     * Round up, honor opposite bounds and never exceed the initial reduction budget. */
    static long demandTarget(List<Long> steps,long current,double required,Objective objective){
        if(current<=0||!Double.isFinite(required)||required<0||objective==Objective.PERFORMANCE)return -1;
        double floor=Math.max(required,minimumTrialCap(current,objective));
        long best=Long.MAX_VALUE;
        for(long step:steps)if(step>0&&step<current&&step>=floor)best=Math.min(best,step);
        return best==Long.MAX_VALUE?-1:best;
    }
    private static double minimumTrialCap(long current,Objective objective){
        return current*(objective==Objective.BATTERY?.50:.70);
    }
    // Follow-ups test one supported step, never beyond the normal demand target.
    private static long lowerTarget(List<Long> steps,long current,long adjacent,double required,Objective goal,
                                    boolean optimize,boolean incremental){
        if(optimize)return thermalTarget(current,adjacent,required);
        long target=demandTarget(steps,current,required,goal);
        return incremental&&target>0&&adjacent>=target?adjacent:target;
    }
    static long thermalTarget(long current,long adjacent,double required){
        return current>0&&adjacent<current&&adjacent>=current*.90&&adjacent>=required?adjacent:-1;
    }
    private static boolean acceptableStatus(SessionStatistics stats,boolean raise,Objective goal,boolean optimize){
        SessionStatistics.Metric m=stats.metrics.get("Thermal Status");
        int max=optimize?3:raise&&goal!=Objective.PERFORMANCE?1:2;
        return covered(m)&&m.min>=0&&m.max<=max;
    }
    private static double cpuRequired(WorkloadDemand demand,Objective objective,int cores){
        return demand==null?Double.NaN:demand.requiredCpuCap(
                WorkloadDemand.corePercentile(percentile(objective),cores),utilization(objective),
                objective==Objective.BATTERY?.03:.01);
    }
    private static double percentile(Objective objective){return objective==Objective.BATTERY?.95:.99;}
    private static double utilization(Objective objective){return objective==Objective.BATTERY?.80:.65;}
    /** Discover only categories that could produce a trial for the selected objective. */
    public static EnumSet<HardwareSnapshot.Page> pages(SessionStatistics stats,Identity local,Objective objective){
        return pages(stats,local,objective,false);
    }
    static EnumSet<HardwareSnapshot.Page> pages(SessionStatistics stats,Identity local,Objective objective,boolean optimize){
        EnumSet<HardwareSnapshot.Page> pages=EnumSet.noneOf(HardwareSnapshot.Page.class);
        if(assess(stats,local,null,objective,optimize).status!=Status.CHECK_HARDWARE)return pages;
        boolean cpuPressure=has(stats,SessionFindings.Kind.CPU_PRESSURE);
        boolean stable=has(stats,SessionFindings.Kind.STABLE_RELATIVE_FPS)
                &&!has(stats,SessionFindings.Kind.FPS_VARIATION)&&!has(stats,SessionFindings.Kind.FRAME_PACING);
        if(assessCpu(stats,local,null,objective,stable,!optimize&&cpuPressure,optimize,false).status==Status.CHECK_HARDWARE)pages.add(HardwareSnapshot.Page.CPU);
        if((optimize||!cpuPressure)&&assessGpu(stats,local,null,objective,optimize,false).status==Status.CHECK_HARDWARE)pages.add(HardwareSnapshot.Page.GPU);
        return pages;
    }
    private static SessionRecommendations assessCpu(SessionStatistics stats,Identity local,HardwareSnapshot hardware,
            Objective objective,boolean stable,boolean raise,boolean optimize,boolean incremental){
        if(has(stats,SessionFindings.Kind.INSUFFICIENT_DATA)||stats.session.durationSeconds<120
                ||(!optimize&&has(stats,SessionFindings.Kind.THERMAL_PRESSURE))||has(stats,SessionFindings.Kind.THERMAL_DEGRADATION)
                ||has(stats,optimize?SessionFindings.Kind.CPU_PRESSURE:SessionFindings.Kind.GPU_PRESSURE)||(!raise&&!stable)
                ||(raise&&objective==Objective.BATTERY)||(!raise&&objective==Objective.PERFORMANCE))
            return result(Status.NOT_ELIGIBLE,"No supported CPU trial for this objective and recording.");
        if(local==null||!local.matches(stats.session.metadata))
            return result(Status.NOT_ELIGIBLE,"CPU trials require matching local device, build and kernel metadata.");
        if(!acceptableStatus(stats,raise,objective,optimize))
            return result(Status.NOT_ELIGIBLE,"CPU trial needs reliable low thermal status.");
        if(!raise&&stats.findings.stableSeconds<stats.session.durationSeconds*.70)
            return result(Status.NOT_ELIGIBLE,"Not enough stable gameplay for a CPU efficiency trial.");
        boolean possible=false;
        for(Map.Entry<Integer,SessionFindings.CoreEvidence> entry:stats.findings.cores.entrySet()){
            SessionFindings.CoreEvidence e=entry.getValue();
            WorkloadDemand demand=stats.findings.cpuDemand.get(entry.getKey());
            if(covered(stats.cpuFrequency.get(entry.getKey()))&&(raise?e.slowBusyCoverage>=.60:demand!=null&&demand.coverage(stats.session.durationSeconds)>=.90)){
                possible=true;break;
            }
        }
        if(!possible)return result(Status.NOT_ELIGIBLE,"CPU policy trials require aligned per-core usage and frequency data.");
        if(hardware==null||!hardware.loaded(HardwareSnapshot.Page.CPU))
            return result(Status.CHECK_HARDWARE,"A possible CPU trial was found. Check local CPU policies and supported frequencies.");
        Map<Integer,String> owners=new HashMap<>();
        Map<HardwareSnapshot.Device,List<Integer>> policies=new LinkedHashMap<>();
        for(HardwareSnapshot.Device d:hardware.cpu){
            if(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(d.path)){
                if(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(hardware,d.path)==null)
                    return result(Status.NO_SUPPORTED_TRIAL,"Legacy CPU policy identity is ambiguous or incomplete.");
            }else if(!d.path.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})"))continue;
            List<Integer> cores=SchedulingPresentation.policyCpuList(d.value("related_cpus"));
            if(cores.isEmpty())return result(Status.NO_SUPPORTED_TRIAL,"CPU policy topology is incomplete.");
            for(int core:cores)if(owners.put(core,d.path)!=null)
                return result(Status.NO_SUPPORTED_TRIAL,"Overlapping CPU policies prevent a reliable core mapping.");
            policies.put(d,cores);
        }
        List<Trial> candidates=new ArrayList<>();
        List<String> rejected=new ArrayList<>();
        for(Map.Entry<HardwareSnapshot.Device,List<Integer>> entry:policies.entrySet()){
            HardwareSnapshot.Device d=entry.getKey();
            List<Integer> cores=entry.getValue();
            CpuFrequencyChoices caps=com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(d.path)
                    ?CpuFrequencyChoices.legacy(d,CpuLimitTransaction.Limit.MAX):CpuFrequencyChoices.from(d,CpuLimitTransaction.Limit.MAX);
            String policyName=cpuPolicyLabel(d);
            int index=caps.values.indexOf(caps.current),nextIndex=index+(raise?1:-1);
            if(index<0){
                rejected.add(policyName+": current limits or supported frequency table unavailable");continue;
            }
            if(nextIndex<0||nextIndex>=caps.values.size()){
                rejected.add(policyName+": no supported "+(raise?"higher":"lower")+" frequency within current min/max bounds");continue;
            }
            long current=caps.current,next=caps.values.get(nextIndex);
            if("no".equals(d.value("scaling_max_freq_writable"))){
                rejected.add(policyName+": limit is read-only");continue;
            }
            boolean eligible=true,matchedPeak=false,busyCore=false;
            // Every core uses the same aligned FPS intervals. Count the common
            // gap once, then bound the union of core-specific gaps conservatively.
            double missingJoint=1-stats.findings.alignedCoverage,peakKhz=0,requiredKhz=0;
            String rejection="";
            for(int core:cores){
                SessionStatistics.Metric frequency=stats.cpuFrequency.get(core);
                SessionFindings.CoreEvidence evidence=stats.findings.cores.get(core);
                if(!covered(frequency)||evidence==null||!Double.isFinite(frequency.max)||frequency.max<=0){
                    eligible=false;rejection="missing core "+core+" clock or usage evidence";break;
                }
                if(frequency.max*1000>current*1.02){
                    eligible=false;rejection=String.format(Locale.US,"core %d recorded peak %.0f MHz exceeds current cap %.0f MHz",core,frequency.max,current/1000.0);break;
                }
                peakKhz=Math.max(peakKhz,frequency.max*1000);
                if(frequency.max*1000>=current*.95)matchedPeak=true;
                if(raise){
                    if(evidence.slowBusyCoverage>=.60&&evidence.slowBusyMeanMhz*1000>=current*.95
                            &&frequency.max*1000>=current*.95)busyCore=true;
                }else{
                    WorkloadDemand demand=stats.findings.cpuDemand.get(core);
                    double coverage=demand==null?0:demand.coverage(stats.session.durationSeconds);
                    double required=cpuRequired(demand,objective,cores.size());
                    if(optimize&&stats.thermal.earlyDuration>0){
                        WorkloadDemand early=stats.thermal.earlyCpu.get(core);
                        if(early==null||early.coverage(stats.thermal.earlyDuration)<.90){
                            eligible=false;rejection="incomplete pre-pressure workload for core "+core;break;
                        }
                        required=Math.max(required,cpuRequired(early,objective,cores.size()));
                    }
                    missingJoint+=Math.max(0,stats.findings.alignedCoverage-coverage);
                    if(coverage<.90||!Double.isFinite(required)){
                        eligible=false;rejection=String.format(Locale.US,"core %d has paired workload data for %.0f%% of recording (90%% required)",core,coverage*100);break;
                    }
                    requiredKhz=Math.max(requiredKhz,required*1000);
                }
            }
            if(!eligible){rejected.add(policyName+": "+rejection);continue;}
            if(raise&&(!matchedPeak||!busyCore)){
                rejected.add(policyName+": no sustained busy core near the current cap. Check scaling and device restrictions before raising it.");continue;
            }
            if(!raise&&missingJoint>.20+1e-9){rejected.add(policyName+": insufficient simultaneous clock and usage coverage across the shared cores");continue;}
            if(!raise)next=lowerTarget(caps.values,current,next,requiredKhz,objective,optimize,incremental);
            if(next<=0||(raise&&Math.abs(next-current)/(double)current>.15)
                    ||!TuningProfile.valid(d.path+"/scaling_max_freq",Long.toString(next))){
                rejected.add(policyName+(raise
                        ? ": no supported higher target within the 15% trial step limit (current cap "
                        : ": no supported lower target with sufficient estimated capacity (current cap ")
                        +String.format(Locale.US,"%.0f",current/1000.0)+" MHz)");continue;
            }
            String label=policyName;
            boolean unusedCap=!raise&&peakKhz<=next;
            // The utilization model is uncalibrated until a controlled retest.
            Confidence confidence=Confidence.MODERATE;
            candidates.add(new Trial(raise?Direction.RAISE:Direction.LOWER,d.path+"/scaling_max_freq",label,current,next,
                    raise?"The same recorded core repeatedly reached high utilization near the current cap during slower gameplay with GPU headroom."
                         :"Paired usage and clock readings suggest this shared CPU policy can sustain the workload at a lower cap. Every related core is checked. Brief spikes may exceed the proposed cap. Sustained busy clocks are protected."+(unusedCap?" The recorded peak was already at or below the proposed limit; this is an unused-headroom trial, not evidence of immediate power savings.":""),
                    raise?"May improve FPS but may increase power and heat. Stop if thermal pressure rises."
                         :"May save power, but a lower shared CPU cap can hurt demanding scenes. Retest and restore the original limit if FPS or frame pacing worsens.",confidence,unusedCap));
        }
        if(candidates.isEmpty())return new SessionRecommendations(Status.NO_SUPPORTED_TRIAL,
                rejected.isEmpty()?"No CPU frequency policy found.":"No compatible CPU trial on the recorded evidence.",
                Collections.emptyList(),rejected);
        if(raise&&candidates.size()!=1)return result(Status.NO_SUPPORTED_TRIAL,"More than one CPU policy may contribute to the slowdown. Isolate the cause before raising a limit.");
        return new SessionRecommendations(Status.TRIAL_AVAILABLE,
                "Experimental CPU policy trials. Recorded kernel limits are not known.",candidates,rejected);
    }
    private static SessionRecommendations assessGpu(SessionStatistics stats,Identity local,HardwareSnapshot hardware,Objective objective,boolean optimize,boolean incremental){
        if(stats==null)return result(Status.NOT_ELIGIBLE,"Open a recorded session first.");
        if(has(stats,SessionFindings.Kind.INSUFFICIENT_DATA)||stats.session.durationSeconds<120)
            return result(Status.NOT_ELIGIBLE,"Record at least two minutes of comparable gameplay before trying kernel changes.");
        if((!optimize&&has(stats,SessionFindings.Kind.THERMAL_PRESSURE))||has(stats,SessionFindings.Kind.THERMAL_DEGRADATION))
            return result(Status.NOT_ELIGIBLE,"Thermal pressure detected. Improve cooling or reduce the game's graphics settings before tuning. Keep thermal protection enabled.");
        if(optimize&&has(stats,SessionFindings.Kind.GPU_PRESSURE))
            return result(Status.NOT_ELIGIBLE,"GPU pressure leaves insufficient headroom.");
        if(!optimize&&has(stats,SessionFindings.Kind.CPU_PRESSURE))
            return result(Status.NOT_ELIGIBLE,"Possible CPU pressure. A busy core alone does not identify the responsible game thread or a safe CPU policy change. No frequency change suggested yet.");
        boolean lower=objective!=Objective.PERFORMANCE&&has(stats,SessionFindings.Kind.STABLE_RELATIVE_FPS)
                &&stats.findings.stableSeconds>=stats.session.durationSeconds*.70
                &&!has(stats,SessionFindings.Kind.GPU_PRESSURE)
                &&!has(stats,SessionFindings.Kind.FPS_VARIATION)&&!has(stats,SessionFindings.Kind.FRAME_PACING);
        boolean raise=has(stats,SessionFindings.Kind.GPU_PRESSURE)&&!lower;
        if(!lower&&!raise)return result(Status.NOT_ELIGIBLE,"No sufficiently supported frequency trial. Keep your current settings and collect another representative recording if needed.");
        if(local==null||!local.matches(stats.session.metadata))
            return result(Status.NOT_ELIGIBLE,"Recording device, build fingerprint or kernel does not match this device, or metadata is missing. General findings remain available; record a fresh local session for tuning.");
        SessionStatistics.Metric frequency=stats.metrics.get("GPU Frequency (MHz)");
        if(!covered(frequency)||!Double.isFinite(frequency.max)||frequency.max<=0)
            return result(Status.NOT_ELIGIBLE,"GPU clock readings are missing or incomplete. Record with GPU utilization and GPU frequency enabled, using Root if needed.");
        if(!acceptableStatus(stats,raise,objective,optimize))
            return result(Status.NOT_ELIGIBLE,"Reliable low thermal-status readings are needed for a frequency trial. No change suggested.");
        SessionFindings evidence=stats.findings;
        WorkloadDemand demand=lower&&!optimize?evidence.gpuDemand.gpuCapDemand(stats,objective==Objective.BATTERY):evidence.gpuDemand;
        double requiredGpu=lower?demand.required(percentile(objective),utilization(objective)):Double.NaN;
        if(optimize&&stats.thermal.earlyDuration>0){
            WorkloadDemand early=stats.thermal.earlyGpu;
            if(early.coverage(stats.thermal.earlyDuration)<.90)
                return result(Status.NOT_ELIGIBLE,"Incomplete GPU workload before thermal pressure.");
            requiredGpu=Math.max(requiredGpu,early.required(percentile(objective),utilization(objective)));
        }
        if(lower&&(evidence.gpuDemand.coverage(stats.session.durationSeconds)<.90||!Double.isFinite(requiredGpu)))
            return result(Status.NOT_ELIGIBLE,"GPU needs paired clock and usage readings for at least 90% of the recording.");
        if(raise&&(evidence.slowBusyGpuFrequencyCoverage<.60||!Double.isFinite(evidence.slowBusyGpuMeanMhz)))
            return result(Status.NOT_ELIGIBLE,"GPU clocks were not consistently measured during saturated, slower gameplay.");
        if(hardware==null||!hardware.loaded(HardwareSnapshot.Page.GPU))
            return result(Status.CHECK_HARDWARE,"A possible "+(lower?"efficiency":"performance")+" trial was found. Check the current local GPU frequency table.");
        HardwareSnapshot.Device devfreq=null,kgsl=null;
        for(HardwareSnapshot.Device d:hardware.gpu){
            if(GpuLimitTransaction.PATH.equals(d.path))devfreq=d;
            if("/sys/class/kgsl/kgsl-3d0".equals(d.path))kgsl=d;
        }
        // A working KGSL node alone does not identify which GPU supplied the recording.
        GpuAdapterCatalog.Candidate candidate=GpuAdapterCatalog.inspect(hardware).preferred;
        if(candidate==null||candidate.unit!=GpuAdapterCatalog.Unit.HZ)
            return result(Status.NO_SUPPORTED_TRIAL,"GPU identity, frequency units or discovery are incomplete or ambiguous.");
        GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(devfreq);
        String gpuKey=GpuLimitTransaction.PATH+"/max_freq",gpuLabel="GPU";
        long current,vendorCeiling;
        List<Long> steps;
        if(caps.canEdit(GpuLimitTransaction.Limit.MAX)&&GpuLimitTransaction.PATH.equals(candidate.path)){
            current=caps.max;
            vendorCeiling=GpuLimitTransaction.warningCeiling(caps,GpuLimitTransaction.reportedCeiling(kgsl,caps));
            steps=caps.choices(GpuLimitTransaction.Limit.MAX);
        }else{
            if(candidate.adapter!=GpuAdapterCatalog.Adapter.STANDARD_DEVFREQ
                    || devfreq!=null || kgsl!=null || !TuningProfile.standardGpuKey(candidate.path+"/max_freq"))
                return result(Status.NO_SUPPORTED_TRIAL,"No unambiguous GPU endpoint with supported units and writable limits.");
            gpuKey=candidate.path+"/max_freq";gpuLabel="GPU / "+candidate.driver;
            current=candidate.max;vendorCeiling=0;
            steps=new ArrayList<>();
            for(String value:com.hydra.kernelmanager.root.StandardGpuTransaction.choices(hardware,
                    com.hydra.kernelmanager.root.StandardGpuTransaction.Field.MAX))steps.add(Long.parseLong(value));
            if(!steps.contains(current))return result(Status.NO_SUPPORTED_TRIAL,"Generic GPU maximum is not eligible for manual trials.");
        }
        double peakHz=frequency.max*1000000.0;
        // A light workload need not reach the configured ceiling. Only a raise
        // requires evidence of saturation near that ceiling; a peak above today's
        // cap still contradicts the current configuration in either direction.
        if(peakHz>current*1.02)
            return result(Status.NO_SUPPORTED_TRIAL,"Recorded peak GPU clock exceeds the current maximum. Re-record with your current settings before tuning.");
        if(raise&&peakHz<current*.95)
            return result(Status.NO_SUPPORTED_TRIAL,"GPU did not approach the current maximum during recording. Raising the limit is not supported.");
        if(vendorCeiling>0&&vendorCeiling<current)
            return result(Status.NO_SUPPORTED_TRIAL,"A separate reported GPU ceiling is below the configured maximum. Resolve the constraint before testing.");
        int index=steps.indexOf(current),nextIndex=index+(lower?-1:1);
        if(index<0||nextIndex<0||nextIndex>=steps.size())
            return result(Status.NO_SUPPORTED_TRIAL,"No adjacent supported GPU frequency step is available in the suggested direction.");
        long next=steps.get(nextIndex);
        boolean relaxed=demand!=evidence.gpuDemand&&evidence.gpuDemand.busyClockMhz()>0;
        double busyHz=evidence.gpuDemand.busyClockMhz()*1e6;
        boolean fpsOnly=relaxed&&stats.frameCount==0;
        if(relaxed){
            // Keep the trial within one supported step and 15% of the busy clock.
            long below=0;
            for(long step:steps)if(step<busyHz)below=Math.max(below,step);
            requiredGpu=Math.max(requiredGpu,Math.max(below,busyHz*(fpsOnly?.90:.85))/1e6);
        }
        if(lower)next=lowerTarget(steps,current,next,requiredGpu*1e6,objective,optimize,incremental);
        if(next<=0||(raise&&Math.abs(next-current)/(double)current>.15)||(vendorCeiling>0&&next>vendorCeiling)
                ||!TuningProfile.valid(gpuKey,Long.toString(next)))
            return result(Status.NO_SUPPORTED_TRIAL,"No supported GPU target meets the clock reserve or safe trial bounds.");
        if(raise&&evidence.slowBusyGpuMeanMhz*1000000.0<current*.95)
            return result(Status.NO_SUPPORTED_TRIAL,"The GPU was not consistently close to the current cap during slower gameplay. Raising it is not supported by the evidence.");
        boolean limited=fpsOnly&&next<busyHz;
        Trial trial=new Trial(lower?Direction.LOWER:Direction.RAISE,gpuKey,gpuLabel,current,next,
                lower?(peakHz<=next?String.format(Locale.US,
                        "The recorded peak was %.1f MHz. The first trial keeps at least %.1f MHz, rounded up for GPU demand and supported steps. Limiting future boosts may leave power use unchanged.",
                        frequency.max,minimumTrialCap(current,objective)/1e6)
                        :limited?"FPS stayed steady around rare GPU peaks. Individual frames were unavailable, so short stutters may have gone undetected. Retest the same scene with frame capture."
                        :relaxed&&next<busyHz?"Brief GPU peaks had steady FPS and frame times. Test one step below the busy clock and check for stutters."
                        :"Paired GPU utilization and clocks suggest the recorded workload fits a lower maximum. Retest the same scene.")
                     :"GPU saturation during slower gameplay, with recorded clocks near the current maximum. Test one higher supported maximum.",
                lower?"Restore the original limit if FPS or frame pacing worsens."
                     :"May increase FPS but can increase heat and battery drain. Stop if thermal pressure rises; never bypass thermal protections.",limited?Confidence.LIMITED:Confidence.MODERATE,lower&&peakHz<=next);
        return new SessionRecommendations(Status.TRIAL_AVAILABLE,
                "Experimental frequency trial. Hardware values are from this check; recorded configuration is not known. Metadata matching is not proof that the recording came from this physical device.",Collections.singletonList(trial));
    }
}
