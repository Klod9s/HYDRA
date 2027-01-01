// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.*;
import com.hydra.kernelmanager.hardware.HardwareSnapshot.Device;
import com.hydra.kernelmanager.hardware.HardwareSnapshot.Page;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.*;
import java.util.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.*;
import static com.hydra.kernelmanager.advisor.SessionFindings.Kind.*;

/** Single-variable trials. Thresholds are experimental screening criteria, not optimal values. */
final class KernelTrials {
    static final class Option {
        final String key, before, after, label, reason;
        Option(String key,String before,String after,String label,String reason){
            this.key=key;this.before=before;this.after=after;this.label=label;this.reason=reason;
        }
        String transition(){
            String unit=key.endsWith("_us")?" µs":key.endsWith("hispeed_load")?"%":key.endsWith("read_ahead_kb")?" KiB":"";
            if(key.endsWith("_freq")){
                double scale=TuningProfile.page(key)==Page.GPU?1e6:1000;
                return String.format(Locale.US,"%.1f → %.1f MHz",number(before)/scale,number(after)/scale);
            }
            return before+" → "+after+unit;
        }
        TuningProfile validate(HardwareSnapshot hw,String name,String device){
            if(!hw.loaded(TuningProfile.page(key))||!before.equals(RootController.batchValue(hw,key)))
                throw new IllegalArgumentException("Setting changed. Review again.");
            TuningProfile profile=TuningProfile.create(name,device,Collections.singletonMap(key,after));
            ProfilePlanner.Review review=ProfilePlanner.review(hw,profile);
            if(!review.blocked.isEmpty()||review.changes.size()!=1)
                throw new IllegalArgumentException("Target is no longer supported.");
            return profile;
        }
    }
    final List<Option> options=new ArrayList<>();
    final Map<String,String> unavailable=new LinkedHashMap<>();
    final List<String> notes=new ArrayList<>();

    static EnumSet<Page> pages(SessionStatistics s,Identity id,KernelRecord r,Objective goal){
        EnumSet<Page> pages=EnumSet.noneOf(Page.class);
        if(!r.comparable()||id==null||!id.matches(s.session.metadata)||s.session.durationSeconds<120
                ||has(s,INSUFFICIENT_DATA)||has(s,THERMAL_PRESSURE)||has(s,THERMAL_DEGRADATION))return pages;
        SessionStatistics.Metric thermal=s.metrics.get("Thermal Status");
        if(thermal==null||thermal.coverage<.8||thermal.min<0||thermal.max>1)return pages;
        EnumSet<Page> eligible=SessionRecommendations.pages(s,id,goal);
        if(eligible.contains(Page.CPU)&&(has(s,CPU_PRESSURE)||has(s,CPU_HEADROOM)))pages.add(Page.GOVERNOR);
        if(goal==Objective.BATTERY&&pages.contains(Page.GOVERNOR))pages.add(Page.CPUSET);
        if(eligible.contains(Page.GPU))pages.add(Page.GPU);
        // A capture gap alone cannot justify a memory or storage tuning trial.
        boolean uneven=has(s,FRAME_PACING)&&(!s.lateGapStall||s.severeLatePacing||s.persistentPacing);
        if(goal!=Objective.BATTERY&&(uneven||has(s,FPS_VARIATION))){
            if(r.pressure("memory")>=1)pages.add(Page.MEMORY);
            if(r.pressure("io")>=1)pages.add(Page.STORAGE);
        }
        return pages;
    }

    static KernelTrials assess(SessionStatistics s,Identity id,KernelRecord r,Objective goal,HardwareSnapshot hw){
        KernelTrials result=new KernelTrials();
        EnumSet<Page> pages=pages(s,id,r,goal);
        if(hw==null)return result;
        if(pages.contains(Page.GOVERNOR)&&hw.loaded(Page.GOVERNOR))result.cpu(s,r,hw,goal);
        if(pages.contains(Page.CPUSET)&&hw.loaded(Page.CPU))result.mask(s,r,hw);
        if(pages.contains(Page.GPU)&&hw.loaded(Page.GPU))result.gpu(s,r,hw,goal);
        if(pages.contains(Page.MEMORY)&&hw.loaded(Page.MEMORY))result.memory(r,hw,goal);
        if(pages.contains(Page.STORAGE)&&hw.loaded(Page.STORAGE))result.storage(r,hw);
        return result;
    }

