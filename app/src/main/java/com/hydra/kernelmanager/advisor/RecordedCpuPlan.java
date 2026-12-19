// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.CpuBoost;
import com.hydra.kernelmanager.hardware.HardwarePresentation;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.ProfilePlanner;
import com.hydra.kernelmanager.root.RootController;
import com.hydra.kernelmanager.root.SystemTuningTransaction;
import com.hydra.kernelmanager.root.UclampTransaction;
import java.util.*;

/** One plan evaluated with the game's CPU bounds. Only the real, unmodified
 * hardware snapshot may be used to prepare a live transaction. */
final class RecordedCpuPlan {
    final List<AdvisorPlan.Item> items;
    final List<String> notes;
    final Map<String,String> recorded;
    private final Map<String,String> current;
    private final KernelRecord source;
    private final AdvisorPlan single;
    final BatchAnalysis.Plan combined;

    private RecordedCpuPlan(KernelRecord source,Map<String,String> limits,List<AdvisorPlan.Item> items,
                            List<String> notes,AdvisorPlan single,BatchAnalysis.Plan combined){
        this.single=single;
        this.combined=combined;
        this.source=source;
        recorded=Collections.unmodifiableMap(limits);
        current=new TreeMap<>();
        for(String key:limits.keySet())current.put(key,source.live.get(key));
        this.items=Collections.unmodifiableList(items);
        this.notes=Collections.unmodifiableList(notes);
    }

    private static Map<String,String> limits(KernelRecord record,HardwareSnapshot hw){
        Map<String,String> limits=new TreeMap<>();
        if(!record.comparable()||!hw.loaded(HardwareSnapshot.Page.CPU))return limits;
        for(HardwareSnapshot.Device cpu:hw.cpu){
            String dir=cpu.path+"/";
            if(!CpuBoost.modern(cpu.path))continue;
            String min=dir+"scaling_min_freq",max=dir+"scaling_max_freq";
            if(!record.changes.contains(min)&&!record.changes.contains(max))continue;
            if(record.boundaryDiffers(min)||record.boundaryDiffers(max)
                    ||!cpu.value("scaling_min_freq").equals(record.live.get(min))
                    ||!cpu.value("scaling_max_freq").equals(record.live.get(max))
                    ||!record.matches(dir+"scaling_governor",cpu.value("scaling_governor"))
                    ||!record.matches(dir+"related_cpus",cpu.value("related_cpus"))
                    ||SchedulingPresentation.policyCpuList(cpu.value("related_cpus")).isEmpty())continue;
            try{
                long floor=Long.parseLong(record.start.get(min)),cap=Long.parseLong(record.start.get(max));
                long liveFloor=Long.parseLong(record.live.get(min)),liveCap=Long.parseLong(record.live.get(max));
                long hwMin=Long.parseLong(cpu.value("cpuinfo_min_freq")),hwMax=Long.parseLong(cpu.value("cpuinfo_max_freq"));
                List<Long> steps=HardwarePresentation.availableCpuSteps(cpu);
                if(hwMin<=0||floor<hwMin||floor>cap||cap>hwMax||liveFloor<hwMin||liveFloor>liveCap||liveCap>hwMax
                        ||!steps.contains(cap))continue;
            }catch(NumberFormatException invalid){continue;}
            if(record.changes.contains(min))limits.put(min,record.start.get(min));
            if(record.changes.contains(max))limits.put(max,record.start.get(max));
        }
        return limits;
    }

    static RecordedCpuPlan assess(SessionStatistics stats,SessionRecommendations.Identity identity,KernelRecord record,
            SessionRecommendations.Objective goal,HardwareSnapshot hw,boolean thermal,BatchAnalysis batch,ComparisonAnalysis learning){
        if(hw==null||identity==null||!identity.matches(stats.session.metadata))return null;
        Map<String,String> limits=limits(record,hw);
        if(limits.isEmpty())return null;
        HardwareSnapshot analysis=hw.withLiveFields(limits);
        AdvisorPlan single=null;
        BatchAnalysis.Plan combined=null;
        List<AdvisorPlan.Item> candidates;
        List<String> notes=new ArrayList<>();
        if(batch==null){
            single=new AdvisorPlan(stats,identity,record.forRecordedSettings(limits),goal,analysis,thermal,learning!=null);
            candidates=single.items;
            if(thermal)notes.add(stats.thermal.details(stats));
            notes.addAll(single.frequencies.skipped);
            notes.addAll(single.retained);
            if(single.frequencies.trials.isEmpty())notes.add(single.frequencies.message);
            notes.addAll(single.extra.unavailable.values());
        }else{
            if(!batch.blockers(identity,thermal).isEmpty())return null;
            List<KernelRecord> projected=new ArrayList<>();
            for(KernelRecord r:batch.records){
                if(!limits.equals(limits(r,hw)))return null;
                projected.add(r.forRecordedSettings(limits));
            }
            combined=new BatchAnalysis(batch.sessions,projected,batch.names).assess(identity,goal,analysis,thermal);
            candidates=combined.items;
            notes.addAll(combined.notes);
        }
        List<AdvisorPlan.Item> items=new ArrayList<>();
        for(AdvisorPlan.Item item:candidates){
            // Keep independent controls (including GPU) from this same joint
            // decision. Never union results from two separate workload budgets.
            if(record.allows(item.key)){
                items.add(item);
                continue;
            }
            int split=item.key.indexOf('/',CpuBoost.ROOT.length()+1);
            if(!item.key.startsWith(CpuBoost.ROOT+"/policy")||split<0)continue;
            String dir=item.key.substring(0,split+1);
            if(limits.containsKey(dir+"scaling_max_freq")||limits.containsKey(dir+"scaling_min_freq"))items.add(item);
        }
        if(learning!=null||batch!=null){
            // For a controlled retest, require restored read-ahead values in
            // the saved profile too. They never enter CPU demand calculations.
            for(String key:record.changes){
                if(key.endsWith("/read_ahead_kb")&&!record.boundaryDiffers(key)
                        &&TuningProfile.valid(key,record.start.get(key))&&TuningProfile.valid(key,record.live.get(key)))
                    limits.put(key,record.start.get(key));
            }
        }
        if(learning!=null){
            if(!learning.matchesLive(record.forRecordedSettings(limits))||!learning.decide(goal,thermal).proceed)return null;
            AdvisorPlan.Item next=learning.next(items);
            if(next==null&&!items.isEmpty())notes.add("Remaining changes were tested already or lack matching recorded settings.");
            items.clear();
            if(next!=null)items.add(next);
        }
        return new RecordedCpuPlan(record,limits,items,notes,single,combined);
    }

