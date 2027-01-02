// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Presentation only. Never creates a tuning target, profile or command. */
public final class VendorGpuReport {
    private VendorGpuReport() {}

    // DiscoveryCommands samples at most 16 lines of 240 bytes per node.
    private static final Pattern ROW = Pattern.compile(
            "^\\[(\\d{1,4})(\\*?)\\]\\s*freq\\s*[:=]\\s*(\\d{1,11})\\s*(MHz|kHz|Hz)?\\s*(?:,.*)?$",
            Pattern.CASE_INSENSITIVE);

    private static String table(HardwareSnapshot.Device device, String node, boolean signed) {
        if (!"yes".equals(device.value(node + "_present"))) return "not observed";
        Map<Integer, Long> points = new TreeMap<>();
        Boolean explicit = null;
        String unknown = "unrecognized or conflicting sample (see raw details)";
        for (int line = 1; line <= 16; line++) {
            String raw = device.fields.get(node + "_line_" + line);
            if (raw == null || raw.isEmpty()) continue;
            if (raw.length() >= 240) return unknown;
            Matcher row = ROW.matcher(raw);
            if (!row.matches() || (!signed && !row.group(2).isEmpty())) return unknown;
            int index = Integer.parseInt(row.group(1));
            long value = Long.parseLong(row.group(3));
            String unit = row.group(4);
            if (explicit != null && explicit != (unit != null)) return unknown;
            explicit = unit != null;
            if ("MHz".equalsIgnoreCase(unit)) value *= 1_000_000L;
            if ("kHz".equalsIgnoreCase(unit)) value *= 1_000L;
            if (value == 0 || (explicit && (value < 10_000_000L || value > 10_000_000_000L))
                    || points.put(index, value) != null) return unknown;
        }
        if (points.isEmpty()) return "present, no sample";
        StringBuilder out = new StringBuilder(explicit ? "sample (Hz)" : "raw sample (unit unknown)");
        for (Map.Entry<Integer, Long> point : points.entrySet())
            out.append("  #").append(point.getKey()).append('=').append(point.getValue());
        return out.toString();
    }

    private static String status(HardwareSnapshot.Device device, String key) {
        return "yes".equals(device.value(key + "_present")) ? "present" : "not observed";
    }

    public static String describe(HardwareSnapshot.Device device) {
        if ("/proc/gpufreq".equals(device.path))
            return "MediaTek DVFS • read-only\nStatus: " + status(device, "gpufreq_var_dump")
                    + "\nOperating points: " + table(device, "gpufreq_opp_dump", false);
        if ("/proc/gpufreqv2".equals(device.path))
            return "MediaTek DVFS v2 • read-only\nStatus: " + status(device, "gpufreq_status")
                    + "\nWorking points: " + table(device, "gpu_working_opp_table", false)
                    + "\nSigned reference only: " + table(device, "gpu_signed_opp_table", true);
        if ("mali_hints".equals(device.value("interface")))
            return "Mali hints • read-only (raw units, not effective limits)\nMinimum: "
                    + device.value("hint_min_freq") + "  Maximum: " + device.value("hint_max_freq");
        return "";
    }

    public static String export(HardwareSnapshot snapshot) {
        if (snapshot == null || !snapshot.loaded(HardwareSnapshot.Page.GPU)) return "";
        StringBuilder report = new StringBuilder();
        for (HardwareSnapshot.Device device : snapshot.gpu) {
            String summary = describe(device);
            if (!summary.isEmpty()) report.append(device.path).append('\n').append(summary).append('\n');
        }
        GpuAdapterCatalog catalog = GpuAdapterCatalog.inspect(snapshot);
        if (report.length() == 0 && catalog.candidates.isEmpty()) return "";
        report.append("GPU selection: ").append(catalog.state).append('\n');
        for (GpuAdapterCatalog.Candidate c : catalog.candidates) {
            if (c.adapter != GpuAdapterCatalog.Adapter.STANDARD_DEVFREQ) continue;
            report.append(c.path).append(" driver=").append(c.driver).append(" device=").append(c.canonicalPath)
                    .append(" min/max writable flags=").append(c.minWritable).append('/').append(c.maxWritable)
                    .append(" selection=").append(c == catalog.preferred ? "preferred" : "not selected")
                    .append(" ").append(c.reason).append('\n');
        }
        return report.toString();
    }
}
