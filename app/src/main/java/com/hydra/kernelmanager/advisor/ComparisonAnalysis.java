// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.io.*;
import java.util.*;
import static com.hydra.kernelmanager.advisor.TrialHistory.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.Objective;
import static com.hydra.kernelmanager.advisor.TuningVerdict.*;
import static com.hydra.kernelmanager.advisor.SessionComparison.change;

/** History may narrow the freshly validated plan. It never supplies write targets. */
final class ComparisonAnalysis {
    final Run baseline,tuned;
    private final List<Estimate[]> pairs;
    final boolean saved;
    final Map<Map<String,String>,Estimate> model;
    private final Estimate first,last;

    static String blocker(SessionStatistics a,SessionStatistics b,SessionComparison comparison,
                          SessionRecommendations.Identity identity,boolean originals,List<KernelRecord> records){
        if(a.thermal.peak>=4||b.thermal.peak>=4)return ThermalEvidence.COOL;
        if(!comparison.performanceComparable)return String.join(" ",comparison.blockers);
        if(!originals||!identity.matches(a.session.metadata)||!identity.matches(b.session.metadata))
            return "Use original local ONYX sessions to learn settings. Imported or foreign results stay read-only.";
        String left=a.session.metadata.get("Meta HYDRA recording"),right=b.session.metadata.get("Meta HYDRA recording");
        if(!KernelRecord.validId(left)||!KernelRecord.validId(right)||left.equals(right)||records.size()!=2)
            return "Choose two distinct local recordings with HYDRA snapshots and root connected.";
        for(KernelRecord record:records){
            if(!record.comparable())return "Connect root and use recordings with start and stop snapshots.";
            if(!KernelRecord.settings(record.start).equals(KernelRecord.settings(record.stop)))
                return "Settings changed during a recording. Repeat it with one configuration.";
        }
        if(a.sustainedPositivePower!=b.sustainedPositivePower)
            return "Power conditions differ. Repeat both runs unplugged before learning settings.";
        if(!a.thermal.reliable(a)||!b.thermal.reliable(b))
            return "Thermal coverage is limited. Record Android thermal status to evaluate another step.";
        return null;
    }

    static ComparisonAnalysis learn(File dir,SessionStatistics a,SessionStatistics b,List<KernelRecord> records){
        long now=System.currentTimeMillis();
        Run first=new Run(a,records.get(0),now),last=new Run(b,records.get(1),now);
        // Keep unmatched pairs available for inspecting settings without recording a trial.
        if(SessionComparison.durationMatch(first.duration,last.duration)!=SessionComparison.DurationMatch.HIGH)
            return new ComparisonAnalysis(first,last,new TrialHistory(),false);
        try{return new ComparisonAnalysis(first,last,TrialHistory.remember(dir,first,last),true);}
        catch(IOException|SecurityException unavailable){
            TrialHistory temporary=new TrialHistory();
            temporary.add(first);temporary.add(last);
            return new ComparisonAnalysis(first,last,temporary,false);
        }
    }
    ComparisonAnalysis(Run a,Run b,TrialHistory history,boolean saved){
        baseline=a;tuned=b;this.saved=saved;
        first=new Estimate(Collections.singletonList(a));last=new Estimate(Collections.singletonList(b));
        model=history.estimates(b);
        pairs=a.settings.equals(b.settings)?Collections.emptyList():history.otherApps(b,a.settings,b.settings);
    }

    static final class Decision {
        final String summary;
        final boolean proceed;
        final List<String> notes;
        Decision(String summary,boolean proceed,List<String> notes){
            this.summary=summary;this.proceed=proceed;this.notes=notes;
        }
    }

    /** Use the comparison's practical thresholds. Performance can trade power
     * for speed, but no goal silently accepts a measured pacing regression. */
    enum Outcome { BETTER, WORSE, LEVEL, TRADE }
    static Outcome outcome(Estimate a,Estimate b,Objective goal,boolean thermal){
        double fps=change(a.fps,b.fps),low=change(a.low,b.low),worst=change(a.worst,b.worst);
        double watts=change(a.watts,b.watts),energy=change(a.energy,b.energy),heat=b.hot-a.hot;
        boolean loss=fps<=-FPS_THRESHOLD||low<=-LOW_THRESHOLD||worst<=-WORST_LOW_THRESHOLD;
        boolean gain=fps>=FPS_THRESHOLD||low>=LOW_THRESHOLD||worst>=WORST_LOW_THRESHOLD;
        boolean saves=energy<=-ENERGY_THRESHOLD||watts<=-ENERGY_THRESHOLD;
        boolean costs=energy>=ENERGY_THRESHOLD||watts>=ENERGY_THRESHOLD;
        if(loss||heat>=10||(b.severe&&!a.severe))return Outcome.WORSE;
        if(thermal)return heat<=-10||(a.severe&&!b.severe)?Outcome.BETTER:Outcome.LEVEL;
        if(goal==Objective.PERFORMANCE&&gain)return Outcome.BETTER;
        if(costs)return gain||saves?Outcome.TRADE:Outcome.WORSE;
        if(saves||heat<=-10||(gain&&goal!=Objective.BATTERY))return Outcome.BETTER;
        return Outcome.LEVEL;
    }

