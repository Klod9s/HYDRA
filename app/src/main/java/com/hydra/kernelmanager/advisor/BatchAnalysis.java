// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.HardwareSnapshot.Page;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.RootController;
import java.util.*;

/** Multi-recording plan: never average away a bottleneck. Every setting must
 * survive each original united plan. Only a less restrictive lower frequency
 * maximum may differ; the complete resolved plan is checked again per recording. */
final class BatchAnalysis {
    static final int MIN=2,MAX=6;
    final List<SessionStatistics> sessions;
    final List<KernelRecord> records;
    final List<String> names;
    BatchAnalysis(List<SessionStatistics> sessions,List<KernelRecord> records,List<String> names){
        if(sessions.size()<MIN||sessions.size()>MAX||records.size()!=sessions.size()||names.size()!=sessions.size())
            throw new IllegalArgumentException("Choose 2–6 recordings.");
        this.sessions=Collections.unmodifiableList(new ArrayList<>(sessions));
        this.records=Collections.unmodifiableList(new ArrayList<>(records));
        this.names=Collections.unmodifiableList(new ArrayList<>(names));
    }
    BatchAnalysis refreshed(List<KernelRecord> current){
        if(current.size()!=records.size())throw new IllegalArgumentException("Recording boundaries unavailable.");
        for(int i=0;i<records.size();i++){
            KernelRecord old=records.get(i),fresh=current.get(i);
            if(!fresh.comparable()||!old.start.equals(fresh.start)||!old.stop.equals(fresh.stop))
                throw new IllegalArgumentException("Recording "+(i+1)+": original boundaries or current settings unavailable. Reopen the batch.");
        }
        return new BatchAnalysis(sessions,current,names);
    }
    private static Map<String,String> settings(Map<String,String> raw){
        Map<String,String> out=new TreeMap<>();
        for(Map.Entry<String,String> e:raw.entrySet())if(e.getKey().startsWith("/"))out.put(e.getKey(),e.getValue());
        return out;
    }
    List<String> blockers(SessionRecommendations.Identity identity){
        return blockers(identity,false);
    }
    List<String> blockers(SessionRecommendations.Identity identity,boolean optimize){
        List<String> errors=new ArrayList<>();
        Set<String> ids=new HashSet<>();
        Map<String,String> baseline=Collections.emptyMap(),live=Collections.emptyMap();
        for(KernelRecord r:records)if(r.comparable()){baseline=settings(r.start);live=settings(r.live);break;}
        for(int i=0;i<sessions.size();i++){
            String prefix="Recording "+(i+1)+": ";
            SessionStatistics s=sessions.get(i);KernelRecord r=records.get(i);
            String id=s.session.metadata.get("Meta HYDRA recording");
            if(!KernelRecord.validId(id)||!ids.add(id))errors.add(prefix+"Missing or duplicate local recording identity.");
            if(identity==null||!identity.matches(s.session.metadata))errors.add(prefix+"Device, ROM or kernel does not match.");
            if(!r.comparable())errors.add(prefix+"Paired local kernel snapshots and current readings are required.");
            else if(!baseline.equals(settings(r.start))||!baseline.equals(settings(r.stop)))
                errors.add(prefix+"Kernel settings differ across recordings or at a recording boundary.");
            else if(!live.equals(settings(r.live)))errors.add(prefix+"Current readings are inconsistent.");
            SessionStatistics.Metric thermal=s.metrics.get("Thermal Status");
            if(s.thermal.peak>=4)errors.add(prefix+ThermalEvidence.COOL);
            else if(optimize){
                if(!s.thermal.eligible(s))errors.add(prefix+"Insufficient thermal pressure or coverage.");
            }else if(thermal==null||thermal.coverage<.8||thermal.min<0||thermal.max>2
                    ||SessionRecommendations.has(s,SessionFindings.Kind.THERMAL_PRESSURE)
                    ||SessionRecommendations.has(s,SessionFindings.Kind.THERMAL_DEGRADATION))
                errors.add(prefix+"Reliable low thermal status is required.");
            if(s.sustainedPositivePower!=sessions.get(0).sustainedPositivePower)
                errors.add(prefix+"Possible charging state differs; use matched conditions.");
            // Pairwise checks also catch differences that a comparison to only the
            // first recording could miss (e.g. duration spread).
            for(int j=0;j<i;j++){
                SessionComparison comparison=SessionComparison.assess(sessions.get(j),s);
                if(!comparison.performanceComparable)
                    errors.add(prefix+"Compared with "+(j+1)+": "+String.join(" ",comparison.blockers));
                else if(comparison.durationMatch!=SessionComparison.DurationMatch.HIGH)
                    errors.add(prefix+"Compared with "+(j+1)+": Use similar recording lengths (within 20%).");
            }
        }
        return errors;
    }
    EnumSet<Page> pages(SessionRecommendations.Identity identity,SessionRecommendations.Objective objective){
        EnumSet<Page> pages=EnumSet.noneOf(Page.class);
        for(int i=0;i<sessions.size();i++){
            SessionStatistics s=sessions.get(i);
            pages.addAll(SessionRecommendations.pages(s,identity,objective));
            pages.addAll(KernelTrials.pages(s,identity,records.get(i),objective));
            SchedulingAdvice.addPages(pages,s);
        }
        return pages;
    }
    static boolean sameControl(AdvisorPlan.Item a,AdvisorPlan.Item b){
        if(!a.key.equals(b.key)||!a.before.equals(b.before)||!a.label.equals(b.label))return false;
        if(a.limit==null||b.limit==null)return a.limit==null&&b.limit==null;
        return a.limit.direction==b.limit.direction&&a.limit.targetLabel.equals(b.limit.targetLabel)
                &&a.limit.expected==b.limit.expected;
    }
    static boolean same(AdvisorPlan.Item a,AdvisorPlan.Item b){
        return sameControl(a,b)&&a.after.equals(b.after);
    }
    private static boolean lowerMaximum(AdvisorPlan.Item item){
        if(item.limit==null||item.limit.clamp()||item.limit.direction!=SessionRecommendations.Direction.LOWER
                ||item.limit.unusedHeadroom||item.limit.requested<=0||item.limit.requested>=item.limit.expected)return false;
        Page page=TuningProfile.page(item.key);
        return page==Page.CPU&&item.key.endsWith("/scaling_max_freq")
                ||page==Page.GPU&&item.key.endsWith("/max_freq");
    }
    static boolean relaxable(AdvisorPlan.Item a,AdvisorPlan.Item b){
        return sameControl(a,b)&&lowerMaximum(a)&&lowerMaximum(b);
    }
    /** Choose an actual supported target from one original plan, not an average.
     * All original plans use the same hardware snapshot. A lower cap that is
     * higher than another lower cap cannot increase its modeled demand exposure. */
    static List<AdvisorPlan.Item> common(List<List<AdvisorPlan.Item>> plans){
        List<AdvisorPlan.Item> result=new ArrayList<>();
        if(plans.isEmpty())return result;
        for(AdvisorPlan.Item first:plans.get(0)){
            AdvisorPlan.Item chosen=first;
            boolean supported=true;
            for(int i=1;i<plans.size();i++){
                AdvisorPlan.Item other=null;
                for(AdvisorPlan.Item item:plans.get(i))if(sameControl(chosen,item)){other=item;break;}
                if(other==null){supported=false;break;}
                if(same(chosen,other))continue;
                if(!relaxable(chosen,other)){supported=false;break;}
                if(other.limit.requested>chosen.limit.requested)chosen=other;
            }
            if(supported)result.add(chosen);
        }
        return result;
    }
    Plan assess(SessionRecommendations.Identity identity,SessionRecommendations.Objective objective,HardwareSnapshot hw){
        return assess(identity,objective,hw,false);
    }
    Plan assess(SessionRecommendations.Identity identity,SessionRecommendations.Objective objective,HardwareSnapshot hw,boolean optimize){
        List<String> errors=blockers(identity,optimize);
        if(!errors.isEmpty())return new Plan(Collections.emptyList(),errors,Collections.emptyList());
        List<AdvisorPlan> plans=new ArrayList<>();
        List<List<AdvisorPlan.Item>> candidates=new ArrayList<>();
        for(int i=0;i<sessions.size();i++){
            AdvisorPlan p=new AdvisorPlan(sessions.get(i),identity,records.get(i),objective,hw,optimize);
            plans.add(p);candidates.add(p.items);
        }
        List<AdvisorPlan.Item> common=common(candidates);
        Map<String,String> withheld=new LinkedHashMap<>();
        for(int i=0;i<plans.size();i++){
            for(AdvisorPlan.Item item:plans.get(i).items)
                if(common.stream().noneMatch(accepted->sameControl(item,accepted)))
                    withheld.putIfAbsent(item.key,item.label+": No compatible target supported by every united plan.");
            for(String reason:plans.get(i).retained)
                withheld.putIfAbsent(reason,reason);
        }
        Set<String> evidence=new LinkedHashSet<>(withheld.values());
        for(int i=0;i<plans.size();i++){
            AdvisorPlan p=plans.get(i);
            if(p.items.isEmpty())evidence.add("Recording "+(i+1)+": "+p.frequencies.message);
            if(optimize){
                SessionStatistics session=sessions.get(i);
                evidence.add("Recording "+(i+1)+": "+session.thermal.details(session));
                evidence.addAll(p.frequencies.skipped);
                continue;
            }
            if(!SessionRecommendations.canEvaluateDischarge(sessions.get(i)))
                evidence.add("Power: "+SessionRecommendations.powerCaveat(sessions.get(i)));
            KernelReview review=new KernelReview(records.get(i),objective,p.frequencies,p.extra,p.scheduling.clamp,hw);
            evidence.addAll(review.keep);evidence.addAll(review.missing);
            evidence.addAll(p.extra.notes);evidence.addAll(p.scheduling.checks);
        }
        // Re-run the SAME joint decision and whole-profile validation against
        // every recording, using the actual final targets, not individual votes.
        List<AdvisorPlan> validated=new ArrayList<>();
        if(!common.isEmpty()){
            for(int i=0;i<plans.size();i++){
                try{validated.add(plans.get(i).forBatch(common,sessions.get(i),objective,hw));}
                catch(IllegalArgumentException invalid){
                    common.clear();validated.clear();
                    evidence.add("Recording "+(i+1)+": combined profile withheld. "+invalid.getMessage());
                    break;
                }
            }
        }
        return new Plan(validated,new ArrayList<>(evidence),common);
    }
    static final class Plan {
        final List<AdvisorPlan> plans;
        final List<String> notes;
        final List<AdvisorPlan.Item> items;
        Plan(List<AdvisorPlan> plans,List<String> notes,List<AdvisorPlan.Item> items){
            this.plans=Collections.unmodifiableList(new ArrayList<>(plans));
            this.notes=Collections.unmodifiableList(new ArrayList<>(notes));
            this.items=Collections.unmodifiableList(new ArrayList<>(items));
        }
        String details(AdvisorPlan.Item item){
            StringBuilder detail=new StringBuilder("United trial · "+plans.size()+" recordings\n"+item.key
                    +"\n"+item.transition());
            for(int i=0;i<plans.size();i++){
                for(AdvisorPlan.Item candidate:plans.get(i).items){
                    if(!same(item,candidate))continue;
                    detail.append("\n\nRecording ").append(i+1).append(": ");
                    if(candidate.limit!=null)detail.append(candidate.limit.confidence==SessionRecommendations.Confidence.STRONG_EVIDENCE
                            ?"Strong evidence. ":"Moderate evidence. ");
                    else detail.append("Experimental evidence. ");
                    detail.append(candidate.reason);
                    break;
                }
            }
            return detail.toString();
        }
        private void requireCommon(List<AdvisorPlan.Item> selected){
            if(selected.isEmpty()||plans.isEmpty())throw new IllegalArgumentException("No common plan. Reopen the batch.");
            for(AdvisorPlan.Item item:selected)
                if(items.stream().noneMatch(candidate->same(item,candidate)))
                    throw new IllegalArgumentException(item.label+" no longer agrees across recordings. Review again.");
        }
        TuningProfile profile(List<AdvisorPlan.Item> selected,TuningProfile existing,String name,String device,HardwareSnapshot hw){
            requireCommon(selected);
            // Additional saved changes (including memory or I/O) were not part of
            // the united plan. Preserve them only if they match the current state.
            if(existing!=null)for(Map.Entry<String,String> entry:existing.values.entrySet()){
                if(selected.stream().anyMatch(i->i.key.equals(entry.getKey())))continue;
                if(!entry.getValue().equals(RootController.batchValue(hw,entry.getKey())))
                    throw new IllegalArgumentException("Existing profile changes unreviewed settings. Save a new profile instead.");
            }
            TuningProfile result=null;
            for(AdvisorPlan p:plans){
                TuningProfile checked=p.profile(selected,existing,name,device,hw);
                if(result==null)result=checked;
                else if(!result.values.equals(checked.values))throw new IllegalArgumentException("Combined profile no longer agrees.");
            }
            return result;
        }
        List<RootController.BatchItem> applyChanges(List<AdvisorPlan.Item> selected,String device,HardwareSnapshot hw){
            requireCommon(selected);
            List<RootController.BatchItem> result=null;
            for(AdvisorPlan p:plans){
                List<RootController.BatchItem> checked=p.applyChanges(selected,device,hw);
                if(result==null)result=checked;
            }
            return result;
        }
    }
}
