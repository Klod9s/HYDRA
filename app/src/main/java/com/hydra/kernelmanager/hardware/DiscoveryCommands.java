// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

/** Constant read-only shell batches; no user input is interpolated. */
public final class DiscoveryCommands {
    private DiscoveryCommands() {}
    private static final String HELPERS =
            "emit() { printf '%s\\t%s\\t%s\\t%s\\n' \"$1\" \"$2\" \"$3\" \"$4\"; }; " +
            "fields() { g=\"$1\"; p=\"$2\"; shift 2; for k in \"$@\"; do " +
            "if [ -r \"$p/$k\" ]; then v=; IFS= read -r v < \"$p/$k\" 2>/dev/null; " +
            "[ -n \"$v\" ] && emit \"$g\" \"$p\" \"$k\" \"$v\"; fi; done; }; ";
    public static final String CPU = HELPERS +
            "for p in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do " +
            "[ -d \"$p\" ] || continue; emit CPU \"$p\" interface cpufreq; " +
            "fields CPU \"$p\" related_cpus affected_cpus scaling_driver scaling_governor " +
            "scaling_available_governors scaling_available_frequencies cpuinfo_min_freq cpuinfo_max_freq " +
            "scaling_min_freq scaling_max_freq scaling_cur_freq; done; :";
    public static final String GPU = HELPERS +
            "p=/sys/class/kgsl/kgsl-3d0; if [ -d \"$p\" ]; then " +
            "emit GPU \"$p\" interface kgsl; fields GPU \"$p\" gpuclk min_gpuclk max_gpuclk gpu_available_frequencies thermal_pwrlevel max_pwrlevel min_pwrlevel freq_table_mhz throttling temp; " +
            "p=/sys/class/kgsl/kgsl-3d0/devfreq; if [ -d \"$p\" ]; then fields GPU \"$p\" governor available_governors " +
            "available_frequencies min_freq max_freq cur_freq; " +
            "for k in min_freq max_freq governor; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
            "emit GPU \"$p\" \"$k\"_writable \"$v\"; done; fi; fi; " +
            "for p in /sys/class/devfreq/*; do [ -d \"$p\" ] || continue; " +
            "n=\"$(readlink -f \"$p\" 2>/dev/null) $p\"; case \"$n\" in " +
            "*gpu*|*GPU*|*mali*|*Mali*|*kgsl*|*adreno*|*3d0*) " +
            "if [ -d /sys/class/kgsl/kgsl-3d0/devfreq ] && " +
            "[ \"$(readlink -f \"$p\")\" = \"$(readlink -f /sys/class/kgsl/kgsl-3d0/devfreq)\" ]; then continue; fi; " +
            "emit GPU \"$p\" interface devfreq; fields GPU \"$p\" name governor available_governors " +
            "available_frequencies min_freq max_freq cur_freq;; esac; done; :";
    public static final String SYSTEM = HELPERS +
            "if meminfo=$(/system/bin/cat /proc/meminfo 2>/dev/null); then printf '%s\\n' \"$meminfo\" | " +
            "while read -r k v unit rest; do case \"$k\" in " +
            "MemTotal:|MemAvailable:|SwapTotal:|SwapFree:) emit MEM /proc/meminfo \"${k%:}\" \"$v $unit\";; esac; done; fi; " +
            // Integer proc sysctls can return EOF after the first short read.
            "for k in swappiness dirty_ratio dirty_background_ratio dirty_bytes dirty_background_bytes; do " +
            "if v=$(/system/bin/cat \"/proc/sys/vm/$k\" 2>/dev/null); then " +
            "[ -n \"$v\" ] && emit MEM /proc/sys/vm \"$k\" \"$v\"; fi; done; " +
            "for k in swappiness dirty_ratio dirty_background_ratio; do if [ -w \"/proc/sys/vm/$k\" ]; then v=yes; else v=no; fi; " +
            "emit MEM /proc/sys/vm \"$k\"_writable \"$v\"; done; " +
            "if swaps=$(/system/bin/cat /proc/swaps 2>/dev/null); then " +
            "printf '%s\\n' \"$swaps\" | (i=0; while IFS= read -r row; do " +
            "emit MEM /proc/swaps row_$i \"$row\"; i=$((i+1)); done; " +
            "emit MEM /proc/swaps row_count \"$i\"; emit MEM /proc/swaps complete yes); fi; " +
            "for p in /sys/block/zram[0-9]*; do [ -d \"$p\" ] || continue; " +
            "emit MEM \"$p\" interface zram; " +
            "for k in disksize initstate comp_algorithm mm_stat; do " +
            "if v=$(/system/bin/cat \"$p/$k\" 2>/dev/null); then " +
            "[ -n \"$v\" ] && emit MEM \"$p\" \"$k\" \"$v\"; fi; done; " +
            "for k in disksize comp_algorithm; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
            "emit MEM \"$p\" \"$k\"_writable \"$v\"; done; done; " +
            "for p in /sys/block/*; do [ -d \"$p/queue\" ] || continue; case \"$p\" in " +
            "*/loop*|*/ram*|*/dm-*|*/zram*) continue;; esac; " +
            "emit IO \"$p\" interface block; p=\"$p/queue\"; " +
            "for k in scheduler read_ahead_kb rotational; do " +
            "if v=$(/system/bin/cat \"$p/$k\" 2>/dev/null); then " +
            "[ -n \"$v\" ] && emit IO \"$p\" \"$k\" \"$v\"; fi; done; " +
            "for k in scheduler read_ahead_kb; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
            "emit IO \"$p\" \"$k\"_writable \"$v\"; done; done; :";
}
