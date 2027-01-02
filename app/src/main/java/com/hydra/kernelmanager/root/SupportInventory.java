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
        // Metadata only. Separate quota so a large KGSL or GED directory cannot hide these.
        {"MediaTek GPU limits (read-only in HYDRA, access flags only)",
                "/proc/gpufreq/gpufreq_opp_max_freq /proc/gpufreq/gpufreq_opp_freq " +
                "/proc/gpufreqv2/limit_table /proc/gpufreqv2/fix_target_opp_index " +
                "/sys/kernel/ged/hal/custom_upbound_gpu_freq /sys/kernel/ged/hal/custom_boost_gpu_freq"},
        {"GPU vendor interfaces","/sys/class/kgsl/* /sys/class/kgsl/kgsl-3d0/* /sys/class/kgsl/kgsl-3d0/devfreq/* /sys/kernel/gpu/* /sys/kernel/ged/* /sys/kernel/ged/hal/* /proc/gpufreq* /proc/gpufreq*/* /proc/ged/*"},
        {"Thermal","/sys/class/thermal/thermal_zone* /sys/class/thermal/cooling_device* /sys/class/thermal/thermal_message/*"},
        {"Scheduling","/proc/sys/kernel/sched* /dev/cpuset/* /dev/cpuctl/* /sys/fs/cgroup/*/cpu.uclamp.*"},
        {"Power and memory","/sys/power/* /sys/module/workqueue/parameters/* /sys/module/cpu_boost/parameters/* /sys/kernel/mm/ksm/* /proc/sys/vm/*"},
        {"Storage","/sys/block/* /sys/block/*/queue/scheduler /sys/block/*/queue/read_ahead_kb /sys/block/zram*/*"}
    };
    static int count(){return GROUPS.length;}
    static String title(int i){return GROUPS[i][0];}
    static String command(int i){
        // Sample every fixed glob before filling spare slots. A large early
        // directory must not hide later interfaces (e.g. cooling devices).
        String[] patterns=GROUPS[i][1].split(" ");
        int quota=LIMIT/patterns.length;
        String globs="'"+String.join("' '",patterns)+"'";
        return "n=0; extra=0; for pass in 1 2; do "+
                "if [ \"$pass\" -eq 2 ] && [ \"$extra\" -eq 0 ]; then break; fi; "+
                "for pattern in "+globs+"; do seen=0; "+
                // Only the hard-coded pattern is expanded. Quote all matched paths.
                "for p in $pattern; do "+
                "[ -e \"$p\" ] || [ -L \"$p\" ] || continue; "+
                "seen=$((seen+1)); if [ \"$pass\" -eq 1 ]; then "+
                "if [ \"$seen\" -gt "+quota+" ]; then extra=1; break; fi; "+
                "elif [ \"$seen\" -le "+quota+" ]; then continue; fi; "+
                "if [ \"$n\" -ge "+LIMIT+" ]; then printf '[entry limit reached]\\n'; break 3; fi; "+
                "n=$((n+1)); if [ ${#p} -gt 240 ]; then printf '[long path omitted]\\n'; continue; fi; "+
                "t=file; [ -d \"$p\" ] && t=dir; [ -L \"$p\" ] && t=link; "+
                "r=no; w=no; [ -r \"$p\" ] && r=yes; [ -w \"$p\" ] && w=yes; "+
                "printf '%s | %s | read=%s write=%s\\n' \"$p\" \"$t\" \"$r\" \"$w\"; "+
                "done; done; done; if [ \"$n\" -eq 0 ]; then printf '[no matching accessible entries]\\n'; fi";
    }
}
