// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.io.File;
import java.io.IOException;
import java.util.*;
import static com.hydra.kernelmanager.advisor.TrialHistory.*;

/** Read-only UI context. Never consulted by planning, selection or apply. */
final class TrialContext {
    static final TrialContext EMPTY=new TrialContext(null,Collections.emptyMap());
    static final String NOTICE="HYDRA can’t detect in-game graphics settings. Retest with the same preset, FPS cap and scene.";
    private final Estimate baseline;
    private final Map<Map<String,String>,Estimate> outcomes;

    private TrialContext(Estimate baseline,Map<Map<String,String>,Estimate> outcomes){
        this.baseline=baseline;
        this.outcomes=outcomes;
    }
    // Called on the recording worker. Opening a recording never votes for a setting.
    static TrialContext read(File dir,SessionStatistics stats,KernelRecord record){
        if(!record.comparable()||!KernelRecord.validId(stats.session.metadata.get("Meta HYDRA recording"))
                ||!KernelRecord.settings(record.start).equals(KernelRecord.settings(record.stop))
                ||stats.mixedApps||stats.mixedFpsSources||stats.session.durationSeconds<120)return EMPTY;
        try{
            long now=System.currentTimeMillis();
            TrialHistory history=TrialHistory.read(dir,now);
            return history.size()<2?EMPTY:match(history,new Run(stats,record,now));
        }catch(IOException|SecurityException unavailable){return EMPTY;}
    }
    static TrialContext match(TrialHistory history,Run current){
        if(!current.similarLoad(current))return EMPTY;
        Map<Map<String,String>,Estimate> outcomes=history.estimates(current);
        Estimate baseline=outcomes.get(current.settings);
        return baseline==null?EMPTY:new TrialContext(baseline,outcomes);
    }
    String note(String key,String before,String after,SessionRecommendations.Objective goal){
        if(baseline==null||!before.equals(baseline.settings.get(key))||before.equals(after))return null;
        Map<String,String> target=new TreeMap<>(baseline.settings);
        target.put(key,after);
        Estimate trial=outcomes.get(target);
        if(trial==null)return null;
        switch(ComparisonAnalysis.outcome(baseline,trial,goal,false)){
            case WORSE:return "Worse results in similar gameplay";
            case TRADE:return "Mixed results in similar gameplay";
            case BETTER:return trial.count>=2&&baseline.count>=2?
                    "Better results across repeat runs":"Better results in a similar run";
            default:return "No clear gain in similar gameplay";
        }
    }
}
