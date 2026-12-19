// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.HardwareSnapshot.Page;
import com.hydra.kernelmanager.profiles.ProfileDraft;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.ProfilePlanner;
import com.hydra.kernelmanager.root.RootController;
import com.hydra.kernelmanager.root.UclampTransaction;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.*;

/** Reviewed values are immutable. Never silently retarget a setting to fit a combination. */
final class AdvisorPlan {
    static final class Item {
        final String key,before,after,label,reason;
        final SessionRecommendations.Trial limit;
        Item(SessionRecommendations.Trial t){
            limit=t;key=t.key;before=t.encoded(t.expected);after=t.encoded(t.requested);
            label=t.clamp()?t.targetLabel:t.targetLabel.split(" \\(",2)[0]+" max";
            reason=t.reason+" "+t.risk;
        }
        Item(KernelTrials.Option o){
            limit=null;key=o.key;before=o.before;after=o.after;
            label=o.label.replaceFirst("^policy([0-9]+) ","Policy $1 ");
            reason=o.reason;
        }
        String format(String raw){
            if(key.endsWith("_freq")){
                double scale=TuningProfile.page(key)==Page.GPU?1e6:1000;
                return new DecimalFormat("#,##0.##",DecimalFormatSymbols.getInstance(Locale.US)).format(Long.parseLong(raw)/scale)+" MHz";
            }
            if(key.endsWith("_us"))return raw+" µs";
            if(key.endsWith("hispeed_load"))return raw+"%";
            if(key.endsWith("read_ahead_kb"))return raw+" KiB";
            if(TuningProfile.page(key)==Page.UCLAMP)
                return UclampTransaction.display(TuningProfile.clamp(key.substring(key.lastIndexOf('/')+1)),raw);
            return raw;
        }
        boolean optionalGpuCap(){
            return limit!=null&&limit.unusedHeadroom&&limit.direction==SessionRecommendations.Direction.LOWER
                    &&TuningProfile.page(key)==Page.GPU;
        }
        String transition(){
            String from=format(before),to=format(after);
            for(String unit:new String[]{" MHz"," µs"," KiB"})
                if(from.endsWith(unit)&&to.endsWith(unit))from=from.substring(0,from.length()-unit.length());
            return from+" → "+to;
        }
        String details(){
            String context=limit==null?"Experimental":limit.confidence==SessionRecommendations.Confidence.STRONG_EVIDENCE?
                    "Strong evidence":"Moderate evidence";
            if(limit!=null&&!limit.clamp())context+=" · "+limit.targetLabel;
            return context+"\n\n"+reason+"\n\n"+key;
        }
    }

    final boolean optimize;
    final SessionRecommendations frequencies;
    final KernelTrials extra;
    final SchedulingAdvice scheduling;
    final List<Item> items;
    final List<String> retained=new ArrayList<>();

