// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import com.hydra.kernelmanager.hardware.CpuBoost;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** Bounded manual tuning of active per-policy WALT governor attributes. */
public final class GovernorTunableTransaction {
    public static final String ROOT="/sys/devices/system/cpu/cpufreq/";
    public enum Setting {
        HISPEED_FREQ("hispeed_freq"), HISPEED_LOAD("hispeed_load"),
        UP_RATE("up_rate_limit_us"), DOWN_RATE("down_rate_limit_us"),
        RTG_BOOST_FREQ("rtg_boost_freq"),
        HISPEED_COND_FREQ("hispeed_cond_freq"),
        ADAPTIVE_LEVEL_1("adaptive_level_1"),
        ADAPTIVE_LOW_FREQ("adaptive_low_freq"),
        ADAPTIVE_HIGH_FREQ("adaptive_high_freq"),
        ADAPTIVE_LEVEL_2("adaptive_level_2"),
        PREDICTIVE_LOAD("pl"),
        BOOST("boost");
        public final String node;
        Setting(String node) { this.node=node; }
    }
    interface Io extends KernelReadIo {
        boolean writable(String node) throws IOException;
        boolean write(String node,String value) throws IOException;
    }
    private GovernorTunableTransaction() {}
    public static boolean supported(String path) {
        return path!=null && path.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})/walt");
    }
    public static String policyPath(String path) {
        return supported(path)?path.substring(0,path.length()-"/walt".length()):null;
    }
    public static Setting fromNode(String node) {
        for (Setting setting:Setting.values()) if (setting.node.equals(node)) return setting;
        return null;
    }
    public static boolean frequency(Setting s) {
        return s==Setting.HISPEED_FREQ || s==Setting.RTG_BOOST_FREQ || s==Setting.HISPEED_COND_FREQ || s==Setting.ADAPTIVE_LEVEL_1 || s==Setting.ADAPTIVE_LOW_FREQ || s==Setting.ADAPTIVE_HIGH_FREQ || s==Setting.ADAPTIVE_LEVEL_2;
    }
    public static String label(Setting s) {
        switch (s) {
            case HISPEED_FREQ: return "Hispeed frequency";
            case HISPEED_LOAD: return "Hispeed load";
            case UP_RATE: return "Up rate limit";
            case DOWN_RATE: return "Down rate limit";
            case RTG_BOOST_FREQ: return "RTG boost frequency";
            case HISPEED_COND_FREQ: return "Conditional hispeed frequency";
            case ADAPTIVE_LEVEL_1: return "Adaptive level 1";
            case ADAPTIVE_LOW_FREQ: return "Adaptive low frequency";
            case ADAPTIVE_HIGH_FREQ: return "Adaptive high frequency";
            case ADAPTIVE_LEVEL_2: return "Adaptive level 2";
            case PREDICTIVE_LOAD: return "Predictive load";
            case BOOST: return "Governor boost";
            default: return s.node;
        }
    }
    private static long number(String raw) {
        if (raw==null || !raw.trim().matches("[0-9]{1,12}")) return -1;
        try { return Long.parseLong(raw.trim()); } catch (NumberFormatException e) { return -1; }
    }
    public static boolean valid(Setting s,String value) {
        if (s==null || value==null) return false;
        if (s==Setting.BOOST) {
            try {
                int boost=Integer.parseInt(value);
                return Integer.toString(boost).equals(value) && boost>=-100 && boost<=1000;
            } catch (NumberFormatException e) { return false; }
        }
        long n=number(value);
        if (n<0 || !Long.toString(n).equals(value)) return false;
        if (frequency(s)) return n<=10000000;
        switch(s) {
            case HISPEED_LOAD: return n<=100;
            case PREDICTIVE_LOAD: return n<=1;
            default: return n<=1000000;
        }
    }
    private static List<Long> steps(String raw,String low,String high) {
        long min=number(low),max=number(high);
        if (raw==null || min<=0 || max<min || max>10000000) return Collections.emptyList();
        TreeSet<Long> values=new TreeSet<>();
        for (String token:raw.trim().split("\\s+")) {
            long n=number(token);
            if (n<min || n>max) return Collections.emptyList();
            values.add(n);
        }
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
    private static boolean permits(Setting s,String value,List<Long> steps,String low,String high,String boostTable) {
        if (!valid(s,value)) return false;
        if (!frequency(s)) return true;
        if (steps.isEmpty()) return false;
        long n=number(value);
        if (n==0) return true;
        if(CpuBoost.disabledBoostStep(boostTable,n,steps))return false;
        // Legacy hispeed keeps its existing step-only contract. Other WALT
        // thresholds may legitimately be off-table, including vendor originals.
        if (s==Setting.HISPEED_FREQ) return steps.contains(n);
        return n>=number(low) && n<=number(high);
    }

    public static boolean canRestore(HardwareSnapshot snapshot,HardwareSnapshot.Device d,Setting s,String original) {
        if (choices(snapshot,d,s).isEmpty()) return false;
        HardwareSnapshot.Device p=policy(snapshot,d.path);
        String low=p.value("cpuinfo_min_freq"),high=p.value("cpuinfo_max_freq");
        return permits(s,original,steps(CpuBoost.eligibleTable(p),low,high),low,high,p.value(CpuBoost.TABLE));
    }
    public static HardwareSnapshot.Device policy(HardwareSnapshot snapshot,String path) {
        String base=policyPath(path);
        if (snapshot!=null && base!=null)
            for (HardwareSnapshot.Device d:snapshot.cpu) if (base.equals(d.path)) return d;
        return null;
    }
    public static List<String> choices(HardwareSnapshot snapshot,HardwareSnapshot.Device d,Setting s) {
        if (d==null || s==null || !supported(d.path) || !"yes".equals(d.value(s.node+"_writable")))
            return Collections.emptyList();
        HardwareSnapshot.Device policy=policy(snapshot,d.path);
        if (policy==null || !"walt".equals(policy.value("scaling_governor"))) return Collections.emptyList();
        String low=policy.value("cpuinfo_min_freq"),high=policy.value("cpuinfo_max_freq");
        List<Long> steps=steps(CpuBoost.eligibleTable(policy),low,high);
        String current=d.value(s.node);
        if (!permits(s,current,steps,low,high,policy.value(CpuBoost.TABLE))) return Collections.emptyList();
        TreeSet<Long> values=new TreeSet<>();
        if (frequency(s)) { values.add(0L); values.addAll(steps); }
        else switch(s) {
            case HISPEED_LOAD: for (long i=0;i<=100;i+=5) values.add(i); break;
            case PREDICTIVE_LOAD: values.add(0L); values.add(1L); break;
            case BOOST: for (long i=-100;i<=1000;i+=25) values.add(i); break;
            default: for (long n:new long[]{0,100,250,500,1000,2000,3000,5000,10000,20000,50000,100000}) values.add(n);
        }
        values.add(Long.parseLong(current));
        List<String> out=new ArrayList<>();
        for (long n:values) out.add(Long.toString(n));
        return Collections.unmodifiableList(out);
    }
    public static String display(Setting s,String value) {
        if (!valid(s,value)) return "Unavailable";
        if (frequency(s)) return "0".equals(value)?"0 (kernel default)":HardwareSnapshotFrequency(value);
        switch(s) {
            case HISPEED_LOAD: case BOOST: return value+"%";
            case PREDICTIVE_LOAD: return "1".equals(value)?"On":"Off";
            default: return value+" µs";
        }
    }
    private static String HardwareSnapshotFrequency(String raw) {
        return com.hydra.kernelmanager.hardware.HardwarePresentation.frequency(raw,1000);
    }
    private static final class Live {
        final String governor,current,low,high,boostTable;
        final List<Long> steps;
        Live(Io io,String path,Setting s) throws IOException {
            String policy=policyPath(path);
            String[] values=frequency(s)
                    ? io.readCpuFrequencyPhase(policy,policy+"/scaling_governor",path+"/"+s.node,policy+"/cpuinfo_min_freq",
                            policy+"/cpuinfo_max_freq",policy+"/scaling_available_frequencies")
                    : io.readMany(policy+"/scaling_governor",path+"/"+s.node);
            governor=values[0].trim(); current=values[1].trim();
            if (frequency(s)) {
                low=values[2].trim(); high=values[3].trim();
                boostTable=values.length==8?values[5]:CpuBoost.UNKNOWN;
                steps=steps(CpuBoost.mergedPhase(values,4,5,2,3),low,high);
            } else { low=""; high=""; boostTable=CpuBoost.UNKNOWN; steps=Collections.emptyList(); }
        }
        boolean stable(Live other) {
            return governor.equals(other.governor) && low.equals(other.low)
                    && high.equals(other.high) && steps.equals(other.steps) && boostTable.equals(other.boostTable);
        }
        boolean ready(Setting s,String expected,String requested) {
            return "walt".equals(governor) && expected.equals(current)
                    && permits(s,current,steps,low,high,boostTable) && permits(s,requested,steps,low,high,boostTable);
        }
    }
    static SystemTuningTransaction.Result run(Io io,String path,Setting s,String expected,String requested) {
        return run(io,path,s,expected,requested,()->true);
    }
    static SystemTuningTransaction.Result run(Io io,String path,Setting s,String expected,String requested,
            java.util.function.BooleanSupplier stillCurrent) {
        if (!supported(path) || !valid(s,expected) || !valid(s,requested))
            return result(CpuLimitTransaction.Status.REJECTED,"Invalid governor tunable request.",null,requested,null);
        boolean attempted=false;
        String original=null;
        try {
            String node=path+"/"+s.node;
            Live first=new Live(io,path,s); original=first.current;
            if(!stillCurrent.getAsBoolean())return cancelled(original,requested,first.current);
            // A valid but changed value is a pre-write conflict, not an
            // uncertain write. Confirm access and stable live dependencies.
            if (!expected.equals(first.current) && first.ready(s,first.current,requested)
                    && permits(s,expected,first.steps,first.low,first.high,first.boostTable) && io.writable(node)) {
                Live confirmed=new Live(io,path,s);
                if(first.stable(confirmed) && confirmed.ready(s,first.current,requested)){
                    if(requested.equals(confirmed.current))
                        return result(CpuLimitTransaction.Status.UNCHANGED,"Already at requested value; no write performed.",original,requested,confirmed.current);
                    return staleValue(original,requested,confirmed.current);
                }
                return result(CpuLimitTransaction.Status.REJECTED,"Governor state changed during validation.",
                        original,requested,confirmed.current,!first.stable(confirmed));
            }
            if (!first.ready(s,expected,requested) || !io.writable(node))
                return result(CpuLimitTransaction.Status.REJECTED,"Governor, current value, frequency table or access changed. Rescan.",original,requested,original,
                        !"walt".equals(first.governor));
            if (expected.equals(requested))
                return result(CpuLimitTransaction.Status.UNCHANGED,"Already selected.",original,requested,original);
            Live fresh=new Live(io,path,s);
            if(first.stable(fresh) && !expected.equals(fresh.current)
                    && fresh.ready(s,fresh.current,requested) && io.writable(node)){
                if(requested.equals(fresh.current)){
                    Live confirmed=new Live(io,path,s);
                    if(fresh.stable(confirmed) && confirmed.ready(s,requested,requested))
                        return result(CpuLimitTransaction.Status.UNCHANGED,"Already at requested value; no write performed.",original,requested,confirmed.current);
                    return result(CpuLimitTransaction.Status.REJECTED,"Governor state changed during validation.",original,requested,confirmed.current,!fresh.stable(confirmed));
                }
                return staleValue(original,requested,fresh.current);
            }
            if (!first.stable(fresh) || !fresh.ready(s,expected,requested))
                return result(CpuLimitTransaction.Status.REJECTED,"Governor state changed during validation.",original,requested,fresh.current,!first.stable(fresh));
            if(!stillCurrent.getAsBoolean())return cancelled(original,requested,fresh.current);
            attempted=true;
            boolean written=io.write(node,requested);
            Live after=new Live(io,path,s);
            if (written && fresh.stable(after) && after.ready(s,requested,requested))
                return result(CpuLimitTransaction.Status.APPLIED,"Governor tunable read-back verified.",original,requested,after.current);
            if (!written && fresh.stable(after) && after.ready(s,original,original))
                return result(CpuLimitTransaction.Status.REJECTED,"Kernel rejected tunable change.",original,requested,after.current);
            return result(CpuLimitTransaction.Status.UNCERTAIN,"Governor or read-back changed. Rescan; no retry.",original,requested,after.current);
        } catch (IOException | RuntimeException e) {
            return result(attempted?CpuLimitTransaction.Status.UNCERTAIN:CpuLimitTransaction.Status.REJECTED,
                    attempted?"Tunable outcome unknown. Rescan.":"Unable to validate governor tunable.",original,requested,null);
        }
    }
    private static SystemTuningTransaction.Result cancelled(String original,String requested,String observed){
        return result(CpuLimitTransaction.Status.REJECTED,"Foreground changed before write; obsolete target cancelled.",original,requested,observed);
    }
    private static SystemTuningTransaction.Result staleValue(String original,String requested,String observed){
        return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,
                "WALT value changed before write; fresh profile replan required.",original,requested,observed,
                false,false,true);
    }
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status,String detail,
            String original,String requested,String observed) {
        return result(status,detail,original,requested,observed,false);
    }
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status,String detail,
            String original,String requested,String observed,boolean companionChanged) {
        return new SystemTuningTransaction.Result(status,detail,original,requested,observed,companionChanged);
    }
}