    private static String measured(Estimate e){
        return String.format(Locale.US,"%d run%s · %.1f FPS",e.count,e.count==1?"":"s",e.fps)
                +(Double.isFinite(e.low)?String.format(Locale.US," · %.1f low",e.low):"")
                +(Double.isFinite(e.watts)?String.format(Locale.US," · %.2f W",e.watts):"")
                +(Double.isFinite(e.energy)?String.format(Locale.US," · %.1f mJ/frame",e.energy):"")
                +String.format(Locale.US," · %.0f%% elevated",e.hot);
    }
    private static void temperatures(List<String> notes,Estimate a,Estimate b){
        List<String> changes=new ArrayList<>();
        for(int i=0;i<SENSORS.size();i++){
            double delta=b.temperatures[i]-a.temperatures[i];
            if(!Double.isFinite(delta))continue;
            String label=SENSORS.get(i).replace(" Temperature","");
            changes.add(String.format(Locale.US,"%s %+.1f°C",label.equals("Temperature")?"Battery":label,delta));
        }
        if(!changes.isEmpty())notes.add("Mean temperature change · "+String.join(", ",changes)
                +". Starting temperature and cooling can affect these readings.");
    }
    private static void differences(List<String> notes,Map<String,String> from,Map<String,String> to){
        Set<String> keys=new TreeSet<>(from.keySet());keys.addAll(to.keySet());
        for(String key:keys)if(!Objects.equals(from.get(key),to.get(key))){
            String label=key;
            if(key.endsWith("/scaling_max_freq")||key.endsWith("/max_freq")){
                String path=key.substring(0,key.lastIndexOf('/'));
                label=path.substring(path.lastIndexOf('/')+1)+" max";
                if(key.endsWith("/max_freq"))label=path+" max";
                else if(label.equals("cpufreq max"))label=path+" max";
            }
            notes.add(label+" · "+display(key,from.get(key))+" → "+display(key,to.get(key)));
        }
    }
    private static String display(String key,String value){
        if(value==null)return "unknown";
        if(key.endsWith("/scaling_max_freq")||key.endsWith("/max_freq")){
            try{return String.format(Locale.US,"%.1f MHz",Long.parseLong(value)/(key.endsWith("/scaling_max_freq")?1e3:1e6));}
            catch(NumberFormatException ignored){return value;}
        }
        return value;
    }

