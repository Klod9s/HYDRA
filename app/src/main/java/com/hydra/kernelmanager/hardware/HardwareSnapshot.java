// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable snapshot of exposed kernel interfaces. Missing nodes stay missing. */
public final class HardwareSnapshot {
    public static final class Device {
        public final String path;
        public final Map<String, String> fields;
        Device(String path, Map<String, String> fields) {
            this.path = path;
            this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }
        public String value(String key) { return fields.getOrDefault(key, "Unavailable"); }
    }

    public final List<Device> cpu, gpu, memory, storage, scheduling;
    public final long capturedAtMillis;

    private HardwareSnapshot(Map<String, Map<String, Map<String, String>>> groups) {
        cpu = devices(groups.get("CPU"));
        gpu = devices(groups.get("GPU"));
        memory = devices(groups.get("MEM"));
        storage = devices(groups.get("IO"));
        scheduling = devices(groups.get("SCHED"));
        capturedAtMillis = System.currentTimeMillis();
    }

    private static List<Device> devices(Map<String, Map<String, String>> items) {
        List<Device> result = new ArrayList<>();
        if (items != null) items.forEach((path, fields) -> result.add(new Device(path, fields)));
        return Collections.unmodifiableList(result);
    }

    public static HardwareSnapshot parse(String... outputs) {
        Map<String, Map<String, Map<String, String>>> groups = new LinkedHashMap<>();
        for (String output : outputs) {
            for (String line : output.split("\n")) {
                String[] row = line.split("\t", 4);
                if (row.length != 4 || !row[1].startsWith("/") || row[2].isEmpty()
                        || row[3].trim().isEmpty()) continue;
                if (!("CPU".equals(row[0]) || "GPU".equals(row[0]) ||
                        "MEM".equals(row[0]) || "IO".equals(row[0]) || "SCHED".equals(row[0]))) continue;
                groups.computeIfAbsent(row[0], k -> new LinkedHashMap<>())
                        .computeIfAbsent(row[1], k -> new LinkedHashMap<>())
                        .putIfAbsent(row[2], row[3].trim());
            }
        }
        return new HardwareSnapshot(groups);
    }
}
