// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.*;

/** Optional CPUFreq boost metadata; observations never create writable steps. */
public final class CpuBoost {
    public static final String ROOT="/sys/devices/system/cpu/cpufreq";
    public static final String TABLE="scaling_boost_frequencies", POLICY="boost", GLOBAL="global_boost";
    public static final String ABSENT="Absent", UNKNOWN="Unavailable", EMPTY="None";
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
    private static Set<Long> ordinarySteps(HardwareSnapshot.Device d){
        Set<Long> ordinary=new TreeSet<>(boostSteps(d.value("scaling_available_frequencies")));
        String raw=d.value(TABLE);
        if(UNKNOWN.equals(raw))return Collections.emptySet();
        Set<Long> marked=boostSteps(raw);
        if(!ABSENT.equals(raw)&&!EMPTY.equals(raw)&&marked.isEmpty())return Collections.emptySet();
        ordinary.removeAll(marked);
        return ordinary;
    }
    public static final class DisablePlan {
        public final Map<String,Long> caps;
        public final String error;
        DisablePlan(Map<String,Long> caps,String error){
            this.caps=Collections.unmodifiableMap(new LinkedHashMap<>(caps));this.error=error;
        }
    }
    /** Plan downward caps only. Never rewrite a minimum. */
    public static DisablePlan planGlobalDisable(HardwareSnapshot snapshot){
        Map<String,Long> caps=new LinkedHashMap<>();
        if(snapshot==null)return new DisablePlan(caps,"CPU snapshot unavailable");
        boolean found=false;
        for(HardwareSnapshot.Device d:snapshot.cpu){
            if(!modern(d.path))continue;
            found=true;
            Set<Long> ordinary=ordinarySteps(d);
            if(ordinary.isEmpty())return new DisablePlan(caps,d.path+": no verified ordinary frequencies; regular="+
                    d.value("scaling_available_frequencies")+", boost="+d.value(TABLE));
            try{
                long min=Long.parseLong(d.value("scaling_min_freq")),max=Long.parseLong(d.value("scaling_max_freq"));
                long hwMin=Long.parseLong(d.value("cpuinfo_min_freq")),hwMax=Long.parseLong(d.value("cpuinfo_max_freq"));
                if(hwMin<=0||hwMax<hwMin||min<hwMin||max<min||max>hwMax||boostSteps(d.value(TABLE)).contains(min))
                    return new DisablePlan(caps,d.path+": incompatible bounds "+min+"/"+max+" (hardware "+hwMin+"/"+hwMax+")");
                long cap=-1;
                for(long n:ordinary)if(n>=min&&n<=max&&n<=hwMax)cap=Math.max(cap,n);
                if(cap<0)return new DisablePlan(caps,d.path+": no non-boost maximum at or below "+max+" and at or above minimum "+min);
                if(cap!=max)caps.put(d.path,cap);
                String policy=d.value(POLICY);
                if(!ABSENT.equals(policy)&&!"0".equals(policy)&&!"1".equals(policy))
                    return new DisablePlan(caps,d.path+": policy boost state "+policy);
                if("1".equals(policy)&&!writableSwitch(snapshot,d.path+"/boost"))
                    return new DisablePlan(caps,d.path+": policy boost is enabled but not writable");
            }catch(NumberFormatException ex){return new DisablePlan(caps,d.path+": unreadable frequency bounds");}
        }
        return new DisablePlan(caps,found?null:"No modern CPU policies");
    }
    public static Map<String,Long> globalDisableCaps(HardwareSnapshot snapshot){
        DisablePlan plan=planGlobalDisable(snapshot);
        return plan.error==null?plan.caps:null;
    }
    /** A live unlisted minimum is an observation, not a requested OPP. */
    public static boolean safeDisable(HardwareSnapshot snapshot,String path){
        if(snapshot==null||!switchPath(path))return false;
        boolean global=(ROOT+"/boost").equals(path),found=false;
        for(HardwareSnapshot.Device device:snapshot.cpu){
            if(!modern(device.path)||(!global&&!path.equals(device.path+"/boost")))continue;
            Set<Long> ordinary=ordinarySteps(device);
            try{
                long min=Long.parseLong(device.value("scaling_min_freq")),max=Long.parseLong(device.value("scaling_max_freq"));
                if(min<=0||min>max||!ordinary.contains(max)||boostSteps(device.value(TABLE)).contains(min))return false;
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
