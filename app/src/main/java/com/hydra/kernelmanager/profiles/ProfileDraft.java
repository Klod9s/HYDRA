// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.*;

/** A detached, typed profile editor; never owns kernel IO or root transactions. */
public final class ProfileDraft {
    private final Map<String,String> values=new LinkedHashMap<>();
    public ProfileDraft(Map<String,String> source){for(Map.Entry<String,String> e:source.entrySet())put(e.getKey(),e.getValue());}
    public Map<String,String> values(){return Collections.unmodifiableMap(new LinkedHashMap<>(values));}
    public void put(String key,String value){
        if(!TuningProfile.valid(key,value) || (!values.containsKey(key) && values.size()>=TuningProfile.MAX_SETTINGS))
            throw new IllegalArgumentException("Unsupported setting or profile limit reached");
        values.put(key,value);
    }
    public static Map<String,String> merge(Map<String,String> existing,Map<String,String> changes){
        Map<String,String> out=new LinkedHashMap<>(existing);out.putAll(changes);return out;
    }
    /** Keep explicit draft values first; offer compatible live values only for omitted keys.
     * The result is a candidate list, not a saved profile. Selection happens separately. */
    public static Map<String,String> withCurrentOptions(Map<String,String> draft,Map<String,String> live){
        Map<String,String> out=new LinkedHashMap<>(draft);
        for(Map.Entry<String,String> entry:live.entrySet())
            if(TuningProfile.valid(entry.getKey(),entry.getValue()))
                out.putIfAbsent(entry.getKey(),entry.getValue());
        return out;
    }
    /** A governor switch can remove the policy's WALT directory even if a
     * requested tunable happens to equal its current value. */
    public static boolean conflictsWithWalt(String key,Map<String,String> values){
        int split=key.indexOf("/walt/");
        if(split<0)return false;
        String governor=values.get(key.substring(0,split)+"/scaling_governor");
        return governor!=null && !"walt".equals(governor);
    }
    public static void validateWalt(Map<String,String> values){
        for(String key:values.keySet())if(conflictsWithWalt(key,values))
            throw new IllegalArgumentException("Keep the WALT governor on policies with WALT settings.");
    }

    /** Sparse profiles may omit either bound; reject explicitly inverted pairs. */
    public static void validatePairs(Map<String,String> selected){
        validateWalt(selected);
        for(Map.Entry<String,String> e:selected.entrySet()){
            String key=e.getKey(),other=null;
            if(key.endsWith("/cpu.uclamp.min")){
                String upper=selected.get(key.substring(0,key.lastIndexOf('/')+1)+"cpu.uclamp.max");
                if(upper!=null&&!com.hydra.kernelmanager.root.UclampTransaction.compatible(e.getValue(),upper))
                    throw new IllegalArgumentException("Minimum utilization exceeds maximum.");
            }
            if(key.equals("/proc/sys/vm/dirty_background_ratio") && selected.containsKey("/proc/sys/vm/dirty_ratio")
                    && Integer.parseInt(e.getValue())>=Integer.parseInt(selected.get("/proc/sys/vm/dirty_ratio")))
                throw new IllegalArgumentException("Background dirty ratio must be lower than the dirty ratio.");
            if(key.endsWith("/scaling_min_freq"))other=key.substring(0,key.lastIndexOf('/')+1)+"scaling_max_freq";
            else if(key.equals("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq") || (TuningProfile.standardGpuKey(key)&&key.endsWith("/min_freq")))other=key.substring(0,key.lastIndexOf('/')+1)+"max_freq";
            if(other!=null && selected.containsKey(other) && Long.parseLong(e.getValue())>Long.parseLong(selected.get(other)))
                throw new IllegalArgumentException("Minimum frequency exceeds maximum; adjust or exclude one bound.");
        }
    }
}
