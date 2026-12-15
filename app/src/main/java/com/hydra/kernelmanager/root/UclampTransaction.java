// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** Group-level percentage clamps, not global 0–1024 sysctls. */
public final class UclampTransaction {
    public enum Setting {
        MIN("cpu.uclamp.min"), MAX("cpu.uclamp.max");
        public final String node;
        Setting(String node) { this.node = node; }
    }
    interface Io extends KernelReadIo {
        boolean writable(String path) throws IOException;
        boolean leaf(String path) throws IOException;
        boolean write(String path,String value) throws IOException;
    }
    private UclampTransaction() {}
    public static boolean supported(String path) {
        return com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(path)
                || (path != null && path.matches("/dev/cpuctl/(top-app|foreground|background|system-background)"));
    }
    public static int hundredths(Setting setting,String raw) {
        if (setting == null || raw == null) return -1;
        raw = raw.trim();
        if (setting == Setting.MAX && "max".equals(raw)) return 10000;
        if (!raw.matches("[0-9]{1,3}(\\.[0-9]{1,2})?")) return -1;
        String[] parts = raw.split("\\.");
        int n = Integer.parseInt(parts[0])*100;
        if (parts.length == 2)
            n += Integer.parseInt(parts[1])*(parts[1].length()==1?10:1);
        return n <= 10000 ? n : -1;
    }
    private static String format(Setting setting,int n) {
        if (n < 0 || n > 10000) return null;
        if (setting == Setting.MAX && n == 10000) return "max";
        return String.format(Locale.US,"%d.%02d",n/100,n%100);
    }
    public static String normalize(Setting setting,String raw) {
        return format(setting,hundredths(setting,raw));
    }
    public static boolean valid(Setting setting,String value) {
        return value != null && value.equals(normalize(setting,value));
    }
    public static String display(Setting setting,String value) {
        String normalized = normalize(setting,value);
        if (normalized == null) return "Unavailable";
        return "max".equals(normalized) ? "100%" : normalized+"%";
    }
    public static boolean compatible(String min,String max) {
        int lo=hundredths(Setting.MIN,min), hi=hundredths(Setting.MAX,max);
        return lo>=0 && hi>=lo;
    }
    public static boolean permits(Setting setting,String expected,String companion,String requested) {
        if (!valid(setting,expected) || !valid(setting,requested)) return false;
        Setting other=setting==Setting.MIN?Setting.MAX:Setting.MIN;
        if (!valid(other,companion)) return false;
        return setting==Setting.MIN
                ? compatible(expected,companion) && compatible(requested,companion)
                : compatible(companion,expected) && compatible(companion,requested);
    }
    /** Precision is validated by permits(). The picker presets are not a whitelist. */
    static boolean editable(HardwareSnapshot.Device d,Setting setting) {
        return d!=null && setting!=null && supported(d.path) && "yes".equals(d.value("leaf"))
                && "yes".equals(d.value(setting.node+"_writable"))
                && (!com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(d.path)
                || ("yes".equals(d.value("cgroup2_verified")) && "domain".equals(d.value("cgroup.type"))))
                && compatible(d.value(Setting.MIN.node),d.value(Setting.MAX.node));
    }
    public static List<String> choices(HardwareSnapshot.Device d,Setting setting) {
        return choices(d,setting,null);
    }
    public static List<String> choices(HardwareSnapshot.Device d,Setting setting,String plannedOpposite) {
        if(!editable(d,setting))return Collections.emptyList();
        String min=normalize(Setting.MIN,d.value(Setting.MIN.node));
        String max=normalize(Setting.MAX,d.value(Setting.MAX.node));
        if (!compatible(min,max)) return Collections.emptyList();
        String current=setting==Setting.MIN?min:max;
        String other=plannedOpposite!=null?plannedOpposite:(setting==Setting.MIN?max:min);
        Setting opposite=setting==Setting.MIN?Setting.MAX:Setting.MIN;
        if(!valid(opposite,other))return Collections.emptyList();
        int boundary=hundredths(opposite,other);
        int low=setting==Setting.MIN?0:boundary,high=setting==Setting.MIN?boundary:10000;
        TreeSet<Integer> values=new TreeSet<>();
        for(int n=0;n<=10000;n+=500)if(n>=low&&n<=high)values.add(n);
        int observed=hundredths(setting,current);
        if(observed>=low&&observed<=high)values.add(observed);
        values.add(boundary);
        List<String> out=new ArrayList<>();
        for (int n:values) out.add(format(setting,n));
        return Collections.unmodifiableList(out);
    }
    private static final class Live {
        final String min,max;
        Live(Io io,String path) throws IOException {
            String[] values=io.readMany(path+"/"+Setting.MIN.node,path+"/"+Setting.MAX.node);
            min=normalize(Setting.MIN,values[0]); max=normalize(Setting.MAX,values[1]);
        }
        String value(Setting s) { return s==Setting.MIN?min:max; }
        String other(Setting s) { return s==Setting.MIN?max:min; }
        boolean ready(Setting s,String expected,String companion,String requested) {
            return expected.equals(value(s)) && companion.equals(other(s))
                    && permits(s,expected,companion,requested);
        }
    }
    static SystemTuningTransaction.Result run(Io io,String path,Setting setting,
            String expected,String companion,String requested) {
        if (!supported(path) || !permits(setting,expected,companion,requested))
            return result(CpuLimitTransaction.Status.REJECTED,"Invalid utilization clamp request.",null,requested,null,false);
        String original=null;
        boolean attempted=false;
        try {
            String node=path+"/"+setting.node;
            Live first=new Live(io,path);
            original=first.value(setting);
            if (!first.ready(setting,expected,companion,requested) || !io.leaf(path) || !io.writable(node))
                return result(CpuLimitTransaction.Status.REJECTED,"Clamp values, leaf status or access changed. Rescan.",
                        original,requested,original,!companion.equals(first.other(setting)));
            if (expected.equals(requested))
                return result(CpuLimitTransaction.Status.UNCHANGED,"Already selected.",original,requested,original,false);
            Live fresh=new Live(io,path);
            if (!fresh.ready(setting,expected,companion,requested) || !io.leaf(path))
                return result(CpuLimitTransaction.Status.REJECTED,"Clamp state changed during validation.",
                        original,requested,fresh.value(setting),!companion.equals(fresh.other(setting)));
            attempted=true;
            boolean written=io.write(node,requested);
            Live after=new Live(io,path);
            boolean companionChanged=!companion.equals(after.other(setting));
            boolean stable=!companionChanged && io.leaf(path) && compatible(after.min,after.max);
            if (written && stable && requested.equals(after.value(setting)))
                return result(CpuLimitTransaction.Status.APPLIED,"Requested group clamp verified.",original,requested,after.value(setting),false);
            if (!written && stable && original.equals(after.value(setting)))
                return result(CpuLimitTransaction.Status.REJECTED,"Kernel rejected clamp write.",original,requested,after.value(setting),false);
            return result(CpuLimitTransaction.Status.UNCERTAIN,"Clamp outcome differs. Rescan; no retry.",
                    original,requested,after.value(setting),companionChanged);
        } catch (IOException | RuntimeException e) {
            return result(attempted?CpuLimitTransaction.Status.UNCERTAIN:CpuLimitTransaction.Status.REJECTED,
                    attempted?"Clamp outcome unknown. Rescan.":"Unable to validate clamps.",original,requested,null,false);
        }
    }
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status,String detail,
            String original,String requested,String observed,boolean companionChanged) {
        return new SystemTuningTransaction.Result(status,detail,original,requested,observed,companionChanged);
    }
}