    AdvisorPlan(SessionStatistics stats,SessionRecommendations.Identity identity,KernelRecord record,
                SessionRecommendations.Objective goal,HardwareSnapshot hw){
        this(stats,identity,record,goal,hw,false);
    }
    AdvisorPlan(SessionStatistics stats,SessionRecommendations.Identity identity,KernelRecord record,
                SessionRecommendations.Objective goal,HardwareSnapshot hw,boolean optimize){
        this(stats,identity,record,goal,hw,optimize,false);
    }
    AdvisorPlan(SessionStatistics stats,SessionRecommendations.Identity identity,KernelRecord record,
                SessionRecommendations.Objective goal,HardwareSnapshot hw,boolean optimize,boolean incremental){
        this.optimize=optimize;
        frequencies=SessionRecommendations.assess(stats,identity,hw,goal,optimize,incremental).forRecord(record);
        // Thermal trials are frequency-only. Never substitute a governor or
        // scheduler increase when heat rules have withheld a performance cap.
        boolean limitsOnly=optimize||stats.thermal.peak>=3
                ||(stats.thermal.peak==2&&goal==SessionRecommendations.Objective.PERFORMANCE);
        extra=limitsOnly?new KernelTrials():KernelTrials.assess(stats,identity,record,goal,hw);
        scheduling=limitsOnly?new SchedulingAdvice():SchedulingAdvice.assess(stats,identity,hw,goal);
        if(scheduling.clamp!=null&&!record.allows(scheduling.clamp.key))scheduling.clamp=null;
        List<Item> candidates=new ArrayList<>();
        for(SessionRecommendations.Trial trial:frequencies.displayTrials())candidates.add(new Item(trial));
        if(scheduling.clamp!=null)candidates.add(new Item(scheduling.clamp));
        for(KernelTrials.Option option:extra.options)candidates.add(new Item(option));
        items=Collections.unmodifiableList(decide(candidates,stats,goal,hw,incremental));
        for(Item candidate:candidates)if(!items.contains(candidate)){
            String reason=candidate.limit!=null&&candidate.limit.unusedHeadroom
                    &&(!candidate.optionalGpuCap()||optimize||incremental)
                    ?"The proposed cap would leave the recorded peak unchanged."
                    :optimize?"Combined workload or hardware checks ruled out this change."
                    :"No additional change justified for this plan.";
            retained.add(candidate.label+": "+reason);
        }
    }

    private AdvisorPlan(AdvisorPlan original,List<Item> validated){
        optimize=original.optimize;frequencies=original.frequencies;extra=original.extra;scheduling=original.scheduling;
        retained.addAll(original.retained);
        items=Collections.unmodifiableList(new ArrayList<>(validated));
    }

    /** Batch-only relaxation of an already selected lower maximum. No new
     * setting, direction or more aggressive target may enter the plan. */
    AdvisorPlan forBatch(List<Item> shared,SessionStatistics stats,
                         SessionRecommendations.Objective goal,HardwareSnapshot hw){
        List<Item> candidates=new ArrayList<>();
        for(Item target:shared){
            Item original=null;
            for(Item item:items)if(BatchAnalysis.sameControl(item,target)){original=item;break;}
            if(original==null)throw new IllegalArgumentException(target.label+" is not supported by this recording.");
            if(BatchAnalysis.same(original,target)){candidates.add(original);continue;}
            if(optimize||!BatchAnalysis.relaxable(original,target)||target.limit.requested<original.limit.requested)
                throw new IllegalArgumentException(target.label+" would exceed the validated trial.");
            SessionRecommendations.Trial t=original.limit;
            candidates.add(new Item(new SessionRecommendations.Trial(t.direction,t.key,t.targetLabel,t.expected,
                    target.limit.requested,t.reason+" Batch uses "+target.format(target.after)
                    +" rather than "+original.format(original.after)+" to protect the highest demand across recordings. "
                    +"This less restrictive cap may leave this recording's actual clocks unchanged.",
                    t.risk,t.confidence,false)));
        }
        List<Item> validated=decide(candidates,stats,goal,hw,false);
        if(validated.size()!=shared.size())
            throw new IllegalArgumentException("The complete batch plan exceeds this recording's joint workload or hardware checks.");
        AdvisorPlan result=new AdvisorPlan(this,validated);
        if(!validated.isEmpty())result.profile(validated,null,"Batch advisor","local",hw);
        return result;
    }

    // Bound the union of intervals above the target utilization across ALL changed
    // cores and the GPU. Summing shares is conservative even for correlated bursts.
    static final class Exposure {
        double above,missing;
        void add(WorkloadDemand demand,double duration,double mhz,double utilization){
            if(demand==null){missing=1;return;}
            above+=demand.shareAbove(mhz*utilization);
            missing+=1-demand.coverage(duration);
        }
        boolean fits(Exposure used,boolean battery){
            return missing+used.missing<=.20+1e-9&&above+used.above<=(battery?.05:.01)+1e-9;
        }
    }

