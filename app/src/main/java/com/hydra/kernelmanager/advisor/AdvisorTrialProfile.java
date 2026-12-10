// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.ProfilePlanner;
import com.hydra.kernelmanager.root.RootController;
import java.util.Collections;

/** Builds exactly one reviewed typed setting after fresh discovery. No writes or storage. */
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
        if(!matches(reviewed,fresh)||snapshot==null
                ||!Long.toString(reviewed.expected).equals(RootController.batchValue(snapshot,reviewed.key)))
            throw new IllegalArgumentException("Recommendation changed. Review again.");
        TuningProfile profile=TuningProfile.create(name,device,
                Collections.singletonMap(fresh.key,Long.toString(fresh.requested)));
        ProfilePlanner.Review validation=ProfilePlanner.review(snapshot,profile);
        if(!validation.blocked.isEmpty()||validation.changes.size()!=1||!validation.unchanged.isEmpty())
            throw new IllegalArgumentException("Profile is not compatible with the current kernel settings");
        return profile;
    }
}
