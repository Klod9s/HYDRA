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

    final SessionRecommendations frequencies;
    final KernelTrials extra;
    final SchedulingAdvice scheduling;
    final List<Item> items=new ArrayList<>();

    AdvisorPlan(SessionStatistics stats,SessionRecommendations.Identity identity,KernelRecord record,
                SessionRecommendations.Objective goal,HardwareSnapshot hw){
        frequencies=SessionRecommendations.assess(stats,identity,hw,goal).forRecord(record);
        extra=KernelTrials.assess(stats,identity,record,goal,hw);
        scheduling=SchedulingAdvice.assess(stats,identity,hw,goal);
        if(scheduling.clamp!=null&&!record.allows(scheduling.clamp.key))scheduling.clamp=null;
        // Prefer demand-based limits over alternative tuning knobs for the same policy.
        for(SessionRecommendations.Trial trial:frequencies.displayTrials())items.add(new Item(trial));
        if(scheduling.clamp!=null)items.add(new Item(scheduling.clamp));
        for(KernelTrials.Option option:extra.options)items.add(new Item(option));
    }

    static List<Item> compatible(List<Item> candidates){
        List<Item> result=new ArrayList<>();
        for(Item item:candidates){
            result.add(item);
            if(conflict(result,null)!=null)result.remove(result.size()-1);
        }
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
        if(values.size()>TuningProfile.MAX_SETTINGS)return "A profile holds up to 64 settings.";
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

    TuningProfile profile(List<Item> selected,TuningProfile existing,String name,String device,HardwareSnapshot hw){
        if(selected.isEmpty())throw new IllegalArgumentException("Choose a setting first.");
        if(existing!=null&&!device.equals(existing.device))throw new IllegalArgumentException("Profile belongs to a different device.");
        String issue=conflict(selected,existing);
        if(issue!=null)throw new IllegalArgumentException(issue);
        List<SessionRecommendations.Trial> limits=new ArrayList<>();
        Map<String,String> values=existing==null?new LinkedHashMap<>():new LinkedHashMap<>(existing.values);
        for(Item item:selected){
            boolean found=false;
            for(Item fresh:items)if(item.key.equals(fresh.key)&&item.before.equals(fresh.before)
                    &&item.after.equals(fresh.after)&&item.label.equals(fresh.label)){found=true;break;}
            if(!found||!item.before.equals(RootController.batchValue(hw,item.key)))
                throw new IllegalArgumentException(item.label+" changed. Review again.");
            if(item.limit!=null)limits.add(item.limit);
            values.put(item.key,item.after);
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
