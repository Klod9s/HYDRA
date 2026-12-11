// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.io.IOException;
import java.util.*;

/** Immutable ordered profile IDs; lower index wins. Normal is never ranked. */
public final class ProfilePriority {
    public final boolean enabled;
    public final List<String> order;
    private final Map<String,Integer> ranks=new HashMap<>();
    public ProfilePriority(boolean enabled,List<String> order){
        if(order==null || order.size()>TuningProfile.MAX_PROFILES)throw new IllegalArgumentException("Invalid priority list");
        List<String> copy=new ArrayList<>(order);
        for(int i=0;i<copy.size();i++){
            String id=copy.get(i);
            if(!AppAssignments.validId(id) || ranks.put(id,i)!=null)throw new IllegalArgumentException("Invalid priority ID");
        }
        this.enabled=enabled;this.order=Collections.unmodifiableList(copy);
    }
    public static List<String> normalize(List<String> saved,List<TuningProfile> profiles){
        Set<String> available=new LinkedHashSet<>();
        for(TuningProfile p:profiles)available.add(p.id);
        List<String> result=new ArrayList<>();
        for(String id:saved)if(available.remove(id))result.add(id);
        result.addAll(available);
        return result;
    }
    /** Only a verified, non-Normal profile may be retained by this rule.
     * Rank and grace are logical profile identity, even for equal kernel values.
     * The engine still avoids redundant writes using value equality. */
    boolean delays(TuningProfile retained,TuningProfile next,TuningProfile normal){
        if(retained==null || next==null || normal==null || retained.id.equals(normal.id)
                || retained.id.equals(next.id))return false;
        if(next.id.equals(normal.id))return true;
        if(!enabled)return false;
        return ranks.getOrDefault(retained.id,Integer.MAX_VALUE)<ranks.getOrDefault(next.id,Integer.MAX_VALUE);
    }
    /** Normal grace is independent of verification; rank delays are not. */
    boolean retainsTarget(TuningProfile retained,TuningProfile next,TuningProfile normal,boolean verified){
        return delays(retained,next,normal) && (verified || next.id.equals(normal.id));
    }
    String command(){return "PRIORITY "+(enabled?"1":"0")+(order.isEmpty()?"":" "+String.join(" ",order))+"\n";}
    static ProfilePriority parse(String line)throws IOException{
        String[] parts=line.split(" ",-1);
        if(parts.length<2 || parts.length>TuningProfile.MAX_PROFILES+2 || !"PRIORITY".equals(parts[0])
                || !("0".equals(parts[1])||"1".equals(parts[1])))throw new IOException("Invalid priority command");
        try{return new ProfilePriority("1".equals(parts[1]),Arrays.asList(parts).subList(2,parts.length));}
        catch(IllegalArgumentException e){throw new IOException("Invalid priority list",e);}
    }
}
