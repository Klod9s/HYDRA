// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.DiscoveryCommands;

/** Fixed read set. No paths, values or shell fragments are supplied by ONYX. */
final class AdvisorRead {
    private AdvisorRead() {}
    static final String COMMAND =
        "( LC_ALL=C; export LC_ALL; budget=0; emit() { budget=$((budget+${#1}+${#2}+2)); [ \"$budget\" -le 14000 ] || exit 2; printf '%s\\t%s\\n' \"$1\" \"$2\"; }; " +
        "sample() { for file in \"$@\"; do [ -r \"$file\" ] || continue; " +
        // A byte-at-a-time shell read can return only the first digit of a proc sysctl.
        "case \"$file\" in /proc/sys/*) v=$(/system/bin/cat \"$file\") || continue;; " +
        "*) v=; IFS= read -r v < \"$file\";; esac; [ -n \"$v\" ] && emit \"$file\" \"$v\"; done; }; " +
        "base=/sys/devices/system/cpu/cpufreq; sample \"$base/boost\" /proc/sys/walt/sched_boost; " +
        "set -- \"$base\"/policy[0-9]*; [ -d \"$1\" ] || set -- /sys/devices/system/cpu/cpu[0-9]*/cpufreq; " +
        "for d in \"$@\"; do [ -w \"$d/scaling_governor\" ] && emit \"@$d/governor_writable\" yes; sample \"$d/scaling_min_freq\" \"$d/scaling_max_freq\" \"$d/scaling_governor\" \"$d/related_cpus\" \"$d/boost\"; done; " +
        "for d in \"$base\"/policy[0-9]*/walt \"$base\"/policy[0-9]*/schedutil \"$base/walt\" \"$base/schedutil\"; do " +
        "sample \"$d/rate_limit_us\" \"$d/up_rate_limit_us\" \"$d/down_rate_limit_us\" \"$d/hispeed_load\" \"$d/hispeed_freq\" \"$d/boost\" \"$d/rtg_boost_freq\"; done; " +
        DiscoveryCommands.GPU_IDENTITY_PROBE +
        "kgsl=/sys/class/kgsl/kgsl-3d0/devfreq; kgsl_real=; if [ -d \"$kgsl\" ]; then gpu_identity \"$kgsl\"; kgsl_real=\"$gi_real\"; sample \"$kgsl/min_freq\" \"$kgsl/max_freq\" \"$kgsl/governor\"; fi; " +
        "gpu_count=0; for d in /sys/class/devfreq/*; do [ -d \"$d\" ] || continue; gpu_count=$((gpu_count+1)); [ \"$gpu_count\" -le 128 ] || exit 2; " +
        "gpu_identity \"$d\"; gpu_name=; if [ -r \"$d/name\" ]; then IFS= read -r gpu_name < \"$d/name\"; fi; " +
        "if [ -n \"$kgsl_real\" ] && [ \"$gi_real\" = \"$kgsl_real\" ]; then continue; fi; " +
        "case \"$gi_real $d $gi_driver $gpu_name\" in " + DiscoveryCommands.GPU_SCAN_PATTERN + ") " +
        "sample \"$d/min_freq\" \"$d/max_freq\" \"$d/governor\";; esac; done; " +
        "for g in top-app foreground background system-background; do " +
        "sample /dev/cpuset/$g/cpus /dev/cpuctl/$g/cpu.uclamp.min /dev/cpuctl/$g/cpu.uclamp.max " +
        "/sys/fs/cgroup/$g/cpuset.cpus /sys/fs/cgroup/$g/cpu.uclamp.min /sys/fs/cgroup/$g/cpu.uclamp.max; done; " +
        "sample /proc/sys/vm/swappiness /proc/sys/vm/page-cluster /proc/sys/vm/dirty_ratio /proc/sys/vm/dirty_background_ratio " +
        "/proc/sys/vm/vfs_cache_pressure /sys/block/zram[0-9]*/disksize /sys/block/zram[0-9]*/comp_algorithm; " +
        "for d in /sys/block/*; do case \"$d\" in */ram*|*/loop*|*/dm-*|*/zram*) continue;; esac; " +
        "sample \"$d/queue/scheduler\" \"$d/queue/read_ahead_kb\" \"$d/queue/nr_requests\"; " +
        "if [ -r \"$d/stat\" ]; then read -r reads merged sectors rest < \"$d/stat\"; " +
        "emit \"@$d/reads\" \"$reads\"; emit \"@$d/sectors\" \"$sectors\"; fi; done; " +
        "for k in memory io cpu; do if [ -r /proc/pressure/$k ]; then " +
        "read -r kind a b c total < /proc/pressure/$k; [ \"$kind\" = some ] && emit \"@$k\" \"${total#total=}\"; fi; done; " +
        // Raw CPU time counters for independent endpoint diagnostics (no polling).
        "cpu_count=0; while read -r cpu rest; do case \"$cpu\" in cpu) continue;; cpu[0-9]*) " +
        "cpu_count=$((cpu_count+1)); [ \"$cpu_count\" -le 128 ] || break; emit \"@cpu_stat/$cpu\" \"$rest\";; *) break;; esac; done < /proc/stat; " +
        "while read -r k n rest; do case \"$k\" in pswpin|pswpout|pgmajfault) emit \"@$k\" \"$n\";; esac; done < /proc/vmstat; " +
        "while read -r name type size used rest; do case \"$name\" in */zram[0-9]*) emit \"@$name/used_kb\" \"$used\";; esac; done < /proc/swaps; : ) 2>/dev/null";
}