    Decision decide(Objective goal,boolean thermal){
        List<String> notes=new ArrayList<>();
        Estimate a=model.get(first.settings),b=model.get(last.settings);
        boolean same=first.settings.equals(last.settings);
        notes.add("Baseline · "+measured(first));
        notes.add("Tuned · "+measured(last));
        if(!Double.isFinite(first.low)||!Double.isFinite(last.low)||!Double.isFinite(first.worst)||!Double.isFinite(last.worst))
            notes.add("Frame pacing is only partly measured. Confirm with frame capture.");
        if(!Double.isFinite(first.energy)||!Double.isFinite(last.energy))
            notes.add("Energy savings are unverified. Repeat unplugged with power readings.");
        if(!same){
            notes.add("Recorded changes · Baseline → tuned");
            differences(notes,first.settings,last.settings);
        }
        if(SessionComparison.durationMatch(baseline.duration,tuned.duration)!=SessionComparison.DurationMatch.HIGH)
            return new Decision("This pair is for review only. To suggest another change, Hydra needs runs that match in length by at least 80%.",false,notes);
        if(!saved)notes.add("History unavailable. Using this pair only.");
        if(!baseline.comparable(tuned)||a==null||b==null)
            return new Decision("Upper FPS ranges differ. Match the scene and FPS cap before another step.",false,notes);
        notes.add(model.size()+" measured configurations for this workload. Repeated runs use medians.");
        if(a.count>1)notes.add("Baseline median · "+measured(a));
        if(!same&&b.count>1)notes.add("Tuned median · "+measured(b));
        temperatures(notes,same?first:a,same?last:b);
        if(!same){
            int better=0,worse=0;
            for(Estimate[] pair:pairs){
                Outcome result=outcome(pair[0],pair[1],goal,thermal);
                if(result==Outcome.BETTER)better++;
                if(result==Outcome.WORSE||result==Outcome.TRADE)worse++;
            }
            if(!pairs.isEmpty())notes.add("Same change in "+pairs.size()+" other apps · "+better+" improved, "+worse+" showed losses or trade-offs.");
            if(worse>0)notes.add("Keep this trial app-specific. Results differ in other workloads.");
        }
        Outcome pair=outcome(first,last,goal,thermal);
        if(same&&(pair!=Outcome.LEVEL||outcome(last,first,goal,thermal)!=Outcome.LEVEL))
            return new Decision("The same settings produced different results. Repeat the scene to check variability.",false,notes);
        Outcome trend=outcome(a,b,goal,thermal);
        if(pair==Outcome.WORSE||trend==Outcome.WORSE){
            if(outcome(last,first,goal,thermal)==Outcome.WORSE||trend==Outcome.BETTER||pair==Outcome.BETTER)
                return new Decision("Results conflict. Repeat both settings before changing another limit.",false,notes);
            return new Decision("Tuned settings lost ground. Recheck the baseline before going further.",false,notes);
        }
        if(pair==Outcome.TRADE||trend==Outcome.TRADE)
            return new Decision("The gain came with a cost. Repeat the trial or select a different goal.",false,notes);
        Estimate best=b;
        for(Estimate candidate:model.values()){
            if(candidate==b||candidate.severe||outcome(b,candidate,goal,thermal)!=Outcome.BETTER
                    ||outcome(a,candidate,goal,thermal)==Outcome.WORSE)continue;
            if(outcome(best,candidate,goal,thermal)==Outcome.BETTER)best=candidate;
        }
        if(best!=b){
            notes.add("Tuned → earlier candidate · "+measured(best));
            differences(notes,b.settings,best.settings);
            return new Decision("An earlier configuration measured better. Retest it before another step.",false,notes);
        }
        if(!same&&trend==Outcome.LEVEL&&pair==Outcome.LEVEL&&a.count>=2&&b.count>=2
                &&(thermal||goal==Objective.PERFORMANCE||Double.isFinite(a.energy)&&Double.isFinite(b.energy)))
            return new Decision("Repeated runs show no meaningful gain. Keep the current limits for this workload.",false,notes);
        if(!same&&trend==Outcome.BETTER&&pair==Outcome.BETTER)
            notes.add("Tuned leads the baseline for this goal. Repeat to confirm.");
        if(!thermal&&goal==Objective.PERFORMANCE&&change(first.watts,last.watts)>=ENERGY_THRESHOLD)
            notes.add("Higher performance used more power. Watch sustained temperatures.");
        String summary=same?"Matching settings give a repeatability check.":pair==Outcome.BETTER?
                "The tuned run improved for this goal.":"No clear winner yet. Another small trial is optional.";
        return new Decision(summary,true,notes);
    }

    boolean matchesLive(KernelRecord record){
        if(!record.comparable()||!tuned.settings.equals(KernelRecord.settings(record.start))
                ||!tuned.settings.equals(KernelRecord.settings(record.stop)))return false;
        // The global scheduler boost may settle after gameplay. KernelRecord
        // still enforces its scope for every individual candidate.
        for(String key:record.changes){
            if(key.equals("/proc/sys/walt/sched_boost")&&record.live.containsKey(key)
                    &&Objects.equals(tuned.settings.get(key),baseline.settings.get(key)))continue;
            return false;
        }
        return true;
    }
    void validate(KernelRecord record,AdvisorPlan fresh,List<AdvisorPlan.Item> selected,Objective goal,boolean thermal){
        AdvisorPlan.Item candidate=next(fresh.items);
        if(!matchesLive(record)||!decide(goal,thermal).proceed||candidate==null||selected.size()!=1
                ||!candidate.sameTrial(selected.get(0)))
            throw new IllegalArgumentException("Trial settings changed. Analyze the comparison again.");
    }

    /** Earlier winners are suggested for retesting, never replayed automatically. */
    AdvisorPlan.Item next(List<AdvisorPlan.Item> items){
        for(AdvisorPlan.Item item:items){
            if(!item.before.equals(tuned.settings.get(item.key)))continue;
            Map<String,String> target=new TreeMap<>(tuned.settings);
            target.put(item.key,item.after);
            if(!model.containsKey(target))return item;
        }
        return null;
    }
}
