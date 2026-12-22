// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.SystemTuningTransaction;
import java.util.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.*;

/** Explanations for controls outside the selectable trial list. Never creates a profile. */
final class KernelReview {
    final List<String> keep=new ArrayList<>(), missing=new ArrayList<>();
    private final Set<String> offered=new HashSet<>();
    private final Map<String,String> access=new HashMap<>();
    private final KernelRecord record;
    private final Objective objective;

    KernelReview(KernelRecord record,Objective objective,SessionRecommendations frequencies,
                 KernelTrials trials,Trial clamp,HardwareSnapshot hw){
        this.record=record;
        this.objective=objective;
        for(Trial trial:frequencies.trials)offered.add(trial.key);
        for(KernelTrials.Option option:trials.options)offered.add(option.key);
        if(clamp!=null)offered.add(clamp.key);
        for(String reason:frequencies.skipped){
            String lower=reason.toLowerCase(Locale.ROOT);
            boolean stable=lower.contains("no supported lower")||lower.contains("no supported higher")
                    ||lower.contains("no sustained busy")||lower.contains("already at");
            (stable?keep:missing).add(reason);
        }
        missing.addAll(trials.unavailable.values());
        offered.addAll(trials.unavailable.keySet());
        if(!record.comparable()){
            missing.add("Kernel trials: "+record.summary());
            return;
        }
        if(hw!=null){
            for(List<HardwareSnapshot.Device> devices:Arrays.asList(hw.scheduling,hw.cpu,hw.gpu,hw.memory,hw.storage)){
                for(HardwareSnapshot.Device d:devices){
                    if("no".equals(d.value("global_boost_writable")))
                        access.put("/sys/devices/system/cpu/cpufreq/boost","no");
                    for(Map.Entry<String,String> field:d.fields.entrySet()){
                        String name=field.getKey();
                        if(name.endsWith("_writable"))access.put(d.path+"/"+name.substring(0,name.length()-9),field.getValue());
                    }
                }
            }
            if(hw.cpu.isEmpty())missing.add("CPU policies: No policy data for this recording.");
            for(HardwareSnapshot.Device cpu:hw.cpu){
                String path=cpu.path;
                String name=cpuPolicyName(cpu);
                String gov=cpu.value("scaling_governor");
                report(path+"/scaling_governor",name+" governor","No supported switch justified for this objective.");
                if("walt".equals(gov)||"schedutil".equals(gov)){
                    String base=path+"/"+gov+"/";
                    if("walt".equals(gov)){
                        report(base+"hispeed_freq",name+" hispeed frequency","No lower step met the workload and policy bounds.");
                        report(base+"hispeed_load",name+" hispeed load","Only raised for light workloads in Eco mode with room below 95%.");
                        report(base+"rtg_boost_freq",name+" RTG boost frequency","No lower active step met the demand check.");
                        report(base+"boost",name+" WALT boost","Only positive boosts of at least 25 qualify for reduction.");
                        report(base+"up_rate_limit_us",name+" WALT up rate","No supported timing step met the load and objective checks.");
                        report(base+"down_rate_limit_us",name+" WALT down rate","Longer delays can hold clocks high. No change proposed.");
                    }else report(base+"rate_limit_us",name+" schedutil rate","Only single-policy rates with verified ownership qualify.");
                }
            }
            com.hydra.kernelmanager.hardware.GpuAdapterCatalog.Candidate gpu=
                    com.hydra.kernelmanager.hardware.GpuAdapterCatalog.inspect(hw).preferred;
            if(gpu!=null){
                report(gpu.path+"/governor","GPU governor","Only fixed performance or powersave modes qualify for a switch.");
                report(gpu.path+"/min_freq","GPU minimum",gpu.minWritable?
                        "Requires Eco mode, low demand near the floor and a lower supported step.":"Read-only on this device.");
            }else missing.add("GPU scaling: No verified GPU frequency table for this objective.");
        }
        String group=null,clampPath=null;
        for(String key:record.keys()){
            if((key.endsWith("/top-app/cpus")||key.endsWith("/top-app/cpuset.cpus"))
                    && (group==null||offered.contains(key)))group=key;
            if(key.endsWith("/top-app/cpu.uclamp.min")||key.endsWith("/top-app/cpu.uclamp.max")){
                String path=key.substring(0,key.lastIndexOf('/'));
                if(clampPath==null||offered.contains(key))clampPath=path;
            }
        }
        // A live trial identifies the selected hierarchy even when both were recorded.
        if(clamp!=null)clampPath=clamp.key.substring(0,clamp.key.lastIndexOf('/'));
        for(KernelTrials.Option option:trials.options)
            if(option.key.endsWith("/top-app/cpus")||option.key.endsWith("/top-app/cpuset.cpus"))group=option.key;
        report(group,"Top-app cpuset","Restricting cores requires Eco mode, light load across all cores and an idle high-performance core.");
        report(clampPath==null?null:clampPath+"/cpu.uclamp.min","Top-app uclamp min","Only a positive floor can be reduced in Eco mode.");
        report(clampPath==null?null:clampPath+"/cpu.uclamp.max","Top-app uclamp max","Requires CPU pressure and room to raise the ceiling.");
        report("/sys/devices/system/cpu/cpufreq/boost","Global CPU boost","Manual control only.");
        memoryAndStorage();
    }

