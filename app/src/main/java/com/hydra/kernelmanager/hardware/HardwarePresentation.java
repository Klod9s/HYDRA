// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Presentation only: never changes raw snapshot values or accesses the kernel. */
public final class HardwarePresentation {
    private HardwarePresentation() {}

    public static String frequency(String raw, long divisor) {
        try {
            long value = Long.parseLong(raw);
            if (value < 0 || divisor <= 0) return "Unavailable";
            return String.format(Locale.US, "%.3f", value / (double) divisor)
                    .replaceFirst("\\.?0+$", "") + " MHz";
        } catch (NumberFormatException e) { return "Unavailable"; }
    }

    public static String frequencyList(String raw, long divisor) {
        if ("Unavailable".equals(raw)) return raw;
        List<String> values = new ArrayList<>();
        for (String token : raw.trim().split("\\s+")) {
            String formatted = frequency(token, divisor);
            if (!"Unavailable".equals(formatted)) values.add(formatted.replace(" MHz", ""));
        }
        return values.isEmpty() ? "Unavailable" : String.join(", ", values) + " MHz";
    }

    public static String memoryKiB(String raw) {
        try {
            String[] parts = raw.trim().split("\\s+");
            if (parts.length != 2 || !"kB".equals(parts[1])) return "Unavailable";
            long value = Long.parseLong(parts[0]);
            if (value < 0) return "Unavailable";
            return String.format(Locale.US, "%.2f GiB", value / 1048576.0);
        } catch (NumberFormatException e) { return "Unavailable"; }
    }

    public static String bytes(String raw) {
        try {
            long value = Long.parseLong(raw);
            if (value < 0) return "Unavailable";
            return String.format(Locale.US, "%.2f GiB", value / 1073741824.0);
        } catch (NumberFormatException e) { return "Unavailable"; }
    }

    public static Map<String, List<HardwareSnapshot.Device>> group(
            List<HardwareSnapshot.Device> devices, String childSuffix) {
        Map<String, List<HardwareSnapshot.Device>> result = new LinkedHashMap<>();
        for (HardwareSnapshot.Device device : devices) {
            String path = device.path;
            if (path.endsWith(childSuffix)) path = path.substring(0, path.length() - childSuffix.length());
            result.computeIfAbsent(path, k -> new ArrayList<>()).add(device);
        }
        return result;
    }

    /** Bus/bandwidth monitors must never be offered as GPU core clock controls. */
    public static boolean isGpuBandwidthMonitor(HardwareSnapshot.Device device) {
        String identity = (device.path + " " + device.value("name") + " " +
                device.value("governor")).toLowerCase(Locale.ROOT);
        return identity.contains("busmon") || identity.contains("gpubw") ||
                identity.contains("gpu_bw") || identity.contains("gpu-bw") ||
                identity.contains("bwmon") || identity.contains("bandwidth");
    }

    /** Only the kernel's actual listed steps are candidates, never an invented hardware max. */
    public static List<Long> availableCpuSteps(HardwareSnapshot.Device device) {
        java.util.TreeSet<Long> steps = new java.util.TreeSet<>();
        for (String token : CpuBoost.eligibleTable(device).split("\\s+")) {
            try {
                long value = Long.parseLong(token);
                if (value > 0) steps.add(value);
            } catch (NumberFormatException ignored) {}
        }
        return Collections.unmodifiableList(new ArrayList<>(steps));
    }

    public static String diagnostic(HardwareSnapshot snapshot) {
        StringBuilder out = new StringBuilder();
        out.append("Full scan (epoch ms): ").append(snapshot.capturedAtMillis==0?"Not collected":Long.toString(snapshot.capturedAtMillis)).append('\n');
        out.append("Last refresh (epoch ms): ").append(snapshot.lastRefreshMillis).append('\n');
        if (snapshot.partial)
            out.append("Cached snapshot: data may be mixed-age or incomplete. Collect full diagnostics for a fresh complete scan.\n");
        out.append("Discovered pages: ").append(snapshot.pageReadMillis).append('\n');
        out.append("All pages discovered: ").append(snapshot.allPagesLoaded()).append('\n');
        out.append("Category full-read times: ").append(snapshot.sectionRefreshMillis).append('\n');
        append(out, "CPU", snapshot.cpu);
        append(out, "GPU", snapshot.gpu);
        appendGpuCatalog(out,snapshot);
        append(out, "MEMORY", snapshot.memory);
        append(out, "STORAGE", snapshot.storage);
        append(out, "SCHEDULING", snapshot.scheduling);
        append(out, "EXTRAS", snapshot.extras);
        out.append("\n[KNOWN CONTROL ACCESS SUMMARY]\n")
                .append("Advisory node probes only; unavailable reads and denied writes do not establish their cause.\n");
        for(java.util.List<HardwareSnapshot.Device> group:java.util.Arrays.asList(
                snapshot.cpu,snapshot.gpu,snapshot.memory,snapshot.storage,snapshot.scheduling,snapshot.extras)){
            for(HardwareSnapshot.Device device:group){
                for(java.util.Map.Entry<String,String> field:device.fields.entrySet()){
                    String key=field.getKey();
                    if(!key.endsWith("_writable"))continue;
                    String name=key.substring(0,key.length()-"_writable".length());
                    String value=device.fields.get(name);
                    boolean available=value!=null&&!value.isEmpty()&&!"Unavailable".equalsIgnoreCase(value);
                    out.append(device.path).append(" / ").append(name).append(": ");
                    if(!available)out.append("value missing or unreadable; ");
                    if("yes".equals(field.getValue()))out.append("write probe passed");
                    else if("no".equals(field.getValue()))out.append("write probe not passed (missing or restricted)");
                    else out.append("write access unknown: ").append(field.getValue());
                    out.append('\n');
                }
            }
        }
        return out.toString();
    }

    private static void appendGpuCatalog(StringBuilder out,HardwareSnapshot snapshot){
        GpuAdapterCatalog catalog=GpuAdapterCatalog.inspect(snapshot);
        out.append("\n[GPU ADAPTER CATALOG]\n");
        out.append("State: ").append(catalog.state).append('\n');
        out.append("Preferred candidate: ").append(catalog.preferred==null?"None":catalog.preferred.path).append('\n');
        out.append("Read-only identification; candidate eligibility is not verified tuning support.\n");
        for(GpuAdapterCatalog.Candidate c:catalog.candidates){
            out.append(c.path).append('\n');
            out.append("  Adapter: ").append(c.adapter).append('\n');
            out.append("  Canonical path: ").append(c.canonicalPath.isEmpty()?"Unavailable":c.canonicalPath).append('\n');
            out.append("  Driver: ").append(c.driver.isEmpty()?"Unavailable":c.driver).append('\n');
            out.append("  Unit: ").append(c.eligible?c.unit:GpuAdapterCatalog.Unit.UNKNOWN).append('\n');
            out.append("  Candidate: ").append(c.eligible?"Eligible for investigation":c.reason).append('\n');
            out.append("  Min/max access flags: ").append(c.minWritable).append('/').append(c.maxWritable).append('\n');
        }
    }

    private static void append(StringBuilder out, String title, List<HardwareSnapshot.Device> devices) {
        out.append("\n[").append(title).append("]\n");
        if (devices.isEmpty()) out.append("No matching readable interface discovered.\n");
        for (HardwareSnapshot.Device device : devices) {
            out.append(device.path).append('\n');
            device.fields.forEach((key, value) -> out.append("  ").append(key).append(": ").append(value).append('\n'));
        }
    }
}
