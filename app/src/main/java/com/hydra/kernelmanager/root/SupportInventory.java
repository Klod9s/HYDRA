// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

/** Fixed, shallow, read-only inventory. Unknown files are never opened.
 * The shell's access checks are advisory, not proof that a write will work. */
final class SupportInventory {
    private SupportInventory(){}
    static final int LIMIT=40;
    static final String PROPERTIES="for k in ro.soc.manufacturer ro.soc.model ro.board.platform ro.hardware ro.product.device ro.build.display.id ro.build.version.incremental; do printf '%s: ' \"$k\"; /system/bin/getprop \"$k\"; done";
    private static final String[][] GROUPS={
        {"CPU policies","/sys/devices/system/cpu/cpufreq/policy*/* /sys/devices/system/cpu/cpufreq/* /sys/devices/system/cpu/cpu[0-9]*/cpufreq"},
        {"CPU governor parameters","/sys/devices/system/cpu/cpufreq/policy*/walt/* /sys/devices/system/cpu/cpufreq/policy*/schedutil/* /sys/devices/system/cpu/cpufreq/walt/* /sys/devices/system/cpu/cpufreq/schedutil/*"},
        {"GPU devfreq","/sys/class/devfreq/* /sys/class/devfreq/*/governor /sys/class/devfreq/*/available_frequencies /sys/class/devfreq/*/min_freq /sys/class/devfreq/*/max_freq"},
        {"GPU vendor interfaces","/sys/class/kgsl/* /sys/class/kgsl/kgsl-3d0/* /sys/class/kgsl/kgsl-3d0/devfreq/* /sys/kernel/gpu/* /sys/kernel/ged/* /sys/kernel/ged/hal/* /proc/gpufreq* /proc/gpufreq*/* /proc/ged/*"},
        {"Thermal","/sys/class/thermal/thermal_zone* /sys/class/thermal/cooling_device* /sys/class/thermal/thermal_message/*"},
        {"Scheduling","/proc/sys/kernel/sched* /dev/cpuset/* /dev/cpuctl/* /sys/fs/cgroup/*/cpu.uclamp.*"},
        {"Power and memory","/sys/power/* /sys/module/workqueue/parameters/* /sys/module/cpu_boost/parameters/* /sys/kernel/mm/ksm/* /proc/sys/vm/*"},
        {"Storage","/sys/block/* /sys/block/*/queue/scheduler /sys/block/*/queue/read_ahead_kb /sys/block/zram*/*"}
    };
    static int count(){return GROUPS.length;}
    static String title(int i){return GROUPS[i][0];}
    static String command(int i){
        return "n=0; for p in "+GROUPS[i][1]+"; do "+
                "[ -e \"$p\" ] || [ -L \"$p\" ] || continue; "+
                "if [ \"$n\" -ge "+LIMIT+" ]; then printf '[entry limit reached]\\n'; break; fi; "+
                "n=$((n+1)); if [ ${#p} -gt 240 ]; then printf '[long path omitted]\\n'; continue; fi; "+
                "t=file; [ -d \"$p\" ] && t=dir; [ -L \"$p\" ] && t=link; "+
                "r=no; w=no; [ -r \"$p\" ] && r=yes; [ -w \"$p\" ] && w=yes; "+
                "printf '%s | %s | read=%s write=%s\\n' \"$p\" \"$t\" \"$r\" \"$w\"; "+
                "done; if [ \"$n\" -eq 0 ]; then printf '[no matching accessible entries]\\n'; fi";
    }
}