    private void offer(KernelRecord r,HardwareSnapshot hw,String key,String target,String label,String reason){
        if(target==null||!TuningProfile.valid(key,target))return;
        String before=RootController.batchValue(hw,key);
        if(before==null||before.equals(target))return;
        String recorded=r.start.get(key);
        if(!r.allows(key))return;
        if(key.endsWith("/scheduler"))recorded=SystemTuningTransaction.scheduler(recorded).current;
        if(!before.equals(recorded)){
            unavailable.put(key,label+": Live value no longer matches the recorded setting.");
            return;
        }
        Option option=new Option(key,before,target,label,reason);
        try{option.validate(hw,"Advisor","local");options.add(option);}
        catch(IllegalArgumentException unsupported){unavailable.put(key,label+": Read-only or incompatible with the current hardware.");}
    }

    // A governor cannot resolve a locked range or a contradictory clock trace.
    static Set<Integer> overlappingCores(HardwareSnapshot hw){
        Set<Integer> seen=new HashSet<>(),overlap=new HashSet<>();
        for(Device cpu:hw.cpu)for(int core:SchedulingPresentation.policyCpuList(cpu.value("related_cpus")))
            if(!seen.add(core))overlap.add(core);
        return overlap;
    }

    static boolean usablePolicy(SessionStatistics stats,Device cpu,List<Integer> cores,Set<Integer> overlap){
        long min=number(cpu.value("scaling_min_freq")),max=number(cpu.value("scaling_max_freq"));
        if(min<=0||max<=min||cores.isEmpty())return false;
        for(int core:cores){
            SessionStatistics.Metric clock=stats.cpuFrequency.get(core);
            if(overlap.contains(core)||clock==null||!(clock.coverage>=.80&&clock.max>0&&clock.max*1000<=max*1.02))
                return false;
        }
        return true;
    }

    static boolean usableGpu(SessionStatistics stats,GpuAdapterCatalog.Candidate gpu,boolean pressure){
        SessionStatistics.Metric clock=stats.metrics.get("GPU Frequency (MHz)");
        return gpu.min>0&&gpu.max>gpu.min&&clock!=null&&clock.max>0&&clock.max*1e6<=gpu.max*1.02
                &&(pressure||has(stats,GPU_HEADROOM));
    }

    private void cpu(SessionStatistics s,KernelRecord r,HardwareSnapshot hw,Objective goal){
        boolean pressure=has(s,CPU_PRESSURE);
        if(pressure&&"0".equals(r.start.get("/sys/devices/system/cpu/cpufreq/boost")))
            notes.add("Global CPU boost was disabled at both boundaries. Compare against the device default before raising clocks. Boost may increase heat.");
        Set<Integer> overlap=overlappingCores(hw);
        for(Device cpu:hw.cpu){
            String path=cpu.path,gov=cpu.value("scaling_governor");
            if(!r.matches(path+"/scaling_governor",gov)||!r.matches(path+"/related_cpus",cpu.value("related_cpus")))continue;
            List<Integer> cores=SchedulingPresentation.policyCpuList(cpu.value("related_cpus"));
            if(!usablePolicy(s,cpu,cores,overlap)
                    ||!r.matches(path+"/scaling_min_freq",cpu.value("scaling_min_freq"))
                    ||!r.matches(path+"/scaling_max_freq",cpu.value("scaling_max_freq")))continue;
            boolean busy=false,light=true,belowCap=true;
            long cap=number(cpu.value("scaling_max_freq"));
            for(int core:cores){
                SessionFindings.CoreEvidence e=s.findings.cores.get(core);
                if(e!=null&&e.slowBusyCoverage>=.60){
                    busy=true;
                    belowCap&=belowLimitDuringDrops(e.slowBusyMeanMhz,cap);
                }
                if(e==null||!(e.stableLowCoverage>=.90))light=false;
            }
            if(pressure ? !busy : !light)continue;
            String policy=SessionRecommendations.cpuPolicyName(cpu);
            if((pressure?"powersave":"performance").equals(gov)&&r.matches("@"+path+"/governor_writable","yes")){
                List<String> choices=CpuGovernorTransaction.available(cpu.value("scaling_available_governors"));
                for(String target:new String[]{"schedutil","walt"})if(choices.contains(target)){
                    offer(r,hw,path+"/scaling_governor",target,policy+" governor",
                            pressure?"Busy cores coincided with drops under powersave. Test dynamic scaling and watch heat."
                                    :"Light load under performance. Test dynamic scaling and watch frame time spikes.");
                    break;
                }
            }
            for(Device d:hw.scheduling){
                if(!d.path.equals(path+"/"+gov))continue;
                boolean walt="walt".equals(gov);
                if(!walt&&!"schedutil".equals(gov))continue;
                if(walt&&!pressure&&number(d.value("boost"))>=25
                        &&GovernorTunableTransaction.choices(hw,d,GovernorTunableTransaction.Setting.BOOST).contains(d.value("boost")))
                    offer(r,hw,d.path+"/boost",Long.toString(number(d.value("boost"))-25),policy+" WALT boost",
                            "Light load with positive boost. Test a smaller boost and check touch response.");
                if(!pressure){
                    lightPolicy(s,r,hw,cpu,d,cores,goal,policy,walt);
                    continue;
                }
                // Sampled clocks cannot prove millisecond governor latency.
                // A shorter update interval cannot raise a binding maximum.
                if(!belowCap)continue;
                String node=walt?"up_rate_limit_us":"rate_limit_us";
                long rate=number(d.value(node));
                if(rate<10000)continue;
                List<String> choices=walt?GovernorTunableTransaction.choices(hw,d,GovernorTunableTransaction.Setting.UP_RATE)
                        :SchedutilCatalog.choices(SchedutilCatalog.find(hw,d.path));
                long next=-1;
                for(String choice:choices)if(number(choice)<rate)next=Math.max(next,number(choice));
                if(next>=rate/2&&next>=5000)offer(r,hw,d.path+"/"+node,Long.toString(next),policy+" "+gov+" rate (µs)",
                        "Busy cores stayed below the cap during FPS drops. A long update interval may contribute, but sampled clocks cannot prove a delay. Check power limits and retest.");
            }
        }
    }