    private static Exposure exposure(Item item,SessionStatistics stats,HardwareSnapshot hw,boolean battery,boolean early){
        Exposure cost=new Exposure();
        if(item.limit==null||item.limit.clamp()||item.limit.direction!=SessionRecommendations.Direction.LOWER)return cost;
        double utilization=battery?.80:.65,duration=early?stats.thermal.earlyDuration:stats.session.durationSeconds;
        if(TuningProfile.page(item.key)==Page.GPU){
            cost.add(early?stats.thermal.earlyGpu:stats.findings.gpuDemand,duration,item.limit.requested/1e6,utilization);
        }else{
            for(HardwareSnapshot.Device cpu:hw.cpu)if(item.key.equals(cpu.path+"/scaling_max_freq")){
                List<Integer> cores=com.hydra.kernelmanager.hardware.SchedulingPresentation.policyCpuList(cpu.value("related_cpus"));
                if(cores.isEmpty())break;
                for(int core:cores)cost.add((early?stats.thermal.earlyCpu:stats.findings.cpuDemand).get(core),duration,item.limit.requested/1000.0,utilization);
                return cost;
            }
            cost.missing=1;
        }
        return cost;
    }

    private static String domain(Item item){
        String path=item.key.substring(0,item.key.lastIndexOf('/'));
        switch(TuningProfile.page(item.key)){
            case GOVERNOR:return path.substring(0,path.lastIndexOf('/'));
            case CPU:case STORAGE:return path;
            case CPUSET:case UCLAMP:return "top-app";
            default:return TuningProfile.page(item.key).name();
        }
    }

    private static int priority(Item item){
        // Resolve fixed governors before changing clocks. Prefer measured demand
        // over timing heuristics, and policy-local controls over group-wide edits.
        if(item.key.endsWith("/scaling_governor")||item.key.endsWith("/governor"))return 0;
        // A cap above the observed workload must never displace active trials.
        if(item.optionalGpuCap())return 5;
        if(item.limit!=null&&!item.limit.clamp())return 1;
        if(domain(item).equals("top-app"))return 4;
        return item.key.endsWith("_freq")?2:3;
    }

    private List<Item> decide(List<Item> candidates,SessionStatistics stats,
                                     SessionRecommendations.Objective goal,HardwareSnapshot hw,boolean incremental){
        List<Item> result=new ArrayList<>();
        if(candidates.isEmpty()||hw==null)return result;
        boolean battery=goal==SessionRecommendations.Objective.BATTERY;
        boolean cpuPressure=SessionRecommendations.has(stats,SessionFindings.Kind.CPU_PRESSURE);
        boolean gpuPressure=SessionRecommendations.has(stats,SessionFindings.Kind.GPU_PRESSURE);
        if(cpuPressure&&gpuPressure)return result;
        Map<Item,Exposure> costs=new HashMap<>();
        for(Item item:candidates)costs.put(item,exposure(item,stats,hw,battery,false));
        List<Item> ranked=new ArrayList<>(candidates);
        ranked.sort(Comparator.comparingInt(AdvisorPlan::priority)
                .thenComparingDouble(i->costs.get(i).above)
                .thenComparingDouble(i->costs.get(i).missing));
        Set<String> domains=new HashSet<>();
        Exposure used=new Exposure(),earlyUsed=new Exposure();
        boolean cpuTuned=false;
        for(Item item:ranked){
            Page page=TuningProfile.page(item.key);
            boolean cpu=page==Page.CPU||page==Page.GOVERNOR;
            if(item.limit!=null&&item.limit.unusedHeadroom
                    &&(!item.optionalGpuCap()||optimize||incremental||goal==SessionRecommendations.Objective.PERFORMANCE))continue;
            if(cpuTuned&&domain(item).equals("top-app"))continue;
            if(domains.contains(domain(item)))continue;
            // System-wide stalls cannot isolate a queue or swap bottleneck
            // when the recording already shows CPU or GPU saturation.
            if((cpuPressure||gpuPressure)&&(page==Page.STORAGE||page==Page.MEMORY))continue;
            Exposure cost=costs.get(item);
            Exposure early=optimize&&stats.thermal.earlyDuration>0?exposure(item,stats,hw,battery,true):null;
            if(!cost.fits(used,battery)||(early!=null&&!early.fits(earlyUsed,battery))){
                // A weaker timing heuristic cannot replace rejected capacity evidence.
                domains.add(domain(item));
                continue;
            }
            result.add(item);
            if(conflict(result,null)!=null){result.remove(result.size()-1);continue;}
            domains.add(domain(item));
            cpuTuned|=cpu;
            used.above+=cost.above;
            used.missing+=cost.missing;
            if(early!=null){earlyUsed.above+=early.above;earlyUsed.missing+=early.missing;}
        }
        // Run the same whole-profile planner before display and again on save.
        if(!result.isEmpty()){
            Map<String,String> values=new LinkedHashMap<>();
            for(Item item:result)values.put(item.key,item.after);
            ProfilePlanner.Review review=ProfilePlanner.review(hw,TuningProfile.create("Advisor","local",values));
            if(!review.blocked.isEmpty()||review.changes.size()!=values.size())result.clear();
        }
        result.sort(Comparator.comparingInt(candidates::indexOf));
        return result;
    }

