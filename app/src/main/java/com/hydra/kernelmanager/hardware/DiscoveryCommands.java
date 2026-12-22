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
    private static final String BOOST_FIELDS =
            "boost_field() { bf_node=\"$1\"; bf_key=\"$2\"; bf_value=Unavailable; " +
            "if [ ! -e \"$bf_node\" ]; then bf_value=Absent; " +
            "elif [ -r \"$bf_node\" ]; then bf_read=; " +
            "if IFS= read -r bf_read < \"$bf_node\" 2>/dev/null || [ -n \"$bf_read\" ]; then case \"$bf_read\" in *[![:space:]]*) bf_value=\"$bf_read\";; *) [ \"$bf_key\" = scaling_boost_frequencies ] && bf_value=None;; esac; fi; fi; " +
            "emit CPU \"$p\" \"$bf_key\" \"$bf_value\"; }; ";
    private static final String MODERN_CPU = HELPERS + BOOST_FIELDS +
            "for p in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do " +
            "[ -d \"$p\" ] || continue; emit CPU \"$p\" interface cpufreq; " +
            "fields CPU \"$p\" related_cpus affected_cpus scaling_driver scaling_governor " +
            "scaling_available_governors scaling_available_frequencies cpuinfo_min_freq cpuinfo_max_freq " +
            "scaling_min_freq scaling_max_freq scaling_cur_freq; " +
            "boost_field \"$p/scaling_boost_frequencies\" scaling_boost_frequencies; " +
            "boost_field \"$p/boost\" boost; " +
            "boost_field /sys/devices/system/cpu/cpufreq/boost global_boost; " +
            "for k in boost global_boost; do node=\"$p/boost\"; [ \"$k\" = global_boost ] && node=/sys/devices/system/cpu/cpufreq/boost; " +
            "if [ -f \"$node\" ] && [ -w \"$node\" ]; then v=yes; else v=no; fi; emit CPU \"$p\" \"${k}_writable\" \"$v\"; done; done; :";
    // Legacy discovery is read-only. Do not run it for targeted modern writes.
    private static final String LEGACY_CPU = HELPERS +
            "count=0; for p in /sys/devices/system/cpu/cpu[0-9]*/cpufreq; do " +
            "[ -d \"$p\" ] || continue; n=${p%/cpufreq}; n=${n##*/cpu}; " +
            "case \"$n\" in ''|*[!0-9]*) continue;; esac; " +
            "[ \"$count\" -lt 128 ] || break; count=$((count+1)); " +
            "emit CPU \"$p\" interface legacy_cpufreq; " +
            "for k in scaling_min_freq scaling_max_freq scaling_governor; do "+
            "if [ -w \"$p/$k\" ]; then emit CPU \"$p\" \"${k}_writable\" yes; fi; done; " +
            "real=$(readlink -f \"$p\" 2>/dev/null) || real=; " +
            "case \"$real\" in /sys/devices/system/cpu/*) emit CPU \"$p\" canonical_path \"$real\";; esac; " +
            "fields CPU \"$p\" related_cpus affected_cpus scaling_driver scaling_governor " +
            "scaling_available_governors scaling_available_frequencies cpuinfo_min_freq cpuinfo_max_freq " +
            "scaling_min_freq scaling_max_freq scaling_cur_freq; done; :";
    public static final String CPU = MODERN_CPU + "; found=no; " +
            "for q in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do " +
            "[ -d \"$q\" ] && { found=yes; break; }; done; " +
            "if [ \"$found\" = no ]; then " + LEGACY_CPU + "; fi; :";
    private static final String GPU_KGSL = HELPERS +
            "p=/sys/class/kgsl/kgsl-3d0; if [ -d \"$p\" ]; then " +
            "emit GPU \"$p\" interface kgsl; fields GPU \"$p\" gpuclk min_gpuclk max_gpuclk gpu_available_frequencies thermal_pwrlevel max_pwrlevel min_pwrlevel freq_table_mhz throttling temp; " +
            "p=/sys/class/kgsl/kgsl-3d0/devfreq; if [ -d \"$p\" ]; then fields GPU \"$p\" governor available_governors " +
            "available_frequencies min_freq max_freq cur_freq; " +
            "for k in min_freq max_freq governor; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
            "emit GPU \"$p\" \"$k\"_writable \"$v\"; done; fi; fi; ";
    // Metadata probes run only on explicit GPU discovery, not the existing KGSL refresh path.
    /** Shared identity probe for discovery and Advisor's recording boundaries. */
    public static final String GPU_IDENTITY_PROBE =
            "gpu_identity() { gi_path=\"$1\"; gi_real=; gi_driver=; " +
            "gi_real=$(readlink -f \"$gi_path\" 2>/dev/null) || gi_real=; " +
            "case \"$gi_real\" in /sys/devices/*/devfreq/*) ;; *) gi_real=;; esac; " +
            "if [ -L \"$gi_path/device/driver\" ]; then gi_driver=$(readlink -f \"$gi_path/device/driver\" 2>/dev/null); fi; " +
            "if [ -z \"$gi_driver\" ] && [ -n \"$gi_real\" ]; then gi_parent=${gi_real%/devfreq/*}; " +
            "if [ -L \"$gi_parent/driver\" ]; then gi_driver=$(readlink -f \"$gi_parent/driver\" 2>/dev/null); fi; fi; " +
            "case \"$gi_driver\" in /sys/bus/*/drivers/*) gi_driver=${gi_driver##*/};; *) gi_driver=;; esac; }; ";
    private static final String GPU_IDENTITY = GPU_IDENTITY_PROBE +
            "gpu_meta() { [ -n \"$gi_real\" ] && emit GPU \"$1\" canonical_path \"$gi_real\"; " +
            "[ -n \"$gi_driver\" ] && emit GPU \"$1\" driver \"$gi_driver\"; :; }; " +
            "gpu_access() { for ga_node in min_freq max_freq governor; do " +
            "if [ -w \"$1/$ga_node\" ]; then ga_value=yes; else ga_value=no; fi; " +
            "emit GPU \"$1\" \"${ga_node}_writable\" \"$ga_value\"; done; }; ";
    // Vendor procfs reports are diagnostic-only. Their indices and units vary by kernel.
    private static final String GPU_VENDOR_REPORTS =
            "for vp in /proc/gpufreq /proc/gpufreqv2; do [ -d \"$vp\" ] || continue; " +
            "case \"$vp\" in /proc/gpufreq) nodes='gpufreq_var_dump gpufreq_opp_dump';; " +
            "*) nodes='gpufreq_status gpu_working_opp_table gpu_signed_opp_table';; esac; " +
            "for vn in $nodes; do [ -r \"$vp/$vn\" ] || continue; " +
            "emit GPU \"$vp\" interface mediatek_proc; emit GPU \"$vp\" \"${vn}_present\" yes; " +
            "/system/bin/head -c 4096 \"$vp/$vn\" 2>/dev/null | (i=0; while IFS= read -r line; do " +
            "i=$((i+1)); [ \"$i\" -le 16 ] || break; " +
            "v=$(printf '%.240s' \"$line\"); [ -n \"$v\" ] && emit GPU \"$vp\" \"${vn}_line_$i\" \"$v\"; done); " +
            "done; done; :";
    // Vendor hints may use different units from devfreq. Report their presence
    // even on kernels with no GPU class entry. Never submit them as limits.
    private static final String MALI_HINTS =
            "if [ ! -d /sys/class/kgsl/kgsl-3d0 ]; then mh_count=0; " +
            "for mh in /sys/devices/platform/*.mali /sys/devices/platform/*/*.mali; do " +
            "[ -r \"$mh/hint_min_freq\" ] || [ -r \"$mh/hint_max_freq\" ] || continue; " +
            "mh_count=$((mh_count+1)); [ \"$mh_count\" -le 4 ] || break; " +
            "emit GPU \"$mh\" interface mali_hints; fields GPU \"$mh\" hint_min_freq hint_max_freq; " +
            "done; fi; :";
    // Candidate discovery is intentionally broad; GpuAdapterCatalog validates driver,
    // canonical endpoint, units and writable fields before any recommendation.
    public static final String GPU_SCAN_PATTERN = "*[gG][pP][uU]*|*[mM][aA][lL][iI]*|*[kK][gG][sS][lL]*|*[aA][dD][rR][eE][nN][oO]*|*3[dD]0*|*[gG]3[dD]*|*[xX][cC][lL][iI][pP][sS][eE]*|*[pP][vV][rR]*|*[pP][oO][wW][eE][rR][vV][rR]*|*[pP][aA][nN][fF][rR][oO][sS][tT]*|*[pP][aA][nN][tT][hH][oO][rR]*|*[sS][gG][pP][uU]*|*[kK][bB][aA][sS][eE]*|*[pP][vV][rR][sS][rR][vV][kK][mM]*|*[aA][mM][dD][gG][pP][uU]*";
    public static final String GPU = GPU_KGSL + GPU_IDENTITY +
            "kgsl_real=; p=/sys/class/kgsl/kgsl-3d0/devfreq; if [ -d \"$p\" ]; then gpu_identity \"$p\"; kgsl_real=\"$gi_real\"; gpu_meta \"$p\"; fi; " +
            "gpu_count=0; for p in /sys/class/devfreq/*; do [ -d \"$p\" ] || continue; " +
            "gpu_count=$((gpu_count+1)); if [ \"$gpu_count\" -gt 128 ]; then " +
            "emit GPU /sys/class/devfreq scan_status truncated; break; fi; " +
            "gpu_identity \"$p\"; gpu_name=; if [ -r \"$p/name\" ]; then IFS= read -r gpu_name < \"$p/name\" 2>/dev/null; fi; " +
            "n=\"$gi_real $p $gi_driver $gpu_name\"; case \"$n\" in " +
            GPU_SCAN_PATTERN + ") " +
            "if [ -n \"$kgsl_real\" ] && [ \"$gi_real\" = \"$kgsl_real\" ]; then continue; fi; " +
            "emit GPU \"$p\" interface devfreq; gpu_meta \"$p\"; fields GPU \"$p\" name governor available_governors " +
            "available_frequencies min_freq max_freq cur_freq; gpu_access \"$p\";; esac; done; " + GPU_VENDOR_REPORTS + "; " + MALI_HINTS;
    private static final String MEMINFO = HELPERS +
            "if meminfo=$(/system/bin/cat /proc/meminfo 2>/dev/null); then printf '%s\\n' \"$meminfo\" | " +
            "while read -r k v unit rest; do case \"$k\" in " +
            "MemTotal:|MemAvailable:|SwapTotal:|SwapFree:) emit MEM /proc/meminfo \"${k%:}\" \"$v $unit\";; esac; done; fi; " ;
    private static final String SWAP_RA_INFO =
            "if v=$(/system/bin/cat /sys/kernel/mm/swap/vma_ra_enabled 2>/dev/null); then " +
            "[ -n \"$v\" ] && emit MEM /proc/sys/vm swap_vma_readahead_sysfs \"$v\"; fi; ";
    private static final String MEMORY = MEMINFO +
            // Integer proc sysctls can return EOF after the first short read.
            "for k in swappiness dirty_ratio dirty_background_ratio dirty_bytes dirty_background_bytes vfs_cache_pressure dirty_expire_centisecs dirty_writeback_centisecs page-cluster compaction_proactiveness min_free_kbytes watermark_scale_factor watermark_boost_factor vfs_cache_pressure_denom swap_vma_readahead; do " +
            "if v=$(/system/bin/cat \"/proc/sys/vm/$k\" 2>/dev/null); then " +
            "[ -n \"$v\" ] && emit MEM /proc/sys/vm \"$k\" \"$v\"; fi; done; " +
            "for k in swappiness dirty_ratio dirty_background_ratio vfs_cache_pressure dirty_expire_centisecs dirty_writeback_centisecs page-cluster compaction_proactiveness; do if [ -w \"/proc/sys/vm/$k\" ]; then v=yes; else v=no; fi; " +
            "emit MEM /proc/sys/vm \"$k\"_writable \"$v\"; done; " + SWAP_RA_INFO;
    private static final String ZRAM_NODES = HELPERS +
            "if swaps=$(/system/bin/cat /proc/swaps 2>/dev/null); then " +
            "printf '%s\\n' \"$swaps\" | (i=0; while IFS= read -r row; do " +
            "emit MEM /proc/swaps row_$i \"$row\"; i=$((i+1)); done; " +
            "emit MEM /proc/swaps row_count \"$i\"; emit MEM /proc/swaps complete yes); fi; " +
            "for p in /sys/block/zram[0-9]*; do [ -d \"$p\" ] || continue; " +
            "emit MEM \"$p\" interface zram; " +
            "for k in disksize initstate comp_algorithm mm_stat; do " +
            "[ -r \"$p/$k\" ] || continue; v=; if IFS= read -r v < \"$p/$k\" 2>/dev/null || v=$(/system/bin/cat \"$p/$k\" 2>/dev/null); then " +
            "[ -n \"$v\" ] && emit MEM \"$p\" \"$k\" \"$v\"; fi; done; " +
            "for k in disksize comp_algorithm; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
            "emit MEM \"$p\" \"$k\"_writable \"$v\"; done; done; " ;
    private static final String IOSCHED_FIELDS =
            "for k in back_seek_max back_seek_penalty fifo_expire_async fifo_expire_sync low_latency max_budget slice_idle slice_idle_us timeout_sync read_lat_nsec write_lat_nsec fifo_batch front_merges prio_aging_expire read_expire write_expire writes_starved strict_guarantees async_depth; do " +
            "[ -r \"$p/iosched/$k\" ] || continue; v=; " +
            "if IFS= read -r v < \"$p/iosched/$k\" 2>/dev/null || v=$(/system/bin/cat \"$p/iosched/$k\" 2>/dev/null); then " +
            "[ -n \"$v\" ] || continue; emit IO \"$p\" \"iosched/$k\" \"$v\"; " +
            "if [ -w \"$p/iosched/$k\" ]; then v=yes; else v=no; fi; emit IO \"$p\" \"iosched/${k}_writable\" \"$v\"; fi; done; ";
    private static final String STORAGE = HELPERS +
            "for p in /sys/block/*; do [ -d \"$p/queue\" ] || continue; case \"$p\" in " +
            "*/loop*|*/ram*|*/dm-*|*/zram*) continue;; esac; " +
            "emit IO \"$p\" interface block; p=\"$p/queue\"; " +
            "for k in scheduler read_ahead_kb nr_requests nomerges rotational rq_affinity iostats add_random; do " +
            "[ -r \"$p/$k\" ] || continue; v=; if IFS= read -r v < \"$p/$k\" 2>/dev/null || v=$(/system/bin/cat \"$p/$k\" 2>/dev/null); then " +
            "[ -n \"$v\" ] && emit IO \"$p\" \"$k\" \"$v\"; fi; done; " +
            "for k in scheduler read_ahead_kb nr_requests nomerges rotational rq_affinity iostats add_random; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
            "emit IO \"$p\" \"$k\"_writable \"$v\"; done; " + IOSCHED_FIELDS + "done; :";
    private static final String ZRAM = MEMINFO + ZRAM_NODES;
    public static final String SYSTEM = MEMORY + ZRAM_NODES + STORAGE;

    // Single-line sysfs/cgroup attributes can be read without starting a cat
    // process. A short read/EOF falls back to cat; proc sysctl nodes always use
    // cat because some handlers truncate after the first byte on shell read.
    private static final String SCHED_HELPERS = HELPERS +
            "sched_fields() { sf_path=\"$1\"; shift; for sf_key in \"$@\"; do " +
            "[ -f \"$sf_path/$sf_key\" ] || continue; sf_value=; " +
            "case \"$sf_path/$sf_key\" in /proc/*|*/target_loads|*/zone_max_util_pct) " +
            "sf_value=$(/system/bin/cat \"$sf_path/$sf_key\" 2>/dev/null) || continue;; " +
            "*) if ! IFS= read -r sf_value < \"$sf_path/$sf_key\" 2>/dev/null; then " +
            "sf_value=$(/system/bin/cat \"$sf_path/$sf_key\" 2>/dev/null) || continue; fi;; esac; " +
            "[ -n \"$sf_value\" ] || sf_value='<empty>'; " +
            "emit SCHED \"$sf_path\" \"$sf_key\" \"$sf_value\"; done; }; ";

    private static final String GROUP_FIELDS =
            "cpus cpuset.cpus effective_cpus cpuset.effective_cpus cpuset.cpus.effective " +
            "cpu.uclamp.min cpu.uclamp.max uclamp.min uclamp.max cpu.shares cpu.weight cpu.max " +
            "schedtune.boost schedtune.prefer_idle";

    private static final String V2_GROUP_FIELDS =
            "cgroup.controllers cgroup.subtree_control cgroup.type cpuset.cpus.partition " +
            "cpuset.cpus.exclusive cpuset.cpus.exclusive.effective cpu.uclamp.min cpu.uclamp.max";

    private static String groupBatch(String root) {
        return SCHED_HELPERS + "root='" + root + "'; if [ -d \"$root\" ]; then " +
                "count=0; examined=0; seen='|'; for dir in \"$root\" \"$root/top-app\" \"$root/foreground\" " +
                "\"$root/background\" \"$root/system-background\" \"$root/restricted\" \"$root/\"*; do " +
                "[ -d \"$dir\" ] || continue; name=${dir##*/}; examined=$((examined+1)); [ \"$examined\" -le 128 ] || break; " +
                "case \"$name\" in uid_*|pid_*|app_*|user_*|session-*|*'|'*) continue;; esac; " +
                "case \"$seen\" in *\"|$dir|\"*) continue;; esac; seen=\"$seen$dir|\"; " +
                "if [ -f \"$dir/cpus\" ] || [ -f \"$dir/cpuset.cpus\" ] || " +
                "[ -f \"$dir/cpuset.cpus.effective\" ] || [ -f \"$dir/cpu.uclamp.min\" ] || " +
                "[ -f \"$dir/uclamp.min\" ] || [ -f \"$dir/cpu.shares\" ] || " +
                "[ -f \"$dir/cpu.weight\" ] || [ -f \"$dir/schedtune.boost\" ]; then " +
                "sched_fields \"$dir\" " + GROUP_FIELDS + "; " +
                (root.equals("/sys/fs/cgroup")?"sched_fields \"$dir\" "+V2_GROUP_FIELDS+"; ":"")+
                "count=$((count+1)); " +
                "[ \"$count\" -lt 12 ] || break; fi; done; fi; :";
    }

    /** Separate manual discovery, not part of foreground profile sampling. */
    public static final String CORE_CONTROL = HELPERS +
            "base=/sys/devices/system/cpu; info=\"$base/hydra_core_control\"; " +
            "for k in possible present online; do v=; if ! IFS= read -r v < \"$base/$k\" 2>/dev/null; then " +
            "v=$(/system/bin/cat \"$base/$k\" 2>/dev/null) || continue; fi; " +
            "[ -n \"$v\" ] && emit SCHED \"$info\" \"$k\" \"$v\"; done; " +
            "count=0; for p in \"$base\"/cpu[0-9]*/online; do [ -f \"$p\" ] || continue; " +
            "d=${p%/online}; k=${d##*/}; v=; if ! IFS= read -r v < \"$p\" 2>/dev/null; then " +
            "v=$(/system/bin/cat \"$p\" 2>/dev/null) || continue; fi; " +
            "[ \"$v\" = 0 ] || [ \"$v\" = 1 ] || continue; emit SCHED \"$info\" \"$k\" \"$v\"; " +
            "if [ -w \"$p\" ]; then v=yes; else v=no; fi; emit SCHED \"$info\" \"${k}_writable\" \"$v\"; " +
            "count=$((count+1)); [ \"$count\" -lt 128 ] || break; done; :";
    private static final String SCHED_GLOBAL = SCHED_HELPERS +
            "sched_fields /sys/devices/system/cpu possible present online offline; " +
            "sched_fields /proc/sys/kernel sched_util_clamp_min sched_util_clamp_max " +
            "sched_util_clamp_min_rt_default sched_boost sched_upmigrate sched_downmigrate " +
            "sched_group_upmigrate sched_group_downmigrate sched_walt_rotate_big_tasks " +
            "sched_migration_cost_ns sched_latency_ns sched_min_granularity_ns " +
            "sched_wakeup_granularity_ns sched_energy_aware sched_autogroup_enabled; " +
            "sched_fields /proc/sys/walt sched_boost sched_upmigrate sched_downmigrate " +
            "sched_group_upmigrate sched_group_downmigrate sched_walt_rotate_big_tasks " +
            "sched_high_irqload sched_ravg_window_nr_ticks sched_min_task_util_for_boost " +
            "sched_min_task_util_for_colocation; :";

    private static final String SCHED_POLICIES = SCHED_HELPERS +
            "count=0; for dir in /sys/devices/system/cpu/cpufreq/walt " +
            "/sys/devices/system/cpu/cpufreq/schedutil /sys/devices/system/cpu/cpufreq/policy[0-9]*/walt " +
            "/sys/devices/system/cpu/cpufreq/policy[0-9]*/schedutil; do [ -d \"$dir\" ] || continue; " +
            "sched_fields \"$dir\" rate_limit_us up_rate_limit_us down_rate_limit_us hispeed_freq " +
            "hispeed_load target_loads pl rtg_boost_freq adaptive_low_freq adaptive_high_freq " +
            "adaptive_level_1 adaptive_level_2 hispeed_cond_freq boost zone_max_util_pct; " +
            "case \"$dir\" in */policy[0-9]*/walt) " +
            "for k in hispeed_freq hispeed_load up_rate_limit_us down_rate_limit_us rtg_boost_freq hispeed_cond_freq adaptive_low_freq adaptive_high_freq adaptive_level_1 adaptive_level_2 pl boost; do " +
            "[ -f \"$dir/$k\" ] || continue; if [ -w \"$dir/$k\" ]; then v=yes; else v=no; fi; " +
            "emit SCHED \"$dir\" \"$k\"_writable \"$v\"; done;; esac; " +
            "count=$((count+1)); [ \"$count\" -lt 12 ] || break; done; :";

    private static final String CPUSET_ACCESS = SCHED_HELPERS +
            "for dir in /dev/cpuset/top-app /dev/cpuset/foreground /dev/cpuset/background /dev/cpuset/system-background /dev/cpuset/restricted; do " +
            "[ -f \"$dir/cpus\" ] || continue; " +
            "if [ -w \"$dir/cpus\" ]; then v=yes; else v=no; fi; emit SCHED \"$dir\" cpus_writable \"$v\"; " +
            "v=yes; if [ ! -r \"$dir\" ] || [ ! -x \"$dir\" ]; then v=no; fi; " +
            "for child in \"$dir/\"* \"$dir/\".[!.]* \"$dir/\"..?*; do " +
            "if [ -d \"$child\" ]; then v=no; break; fi; done; emit SCHED \"$dir\" leaf \"$v\"; done; :";

    private static final String UCLAMP_ACCESS = SCHED_HELPERS +
            "for dir in /dev/cpuctl/top-app /dev/cpuctl/foreground /dev/cpuctl/background /dev/cpuctl/system-background; do " +
            "[ -f \"$dir/cpu.uclamp.min\" ] && [ -f \"$dir/cpu.uclamp.max\" ] || continue; " +
            "for k in cpu.uclamp.min cpu.uclamp.max; do if [ -w \"$dir/$k\" ]; then v=yes; else v=no; fi; " +
            "emit SCHED \"$dir\" \"$k\"_writable \"$v\"; done; " +
            "v=yes; if [ ! -r \"$dir\" ] || [ ! -x \"$dir\" ]; then v=no; fi; " +
            "for child in \"$dir/\"* \"$dir/\".[!.]* \"$dir/\"..?*; do " +
            "if [ -d \"$child\" ]; then v=no; break; fi; done; emit SCHED \"$dir\" leaf \"$v\"; done; :";

    private static String unifiedGroupDiscovery(String path,boolean includeHeader){
        String clamp=CgroupV2.clampGroup(path)?"if "+CgroupV2.clampGuard(path)+"; then emit SCHED \"$d\" cgroup2_verified yes; emit SCHED \"$d\" leaf yes; "+
                "for k in cpu.uclamp.min cpu.uclamp.max; do if [ -w \"$d/$k\" ]; then v=yes; else v=no; fi; "+
                "emit SCHED \"$d\" \"${k}_writable\" \"$v\"; done; fi; ":"";
        String prefix=includeHeader?SCHED_HELPERS+"if [ -d /sys/fs/cgroup ]; then sched_fields /sys/fs/cgroup "+GROUP_FIELDS+" "+V2_GROUP_FIELDS+"; fi; ":"";
        return prefix+"d='"+path+"'; if [ -d \"$d\" ]; then "+
                (includeHeader?"":"")+
                "sched_fields \"$d\" "+GROUP_FIELDS+" "+V2_GROUP_FIELDS+"; "+
                "identity=$(stat -c '%d:%i' \"$d\" 2>/dev/null) && emit SCHED \"$d\" group_identity \"$identity\"; "+clamp+
                "if [ -f \"$d/cpuset.cpus\" ] && "+CgroupV2.cpusetGuard(path)+"; then "+
                "emit SCHED \"$d\" cpuset2_verified yes; emit SCHED \"$d\" leaf yes; "+
                "if [ -w \"$d/cpuset.cpus\" ]; then v=yes; else v=no; fi; emit SCHED \"$d\" cpuset.cpus_writable \"$v\"; fi; fi; :";
    }
    private static String unifiedGroupDiscovery(String path){
        return unifiedGroupDiscovery(path,true);
    }
    private static String unifiedGroups(){
        return unifiedGroupDiscovery(CgroupV2.ROOT+"/top-app",true)+"; "+
                unifiedGroupDiscovery(CgroupV2.ROOT+"/foreground",false)+"; "+
                unifiedGroupDiscovery(CgroupV2.ROOT+"/background",false)+"; "+
                unifiedGroupDiscovery(CgroupV2.ROOT+"/system-background",false)+"; "+
                unifiedGroupDiscovery(CgroupV2.ROOT+"/restricted",false);
    }

    private static final String VM_REFRESH = HELPERS +
            "p=/proc/sys/vm; for k in swappiness dirty_ratio dirty_background_ratio dirty_bytes dirty_background_bytes vfs_cache_pressure dirty_expire_centisecs dirty_writeback_centisecs page-cluster compaction_proactiveness min_free_kbytes watermark_scale_factor watermark_boost_factor vfs_cache_pressure_denom swap_vma_readahead; do " +
            "if v=$(/system/bin/cat \"$p/$k\" 2>/dev/null); then [ -n \"$v\" ] && emit MEM \"$p\" \"$k\" \"$v\"; fi; done; " +
            "for k in swappiness dirty_ratio dirty_background_ratio vfs_cache_pressure dirty_expire_centisecs dirty_writeback_centisecs page-cluster compaction_proactiveness; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
            "emit MEM \"$p\" \"$k\"_writable \"$v\"; done; " + SWAP_RA_INFO + ":";
    private static final String TOPOLOGY_REFRESH = SCHED_HELPERS +
            "sched_fields /sys/devices/system/cpu possible present online offline; :";

    // Only supported groups plus their parent are necessary on editable pages.
    private static String editableGroups(String root, boolean cpuset) {
        String groups=cpuset?"top-app foreground background system-background restricted":
                "top-app foreground background system-background";
        return SCHED_HELPERS+"sched_fields '"+root+"' "+GROUP_FIELDS+"; "+
                "for group in "+groups+"; do dir='"+root+"/'\"$group\"; "+
                "[ -d \"$dir\" ] || continue; sched_fields \"$dir\" "+GROUP_FIELDS+"; done; :";
    }

    // Advanced must not repeat the editable WALT and group scans. Its own
    // snapshot merge preserves the fields/access flags of already loaded pages.
    private static String advancedGroupBatch(String root) {
        String command=groupBatch(root);
        String skip=root.equals("/dev/cpuset")
                ?"top-app|foreground|background|system-background|restricted"
                :root.equals("/dev/cpuctl")?"top-app|foreground|background|system-background":null;
        if (skip==null) return command;
        return command.replace("case \"$name\" in uid_*|",
                "case \"$name\" in "+skip+"|uid_*|");
    }
    private static final String WALT_POLICIES=SCHED_POLICIES.replace(
            "for dir in /sys/devices/system/cpu/cpufreq/walt /sys/devices/system/cpu/cpufreq/schedutil "+
            "/sys/devices/system/cpu/cpufreq/policy[0-9]*/walt /sys/devices/system/cpu/cpufreq/policy[0-9]*/schedutil;",
            "for dir in /sys/devices/system/cpu/cpufreq/policy[0-9]*/walt;");
    private static final String SCHEDUTIL_POLICIES=SCHED_HELPERS+"count=0; " +
            "for dir in /sys/devices/system/cpu/cpufreq/schedutil /sys/devices/system/cpu/cpufreq/policy[0-9]*/schedutil; do " +
            "[ -d \"$dir\" ] || continue; " +
            "emit SCHED \"$dir\" interface schedutil; sched_fields \"$dir\" rate_limit_us up_rate_limit_us down_rate_limit_us; " +
            "for k in rate_limit_us up_rate_limit_us down_rate_limit_us; do " +
            "[ -f \"$dir/$k\" ] || continue; if [ -w \"$dir/$k\" ]; then v=yes; else v=no; fi; " +
            "emit SCHED \"$dir\" \"${k}_writable\" \"$v\"; done; " +
            "count=$((count+1)); [ \"$count\" -lt 65 ] || break; done; :";
    // Conservative discovery is read-only and limited to known scalar attributes.
    private static final String CONSERVATIVE_POLICIES=SCHED_HELPERS+"count=0; " +
            "for dir in /sys/devices/system/cpu/cpufreq/conservative /sys/devices/system/cpu/cpufreq/policy[0-9]*/conservative; do " +
            "[ -d \"$dir\" ] || continue; " +
            "sched_fields \"$dir\" sampling_rate sampling_rate_min sampling_down_factor up_threshold down_threshold freq_step ignore_nice_load; " +
            "count=$((count+1)); [ \"$count\" -lt 65 ] || break; done; :";
    // Global WALT remains diagnostic-only; schedutil and per-policy WALT
    // are owned by the Governor page.
    private static final String ADVANCED_POLICIES=SCHED_POLICIES.replace(
            "for dir in /sys/devices/system/cpu/cpufreq/walt /sys/devices/system/cpu/cpufreq/schedutil "+
            "/sys/devices/system/cpu/cpufreq/policy[0-9]*/walt /sys/devices/system/cpu/cpufreq/policy[0-9]*/schedutil;",
            "for dir in /sys/devices/system/cpu/cpufreq/walt;");

    /** First visit reads only the active page and its required dependencies. */
    public static String[] pageBatches(HardwareSnapshot.Page page) {
        switch (page) {
            case CPU: return new String[]{CPU};
            case GPU: return new String[]{GPU};
            case CPUSET: return new String[]{TOPOLOGY_REFRESH,editableGroups("/dev/cpuset",true),CPUSET_ACCESS,unifiedGroups()};
            case UCLAMP: return new String[]{editableGroups("/dev/cpuctl",false),UCLAMP_ACCESS,unifiedGroups()};
            case GOVERNOR: return new String[]{CPU,WALT_POLICIES+"; "+SCHEDUTIL_POLICIES+"; "+CONSERVATIVE_POLICIES};
            case ADVANCED: return new String[]{SCHED_GLOBAL,advancedGroupBatch("/dev/cpuset"),advancedGroupBatch("/dev/cpuctl"),
                    groupBatch("/dev/stune"),groupBatch("/sys/fs/cgroup"),groupBatch("/sys/fs/cgroup/cpuset"),
                    groupBatch("/sys/fs/cgroup/cpu"),ADVANCED_POLICIES};
            case MEMORY: return new String[]{MEMORY+":"};
            case ZRAM: return new String[]{ZRAM+":"};
            case STORAGE: return new String[]{STORAGE};
            case EXTRAS: return ExtraControls.discovery();
            default: throw new IllegalArgumentException("Unknown discovery page");
        }
    }

    /** Bounded batches for a manual core change, excluding unrelated subsystems. */
    public static String[] coreRefreshBatches() {
        return new String[]{CPU,WALT_POLICIES+"; "+SCHEDUTIL_POLICIES+"; "+CONSERVATIVE_POLICIES,
                "("+TOPOLOGY_REFRESH+") && ("+editableGroups("/dev/cpuset",true)+") && ("+CPUSET_ACCESS+") && ("+unifiedGroups()+")"};
    }

    /** Only fixed scopes or strictly validated block queue paths are accepted. */
    public static String[] refreshBatches(String scope,String path) {
        switch (scope) {
            case "CPU":
                if (path==null || !path.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})"))
                    throw new IllegalArgumentException("Unsupported CPU policy");
                return new String[]{MODERN_CPU.replace("for p in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do ",
                        "for p in '"+path+"'; do ")};
            case "WALT": return new String[]{CPU,SCHED_POLICIES+"; "+SCHEDUTIL_POLICIES+"; "+CONSERVATIVE_POLICIES};
            case "WALT_TUNABLE": return new String[]{CPU,WALT_POLICIES};
            case "GPU": return new String[]{GPU_KGSL+":"};
            case "VM": return new String[]{VM_REFRESH};
            case "SYSTEM": return new String[]{SYSTEM};
            case "ZRAM": return new String[]{ZRAM+":"};
            case "CPUSET":
                if(CgroupV2.cpusetGroup(path))return new String[]{TOPOLOGY_REFRESH+"; "+unifiedGroupDiscovery(path)};
                if (path==null || !path.matches("/dev/cpuset/(top-app|foreground|background|system-background|restricted)"))
                    throw new IllegalArgumentException("Unsupported cpuset");
                return new String[]{TOPOLOGY_REFRESH+"; "+SCHED_HELPERS+
                        "sched_fields /dev/cpuset "+GROUP_FIELDS+"; sched_fields '"+path+"' "+GROUP_FIELDS+"; "+
                        CPUSET_ACCESS.replace("for dir in /dev/cpuset/top-app /dev/cpuset/foreground /dev/cpuset/background /dev/cpuset/system-background /dev/cpuset/restricted; do ",
                                "for dir in '"+path+"'; do ")};
            case "UCLAMP":
                if(CgroupV2.clampGroup(path))return new String[]{unifiedGroupDiscovery(path)};
                if (path==null || !path.matches("/dev/cpuctl/(top-app|foreground|background|system-background)"))
                    throw new IllegalArgumentException("Unsupported clamp group");
                return new String[]{SCHED_HELPERS+
                        "sched_fields /dev/cpuctl "+GROUP_FIELDS+"; sched_fields '"+path+"' "+GROUP_FIELDS+"; "+
                        UCLAMP_ACCESS.replace("for dir in /dev/cpuctl/top-app /dev/cpuctl/foreground /dev/cpuctl/background /dev/cpuctl/system-background; do ",
                                "for dir in '"+path+"'; do ")};
            case "IO":
                if (path==null || !path.matches("/sys/block/(sd[a-z]+|mmcblk[0-9]+|nvme[0-9]+n[0-9]+|vd[a-z]+)/queue"))
                    throw new IllegalArgumentException("Unsupported queue");
                return new String[]{HELPERS+"p='"+path+"'; if [ -d \"$p\" ]; then " +
                        "for k in scheduler read_ahead_kb nr_requests nomerges rotational rq_affinity iostats add_random; do " +
                        "if v=$(/system/bin/cat \"$p/$k\" 2>/dev/null); then [ -n \"$v\" ] && emit IO \"$p\" \"$k\" \"$v\"; fi; done; " +
                        "for k in scheduler read_ahead_kb nr_requests nomerges rotational rq_affinity iostats add_random; do if [ -w \"$p/$k\" ]; then v=yes; else v=no; fi; " +
                        "emit IO \"$p\" \"$k\"_writable \"$v\"; done; " + IOSCHED_FIELDS + "fi; :"};
            default: throw new IllegalArgumentException("Unsupported refresh scope");
        }
    }

    /** Bounded, read-only batches; no PID walks, cgroup moves or arbitrary user paths. */
    public static String[] schedulingBatches() {
        return new String[] { SCHED_GLOBAL+"; "+CORE_CONTROL, groupBatch("/dev/cpuset"), groupBatch("/dev/cpuctl"),
                groupBatch("/dev/stune"), unifiedGroups(), groupBatch("/sys/fs/cgroup"),
                groupBatch("/sys/fs/cgroup/cpuset"), groupBatch("/sys/fs/cgroup/cpu"),
                SCHED_POLICIES+"; "+SCHEDUTIL_POLICIES+"; "+CONSERVATIVE_POLICIES, CPUSET_ACCESS, UCLAMP_ACCESS };
    }
}
