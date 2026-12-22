// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.*;

/** Immutable, session-only automatic profile configuration. No kernel IO. */
public final class AutoProfilePlan {
    public final TuningProfile fallback;
    private final Map<String,TuningProfile> effective;

    private AutoProfilePlan(TuningProfile fallback,Map<String,TuningProfile> effective) {
        this.fallback=fallback;
        this.effective=Collections.unmodifiableMap(new LinkedHashMap<>(effective));
    }

    public static AutoProfilePlan create(List<TuningProfile> profiles,Map<String,String> assignments,
            String defaultId,String device,String ownPackage) {
        if (profiles==null || assignments==null || assignments.isEmpty())
            throw new IllegalArgumentException("Assign at least one app first.");
        Map<String,TuningProfile> byId=new HashMap<>();
        for (TuningProfile profile:profiles) byId.put(profile.id,profile);
        TuningProfile fallback=byId.get(defaultId);
        if (fallback==null || !fallback.device.equals(device))
            throw new IllegalArgumentException("Choose a compatible default profile.");
        validateAutomaticKeys(fallback.values.keySet(),fallback.values);
        ProfileDraft.validateWalt(fallback.values);
        Map<String,TuningProfile> result=new LinkedHashMap<>();
        for (Map.Entry<String,String> entry:assignments.entrySet()) {
            String pkg=entry.getKey();
            if (!AppAssignments.validPackage(pkg) || pkg.equals(ownPackage)) continue;
            TuningProfile profile=byId.get(entry.getValue());
            if (profile==null || !profile.device.equals(device))
                throw new IllegalArgumentException("Remove incompatible or missing app assignments first.");
            if (!fallback.values.keySet().containsAll(profile.values.keySet()))
                throw new IllegalArgumentException("Default profile must cover every setting used by app profiles.");
            Map<String,String> merged=new LinkedHashMap<>(fallback.values);
            merged.putAll(profile.values);
            validateAutomaticKeys(merged.keySet(),merged);
            ProfileDraft.validatePairs(merged);
            result.put(pkg,new TuningProfile(profile.id,profile.name,device,merged));
        }
        if (result.isEmpty()) throw new IllegalArgumentException("Assign at least one app first.");
        return new AutoProfilePlan(fallback,result);
    }

    /** Capture only keys that assigned profiles can modify. No saved default needed. */
    public static Set<String> assignedKeys(List<TuningProfile> profiles,Map<String,String> assignments,String device) {
        Map<String,TuningProfile> byId=new HashMap<>();
        for(TuningProfile p:profiles) byId.put(p.id,p);
        Set<String> keys=new LinkedHashSet<>();
        Map<String,String> switches=new HashMap<>();
        for(String id:assignments.values()) {
            TuningProfile p=byId.get(id);
            if(p==null || !p.device.equals(device)) throw new IllegalArgumentException("Remove incompatible or missing assignments first.");
            for(String key:p.values.keySet()){
                keys.add(key);
                if(key.endsWith("/scaling_governor") && !"schedutil".equals(p.values.get(key)))switches.put(key,p.values.get(key));
            }
        }
        if(keys.isEmpty() || keys.size()>TuningProfile.MAX_SETTINGS)
            throw new IllegalArgumentException("Assign apps with at most "+TuningProfile.MAX_SETTINGS+" distinct settings.");
        validateAutomaticKeys(keys,switches);
        return keys;
    }

    /** Check the whole proposed assignment set before saving. Removals must
     * still work when an old assignment is incompatible or missing. */
    public static void validateMembership(List<TuningProfile> profiles,TuningProfile profile,
                                          Map<String,String> current,Set<String> selected){
        if(selected.stream().allMatch(pkg->profile.id.equals(current.get(pkg))))return;
        ProfileDraft.validatePairs(profile.values);
        assignedKeys(profiles,AppAssignments.membership(current,profile.id,selected),profile.device);
    }

