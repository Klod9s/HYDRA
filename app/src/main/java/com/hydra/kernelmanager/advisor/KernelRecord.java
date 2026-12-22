// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

/** Local boundary observations. Identical endpoints cannot exclude changes in between. */
final class KernelRecord {
    static final KernelRecord EMPTY=new KernelRecord("","","",0);
    final Map<String,String> start,stop,live;
    final long elapsed;
    final boolean paired;
    private final boolean isolatedWaltChange;
    final List<String> changes=new ArrayList<>();

    // Trial history compares kernel settings only, excluding elapsed time and counters.
    static Map<String,String> settings(Map<String,String> raw){
        Map<String,String> settings=new TreeMap<>();
        for(Map.Entry<String,String> e:raw.entrySet())if(e.getKey().startsWith("/"))settings.put(e.getKey(),e.getValue());
        return settings;
    }

    static boolean validId(String id){
        return id!=null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }
    KernelRecord(String first,String last,String current,double seconds){
        this(parse(first),parse(last),parse(current),seconds,true);
    }
    private KernelRecord(Map<String,String> start,Map<String,String> stop,Map<String,String> live,double seconds,boolean original){
        this.start=start;this.stop=stop;this.live=live;
        elapsed=delta("@elapsed");
        paired=elapsed>0 && Math.abs(elapsed-seconds*1000)<=Math.max(6000,seconds*30);
        for(String key:keys()){
            if(!Objects.equals(start.get(key),stop.get(key))
                    ||(!live.isEmpty()&&!Objects.equals(stop.get(key),live.get(key))))changes.add(key);
        }
        // Reconstructing recorded limits must never hide a second changed setting.
        isolatedWaltChange=original && changes.size()==1 && changes.contains(WALT) && boundaryDiffers(WALT)
                && validBoost(start.get(WALT)) && validBoost(stop.get(WALT)) && validBoost(live.get(WALT));
    }
    private static boolean validBoost(String value){
        if(value==null)return false;
        try{return Integer.parseInt(value)>=0;}catch(NumberFormatException invalid){return false;}
    }
    // Offline checks only. Keep every mismatch outside the reviewed profile fields.
    KernelRecord forRecordedSettings(Map<String,String> limits){
        if(!comparable())return this;
        Map<String,String> values=new TreeMap<>(live);
        for(Map.Entry<String,String> entry:limits.entrySet()){
            String key=entry.getKey();
            if(!live.containsKey(key)||boundaryDiffers(key)||!entry.getValue().equals(start.get(key)))
                throw new IllegalArgumentException("Recording settings changed. Reopen the session.");
            values.put(key,entry.getValue());
        }
        return new KernelRecord(start,stop,Collections.unmodifiableMap(values),elapsed/1000.0,isolatedWaltChange);
    }
    private static Map<String,String> parse(String raw){
        Map<String,String> map=new TreeMap<>();
        for(String line:raw.split("\n")){
            String[] pair=line.split("\t",2);
            if(pair.length!=2||!pair[0].matches("[/@][a-zA-Z0-9_./,:@+-]{1,255}"))continue;
            String value=pair[1].trim();
            if(!value.isEmpty()&&value.length()<=256)map.put(pair[0],value);
        }
        return Collections.unmodifiableMap(map);
    }
    Set<String> keys(){
        Set<String> keys=new TreeSet<>(start.keySet());
        keys.addAll(stop.keySet());keys.addAll(live.keySet());
        keys.removeIf(k->k.startsWith("@"));
        return keys;
    }
    boolean present(){return !start.isEmpty()||!stop.isEmpty();}
    private static final String WALT="/proc/sys/walt/sched_boost";
    private static final String CPU="/sys/devices/system/cpu/";
    private static boolean hasSettings(Map<String,String> values){
        for(String key:values.keySet())if(key.startsWith("/"))return true;
        return false;
    }
    boolean comparable(){return paired&&hasSettings(start)&&hasSettings(stop)&&hasSettings(live);}
    boolean boundaryDiffers(String key){return !Objects.equals(start.get(key),stop.get(key));}

