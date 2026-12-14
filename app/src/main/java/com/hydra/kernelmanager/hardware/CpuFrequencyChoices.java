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
        return from(device,limit,null);
    }

    /** For a reviewed profile only: opposite limit after an earlier validated step. */
    public static CpuFrequencyChoices from(HardwareSnapshot.Device device, Limit limit, Long plannedOpposite) {
        if (device == null || limit == null || !device.path.startsWith(PREFIX)) return unavailable();
        String suffix = device.path.substring(PREFIX.length());
        if (!suffix.matches("0|[1-9][0-9]*")) return unavailable();
        try {
            return choices(device,limit,plannedOpposite,Integer.parseInt(suffix));
        } catch (NumberFormatException e) { return unavailable(); }
    }

    /** Legacy choices carry no modern policy ID; callers must retain the exact path. */
    public static CpuFrequencyChoices legacy(HardwareSnapshot.Device device,Limit limit){
        return legacy(device,limit,null);
    }
    /** For a reviewed profile only: opposite limit after an earlier validated step. */
    public static CpuFrequencyChoices legacy(HardwareSnapshot.Device device,Limit limit,Long plannedOpposite){
        if(device==null || limit==null || !LegacyCpuDiscovery.isLegacy(device.path))return unavailable();
        return choices(device,limit,plannedOpposite,-1);
    }
    private static CpuFrequencyChoices choices(HardwareSnapshot.Device device,Limit limit,Long plannedOpposite,int policy){
        try {
            long hwMin = Long.parseLong(device.value("cpuinfo_min_freq"));
            long hwMax = Long.parseLong(device.value("cpuinfo_max_freq"));
            long min = Long.parseLong(device.value("scaling_min_freq"));
            long max = Long.parseLong(device.value("scaling_max_freq"));
            long current = limit == Limit.MIN ? min : max;
            List<Long> steps = HardwarePresentation.availableCpuSteps(device);
            // Effective bounds may be vendor values absent from the step table.
            // They are observations, not additional selectable targets.
            if (hwMin <= 0 || hwMax < hwMin || min < hwMin || max < min || max > hwMax ||
                    (policy<0 && !steps.contains(current)))
                return unavailable();
            long opposite=plannedOpposite==null?(limit==Limit.MIN?max:min):plannedOpposite;
            if(plannedOpposite!=null && (opposite<hwMin || opposite>hwMax || !steps.contains(opposite))) return unavailable();
            List<Long> candidates = new ArrayList<>();
            for (long step : steps) {
                if (step < hwMin || step > hwMax) continue;
                if (limit == Limit.MIN ? step <= opposite : step >= opposite) candidates.add(step);
            }
            return new CpuFrequencyChoices(policy, current, candidates);
        } catch (NumberFormatException e) { return unavailable(); }
    }

    private static CpuFrequencyChoices unavailable() {
        return new CpuFrequencyChoices(-1, -1, Collections.emptyList());
    }
}
