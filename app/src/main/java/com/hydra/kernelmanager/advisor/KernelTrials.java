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
    final List<String> notes=new ArrayList<>();

    static EnumSet<Page> pages(SessionStatistics s,Identity id,KernelRecord r,Objective goal){
        EnumSet<Page> pages=EnumSet.noneOf(Page.class);
        if(!r.comparable()||id==null||!id.matches(s.session.metadata)||s.session.durationSeconds<120
                ||has(s,INSUFFICIENT_DATA)||has(s,THERMAL_PRESSURE)||has(s,THERMAL_DEGRADATION))return pages;
        SessionStatistics.Metric thermal=s.metrics.get("Thermal Status");
        if(thermal==null||thermal.coverage<.8||thermal.min<0||thermal.max>1)return pages;
        EnumSet<Page> eligible=SessionRecommendations.pages(s,id,goal);
        if(eligible.contains(Page.CPU)&&(has(s,CPU_PRESSURE)||has(s,CPU_HEADROOM)))pages.add(Page.GOVERNOR);
        if(eligible.contains(Page.GPU))pages.add(Page.GPU);
        if(goal!=Objective.BATTERY&&(has(s,FRAME_PACING)||has(s,FPS_VARIATION))){
            if(r.pressure("memory")>=1)pages.add(Page.MEMORY);
            if(r.pressure("io")>=1)pages.add(Page.STORAGE);
        }
        return pages;
    }

    static KernelTrials assess(SessionStatistics s,Identity id,KernelRecord r,Objective goal,HardwareSnapshot hw){
        KernelTrials result=new KernelTrials();
        EnumSet<Page> pages=pages(s,id,r,goal);
        if(hw==null)return result;
        if(pages.contains(Page.GOVERNOR)&&hw.loaded(Page.GOVERNOR))result.cpu(s,r,hw);
        if(pages.contains(Page.GPU)&&hw.loaded(Page.GPU))result.gpu(s,r,hw);
        if(pages.contains(Page.MEMORY)&&hw.loaded(Page.MEMORY))result.memory(r,hw);
        if(pages.contains(Page.STORAGE)&&hw.loaded(Page.STORAGE))result.storage(r,hw);
        return result;
    }

    private void offer(KernelRecord r,HardwareSnapshot hw,String key,String target,String label,String reason){
        if(target==null||!TuningProfile.valid(key,target))return;
        String before=RootController.batchValue(hw,key);
        if(before==null||before.equals(target))return;
        String recorded=r.start.get(key);
        if(!r.matches(key,recorded))return;
        if(key.endsWith("/scheduler"))recorded=SystemTuningTransaction.scheduler(recorded).current;
        if(!before.equals(recorded))return;
        Option option=new Option(key,before,target,label,reason);
        try{option.validate(hw,"Advisor","local");options.add(option);}
        catch(IllegalArgumentException unsupported){ /* No profile for unsupported or read-only nodes. */ }
    }

    private void cpu(SessionStatistics s,KernelRecord r,HardwareSnapshot hw){
        boolean pressure=has(s,CPU_PRESSURE);
        if(pressure&&"0".equals(r.start.get("/sys/devices/system/cpu/cpufreq/boost")))
            notes.add("Global CPU boost was disabled at both boundaries. Compare against the device default before raising clocks. Boost may increase heat.");
        for(Device cpu:hw.cpu){
            String path=cpu.path,gov=cpu.value("scaling_governor");
            if(!r.matches(path+"/scaling_governor",gov)||!r.matches(path+"/related_cpus",cpu.value("related_cpus")))continue;
            List<Integer> cores=SchedulingPresentation.cpuList(cpu.value("related_cpus").trim().replaceAll("\\s+",","));
            if(cores.isEmpty())continue;
            boolean busy=false,light=true;
            for(int core:cores){
                SessionFindings.CoreEvidence e=s.findings.cores.get(core);
                if(e!=null&&e.slowBusyCoverage>=.60)busy=true;
                if(e==null||!(e.stableLowCoverage>=.90))light=false;
            }
            if(pressure ? !busy : !light)continue;
            String policy=path.substring(path.lastIndexOf('/')+1);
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
                if(!pressure)continue;
                String node=walt?"up_rate_limit_us":"rate_limit_us";
                long rate=number(d.value(node));
                if(rate<10000)continue;
                List<String> choices=walt?GovernorTunableTransaction.choices(hw,d,GovernorTunableTransaction.Setting.UP_RATE)
                        :SchedutilCatalog.choices(SchedutilCatalog.find(hw,d.path));
                long next=-1;
                for(String choice:choices)if(number(choice)<rate)next=Math.max(next,number(choice));
                if(next>=rate/2&&next>=5000)offer(r,hw,d.path+"/"+node,Long.toString(next),policy+" "+gov+" rate (µs)",
                        "CPU pressure with a long update interval. Test faster response and compare power and temperature.");
            }
        }
    }

    private void gpu(SessionStatistics s,KernelRecord r,HardwareSnapshot hw){
        GpuAdapterCatalog.Candidate gpu=GpuAdapterCatalog.inspect(hw).preferred;
        if(gpu==null)return;
        boolean pressure=has(s,GPU_PRESSURE);
        for(Device d:hw.gpu)if(d.path.equals(gpu.path)){
            if(!r.matches(d.path+"/min_freq",d.value("min_freq"))||!r.matches(d.path+"/max_freq",d.value("max_freq")))return;
            if(d.value("min_freq").equals(d.value("max_freq"))){
                notes.add("GPU scaling is locked at one frequency. Review the minimum and maximum together before testing a governor.");
                return;
            }
            if(!(pressure?"powersave":"performance").equals(d.value("governor")))return;
            List<String> choices=CpuGovernorTransaction.available(d.value("available_governors"));
            for(String target:new String[]{"msm-adreno-tz","simple_ondemand"})if(choices.contains(target)){
                offer(r,hw,d.path+"/governor",target,"GPU governor",
                        pressure?"GPU saturation under powersave. Compare dynamic scaling and monitor heat."
                                :"GPU headroom under performance. Compare dynamic scaling and watch for frame drops.");
                return;
            }
        }
    }

    private void memory(KernelRecord r,HardwareSnapshot hw){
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
            offer(r,hw,key,Long.toString(swap-10),"Swappiness",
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
    private static long number(String text){
        try{return Long.parseLong(text);}catch(NumberFormatException e){return -1;}
    }
}
