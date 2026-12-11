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
    /** Sparse profiles may omit either bound; reject explicitly inverted pairs. */
    public static void validatePairs(Map<String,String> selected){
        for(Map.Entry<String,String> e:selected.entrySet()){
            String key=e.getKey(),other=null;
            if(key.endsWith("/scaling_min_freq"))other=key.substring(0,key.lastIndexOf('/')+1)+"scaling_max_freq";
            else if(key.equals("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq") || (TuningProfile.standardGpuKey(key)&&key.endsWith("/min_freq")))other=key.substring(0,key.lastIndexOf('/')+1)+"max_freq";
            if(other!=null && selected.containsKey(other) && Long.parseLong(e.getValue())>Long.parseLong(selected.get(other)))
                throw new IllegalArgumentException("Minimum frequency exceeds maximum; adjust or exclude one bound.");
        }
    }
}
