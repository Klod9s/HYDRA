// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import com.hydra.kernelmanager.root.CpuLimitTransaction.Limit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Snapshot-backed candidate list; the root transaction still revalidates live values. */
public final class CpuFrequencyChoices {
    private static final String PREFIX = "/sys/devices/system/cpu/cpufreq/policy";
    public final int policy;
    public final long current;
    public final List<Long> values;
    private CpuFrequencyChoices(int policy, long current, List<Long> values) {
        this.policy = policy;
        this.current = current;
        this.values = Collections.unmodifiableList(new ArrayList<>(values));
    }

    public static CpuFrequencyChoices from(HardwareSnapshot.Device device, Limit limit) {
        if (device == null || limit == null || !device.path.startsWith(PREFIX)) return unavailable();
        String suffix = device.path.substring(PREFIX.length());
        if (!suffix.matches("0|[1-9][0-9]*")) return unavailable();
        try {
            int policy = Integer.parseInt(suffix);
            long hwMin = Long.parseLong(device.value("cpuinfo_min_freq"));
            long hwMax = Long.parseLong(device.value("cpuinfo_max_freq"));
            long min = Long.parseLong(device.value("scaling_min_freq"));
            long max = Long.parseLong(device.value("scaling_max_freq"));
            long current = limit == Limit.MIN ? min : max;
            List<Long> steps = HardwarePresentation.availableCpuSteps(device);
            if (hwMin <= 0 || hwMax < hwMin || min <= 0 || max < min ||
                    current < hwMin || current > hwMax || !steps.contains(current))
                return unavailable();
            List<Long> candidates = new ArrayList<>();
            for (long step : steps) {
                if (step < hwMin || step > hwMax) continue;
                if (limit == Limit.MIN ? step <= max : step >= min) candidates.add(step);
            }
            return new CpuFrequencyChoices(policy, current, candidates);
        } catch (NumberFormatException e) { return unavailable(); }
    }

    private static CpuFrequencyChoices unavailable() {
        return new CpuFrequencyChoices(-1, -1, Collections.emptyList());
    }
}