    boolean needsRecordedSettings(List<AdvisorPlan.Item> selected){
        return selected.stream().anyMatch(item->!source.allows(item.key));
    }

    TuningProfile baseline(String name,String device){
        return TuningProfile.create(name,device,recorded);
    }

    // Show every additional baseline setting before creating a profile.
    List<String> retainedSettings(List<AdvisorPlan.Item> selected){
        List<String> rows=new ArrayList<>();
        for(Map.Entry<String,String> entry:recorded.entrySet()){
            String key=entry.getKey();
            if(selected.stream().anyMatch(i->i.key.equals(key)))continue;
            if(key.endsWith("/read_ahead_kb")){
                rows.add(key.substring("/sys/block/".length(),key.indexOf("/queue/"))+" read-ahead · "+entry.getValue()+" KiB");
            }else{
                String id=key.substring((CpuBoost.ROOT+"/policy").length(),key.lastIndexOf('/'));
                String bound=key.endsWith("/scaling_min_freq")?"min":"max";
                rows.add(String.format(Locale.US,"CPU policy %s %s · %,.1f MHz",id,bound,Long.parseLong(entry.getValue())/1000.0));
            }
        }
        return rows;
    }

    boolean matches(TuningProfile profile){
        if(profile==null||!profile.values.entrySet().containsAll(recorded.entrySet()))return false;
        for(Map.Entry<String,String> e:profile.values.entrySet()){
            String key=e.getKey();
            String value=source.start.get(key);
            if(value==null||source.boundaryDiffers(key))return false;
            if(key.endsWith("/scheduler"))value=SystemTuningTransaction.scheduler(value).current;
            if(TuningProfile.page(key)==HardwareSnapshot.Page.UCLAMP)
                value=UclampTransaction.normalize(TuningProfile.clamp(key.substring(key.lastIndexOf('/')+1)),value);
            if(!e.getValue().equals(value))return false;
        }
        return true;
    }

    TuningProfile update(RecordedCpuPlan reviewed,List<AdvisorPlan.Item> selected,TuningProfile profile,
                         String device,HardwareSnapshot live){
        if(reviewed==null||!current.equals(reviewed.current)||!recorded.equals(reviewed.recorded)
                ||selected.isEmpty()||!matches(profile)||!device.equals(profile.device))
            throw new IllegalArgumentException("CPU limits or profile changed. Reopen the session.");
        for(String key:current.keySet())if(!current.get(key).equals(RootController.batchValue(live,key)))
            throw new IllegalArgumentException("Current settings changed. Reopen the session.");
        for(AdvisorPlan.Item item:selected){
            if(items.stream().noneMatch(fresh->BatchAnalysis.same(fresh,item))
                    ||reviewed.items.stream().noneMatch(old->BatchAnalysis.same(old,item)))
                throw new IllegalArgumentException("Trial changed. Reopen the session.");
        }
        // Reuse the full selection, conflict and compatibility checks. Then
        // verify that the resulting saved profile is feasible from the real state.
        HardwareSnapshot analysis=live.withLiveFields(recorded);
        TuningProfile result=combined==null?single.profile(selected,profile,profile.name,device,analysis)
                :combined.profile(selected,profile,profile.name,device,analysis);
        ProfilePlanner.Review check=ProfilePlanner.review(live,result);
        if(!check.blocked.isEmpty()||check.changes.size()+check.unchanged.size()!=result.values.size())
            throw new IllegalArgumentException("Profile no longer matches supported hardware.");
        return result;
    }
}