    static String conflict(List<Item> items,TuningProfile existing){
        Map<String,String> values=existing==null?new LinkedHashMap<>():new LinkedHashMap<>(existing.values);
        Set<String> selected=new HashSet<>();
        SessionRecommendations.Direction direction=null;
        for(Item item:items){
            if(item.limit!=null){
                if(direction!=null&&direction!=item.limit.direction)
                    return "Choose either performance or efficiency limits.";
                direction=item.limit.direction;
            }
            if(!selected.add(item.key))return "Duplicate setting. Reopen the session.";
            values.put(item.key,item.after);
        }
        if(values.size()>TuningProfile.MAX_SETTINGS)return "A profile holds up to "+TuningProfile.MAX_SETTINGS+" settings.";
        try{ProfileDraft.validatePairs(values);}
        catch(IllegalArgumentException e){return e.getMessage();}
        boolean mask=false,cpu=false;
        for(String key:values.keySet()){
            Page page=TuningProfile.page(key);
            if(page==Page.CPUSET&&key.contains("/top-app/"))mask=true;
            if(page==Page.CPU||page==Page.GOVERNOR||page==Page.UCLAMP)cpu=true;
            if(page==Page.UCLAMP&&key.endsWith(".min")){
                String max=values.get(key.substring(0,key.length()-3)+"max");
                if(max!=null&&!UclampTransaction.compatible(values.get(key),max))return "Top-app minimum exceeds the selected maximum.";
            }
            if(page!=Page.GOVERNOR)continue;
            String dir=key.substring(0,key.lastIndexOf('/'));
            String policy=dir.substring(0,dir.lastIndexOf('/'));
            String governor=values.get(policy+"/scaling_governor");
            if(governor!=null&&!dir.endsWith("/"+governor))return "The selected governor does not support these tunables.";
            if(!dir.endsWith("/walt")||!(key.endsWith("/hispeed_freq")||key.endsWith("/rtg_boost_freq")))continue;
            String high=values.get(policy+"/scaling_max_freq"),low=values.get(policy+"/scaling_min_freq");
            long target=Long.parseLong(values.get(key));
            if(target>0&&((high!=null&&target>Long.parseLong(high))||(low!=null&&target<Long.parseLong(low)))){
                String name=policy.substring(policy.lastIndexOf("policy")+6);
                String field=key.endsWith("/hispeed_freq")?"WALT hispeed":"RTG boost";
                return "Policy "+name+" · "+field+" conflicts with the CPU limits.";
            }
        }
        // Restricting the available CPUs changes the workload distribution used by the model.
        if(mask&&cpu&&(selected.stream().anyMatch(k->TuningProfile.page(k)==Page.CPUSET)
                ||items.stream().anyMatch(i->TuningProfile.page(i.key)==Page.CPU||TuningProfile.page(i.key)==Page.GOVERNOR||TuningProfile.page(i.key)==Page.UCLAMP)))
            return "A top-app cpuset change redistributes load. Test it separately from CPU tuning.";
        return null;
    }

