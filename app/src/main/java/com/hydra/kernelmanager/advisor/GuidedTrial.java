// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.SystemTuningTransaction;
import com.hydra.kernelmanager.root.UclampTransaction;
import java.util.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.Objective;

/** Immutable trial intent. Historical checks deliberately ignore the current idle configuration. */
final class GuidedTrial {
    final String file,recording;
    final long modified,size,started;
    final double duration;
    final Objective objective;
    final TuningProfile profile;

    GuidedTrial(String file,long modified,long size,String recording,long started,double duration,Objective objective,TuningProfile profile){
        if(!Double.isFinite(duration)||duration<120||!KernelRecord.validId(recording)||modified<0||size<=0||started<modified||file.isEmpty()||file.contains("\n"))
            throw new IllegalArgumentException("Invalid trial baseline");
        this.file=file;this.modified=modified;this.size=size;this.recording=recording;
        this.duration=duration;this.started=started;this.objective=objective;this.profile=profile;
    }
    String encode(){
        return String.join("\n","A8-1",file,Long.toString(modified),Long.toString(size),recording,
                Long.toString(started),Double.toString(duration),objective.name(),profile.encodeStored());
    }
    static GuidedTrial decode(String raw){
        String[] fields=raw.split("\n",-1);
        if(fields.length!=9||!"A8-1".equals(fields[0]))throw new IllegalArgumentException("Unknown trial");
        return new GuidedTrial(fields[1],Long.parseLong(fields[2]),Long.parseLong(fields[3]),fields[4],
                Long.parseLong(fields[5]),Double.parseDouble(fields[6]),Objective.valueOf(fields[7]),TuningProfile.decodeStored(fields[8]));
    }
    boolean eligible(String id,long time){return time>started&&!file.equals(id);}
    static String id(SessionStatistics stats){return stats.session.metadata.get("Meta HYDRA recording");}

    static String recordingWarning(SessionStatistics baseline){
        // The same comparability gates as the final verdict, checked before asking for another run.
        SessionComparison check=SessionComparison.assess(baseline,baseline);
        if(!check.blockers.isEmpty())return check.blockers.get(0);
        if(!check.powerBlockers.isEmpty())return check.powerBlockers.get(0);
        if(check.verdict.status==TuningVerdict.Status.INCONCLUSIVE)
            return "Use a cool baseline with frame intervals and thermal readings.";
        return null;
    }

    private static String value(String key,String raw){
        if(raw==null)return null;
        if(key.endsWith("/scheduler"))return SystemTuningTransaction.scheduler(raw).current;
        UclampTransaction.Setting setting=TuningProfile.clamp(key.substring(key.lastIndexOf('/')+1));
        return setting==null?raw:UclampTransaction.normalize(setting,raw);
    }
    static String baselineIssue(KernelRecord base,TuningProfile profile){
        if(!base.paired)return "A baseline with both kernel readings is required.";
        boolean changed=false;
        for(String key:base.keys())if(base.boundaryDiffers(key))
            return "Baseline changed during recording · "+key;
        for(Map.Entry<String,String> entry:profile.values.entrySet()){
            String key=entry.getKey(),before=value(key,base.start.get(key));
            if(before==null||before.isEmpty())return "Baseline lacks a reading for "+key;
            if(!before.equals(entry.getValue()))changed=true;
        }
        return changed?null:"The profile matches the baseline.";
    }
    String check(String first,String second,KernelRecord base,KernelRecord test){
        if(!recording.equals(first))return "The baseline recording has changed.";
        if(!KernelRecord.validId(second)||recording.equals(second))return "Choose a different recording with HYDRA snapshots.";
        String issue=baselineIssue(base,profile);
        if(issue!=null)return issue;
        if(!test.paired)return "Missing or mistimed retest readings. Keep HYDRA connected for the full recording.";
        for(Map.Entry<String,String> entry:profile.values.entrySet()){
            String key=entry.getKey(),expected=entry.getValue();
            if(!expected.equals(value(key,test.start.get(key)))||!expected.equals(value(key,test.stop.get(key))))
                return "Profile mismatch · "+key+" (expected "+expected+")";
        }
        Set<String> keys=new TreeSet<>(base.keys());
        keys.addAll(test.keys());
        keys.removeAll(profile.values.keySet());
        for(String key:keys){
            if(test.boundaryDiffers(key)||!Objects.equals(base.start.get(key),test.start.get(key)))
                return "Another setting changed or was missing · "+key;
        }
        return null;
    }
    String guidance(TuningVerdict.Status status){
        switch(status){
            case REGRESSION:return "Restore the baseline before testing again.";
            case TRADE_OFF:return "Mixed results. Review the losses before keeping this profile.";
            case PERFORMANCE_IMPROVED:
                if(objective==Objective.BATTERY)return "Performance improved. Battery savings remain unconfirmed.";
                break;
            case EFFICIENCY_IMPROVED:
                if(objective==Objective.PERFORMANCE)return "Efficiency improved. A performance gain remains unconfirmed.";
                break;
            case NO_CLEAR_CHANGE:return "Keep the baseline unless a repeat shows a clear gain.";
            default:return "Repeat under matching conditions before deciding.";
        }
        return "This run supports your goal. Repeat the same scene to confirm.";
    }
}
