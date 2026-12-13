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
    public static boolean switchPath(String path){
        return (ROOT+"/boost").equals(path) || (path!=null && path.endsWith("/boost")
                && modern(path.substring(0,path.length()-6)));
    }
    public static String switchValue(HardwareSnapshot snapshot,String path){
        if(snapshot==null||!switchPath(path))return UNKNOWN;
        boolean global=(ROOT+"/boost").equals(path);
        String value=null;
        for(HardwareSnapshot.Device device:snapshot.cpu){
            if(!modern(device.path)||(!global&&!path.equals(device.path+"/boost")))continue;
            String field=device.value(global?GLOBAL:POLICY);
            if(!"0".equals(field)&&!"1".equals(field))return UNKNOWN;
            if(value!=null&&!value.equals(field))return UNKNOWN;
            value=field;
        }
        return value==null?UNKNOWN:value;
    }
    public static boolean writableSwitch(HardwareSnapshot snapshot,String path){
        if(!"0".equals(switchValue(snapshot,path))&&!"1".equals(switchValue(snapshot,path)))return false;
        boolean global=(ROOT+"/boost").equals(path),found=false;
        for(HardwareSnapshot.Device device:snapshot.cpu){
            if(!modern(device.path)||(!global&&!path.equals(device.path+"/boost")))continue;
            if(!"yes".equals(device.value((global?GLOBAL:POLICY)+"_writable")))return false;
            found=true;
        }
        return found;
    }
    /** Plan only downward changes; never raise an already lower cap or adjust minimum.
     * Null means an ordinary maximum cannot be established safely. */
    public static Map<String,Long> globalDisableCaps(HardwareSnapshot snapshot){
        if(snapshot==null)return null;
        Map<String,Long> result=new LinkedHashMap<>();
        boolean found=false;
        for(HardwareSnapshot.Device d:snapshot.cpu){
            if(!modern(d.path))continue;
            found=true;
            Set<Long> ordinary=new TreeSet<>(boostSteps(d.value("scaling_available_frequencies")));
            String boostTable=d.value(TABLE);
            if(UNKNOWN.equals(boostTable))return null;
            Set<Long> markedBoost=boostSteps(boostTable);
            if(!ABSENT.equals(boostTable)&&markedBoost.isEmpty())return null;
            ordinary.removeAll(markedBoost);
            try{
                long min=Long.parseLong(d.value("scaling_min_freq")),max=Long.parseLong(d.value("scaling_max_freq"));
                long hwMin=Long.parseLong(d.value("cpuinfo_min_freq")),hwMax=Long.parseLong(d.value("cpuinfo_max_freq"));
                if(min<hwMin||max<min||max>hwMax||!ordinary.contains(min))return null;
                long cap=-1;
                for(long n:ordinary)if(n>=min&&n<=max&&n<=hwMax)cap=Math.max(cap,n);
                if(cap<0)return null;
                if(cap!=max)result.put(d.path,cap);
                String policy=d.value(POLICY);
                if(!ABSENT.equals(policy)&&!"0".equals(policy)&&!"1".equals(policy))return null;
                if("1".equals(policy)&&!writableSwitch(snapshot,d.path+"/boost"))return null;
            }catch(NumberFormatException ex){return null;}
        }
        return found?result:null;
    }
    /** Require ordinary, listed limits before disabling boost. Never adjust limits implicitly. */
    public static boolean safeDisable(HardwareSnapshot snapshot,String path){
        if(snapshot==null||!switchPath(path))return false;
        boolean global=(ROOT+"/boost").equals(path),found=false;
        for(HardwareSnapshot.Device device:snapshot.cpu){
            if(!modern(device.path)||(!global&&!path.equals(device.path+"/boost")))continue;
            Set<Long> ordinary=boostSteps(device.value("scaling_available_frequencies"));
            try{
                long min=Long.parseLong(device.value("scaling_min_freq")),max=Long.parseLong(device.value("scaling_max_freq"));
                if(min>max||!ordinary.contains(min)||!ordinary.contains(max)
                        ||boostOnlyStep(device,min)||boostOnlyStep(device,max))return false;
            }catch(NumberFormatException e){return false;}
            found=true;
        }
        return found;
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