    private void memoryAndStorage(){
        String vm="/proc/sys/vm/swappiness";
        double memory=record.pressure("memory"),io=record.pressure("io");
        if(!Double.isFinite(memory))missing.add("Swappiness: Memory pressure counters unavailable.");
        else if(!record.activeZram())missing.add("Swappiness: Active zRAM could not be verified at both boundaries.");
        else if(memory>=1&&(record.delta("@pswpin")<0||record.delta("@pswpout")<0))
            missing.add("Swappiness: Swap counters are missing or reset.");
        else report(vm,"Swappiness",memory<1?String.format(Locale.US,"Memory stalls %.2f%%, below the 1%% trial threshold.",memory)
                :objective==Objective.BATTERY?"Eco mode avoids changes to system-wide swap behavior."
                :"No supported reduction met the swap traffic and frame stability checks.");
        if(record.activeZram())keep.add("zRAM: Usage is diagnostic. This session cannot establish a better size or compression algorithm.");
        else missing.add("zRAM: No matching active swap device.");
        if(!Double.isFinite(io)){missing.add("Storage: I/O pressure counters unavailable.");return;}
        Set<String> drives=new TreeSet<>();
        for(String key:record.keys())if(key.endsWith("/queue/scheduler")||key.endsWith("/queue/read_ahead_kb"))drives.add(key.substring(0,key.lastIndexOf('/')));
        if(drives.isEmpty())missing.add("Storage: No recorded block queue.");
        String reason=io<1?String.format(Locale.US,"I/O stalls %.2f%%, below the 1%% trial threshold.",io)
                    :objective==Objective.BATTERY?"Eco mode keeps queue settings unchanged."
                    :"No supported change met the read traffic and frame stability checks.";
        Set<String> grouped=new LinkedHashSet<>();
        for(String path:drives){
            String base=path.substring(0,path.lastIndexOf('/'));
            String disk=base.substring(base.lastIndexOf('/')+1);
            if(io>=1&&(record.delta("@"+base+"/reads")<0||record.delta("@"+base+"/sectors")<0)){
                missing.add(disk+" storage: Read counters are missing or reset.");continue;
            }
            report(path+"/scheduler",disk+" scheduler",reason,grouped);
            report(path+"/read_ahead_kb",disk+" read-ahead",reason,grouped);
        }
        if(!grouped.isEmpty())keep.add("Storage · "+String.join(", ",grouped)+": "+reason);
    }
    private void report(String key,String label,String reason){
        report(key,label,reason,null);
    }
    private void report(String key,String label,String reason,Set<String> grouped){
        if(offered.contains(key))return;
        if(key==null||!record.start.containsKey(key)){
            missing.add(label+": No recorded value.");return;
        }
        String blocker=record.blocker(key);
        if(blocker!=null){
            if(blocker.startsWith("WALT "))blocker="CPU governor controls · "+blocker;
            if(!missing.contains(blocker))missing.add(blocker);
            return;
        }
        String value=record.start.get(key);
        if("no".equals(access.get(key)))reason="Read-only on this device.";
        if(key.endsWith("/scheduler"))value=SystemTuningTransaction.scheduler(value).current;
        if(value==null){missing.add(label+": Active value unavailable.");return;}
        if(grouped!=null && !"no".equals(access.get(key))){
            grouped.add(key.endsWith("/scheduler")?"scheduler":"read-ahead");
            return;
        }
        if(key.endsWith("_freq")&&value.matches("[0-9]{1,12}"))
            value=String.format(Locale.US,"%.1f MHz",Long.parseLong(value)/(key.startsWith("/sys/class/")?1e6:1000));
        if(key.endsWith("_us"))value+=" µs";
        if(key.endsWith("read_ahead_kb"))value+=" KiB";
        keep.add(label+" · "+value+": "+reason);
    }
}