    // Use paired demand across the whole policy. A light core alone is insufficient.
    private void lightPolicy(SessionStatistics s,KernelRecord r,HardwareSnapshot hw,Device cpu,Device d,
                             List<Integer> cores,Objective goal,String policy,boolean walt){
        long min=number(cpu.value("scaling_min_freq")),max=number(cpu.value("scaling_max_freq"));
        if(min<=0||max<=min||!r.matches(cpu.path+"/scaling_min_freq",Long.toString(min))
                ||!r.matches(cpu.path+"/scaling_max_freq",Long.toString(max)))return;
        double required=0,missing=0;
        boolean battery=goal==Objective.BATTERY;
        for(int core:cores){
            WorkloadDemand demand=s.findings.cpuDemand.get(core);
            SessionStatistics.Metric clock=s.cpuFrequency.get(core);
            if(demand==null||clock==null||clock.max*1000>max*1.02)return;
            double coverage=demand.coverage(s.session.durationSeconds);
            if(!(coverage>=.9))return;
            missing+=1-coverage;
            required=Math.max(required,1000*demand.required(WorkloadDemand.corePercentile(battery?.95:.99,cores.size()),battery?.80:.65));
        }
        if(missing>.20||!(required<=max*.85))return;
        String rate=walt?"up_rate_limit_us":"rate_limit_us";
        long current=number(d.value(rate));
        if(battery&&current>=0&&current<2000){
            List<String> choices=walt?GovernorTunableTransaction.choices(hw,d,GovernorTunableTransaction.Setting.UP_RATE)
                    :SchedutilCatalog.choices(SchedutilCatalog.find(hw,d.path));
            for(String step:choices)if(number(step)>current&&number(step)<=2000){
                offer(r,hw,d.path+"/"+rate,step,policy+(walt?" WALT up rate":" schedutil rate"),
                        "Light CPU load with stable frames. Test a slightly longer interval between updates. Check for delayed responses.");
                break;
            }
        }
        if(!walt)return;
        String prefix=policy+" WALT ";
        long high=number(d.value("hispeed_freq")),load=number(d.value("hispeed_load"));
        if(battery&&high>0&&load>=50&&load<=90){
            for(String step:GovernorTunableTransaction.choices(hw,d,GovernorTunableTransaction.Setting.HISPEED_LOAD)){
                if(number(step)>load&&number(step)<=load+5){
                    offer(r,hw,d.path+"/hispeed_load",step,prefix+"hispeed load",
                            "Test a higher load threshold before boosting. Check frame pacing during sudden bursts.");
                    break;
                }
            }
        }
        for(GovernorTunableTransaction.Setting setting:Arrays.asList(GovernorTunableTransaction.Setting.HISPEED_FREQ,
                GovernorTunableTransaction.Setting.RTG_BOOST_FREQ)){
            long before=number(d.value(setting.node));
            if(before<=min)continue;
            long next=-1;
            for(String choice:GovernorTunableTransaction.choices(hw,d,setting)){
                long step=number(choice);
                if(step>=min&&step>=required&&step<=max&&step<before)next=Math.max(next,step);
            }
            if(next<before*(battery?.75:.85))continue;
            boolean rtg=setting==GovernorTunableTransaction.Setting.RTG_BOOST_FREQ;
            offer(r,hw,d.path+"/"+setting.node,Long.toString(next),prefix+(rtg?"RTG boost frequency":"hispeed frequency"),
                    "Recorded demand fits a lower supported step. "+(rtg?"RTG membership is unknown. Compare touch latency and frame pacing."
                            :"Check sudden scene changes for slower ramp-up."));
        }
    }

