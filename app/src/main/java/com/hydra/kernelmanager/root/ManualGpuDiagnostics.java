// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

/** Manual support inventory only. No user paths, write probes, or tuning inputs. */
final class ManualGpuDiagnostics {
    private ManualGpuDiagnostics() {}

    // One large table per reply. Leave room for the path and markers under
    // RootSession's 16 KiB transport limit. Never page a changing kernel table.
    static final int TABLE_BYTES = 15000;
    private static final int SMALL_BYTES = 512;

    enum Source {
        LEGACY("/proc/gpufreq",
                new String[]{"gpufreq_opp_dump", "gpufreq_var_dump"},
                "gpufreq_state gpufreq_opp_freq gpufreq_opp_max_freq gpufreq_limited_power gpufreq_limited_by_pbm"),
        V2("/proc/gpufreqv2",
                new String[]{"gpu_working_opp_table", "gpu_signed_opp_table", "gpufreq_status",
                        "limit_table", "stack_working_opp_table", "stack_signed_opp_table"},
                "fix_target_opp_index"),
        GED("/sys/kernel/ged/hal", new String[0],
                "total_gpu_freq_level_count custom_boost_gpu_freq custom_upbound_gpu_freq " +
                "current_freqency previous_freqency gpu_utilization gpu_boost_level " +
                "dvfs_margin_value dvfs_loading_mode fastdvfs_mode"),
        MALI("/sys/class/misc/mali0/device", new String[0],
                "gpuinfo hint_min_freq hint_max_freq");

        final String directory;
        private final String[] tables;
        private final String small;
        Source(String directory, String[] tables, String small) {
            this.directory = directory;
            this.tables = tables;
            this.small = small;
        }

        int count() { return tables.length + 1; }

        String command(int index) {
            boolean grouped = index == tables.length;
            int limit = grouped ? SMALL_BYTES : TABLE_BYTES;
            String names = grouped ? small : tables[index];
            // The sentinel preserves trailing newlines in command substitution.
            // Values are printed as data only, never parsed as shell commands.
            return "( export LC_ALL=C; for node in " + names + "; do " +
                    "p=" + directory + "/$node; printf '\\n[%s]\\n' \"$p\"; " +
                    "if [ ! -e \"$p\" ]; then printf '[missing or inaccessible]\\n'; " +
                    "elif [ ! -f \"$p\" ] || [ ! -r \"$p\" ]; then printf '[unreadable]\\n'; " +
                    "elif data=$( /system/bin/head -c " + (limit+1) + " \"$p\" 2>/dev/null && printf . ); then " +
                    "data=${data%.}; if [ -z \"$data\" ]; then printf '[empty]\\n'; " +
                    "elif [ \"${#data}\" -gt " + limit + " ]; then " +
                    "printf '%." + limit + "s\\n[truncated at " + limit + " bytes]\\n' \"$data\"; " +
                    "else printf '%s\\n' \"$data\"; fi; " +
                    "else printf '[read failed]\\n'; fi; done )";
        }
    }

    static String probe() {
        StringBuilder command = new StringBuilder();
        for (Source source : Source.values())
            command.append("if [ -d ").append(source.directory).append(" ]; then echo ")
                    .append(source.name()).append("; fi; ");
        return command.append(":").toString();
    }
}