    static EnumSet<Page> pages(List<Item> selected,TuningProfile existing){
        EnumSet<Page> pages=existing==null?EnumSet.noneOf(Page.class):existing.pages();
        for(Item item:selected)pages.add(TuningProfile.page(item.key));
        if(pages.contains(Page.CPUSET)||pages.contains(Page.UCLAMP)||pages.contains(Page.GOVERNOR))pages.add(Page.CPU);
        return pages;
    }

    private static boolean affectsCompute(Page page){
        return page==Page.CPU||page==Page.GOVERNOR||page==Page.GPU||page==Page.CPUSET||page==Page.UCLAMP;
    }

    /** Prepare only the reviewed targets. No stored profile or assignment is involved. */
    List<RootController.BatchItem> applyChanges(List<Item> selected,String device,HardwareSnapshot hw){
        TuningProfile targets=profile(selected,null,"Advisor",device,hw);
        ProfilePlanner.Review review=ProfilePlanner.review(hw,targets);
        if(!review.blocked.isEmpty()||review.changes.size()!=selected.size())
            throw new IllegalArgumentException("Settings changed. Review again.");
        for(RootController.BatchItem change:review.changes){
            if(!change.requested.equals(targets.values.get(change.key)))
                throw new IllegalArgumentException("The requested value changed. Review again.");
            if(change.key.startsWith(com.hydra.kernelmanager.root.GpuLimitTransaction.PATH+"/")
                    &&change.key.endsWith("_freq")&&RootController.batchGpuWarningRequired(hw,Long.parseLong(change.requested)))
                throw new IllegalArgumentException("GPU frequency exceeds the reported limit.");
        }
        return review.changes;
    }

    TuningProfile profile(List<Item> selected,TuningProfile existing,String name,String device,HardwareSnapshot hw){
        if(selected.isEmpty())throw new IllegalArgumentException("Choose a setting first.");
        if(existing!=null&&!device.equals(existing.device))throw new IllegalArgumentException("Profile belongs to a different device.");
        String issue=conflict(selected,existing);
        if(issue!=null)throw new IllegalArgumentException(issue);
        List<SessionRecommendations.Trial> limits=new ArrayList<>();
        Map<String,String> values=existing==null?new LinkedHashMap<>():new LinkedHashMap<>(existing.values);
        for(Item item:selected){
            boolean found=false;
            for(Item fresh:items)if(BatchAnalysis.same(item,fresh)){found=true;break;}
            if(!found||!item.before.equals(RootController.batchValue(hw,item.key)))
                throw new IllegalArgumentException(item.label+" changed. Review again.");
            if(item.limit!=null)limits.add(item.limit);
            values.put(item.key,item.after);
        }
        // A saved profile can introduce additional caps or governor changes that
        // were never part of the measured baseline. Do not bypass the joint check.
        if(existing!=null&&selected.stream().anyMatch(i->affectsCompute(TuningProfile.page(i.key)))){
            for(Map.Entry<String,String> entry:existing.values.entrySet()){
                String key=entry.getKey();
                if(!affectsCompute(TuningProfile.page(key))||selected.stream().anyMatch(i->key.equals(i.key)))continue;
                if(!entry.getValue().equals(RootController.batchValue(hw,key)))
                    throw new IllegalArgumentException("This profile changes other CPU or GPU settings. Save a new profile for this plan.");
            }
        }
        if(!limits.isEmpty())AdvisorTrialProfile.createSelected(name,device,limits,hw);
        TuningProfile profile=existing==null?TuningProfile.create(name,device,values):
                new TuningProfile(existing.id,existing.name,device,values);
        ProfilePlanner.Review review=ProfilePlanner.review(hw,profile);
        if(!review.blocked.isEmpty()||review.changes.size()+review.unchanged.size()!=values.size())
            throw new IllegalArgumentException("The combined profile failed hardware checks. Review the selected settings.");
        return profile;
    }
}
