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

    public enum Page { CPU, GPU, CPUSET, UCLAMP, GOVERNOR, ADVANCED, MEMORY, ZRAM, STORAGE, EXTRAS }
    public final Map<Page,Long> pageReadMillis;
    public boolean loaded(Page page) { return pageReadMillis.containsKey(page); }
    public boolean allPagesLoaded() { return pageReadMillis.size()==Page.values().length; }

    public final List<Device> cpu, gpu, memory, storage, scheduling, extras;
    public final long capturedAtMillis;
    public final long lastRefreshMillis;
    public final boolean partial;
    public final Map<String,Long> sectionRefreshMillis;

    private HardwareSnapshot(Map<String, Map<String, Map<String, String>>> groups) {
        this(groups,true);
    }

    private HardwareSnapshot(Map<String, Map<String, Map<String, String>>> groups,boolean full) {
        cpu = LegacyCpuDiscovery.normalize(devices(groups.get("CPU")));
        gpu = devices(groups.get("GPU"));
        memory = devices(groups.get("MEM"));
        storage = devices(groups.get("IO"));
        scheduling = devices(groups.get("SCHED"));
        extras = devices(groups.get("EXTRA"));
        capturedAtMillis = full?System.currentTimeMillis():0;
        lastRefreshMillis = capturedAtMillis;
        partial = !full;
        Map<Page,Long> pages=new LinkedHashMap<>();
        if (full) for (Page page:Page.values()) pages.put(page,capturedAtMillis);
        pageReadMillis=Collections.unmodifiableMap(pages);
        Map<String,Long> times = new LinkedHashMap<>();
        if (full) for (String group : new String[]{"CPU","GPU","MEM","IO","SCHED","EXTRA"}) times.put(group,capturedAtMillis);
        sectionRefreshMillis = Collections.unmodifiableMap(times);
    }

    private HardwareSnapshot(HardwareSnapshot previous, HardwareSnapshot fresh,
            String scope, String path) {
        cpu = scope.equals("CPU") ? replace(previous.cpu,fresh.cpu,path,false) :
                (scope.equals("WALT") || scope.equals("WALT_TUNABLE")) ? fresh.cpu : previous.cpu;
        gpu = scope.equals("GPU") ? replaceGpu(previous.gpu,fresh.gpu,path) : previous.gpu;
        memory = scope.equals("VM") ? replace(previous.memory,fresh.memory,"/proc/sys/vm",false) :
                scope.equals("SYSTEM") ? fresh.memory : scope.equals("ZRAM") ? replacePage(previous.memory,fresh.memory,Page.ZRAM) : previous.memory;
        storage = scope.equals("IO") ? replace(previous.storage,fresh.storage,path,false) :
                scope.equals("SYSTEM") ? fresh.storage : previous.storage;
        List<Device> sched = previous.scheduling;
        if (scope.equals("WALT"))
            sched = replace(sched,fresh.scheduling,"/sys/devices/system/cpu/cpufreq/",true);
        if (scope.equals("WALT_TUNABLE"))
            sched=replaceMatching(sched,fresh.scheduling,HardwareSnapshot::waltGovernor);
        if (scope.equals("CPUSET")) {
            sched = replace(sched,fresh.scheduling,"/sys/devices/system/cpu",false);
            sched = replace(sched,fresh.scheduling,CgroupV2.cpusetGroup(path)?CgroupV2.ROOT:"/dev/cpuset",false);
            sched = replace(sched,fresh.scheduling,path,false);
        }
        if (scope.equals("UCLAMP")) {
            sched = replace(sched,fresh.scheduling,CgroupV2.clampGroup(path)?CgroupV2.ROOT:"/dev/cpuctl",false);
            sched = replace(sched,fresh.scheduling,path,false);
        }
        scheduling = sched;
        extras = scope.equals("EXTRA") ? replace(previous.extras,fresh.extras,path,false) : previous.extras;
        capturedAtMillis = previous.capturedAtMillis;
        lastRefreshMillis = fresh.lastRefreshMillis;
        partial = true;
        pageReadMillis=previous.pageReadMillis;
        Map<String,Long> times = new LinkedHashMap<>(previous.sectionRefreshMillis);
        // Only full-category reads update category timestamps; partial reads do not imply
        // that the remaining nodes in a category were refreshed.
        if (scope.equals("WALT") || scope.equals("WALT_TUNABLE")) times.put("CPU",lastRefreshMillis);
        if (scope.equals("SYSTEM")) { times.put("MEM",lastRefreshMillis); times.put("IO",lastRefreshMillis); }
        sectionRefreshMillis = Collections.unmodifiableMap(times);
    }

    public static HardwareSnapshot empty() {
        return new HardwareSnapshot(Collections.emptyMap(),false);
    }

    private static boolean cpuset(String path) {
        return path.equals("/sys/devices/system/cpu") || path.equals("/dev/cpuset") || path.equals(CgroupV2.ROOT) || CgroupV2.cpusetGroup(path)
                || path.matches("/dev/cpuset/(top-app|foreground|background|system-background|restricted)");
    }
    private static boolean uclamp(String path) {
        return path.equals("/dev/cpuctl") || path.equals(CgroupV2.ROOT) || CgroupV2.cpusetGroup(path) ||
                path.matches("/dev/cpuctl/(top-app|foreground|background|system-background)");
    }
    private static boolean governor(String path) {
        return SchedulingPresentation.governorSettingsPath(path);
    }
    private static boolean waltGovernor(String path) {
        return path.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})/walt");
    }
    private static boolean zram(String path) {
        return path.equals("/proc/swaps") || path.matches("/sys/block/zram[0-9]+");
    }
    private static boolean pageMatches(Page page,String path) {
        switch (page) {
            case CPUSET: return cpuset(path);
            case UCLAMP: return uclamp(path);
            case GOVERNOR: return governor(path);
            case ADVANCED: return (!cpuset(path) && !uclamp(path) && !governor(path)
                    && !path.equals("/sys/devices/system/cpu/hydra_core_control"))
                    || path.equals("/sys/devices/system/cpu") || path.equals("/dev/cpuset") || path.equals("/dev/cpuctl");
            case MEMORY: return !zram(path);
            case ZRAM: return zram(path) || path.equals("/proc/meminfo");
            default: return false;
        }
    }
    private static List<Device> replacePage(List<Device> before,List<Device> fresh,Page page) {
        return replaceMatching(before,fresh,path->pageMatches(page,path));
    }

    private static List<Device> replaceMatching(List<Device> before,List<Device> fresh,
            java.util.function.Predicate<String> matches) {
        Map<String,Device> replacements=new LinkedHashMap<>();
        for (Device d:fresh) if (matches.test(d.path)) replacements.put(d.path,d);
        List<Device> out=new ArrayList<>();
        for (Device d:before) {
            if (!matches.test(d.path)) out.add(d);
            else {
                Device next=replacements.remove(d.path);
                if (next!=null) out.add(d.fields.equals(next.fields)?d:next);
            }
        }
        out.addAll(replacements.values());
        return Collections.unmodifiableList(out);
    }

    /** Merge a complete category read, including successful empty/unsupported results. */
    public HardwareSnapshot loadedPage(Page page,HardwareSnapshot fresh) {
        if (page==null || fresh==null) throw new IllegalArgumentException("Missing discovery page");
        return new HardwareSnapshot(this,fresh,page);
    }

    private HardwareSnapshot(HardwareSnapshot previous,HardwareSnapshot fresh,Page page) {
        cpu=page==Page.CPU || page==Page.GOVERNOR?fresh.cpu:previous.cpu;
        gpu=page==Page.GPU?fresh.gpu:previous.gpu;
        memory=page==Page.MEMORY || page==Page.ZRAM?replacePage(previous.memory,fresh.memory,page):previous.memory;
        storage=page==Page.STORAGE?fresh.storage:previous.storage;
        extras=page==Page.EXTRAS?fresh.extras:previous.extras;
        scheduling=page==Page.CPUSET || page==Page.UCLAMP || page==Page.GOVERNOR || page==Page.ADVANCED
                ?replacePage(previous.scheduling,fresh.scheduling,page):previous.scheduling;
        capturedAtMillis=previous.capturedAtMillis;
        lastRefreshMillis=fresh.lastRefreshMillis;
        partial=true;
        Map<Page,Long> pages=new LinkedHashMap<>(previous.pageReadMillis);
        pages.put(page,lastRefreshMillis);
        if (page==Page.GOVERNOR) pages.put(Page.CPU,lastRefreshMillis);
        pageReadMillis=Collections.unmodifiableMap(pages);
        Map<String,Long> times=new LinkedHashMap<>(previous.sectionRefreshMillis);
        if (page==Page.CPU || page==Page.GOVERNOR) times.put("CPU",lastRefreshMillis);
        if (page==Page.GPU) times.put("GPU",lastRefreshMillis);
        if (page==Page.STORAGE) times.put("IO",lastRefreshMillis);
        if (page==Page.EXTRAS) times.put("EXTRA",lastRefreshMillis);
        sectionRefreshMillis=Collections.unmodifiableMap(times);
    }

    private static boolean matches(String value,String path,boolean prefix) {
        return path!=null && (value.equals(path) || (prefix && value.startsWith(path.endsWith("/")?path:path+"/")));
    }

    private static List<Device> replaceGpu(List<Device> previous,List<Device> fresh,String path) {
        String scopePath=(path!=null && !path.isEmpty())?path:"/sys/class/kgsl/kgsl-3d0";
        Map<String,Device> replacements=new LinkedHashMap<>();
        for (Device d:fresh) if (matches(d.path,scopePath,true)) replacements.put(d.path,d);
        List<Device> out=new ArrayList<>();
        for (Device d:previous) {
            if (!matches(d.path,scopePath,true)) out.add(d);
            else {
                Device next=replacements.remove(d.path);
                if (next!=null) {
                    boolean keepCanonical=d.fields.containsKey("canonical_path") && !next.fields.containsKey("canonical_path");
                    boolean keepDriver=d.fields.containsKey("driver") && !next.fields.containsKey("driver");
                    if (keepCanonical || keepDriver) {
                        Map<String,String> merged=new LinkedHashMap<>(next.fields);
                        if (keepCanonical) merged.put("canonical_path",d.fields.get("canonical_path"));
                        if (keepDriver) merged.put("driver",d.fields.get("driver"));
                        next=new Device(next.path,merged);
                    }
                    out.add(d.fields.equals(next.fields)?d:next);
                }
            }
        }
        out.addAll(replacements.values());
        return Collections.unmodifiableList(out);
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

    /**
     * Core hotplug can recreate policies and cgroup interfaces. Replace the entire
     * CPU/scheduling view with the narrowly rediscovered CPU, governor and Cpuset
     * data. Other scheduling pages must be discovered again before use.
     */
    public HardwareSnapshot afterCoreControlRefresh(HardwareSnapshot fresh) {
        if (fresh == null) throw new IllegalArgumentException("Missing core refresh");
        return new HardwareSnapshot(this,fresh);
    }

    private HardwareSnapshot(HardwareSnapshot previous, HardwareSnapshot fresh) {
        cpu=fresh.cpu;
        scheduling=fresh.scheduling;
        extras=previous.extras;
        gpu=previous.gpu;
        memory=previous.memory;
        storage=previous.storage;
        capturedAtMillis=previous.capturedAtMillis;
        lastRefreshMillis=fresh.lastRefreshMillis;
        partial=true;
        Map<Page,Long> pages=new LinkedHashMap<>(previous.pageReadMillis);
        pages.remove(Page.UCLAMP);
        pages.remove(Page.ADVANCED);
        pages.put(Page.CPU,lastRefreshMillis);
        pages.put(Page.GOVERNOR,lastRefreshMillis);
        pages.put(Page.CPUSET,lastRefreshMillis);
        pageReadMillis=Collections.unmodifiableMap(pages);
        Map<String,Long> times=new LinkedHashMap<>(previous.sectionRefreshMillis);
        times.remove("SCHED");
        times.put("CPU",lastRefreshMillis);
        sectionRefreshMillis=Collections.unmodifiableMap(times);
    }

    /** Merge only the optional core probe. Do not invalidate unrelated pages or
     * mark them discovered. An empty result records unsupported discovery. */
    public HardwareSnapshot withCoreProbe(HardwareSnapshot fresh) {
        return new HardwareSnapshot(this,fresh,true);
    }
    private HardwareSnapshot(HardwareSnapshot previous,HardwareSnapshot fresh,boolean coreProbe){
        cpu=previous.cpu;gpu=previous.gpu;memory=previous.memory;storage=previous.storage;extras=previous.extras;
        String path="/sys/devices/system/cpu/hydra_core_control";
        List<Device> updated=new ArrayList<>(replaceMatching(previous.scheduling,fresh.scheduling,path::equals));
        if(updated.stream().noneMatch(d->path.equals(d.path)))
            updated.add(new Device(path,Collections.singletonMap("status","unavailable")));
        scheduling=Collections.unmodifiableList(updated);
        capturedAtMillis=previous.capturedAtMillis;lastRefreshMillis=fresh.lastRefreshMillis;
        partial=true;pageReadMillis=previous.pageReadMillis;sectionRefreshMillis=previous.sectionRefreshMillis;
    }

    /** Merge only actually read scopes. Missing nodes in the refreshed scope disappear. */
    public HardwareSnapshot refreshed(HardwareSnapshot fresh,String scope,String path) {
        if (fresh==null || !java.util.Arrays.asList("CPU","WALT","WALT_TUNABLE","GPU","VM","IO","SYSTEM","CPUSET","UCLAMP","ZRAM","EXTRA").contains(scope))
            throw new IllegalArgumentException("Invalid refresh scope");
        return new HardwareSnapshot(this,fresh,scope,path);
    }

    /** Update only actually read existing nodes. Category discovery timestamps stay unchanged. */
    public HardwareSnapshot withLiveFields(Map<String,String> values) {
        return new HardwareSnapshot(this,values);
    }
    private HardwareSnapshot(HardwareSnapshot previous,Map<String,String> values){
        Map<String,String> pending=new LinkedHashMap<>(values);
        cpu=updateFields(previous.cpu,pending);gpu=updateFields(previous.gpu,pending);
        memory=updateFields(previous.memory,pending);storage=updateFields(previous.storage,pending);
        scheduling=updateFields(previous.scheduling,pending);
        extras=previous.extras;
        if(!pending.isEmpty())throw new IllegalArgumentException("Unknown live field");
        capturedAtMillis=previous.capturedAtMillis;
        lastRefreshMillis=System.currentTimeMillis();
        partial=true;pageReadMillis=previous.pageReadMillis;sectionRefreshMillis=previous.sectionRefreshMillis;
    }
    private static List<Device> updateFields(List<Device> devices,Map<String,String> pending){
        List<Device> out=new ArrayList<>();
        for(Device d:devices){
            Map<String,String> fields=new LinkedHashMap<>(d.fields);
            for(String node:d.fields.keySet()){
                String key=d.path+"/"+node;
                if(pending.containsKey(key)){
                    String value=pending.remove(key);
                    if(value==null || value.isEmpty())throw new IllegalArgumentException("Empty live field");
                    fields.put(node,value);
                }
            }
            out.add(fields.equals(d.fields)?d:new Device(d.path,fields));
        }
        return Collections.unmodifiableList(out);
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
                        "MEM".equals(row[0]) || "IO".equals(row[0]) || "SCHED".equals(row[0]) || "EXTRA".equals(row[0]))) continue;
                groups.computeIfAbsent(row[0], k -> new LinkedHashMap<>())
                        .computeIfAbsent(row[1], k -> new LinkedHashMap<>())
                        .putIfAbsent(row[2], row[3].trim());
            }
        }
        return new HardwareSnapshot(groups);
    }
}
