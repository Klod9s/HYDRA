// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.GpuAdapterCatalog;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.HardwareSnapshot.Device;
import com.hydra.kernelmanager.hardware.HardwareSnapshot.Page;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import com.hydra.kernelmanager.root.CpusetTransaction;
import com.hydra.kernelmanager.root.UclampTransaction;
import com.hydra.kernelmanager.root.UclampTransaction.Setting;
import java.util.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.*;

/** Live settings are context for a controlled experiment. ONYX does not record
 * task membership or the historical group configuration. */
final class SchedulingAdvice {
    final List<String> checks = new ArrayList<>();
    Trial clamp;

    static void addPages(Set<Page> pages, SessionStatistics stats) {
        if (pages.contains(Page.CPU)) {
            boolean pressure = has(stats, SessionFindings.Kind.CPU_PRESSURE);
            if (pressure || has(stats, SessionFindings.Kind.CPU_HEADROOM)) pages.add(Page.UCLAMP);
            if (pressure) pages.add(Page.CPUSET);
        }
    }

    static SchedulingAdvice assess(SessionStatistics stats, Identity local, HardwareSnapshot hw, Objective goal) {
        SchedulingAdvice advice = new SchedulingAdvice();
        if (hw == null) return advice;
        EnumSet<Page> eligible = SessionRecommendations.pages(stats, local, goal);
        boolean pressure = has(stats, SessionFindings.Kind.CPU_PRESSURE);
        if (eligible.contains(Page.GPU) && hw.loaded(Page.GPU)) {
            boolean gpuPressure = has(stats, SessionFindings.Kind.GPU_PRESSURE);
            GpuAdapterCatalog.Candidate adapter = GpuAdapterCatalog.inspect(hw).preferred;
            for (Device gpu : hw.gpu) {
                if (adapter == null || !gpu.path.equals(adapter.path)) continue;
                if (fixed(gpu.value("governor"), gpuPressure) && KernelTrials.usableGpu(stats, adapter, gpuPressure)) {
                    advice.checks.add("GPU governor · " + gpu.value("governor")
                            + " is active now. Compare the device default under the same scene before changing GPU limits.");
                    break;
                }
            }
        }
        if (!eligible.contains(Page.CPU) || !hw.loaded(Page.CPU)) return advice;
        Set<Integer> overlap = KernelTrials.overlappingCores(hw);
        for (Device cpu : hw.cpu) {
            if (fixed(cpu.value("scaling_governor"), pressure) && KernelTrials.usablePolicy(stats, cpu,
                    SchedulingPresentation.policyCpuList(cpu.value("related_cpus")), overlap)) {
                advice.checks.add("CPU governor · " + cpu.value("scaling_governor") + " is active on "
                        + cpu.value("related_cpus") + ". Retest with the device default before adjusting caps.");
            }
        }
        if (pressure && hw.loaded(Page.CPUSET)) advice.checkMask(hw);
        if (!hw.loaded(Page.UCLAMP)) return advice;
        if (!pressure && (goal != Objective.BATTERY || !allLight(stats, hw))) return advice;
        advice.clamp = candidate(hw, pressure);
        if (advice.clamp == null && pressure && advice.checks.isEmpty())
            advice.checks.add("Top-app scheduling · No verified higher clamp step. Keep the current group settings.");
        return advice;
    }

    private static boolean fixed(String governor, boolean pressure) {
        return (pressure ? "powersave" : "performance").equals(governor);
    }

    private void checkMask(HardwareSnapshot hw) {
        for (Device group : hw.scheduling) {
            if (!group.path.endsWith("/top-app") || !CpusetTransaction.supported(group.path)) continue;
            List<Integer> allowed = new ArrayList<>(CpusetTransaction.allowed(hw, group));
            String mask = group.value(CpusetTransaction.effectiveNode(group.path));
            allowed.removeAll(SchedulingPresentation.cpuList(mask));
            if (!allowed.isEmpty()) checks.add("Top-app cpuset · Effective CPUs " + mask
                    + " exclude available CPUs " + CpusetTransaction.canonical(allowed)
                    + ". Check game thread placement before widening the mask. A wider mask may increase heat.");
        }
    }

    static boolean allLight(SessionStatistics stats, HardwareSnapshot hw) {
        Set<Integer> cores = new HashSet<>();
        for (Device cpu : hw.cpu) {
            List<Integer> ids = SchedulingPresentation.policyCpuList(cpu.value("related_cpus"));
            if (ids.isEmpty()) return false;
            for (int id : ids) {
                SessionFindings.CoreEvidence e = stats.findings.cores.get(id);
                WorkloadDemand demand = stats.findings.cpuDemand.get(id);
                if (!cores.add(id) || e == null || !(e.stableLowCoverage >= .90)
                        || demand == null || !(demand.coverage(stats.session.durationSeconds) >= .90)) return false;
            }
        }
        return !cores.isEmpty() && cores.equals(stats.cpuUsage.keySet()) && has(stats, SessionFindings.Kind.CPU_HEADROOM);
    }

    // Only relax an existing restriction, by at most five percentage points.
    static Trial candidate(HardwareSnapshot hw, boolean pressure) {
        Setting setting = pressure ? Setting.MAX : Setting.MIN;
        Device group = null;
        for (Device d : hw.scheduling) {
            if (!d.path.endsWith("/top-app") || !UclampTransaction.supported(d.path)) continue;
            if (!d.fields.containsKey(Setting.MIN.node) && !d.fields.containsKey(Setting.MAX.node)) continue;
            if (group != null) return null;
            group = d;
        }
        if (group == null) return null;
        int current = UclampTransaction.hundredths(setting, group.value(setting.node));
        if (current <= 0 || (pressure && current == 10000)) return null;
        int best = -1;
        for (String choice : UclampTransaction.choices(group, setting)) {
            int value = UclampTransaction.hundredths(setting, choice);
            int step = pressure ? value - current : current - value;
            if (step > 0 && step <= 500 && (best < 0 || step < Math.abs(best-current))) best = value;
        }
        if (best < 0) return null;
        return new Trial(pressure ? Direction.RAISE : Direction.LOWER, group.path+"/"+setting.node,
                pressure ? "Top-app uclamp max" : "Top-app uclamp min", current, best,
                pressure ? "Busy cores coincided with FPS drops. Test whether relaxing the current top-app utilization ceiling improves frame pacing."
                         : "All observed CPU policies stayed lightly loaded during stable play. Test a lower top-app utilization floor.",
                "This affects the entire top-app group. The recording cannot confirm game thread membership or the previous clamp. "
                        + (pressure ? "Watch for increased heat and power." : "Watch for slower responses or missed frames."),
                Confidence.MODERATE, false);
    }
}
