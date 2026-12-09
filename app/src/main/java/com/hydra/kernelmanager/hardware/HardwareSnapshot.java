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
    public final long lastRefreshMillis;
    public final boolean partial;
    public final Map<String,Long> sectionRefreshMillis;

    private HardwareSnapshot(Map<String, Map<String, Map<String, String>>> groups) {
        cpu = devices(groups.get("CPU"));
        gpu = devices(groups.get("GPU"));
        memory = devices(groups.get("MEM"));
        storage = devices(groups.get("IO"));
        scheduling = devices(groups.get("SCHED"));
        capturedAtMillis = System.currentTimeMillis();
        lastRefreshMillis = capturedAtMillis;
        partial = false;
        Map<String,Long> times = new LinkedHashMap<>();
        for (String group : new String[]{"CPU","GPU","MEM","IO","SCHED"}) times.put(group,capturedAtMillis);
        sectionRefreshMillis = Collections.unmodifiableMap(times);
    }

    private HardwareSnapshot(HardwareSnapshot previous, HardwareSnapshot fresh,
            String scope, String path) {
        cpu = scope.equals("CPU") ? replace(previous.cpu,fresh.cpu,path,false) :
                scope.equals("WALT") ? fresh.cpu : previous.cpu;
        gpu = scope.equals("GPU") ? replace(previous.gpu,fresh.gpu,"/sys/class/kgsl/kgsl-3d0",true) : previous.gpu;
        memory = scope.equals("VM") ? replace(previous.memory,fresh.memory,"/proc/sys/vm",false) :
                scope.equals("SYSTEM") ? fresh.memory : previous.memory;
        storage = scope.equals("IO") ? replace(previous.storage,fresh.storage,path,false) :
                scope.equals("SYSTEM") ? fresh.storage : previous.storage;
        List<Device> sched = previous.scheduling;
        if (scope.equals("WALT"))
            sched = replace(sched,fresh.scheduling,"/sys/devices/system/cpu/cpufreq/",true);
        if (scope.equals("CPUSET")) {
            sched = replace(sched,fresh.scheduling,"/sys/devices/system/cpu",false);
            sched = replace(sched,fresh.scheduling,"/dev/cpuset",false);
            sched = replace(sched,fresh.scheduling,path,false);
        }
        if (scope.equals("UCLAMP")) {
            sched = replace(sched,fresh.scheduling,"/dev/cpuctl",false);
            sched = replace(sched,fresh.scheduling,path,false);
        }
        scheduling = sched;
        capturedAtMillis = previous.capturedAtMillis;
        lastRefreshMillis = fresh.lastRefreshMillis;
        partial = true;
        Map<String,Long> times = new LinkedHashMap<>(previous.sectionRefreshMillis);
        // Only full-category reads update category timestamps; partial reads do not imply
        // that the remaining nodes in a category were refreshed.
        if (scope.equals("WALT")) times.put("CPU",lastRefreshMillis);
        if (scope.equals("SYSTEM")) { times.put("MEM",lastRefreshMillis); times.put("IO",lastRefreshMillis); }
        sectionRefreshMillis = Collections.unmodifiableMap(times);
    }

    private static boolean matches(String value,String path,boolean prefix) {
        return path!=null && (value.equals(path) || (prefix && value.startsWith(path.endsWith("/")?path:path+"/")));
    }

    private static List<Device> replace(List<Device> previous,List<Device> fresh,String path,boolean prefix) {
        Map<String,Device> replacements=new LinkedHashMap<>();
        for (Device d:fresh) if (matches(d.path,path,prefix)) replacements.put(d.path,d);
        List<Device> out=new ArrayList<>();
        for (Device d:previous) {
            if (!matches(d.path,path,prefix)) out.add(d);
            else {
                Device next=replacements.remove(d.path);
                if (next!=null) out.add(d.fields.equals(next.fields)?d:next);
            }
        }
        out.addAll(replacements.values());
        return Collections.unmodifiableList(out);
    }

    /** Merge only actually read scopes. Missing nodes in the refreshed scope disappear. */
    public HardwareSnapshot refreshed(HardwareSnapshot fresh,String scope,String path) {
        if (fresh==null || !java.util.Arrays.asList("CPU","WALT","GPU","VM","IO","SYSTEM","CPUSET","UCLAMP").contains(scope))
            throw new IllegalArgumentException("Invalid refresh scope");
        return new HardwareSnapshot(this,fresh,scope,path);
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
