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
            result.put(pkg,new TuningProfile(profile.id,profile.name,device,merged));
        }
        if (result.isEmpty()) throw new IllegalArgumentException("Assign at least one app first.");
        return new AutoProfilePlan(fallback,result);
    }

    public TuningProfile forPackage(String pkg) {
        TuningProfile profile=pkg==null?null:effective.get(pkg);
        return profile==null?fallback:profile;
    }

    public static boolean sameValues(TuningProfile a,TuningProfile b) {
        return a!=null && b!=null && a.values.equals(b.values);
    }
}
