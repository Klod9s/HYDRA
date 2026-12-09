// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** Bounded manual tuning of active per-policy WALT governor attributes. */
public final class GovernorTunableTransaction {
    public static final String ROOT="/sys/devices/system/cpu/cpufreq/";
    public enum Setting {
        HISPEED_FREQ("hispeed_freq"), HISPEED_LOAD("hispeed_load"),
        UP_RATE("up_rate_limit_us"), DOWN_RATE("down_rate_limit_us");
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
    private static long number(String raw) {
        if (raw==null || !raw.trim().matches("[0-9]{1,12}")) return -1;
        try { return Long.parseLong(raw.trim()); } catch (NumberFormatException e) { return -1; }
    }
    public static boolean valid(Setting s,String value) {
        long n=number(value);
        if (s==null || n<0 || !Long.toString(n).equals(value)) return false;
        switch(s) {
            case HISPEED_FREQ: return n<=10000000;
            case HISPEED_LOAD: return n<=100;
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
    private static boolean permits(Setting s,String value,List<Long> steps) {
        return valid(s,value) && (s!=Setting.HISPEED_FREQ || (!steps.isEmpty()
                && ("0".equals(value) || steps.contains(number(value)))));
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
        List<Long> steps=steps(policy.value("scaling_available_frequencies"),policy.value("cpuinfo_min_freq"),policy.value("cpuinfo_max_freq"));
        String current=d.value(s.node);
        if (!permits(s,current,steps)) return Collections.emptyList();
        TreeSet<Long> values=new TreeSet<>();
        switch(s) {
            case HISPEED_FREQ: values.add(0L); values.addAll(steps); break;
            case HISPEED_LOAD: for (long i=0;i<=100;i+=5) values.add(i); break;
            default: for (long n:new long[]{0,100,250,500,1000,2000,3000,5000,10000,20000,50000,100000}) values.add(n);
        }
        values.add(number(current));
        List<String> out=new ArrayList<>();
        for (long n:values) out.add(Long.toString(n));
        return Collections.unmodifiableList(out);
    }
    public static String display(Setting s,String value) {
        if (!valid(s,value)) return "Unavailable";
        switch(s) {
            case HISPEED_FREQ: return "0".equals(value)?"0 (kernel default behavior)":HardwareSnapshotFrequency(value);
            case HISPEED_LOAD: return value+"%";
            default: return value+" µs";
        }
    }
    private static String HardwareSnapshotFrequency(String raw) {
        return com.hydra.kernelmanager.hardware.HardwarePresentation.frequency(raw,1000);
    }
    private static final class Live {
        final String governor,current,low,high;
        final List<Long> steps;
        Live(Io io,String path,Setting s) throws IOException {
            String policy=policyPath(path);
            String[] values=s==Setting.HISPEED_FREQ
                    ? io.readMany(policy+"/scaling_governor",path+"/"+s.node,policy+"/cpuinfo_min_freq",
                            policy+"/cpuinfo_max_freq",policy+"/scaling_available_frequencies")
                    : io.readMany(policy+"/scaling_governor",path+"/"+s.node);
            governor=values[0].trim(); current=values[1].trim();
            if (s==Setting.HISPEED_FREQ) {
                low=values[2].trim(); high=values[3].trim(); steps=steps(values[4],low,high);
            } else { low=""; high=""; steps=Collections.emptyList(); }
        }
        boolean stable(Live other) {
            return governor.equals(other.governor) && low.equals(other.low)
                    && high.equals(other.high) && steps.equals(other.steps);
        }
        boolean ready(Setting s,String expected,String requested) {
            return "walt".equals(governor) && expected.equals(current)
                    && permits(s,current,steps) && permits(s,requested,steps);
        }
    }
    static SystemTuningTransaction.Result run(Io io,String path,Setting s,String expected,String requested) {
        if (!supported(path) || !valid(s,expected) || !valid(s,requested))
            return result(CpuLimitTransaction.Status.REJECTED,"Invalid governor tunable request.",null,requested,null);
        boolean attempted=false;
        String original=null;
        try {
            String node=path+"/"+s.node;
            Live first=new Live(io,path,s); original=first.current;
            if (!first.ready(s,expected,requested) || !io.writable(node))
                return result(CpuLimitTransaction.Status.REJECTED,"Governor, current value, frequency table or access changed. Rescan.",original,requested,original,
                        !"walt".equals(first.governor));
            if (expected.equals(requested))
                return result(CpuLimitTransaction.Status.UNCHANGED,"Already selected.",original,requested,original);
            Live fresh=new Live(io,path,s);
            if (!first.stable(fresh) || !fresh.ready(s,expected,requested))
                return result(CpuLimitTransaction.Status.REJECTED,"Governor state changed during validation.",original,requested,fresh.current,!first.stable(fresh));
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
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status,String detail,
            String original,String requested,String observed) {
        return result(status,detail,original,requested,observed,false);
    }
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status,String detail,
            String original,String requested,String observed,boolean companionChanged) {
        return new SystemTuningTransaction.Result(status,detail,original,requested,observed,companionChanged);
    }
}