    // Global scheduler controls can return to an idle value after the game closes.
    // A different live value alone does not invalidate measured frequency demand.
    private static String scope(String key){
        if(key.startsWith("/sys/class/kgsl/")||key.startsWith("/sys/class/devfreq/"))return "gpu";
        if(key.startsWith("/proc/sys/vm/")||key.startsWith("/sys/block/zram"))return "memory";
        if(key.startsWith("/sys/block/")&&key.contains("/queue/"))return key.substring(0,key.indexOf("/queue/"));
        if(key.startsWith("/dev/cpuset/")||key.startsWith("/dev/cpuctl/")||key.startsWith("/sys/fs/cgroup/"))return "groups";
        if(key.equals(WALT))return "walt";
        if(key.startsWith(CPU)){
            String path=key.substring(CPU.length());
            if(path.startsWith("cpufreq/policy"))return path.split("/",3)[1];
            if(path.matches("cpu[0-9]+/cpufreq/.*"))return path.substring(0,path.indexOf('/'));
            return "cpu";
        }
        return "unknown";
    }
    private static boolean policyExperiment(String target){
        return target.endsWith("/scaling_max_freq")
                ||target.matches(".*/policy[0-9]+/(walt|schedutil)/(hispeed_freq|hispeed_load|rtg_boost_freq|up_rate_limit_us|rate_limit_us)");
    }
    boolean allows(String target){return blocker(target)==null;}
    String blocker(String target){
        if(!present())return null;
        if(!comparable())return summary();
        if(!matches(target,start.get(target)))return mismatch(target);
        // Only the measured per-policy maximum can pass. Governor, group and
        // minimum-frequency experiments still require stable scheduler settings.
        if(isolatedWaltChange && target.matches(CPU+"cpufreq/policy[0-9]+/scaling_max_freq"))return null;
        String area=scope(target);
        boolean policy=area.startsWith("policy")||area.startsWith("cpu");
        for(String changed:changes){
            String affected=scope(changed);
            if(affected.equals("unknown")||area.equals(affected))return mismatch(changed);
            if(policy||area.equals("groups")){
                if(affected.equals("cpu")||affected.equals("groups")||changed.endsWith("/related_cpus"))return mismatch(changed);
                if(affected.equals("walt")&&(boundaryDiffers(changed)||!start.containsKey(changed)||!live.containsKey(changed)||!policyExperiment(target)))return mismatch(changed);
                if(area.equals("groups")&&(affected.startsWith("policy")||affected.startsWith("cpu")))return mismatch(changed);
            }
        }
        return null;
    }
    private String mismatch(String key){
        String label=key.replace(CPU+"cpufreq/","").replace("/proc/sys/walt/","WALT ");
        return label+": "+values(key)+" (start → stop → current)";
    }
    boolean matches(String key,String value){return value!=null&&value.equals(start.get(key))&&value.equals(stop.get(key))&&value.equals(live.get(key));}
    String row(String key){
        return key+"\n"+values(key);
    }
    private String values(String key){
        return start.getOrDefault(key,"—")+" → "+stop.getOrDefault(key,"—")+" → "+live.getOrDefault(key,"—");
    }
    long delta(String key){
        try{
            long a=Long.parseLong(start.get(key)),b=Long.parseLong(stop.get(key));
            return a>=0&&b>=a?b-a:-1;
        }catch(NumberFormatException e){return -1;}
    }
    double pressure(String kind){
        long us=delta("@"+kind);
        return paired&&us>=0&&us<=elapsed*1000 ? us/(elapsed*10.0) : Double.NaN;
    }
    boolean activeZram(){
        for(String key:start.keySet())if(key.matches("@/dev/(block/)?zram[0-9]+/used_kb")&&stop.containsKey(key))return true;
        return false;
    }
    String summary(){
        if(!present())return "No local kernel snapshots. Live settings only. Connect HYDRA to root before starting and keep it connected until recording stops.";
        if(!paired)return "Incomplete or mismatched snapshots. Record again with HYDRA connected.";
        if(!hasSettings(start)||!hasSettings(stop))return "Kernel settings missing at a recording boundary. Record again with HYDRA connected.";
        if(!hasSettings(live))return "Current settings unavailable. Connect to root and reopen the session.";
        if(!changes.isEmpty()){
            int during=0;
            for(String key:changes)if(boundaryDiffers(key))during++;
            int later=changes.size()-during;
            String message=during==0?"Start and stop match.":during+(during==1?" setting differs":" settings differ")+" between start and stop.";
            if(later>0)message+=" "+later+(later==1?" setting differs":" settings differ")+" only in the current reading.";
            if(changes.size()==1&&changes.contains(WALT)&&start.containsKey(WALT)&&stop.containsKey(WALT)&&live.containsKey(WALT))
                message+="\nWALT sched_boost · "+values(WALT)
                        +(during==0?"\nCPU and GPU limits can still be evaluated.":
                                isolatedWaltChange?"\nCPU maximums can still be evaluated. Scheduler changes are withheld.":
                                "\nCPU trials paused. GPU trials remain eligible.");
            else message+=" Advisor checks each affected setting separately.";
            return message;
        }
        if(live.isEmpty())return "Start and stop match. Connect to root and reopen the session to compare current settings.";
        return "Start, stop and current readings match. Changes during gameplay may go undetected.";
    }
    List<String> diagnostics(){
        List<String> lines=new ArrayList<>();
        if(!paired)return lines;
        for(String kind:new String[]{"cpu","memory","io"}){
            double value=pressure(kind);
            if(Double.isFinite(value))lines.add(String.format(Locale.US,"%s stalls %.2f%%",kind.toUpperCase(Locale.US),value));
        }
        if(!Double.isFinite(pressure("memory")))lines.add("Memory stall data unavailable · Swappiness trials skipped");
        if(!Double.isFinite(pressure("io")))lines.add("I/O stall data unavailable · Queue trials skipped");
        if(delta("@pswpin")>=0&&delta("@pswpout")>=0)
            lines.add("Swap pages in / out · "+delta("@pswpin")+" / "+delta("@pswpout"));
        if(activeZram()){
            for(String key:start.keySet())if(key.endsWith("/used_kb")&&stop.containsKey(key))
                lines.add(key.substring(1,key.lastIndexOf('/'))+" used · "+start.get(key)+" → "+stop.get(key)+" KiB");
        }
        return lines;
    }
}