    private void mask(SessionStatistics s,KernelRecord r,HardwareSnapshot hw){
        if(!SchedulingAdvice.allLight(s,hw)||!hw.loaded(Page.CPUSET))return;
        // Only consider an isolated, highest-clock policy with very little recorded work.
        long highest=0;
        int candidate=-1;
        for(Device cpu:hw.cpu){
            long peak=number(cpu.value("cpuinfo_max_freq"));
            if(peak<=0||!r.matches(cpu.path+"/related_cpus",cpu.value("related_cpus")))return;
            if(peak<highest)continue;
            List<Integer> ids=SchedulingPresentation.policyCpuList(cpu.value("related_cpus"));
            candidate=peak>highest&&ids.size()==1?ids.get(0):-1;
            highest=peak;
        }
        SessionStatistics.Metric usage=s.cpuUsage.get(candidate);
        if(candidate<=0||usage==null||usage.average>10||usage.max>25||usage.coverage<.95)return;
        Device group=null;
        for(Device d:hw.scheduling)if(d.path.endsWith("/top-app")&&CpusetTransaction.supported(d.path)
                &&d.fields.containsKey(CpusetTransaction.node(d.path))){
            if(group!=null)return;
            group=d;
        }
        if(group==null)return;
        List<Integer> allowed=CpusetTransaction.allowed(hw,group);
        String node=CpusetTransaction.node(group.path);
        List<Integer> mask=new ArrayList<>(SchedulingPresentation.cpuList(group.value(node)));
        if(mask.size()<4||!new HashSet<>(mask).equals(s.cpuUsage.keySet())||!mask.remove(Integer.valueOf(candidate)))return;
        String target=CpusetTransaction.canonical(mask);
        if(CpusetTransaction.permits(group.path,allowed,target))
            offer(r,hw,group.path+"/"+node,target,"Top-app cpuset","Core "+candidate+
                    " averaged at most 10% usage. Excluding it affects every top-app task. Test bursts and restore the mask if frames worsen.");
    }

    private void gpuFloor(SessionStatistics s,KernelRecord r,HardwareSnapshot hw,GpuAdapterCatalog.Candidate gpu){
        if(!gpu.minWritable||gpu.unit!=GpuAdapterCatalog.Unit.HZ||!has(s,GPU_HEADROOM)||s.findings.gpuDemand.coverage(s.session.durationSeconds)<.9)return;
        SessionStatistics.Metric clocks=s.metrics.get("GPU Frequency (MHz)");
        if(clocks==null||clocks.min*1e6<gpu.min*.98||clocks.max*1e6>gpu.max*1.02
                ||!(s.findings.stableLowGpuMeanMhz*1e6<=gpu.min*1.15))return;
        long next=-1;
        for(long step:gpu.steps)if(step<gpu.min)next=Math.max(next,step);
        if(next>=gpu.min*.75&&s.findings.gpuDemand.required(.95,.8)*1e6<=next)
            offer(r,hw,gpu.path+"/min_freq",Long.toString(next),"GPU minimum frequency",
                    "Light scenes ran near the GPU floor. Test one lower step and compare frame times when load rises.");
    }

