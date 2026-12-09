// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** Read-only CPU-list parsing. Empty masks are not treated as CPU 0. */
public final class SchedulingPresentation {
    private SchedulingPresentation() {}
    public static List<Integer> cpuList(String raw) {
        if (raw == null || raw.length() > 8192 || raw.trim().isEmpty()) return Collections.emptyList();
        TreeSet<Integer> cpus = new TreeSet<>();
        for (String part : raw.trim().split(",", -1)) {
            if (!part.matches("[0-9]{1,4}(-[0-9]{1,4})?")) return Collections.emptyList();
            String[] bounds = part.split("-");
            int start = Integer.parseInt(bounds[0]);
            int end = bounds.length == 1 ? start : Integer.parseInt(bounds[1]);
            if (start > end || end > 1023) return Collections.emptyList();
            for (int cpu = start; cpu <= end; cpu++) cpus.add(cpu);
        }
        return Collections.unmodifiableList(new ArrayList<>(cpus));
    }

    /** cpufreq exposes related_cpus as whitespace-separated IDs; cpuset uses ranges. */
    public static String policyCores(String raw) {
        if (raw==null || raw.length()>8192) return "Unavailable";
        String normalized=raw.trim().replaceAll("\\s*,\\s*",",").replaceAll("\\s+",",");
        List<Integer> cpus=cpuList(normalized);
        if (cpus.isEmpty()) return "Unavailable";
        StringBuilder out=new StringBuilder();
        for (int i=0;i<cpus.size();) {
            int start=cpus.get(i),end=start;
            while (++i<cpus.size() && cpus.get(i)==end+1) end=cpus.get(i);
            if (out.length()>0) out.append(", ");
            out.append(start);
            if (end!=start) out.append("–").append(end);
        }
        return out.toString();
    }

    public static String cpuSummary(String raw) {
        if ("<empty>".equals(raw)) return "Empty / inherited where applicable";
        List<Integer> cpus = cpuList(raw);
        if (cpus.isEmpty()) return "Unavailable".equals(raw) ? raw : "Unrecognized: " + raw;
        return raw + " (" + cpus.size() + (cpus.size() == 1 ? " CPU)" : " CPUs)");
    }
}
