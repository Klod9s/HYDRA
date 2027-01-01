// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.GpuAdapterCatalog;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.profiles.ProfileDraft;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import com.hydra.kernelmanager.root.ProfilePlanner;
import com.hydra.kernelmanager.root.RootController;
import java.util.*;

/** Save the exact reviewed targets, not a transaction against a transient old limit. */
final class AdvisorTrialProfile {
    private AdvisorTrialProfile(){}

    /** Use the same case-insensitive uniqueness rule as ProfileStore. */
    static String suggestName(String appLabel,List<TuningProfile> profiles){
        String base=appLabel==null?"":appLabel.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+"," ").trim();
        if(base.isEmpty())base="Advisor";
        Set<String> used=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for(TuningProfile profile:profiles)used.add(profile.name);
        for(int number=1;;number++){
            String suffix=" "+number;
            int end=Math.min(base.length(),48-suffix.length());
            if(Character.isHighSurrogate(base.charAt(end-1)))end--;
            String candidate=base.substring(0,end).trim()+suffix;
            if(!used.contains(candidate))return candidate;
        }
    }

    static TuningProfile createSelected(String name,String device,List<SessionRecommendations.Trial> reviewed,
            HardwareSnapshot snapshot){
        if(snapshot==null||reviewed==null||reviewed.isEmpty()||reviewed.size()>TuningProfile.MAX_SETTINGS)
            throw new IllegalArgumentException("Select compatible recommendations first");
        Map<String,String> values=new LinkedHashMap<>();
        SessionRecommendations.Direction direction=null;
        for(SessionRecommendations.Trial item:reviewed){
            if(item==null)throw new IllegalArgumentException("Invalid selected recommendation");
            String requested=item.encoded(item.requested);
            HardwareSnapshot.Page page=TuningProfile.page(item.key);
            if(!TuningProfile.valid(item.key,requested)||!snapshot.loaded(page))
                throw new IllegalArgumentException(item.targetLabel+": hardware data unavailable");
            if(item.clamp()){
                SessionRecommendations.Trial fresh=SchedulingAdvice.candidate(snapshot,item.direction==SessionRecommendations.Direction.RAISE);
                if(fresh==null||!fresh.key.equals(item.key)
                        ||fresh.expected!=item.expected||fresh.requested!=item.requested)
                    throw new IllegalArgumentException("Top-app clamp changed or unavailable. Review the trial again.");
            }else if(page==HardwareSnapshot.Page.CPU&&item.key.endsWith("/scaling_max_freq")){
                String path=item.key.substring(0,item.key.lastIndexOf('/'));
                HardwareSnapshot.Device policy=null;
                for(HardwareSnapshot.Device d:snapshot.cpu)if(d.path.equals(path)){policy=d;break;}
                if(TuningProfile.legacyCpuKey(item.key))
                    policy=com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(snapshot,path);
                String label=SessionRecommendations.cpuPolicyLabel(policy);
                if(policy==null||!label.equals(item.targetLabel)||"no".equals(policy.value("scaling_max_freq_writable")))
                    throw new IllegalArgumentException(item.targetLabel+": policy topology or write support changed");
            }else if(page==HardwareSnapshot.Page.GPU&&item.key.equals(GpuLimitTransaction.PATH+"/max_freq")){
                GpuAdapterCatalog.Candidate candidate=GpuAdapterCatalog.inspect(snapshot).preferred;
                if(candidate==null||!GpuLimitTransaction.PATH.equals(candidate.path))
                    throw new IllegalArgumentException("GPU identity changed or is ambiguous. Review again.");
                HardwareSnapshot.Device devfreq=null,kgsl=null;
                for(HardwareSnapshot.Device d:snapshot.gpu){
                    if(d.path.equals(GpuLimitTransaction.PATH))devfreq=d;
                    if(d.path.equals("/sys/class/kgsl/kgsl-3d0"))kgsl=d;
                }
                GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(devfreq);
                long ceiling=GpuLimitTransaction.warningCeiling(caps,GpuLimitTransaction.reportedCeiling(kgsl,caps));
                if(!caps.canEdit(GpuLimitTransaction.Limit.MAX)||!caps.choices(GpuLimitTransaction.Limit.MAX).contains(item.requested)
                        ||(ceiling>0&&item.requested>ceiling))
                    throw new IllegalArgumentException(item.targetLabel+": target no longer meets GPU bounds");
            }else if(TuningProfile.standardGpuKey(item.key)&&item.key.endsWith("/max_freq")){
                GpuAdapterCatalog.Candidate c=GpuAdapterCatalog.inspect(snapshot).preferred;
                if(c==null||!item.key.equals(c.path+"/max_freq")||!("GPU / "+c.driver).equals(item.targetLabel)
                        ||!com.hydra.kernelmanager.root.StandardGpuTransaction.choices(snapshot,
                            com.hydra.kernelmanager.root.StandardGpuTransaction.Field.MAX).contains(requested))
                    throw new IllegalArgumentException("Generic GPU identity or target changed; review again.");
            }else throw new IllegalArgumentException("Unsupported Advisor target");
            if(direction!=null&&direction!=item.direction)
                throw new IllegalArgumentException("Do not combine efficiency and performance trials");
            direction=item.direction;
            if(values.put(item.key,requested)!=null)
                throw new IllegalArgumentException("Duplicate setting in selection");
            // A profile is reusable intent. Even an already-active target is
            // worth saving; only application requires a fresh write review.
            String live=RootController.batchValue(snapshot,item.key);
            if(!TuningProfile.valid(item.key,live))
                throw new IllegalArgumentException(item.targetLabel+": current limit unavailable");
        }
        TuningProfile profile=TuningProfile.create(name,device,values);
        ProfilePlanner.Review validation=ProfilePlanner.review(snapshot,profile);
        if(!validation.blocked.isEmpty()){
            for(SessionRecommendations.Trial item:reviewed)if(validation.blocked.contains(item.key))
                throw new IllegalArgumentException(item.targetLabel+": target is outside current hardware bounds");
            throw new IllegalArgumentException("Selected profile is incompatible with current hardware");
        }
        if(validation.changes.size()+validation.unchanged.size()!=values.size())
            throw new IllegalArgumentException("Selected limits could not be validated");
        return profile;
    }

    /** Merge only the selected and freshly validated targets. Existing profile identity,
     * app mappings and unrelated settings stay intact. No kernel writes. */
    static TuningProfile updateSelected(TuningProfile existing,String device,
            List<SessionRecommendations.Trial> reviewed,HardwareSnapshot snapshot){
        if(existing==null||!existing.device.equals(device))
            throw new IllegalArgumentException("Choose a compatible existing profile");
        TuningProfile selected=createSelected(existing.name,device,reviewed,snapshot);
        Map<String,String> merged=ProfileDraft.merge(existing.values,selected.values);
        if(merged.size()>TuningProfile.MAX_SETTINGS)
            throw new IllegalArgumentException("Updated profile exceeds "+TuningProfile.MAX_SETTINGS+" settings");
        ProfileDraft.validatePairs(merged);
        return new TuningProfile(existing.id,existing.name,existing.device,merged);
    }

    static boolean stillCurrent(TuningProfile existing,List<TuningProfile> saved){
        if(existing==null||saved==null)return false;
        for(TuningProfile profile:saved)
            if(existing.id.equals(profile.id))return existing.encode().equals(profile.encode());
        return false;
    }
}