    private void gpu(SessionStatistics s,KernelRecord r,HardwareSnapshot hw,Objective goal){
        GpuAdapterCatalog.Candidate gpu=GpuAdapterCatalog.inspect(hw).preferred;
        if(gpu==null)return;
        boolean pressure=has(s,GPU_PRESSURE);
        for(Device d:hw.gpu)if(d.path.equals(gpu.path)){
            if(!r.matches(d.path+"/min_freq",d.value("min_freq"))||!r.matches(d.path+"/max_freq",d.value("max_freq")))return;
            if(d.value("min_freq").equals(d.value("max_freq"))){
                notes.add("GPU scaling is locked at one frequency. Review the minimum and maximum together before testing a governor.");
                return;
            }
            if(!usableGpu(s,gpu,pressure))return;
            if(!pressure&&goal==Objective.BATTERY)gpuFloor(s,r,hw,gpu);
            if(!(pressure?"powersave":"performance").equals(d.value("governor")))return;
            List<String> choices=CpuGovernorTransaction.available(d.value("available_governors"));
            // The Qualcomm-specific governor is not a generic devfreq option.
            // Only explicitly offered, understood dynamic governors are candidates.
            String[] dynamic=gpu.adapter==GpuAdapterCatalog.Adapter.KGSL
                    ?new String[]{"msm-adreno-tz","simple_ondemand"}
                    :new String[]{"simple_ondemand"};
            for(String target:dynamic)if(choices.contains(target)){
                offer(r,hw,d.path+"/governor",target,"GPU governor",
                        pressure?"GPU saturation under powersave. Compare dynamic scaling and monitor heat."
                                :"GPU headroom under performance. Compare dynamic scaling and watch for frame drops.");
                return;
            }
        }
    }

    private void memory(KernelRecord r,HardwareSnapshot hw,Objective goal){
        long in=r.delta("@pswpin"),out=r.delta("@pswpout");
        String key="/proc/sys/vm/swappiness";
        long swap=number(r.start.get(key));
        if(!r.activeZram()||in<0||out<0){
            notes.add("Memory stalls detected. Confirm active zRAM and swap activity before changing swappiness.");
            return;
        }
        boolean churn=in>=r.elapsed/100 && out>=r.elapsed/100;
        if(churn&&swap>=100&&swap<=200){
            int count=options.size();
            offer(r,hw,key,Long.toString(swap-(goal==Objective.PERFORMANCE?10:5)),"Swappiness",
                    "Memory stalls and repeated swap-ins and swap-outs with active zRAM. Test less swapping. Check for app reloads and worse stalls.");
            if(count==options.size())notes.add("Swap churn detected. Swappiness is unavailable, read-only or changed since the recording.");
        }else notes.add("Memory stalls with active zRAM. Keep swappiness unchanged until repeated swap traffic is evident. Check background apps first.");
    }

    private void storage(KernelRecord r,HardwareSnapshot hw){
        for(Device d:hw.storage){
            if(!d.path.endsWith("/queue"))continue;
            String base="@"+d.path.substring(0,d.path.lastIndexOf('/'));
            long reads=r.delta(base+"/reads"),sectors=r.delta(base+"/sectors");
            if(reads<1000||sectors<reads)continue;
            String drive=base.substring(base.lastIndexOf('/')+1);
            double meanKiB=sectors/(2.0*reads);
            long ahead=number(d.value("read_ahead_kb"));
            if(meanKiB<=32&&ahead>=512&&ahead<=4096){
                long next=-1;
                for(String value:SystemTuningTransaction.storageChoices(d,SystemTuningTransaction.Setting.READ_AHEAD))
                    if(number(value)<ahead)next=Math.max(next,number(value));
                if(next>=ahead/2)offer(r,hw,d.path+"/read_ahead_kb",Long.toString(next),drive+" read-ahead (KiB)",
                        "I/O stalls and small average reads. Test less prefetching and compare load times. Sequential reads may slow down.");
            }
            SystemTuningTransaction.Scheduler scheduler=SystemTuningTransaction.scheduler(d.value("scheduler"));
            if("none".equals(scheduler.current)&&scheduler.choices.contains("mq-deadline"))
                offer(r,hw,d.path+"/scheduler","mq-deadline",drive+" scheduler",
                        "I/O stalls during active reads. Compare latency with deadline scheduling. Throughput may fall.");
        }
        if(options.stream().noneMatch(o->TuningProfile.page(o.key)==Page.STORAGE))
            notes.add("I/O stalls detected. Repeat the same loading sequence without background downloads before changing queues.");
    }
    static boolean belowLimitDuringDrops(double mhz,long capKhz){
        return mhz>0&&mhz*1000<capKhz*.95;
    }
    private static long number(String text){
        try{return Long.parseLong(text);}catch(NumberFormatException e){return -1;}
    }
}
