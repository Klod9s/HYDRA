// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.*;

/** Optional CPUFreq boost metadata; observations never create writable steps. */
public final class CpuBoost {
    public static final String ROOT="/sys/devices/system/cpu/cpufreq";
    public static final String TABLE="scaling_boost_frequencies", POLICY="boost", GLOBAL="global_boost";
    public static final String ABSENT="Absent", UNKNOWN="Unavailable";
    private CpuBoost(){}
    public static boolean modern(String policy){return policy!=null && policy.matches(ROOT+"/policy(0|[1-9][0-9]{0,5})");}
    public static boolean enabled(String policy,String global){
        return ("1".equals(policy)||ABSENT.equals(policy)) && ("1".equals(global)||ABSENT.equals(global))
                && ("1".equals(policy)||"1".equals(global));
    }
    public static boolean optionalPath(String path){
        if(path==null)return false;
        if((ROOT+"/boost").equals(path))return true;
        int split=path.lastIndexOf('/');
        if(split<=0 || !modern(path.substring(0,split)))return false;
        String node=path.substring(split+1);
        return TABLE.equals(node)||POLICY.equals(node)||GLOBAL.equals(node);
    }
    /** The per-policy global field is diagnostic metadata, not a sysfs file. */
    public static String actualPath(String path){
        return optionalPath(path)&&path.endsWith("/"+GLOBAL)?ROOT+"/boost":path;
    }
    public static String[] appendPaths(String policy,String... required){
        if(!modern(policy))return required;
        String[] paths=Arrays.copyOf(required,required.length+3);
        paths[required.length]=policy+"/"+TABLE;
        paths[required.length+1]=policy+"/"+POLICY;
        paths[required.length+2]=policy+"/"+GLOBAL;
        return paths;
    }
    private static Set<Long> boostSteps(String raw){
        Set<Long> result=new TreeSet<>();
        if(raw==null || raw.trim().isEmpty())return result;
        for(String token:raw.trim().split("\\s+")){
            try{
                if(!token.matches("[0-9]{1,12}"))return Collections.emptySet();
                long value=Long.parseLong(token);
                if(value<=0)return Collections.emptySet();
                result.add(value);
            }catch(NumberFormatException e){return Collections.emptySet();}
        }
        return result;
    }
    private static String eligibleTable(String regular,String boost,String policy,String global,String low,String high){
        if(regular==null)return "";
        if(!enabled(policy,global) || boostSteps(regular).isEmpty())return regular;
        Set<Long> extras=boostSteps(boost);
        if(extras.isEmpty())return regular;
        try{
            long min=Long.parseLong(low),max=Long.parseLong(high);
            if(min<=0 || max<min)return regular;
            StringBuilder result=new StringBuilder(regular.trim());
            for(long n:extras)if(n>=min && n<=max)result.append(' ').append(n);
            return result.toString();
        }catch(NumberFormatException e){return regular;}
    }
    public static String eligibleTable(HardwareSnapshot.Device d){
        String regular=d.value("scaling_available_frequencies");
        if(!modern(d.path))return regular;
        return eligibleTable(regular,d.value(TABLE),d.value(POLICY),d.value(GLOBAL),
                d.value("cpuinfo_min_freq"),d.value("cpuinfo_max_freq"));
    }
    public static boolean boostOnlyStep(HardwareSnapshot.Device d,long n){
        return modern(d.path) && boostSteps(d.value(TABLE)).contains(n)
                && !boostSteps(d.value("scaling_available_frequencies")).contains(n);
    }
    /** Do not turn the WALT off-table threshold allowance into a boost bypass. */
    public static boolean disabledBoostStep(String raw,long n,Collection<Long> eligible){
        return boostSteps(raw).contains(n) && !eligible.contains(n);
    }
    public static String mergedPhase(String[] values,int regularIndex,int requiredCount,int minIndex,int maxIndex){
        return values.length==requiredCount+3
                ?eligibleTable(values[regularIndex],values[requiredCount],values[requiredCount+1],values[requiredCount+2],
                        values[minIndex],values[maxIndex])
                :values[regularIndex];
    }
}