    /** Static eligibility only. The root process must still review live hardware. */
    public static Map<String,String> exclusions(TuningProfile profile,boolean boot){
        Map<String,String> reasons=new LinkedHashMap<>();
        boolean mixedGpu=mixedGpuEndpoints(profile.values.keySet());

        for(String key:profile.values.keySet()){
            String reason=null;
            if(mixedGpu && TuningProfile.standardGpuKey(key))reason="Conflicting GPU endpoints";
            else if(conflictingRate(key,profile.values))
                reason="Cannot combine schedutil rates with CPU governor switching";
            else if(!boot && TuningProfile.bootOnlyKey(key))reason="Boot or manual only";
            else if(TuningProfile.manualOnlyKey(key))reason="Manual control";
            if(reason!=null)reasons.put(key,reason);
        }
        return reasons;
    }

    public static TuningProfile compatibleCopy(TuningProfile profile,boolean boot,String name){
        Map<String,String> values=new LinkedHashMap<>(profile.values);
        values.keySet().removeAll(exclusions(profile,boot).keySet());
        if(values.isEmpty())throw new IllegalArgumentException("No compatible settings remain.");
        ProfileDraft.validatePairs(values);
        TuningProfile copy=TuningProfile.create(name,profile.device,values);
        if(boot){
            if(!BootProfileSettings.eligible(copy))throw new IllegalArgumentException("Review settings before using Apply on boot.");
        }else validateAutomaticKeys(values.keySet(),values);
        return copy;
    }

    static boolean mixedGpuEndpoints(Set<String> keys){
        String endpoint=null;
        for(String key:keys){
            if(!key.startsWith("/sys/class/devfreq/") && !key.startsWith("/sys/class/kgsl/"))continue;
            String path=key.substring(0,key.lastIndexOf('/'));
            if(endpoint!=null&&!endpoint.equals(path))return true;
            endpoint=path;
        }
        return false;
    }

    public static boolean conflictingRate(String key,java.util.Collection<String> keys){
        if(!com.hydra.kernelmanager.hardware.SchedutilCatalog.profileKey(key))return false;
        return keys.contains(key.substring(0,key.lastIndexOf("/schedutil/"))+"/scaling_governor");
    }

    private static boolean conflictingRate(String key,Map<String,String> values){
        if(!conflictingRate(key,values.keySet()))return false;
        return !"schedutil".equals(values.get(key.substring(0,key.lastIndexOf("/schedutil/"))+"/scaling_governor"));
    }
    private static void validateAutomaticKeys(Set<String> keys,Map<String,String> values){
        if(mixedGpuEndpoints(keys))
            throw new IllegalArgumentException("Assigned profiles must use the same GPU endpoint.");
        if(keys.stream().anyMatch(k->TuningProfile.manualOnlyKey(k)||TuningProfile.bootOnlyKey(k)))
            throw new IllegalArgumentException("This profile includes boot-only or manual settings. Open Manage profiles to review exclusions.");
        if(keys.stream().anyMatch(k->conflictingRate(k,values)))
            throw new IllegalArgumentException("Schedutil automatic profiles cannot change CPU governors on the same policy.");
    }

    public static AutoProfilePlan fromBaseline(List<TuningProfile> profiles,Map<String,String> assignments,
            String device,String ownPackage,Map<String,String> baseline) {
        Set<String> keys=assignedKeys(profiles,assignments,device);
        Map<String,String> values=new LinkedHashMap<>();
        for(String key:keys) {
            String value=baseline.get(key);
            if(!TuningProfile.valid(key,value)) throw new IllegalArgumentException("Could not capture current setting: "+key);
            values.put(key,value);
        }
        TuningProfile fallback=TuningProfile.create("Normal",device,values);
        List<TuningProfile> all=new ArrayList<>(profiles);all.add(fallback);
        return create(all,assignments,fallback.id,device,ownPackage);
    }

    public boolean isAssigned(String pkg) {return pkg!=null && effective.containsKey(pkg);}

    public TuningProfile forPackage(String pkg) {
        TuningProfile profile=pkg==null?null:effective.get(pkg);
        return profile==null?fallback:profile;
    }

    public static boolean sameValues(TuningProfile a,TuningProfile b) {
        return a!=null && b!=null && a.values.equals(b.values);
    }
}
