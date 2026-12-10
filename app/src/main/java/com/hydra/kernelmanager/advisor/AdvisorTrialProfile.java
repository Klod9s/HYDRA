// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.ProfilePlanner;
import com.hydra.kernelmanager.root.RootController;
import java.util.*;

/** Builds a reviewed, typed selection after fresh discovery. No writes or storage. */
final class AdvisorTrialProfile {
    private AdvisorTrialProfile(){}
    static boolean matches(SessionRecommendations.Trial reviewed,SessionRecommendations.Trial fresh){
        return reviewed!=null&&fresh!=null&&reviewed.key.equals(fresh.key)
                &&reviewed.expected==fresh.expected&&reviewed.requested==fresh.requested
                &&reviewed.targetLabel.equals(fresh.targetLabel)&&reviewed.direction==fresh.direction;
    }
    /** Resolve the user's selected trial after fresh discovery, regardless of list order. */
    static SessionRecommendations.Trial findMatching(SessionRecommendations.Trial reviewed,
            java.util.List<SessionRecommendations.Trial> fresh){
        for(SessionRecommendations.Trial candidate:fresh)if(matches(reviewed,candidate))return candidate;
        return null;
    }
    static TuningProfile create(String name,String device,SessionRecommendations.Trial reviewed,
            SessionRecommendations.Trial fresh,HardwareSnapshot snapshot){
        return createSelected(name,device,Collections.singletonList(reviewed),Collections.singletonList(fresh),snapshot);
    }
    static TuningProfile createSelected(String name,String device,List<SessionRecommendations.Trial> reviewed,
            List<SessionRecommendations.Trial> fresh,HardwareSnapshot snapshot){
        if(snapshot==null||reviewed==null||fresh==null||reviewed.isEmpty()||reviewed.size()>TuningProfile.MAX_SETTINGS)
            throw new IllegalArgumentException("Select compatible recommendations first");
        Map<String,String> values=new LinkedHashMap<>();
        SessionRecommendations.Direction direction=null;
        for(SessionRecommendations.Trial item:reviewed){
            SessionRecommendations.Trial candidate=findMatching(item,fresh);
            if(candidate==null||!Long.toString(item.expected).equals(RootController.batchValue(snapshot,item.key)))
                throw new IllegalArgumentException("Recommendation changed. Review again.");
            if(direction!=null&&direction!=item.direction)
                throw new IllegalArgumentException("Do not combine efficiency and performance trials");
            direction=item.direction;
            if(values.put(item.key,Long.toString(candidate.requested))!=null)
                throw new IllegalArgumentException("Duplicate setting in selection");
        }
        TuningProfile profile=TuningProfile.create(name,device,values);
        ProfilePlanner.Review validation=ProfilePlanner.review(snapshot,profile);
        if(!validation.blocked.isEmpty()||validation.changes.size()!=values.size()||!validation.unchanged.isEmpty())
            throw new IllegalArgumentException("Selected profile is not compatible with current kernel settings");
        return profile;
    }

}
