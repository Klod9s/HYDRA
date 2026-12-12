// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Bounded, typed VM and whole-disk queue edits. No arbitrary sysfs writes. */
public final class SystemTuningTransaction {
    public static final String VM = "/proc/sys/vm";
    public enum Setting {
        SWAPPINESS("swappiness", false, 0, 200),
        DIRTY_RATIO("dirty_ratio", false, 1, 100),
        DIRTY_BACKGROUND_RATIO("dirty_background_ratio", false, 1, 100),
        SCHEDULER("scheduler", true, 0, 0),
        READ_AHEAD("read_ahead_kb", true, 0, 4096),
        NR_REQUESTS("nr_requests", true, 4, 4096),
        NOMERGES("nomerges", true, 0, 2);
        public final String node;
        final boolean storage;
        final int min, max;
        Setting(String node, boolean storage, int min, int max) {
            this.node = node; this.storage = storage; this.min = min; this.max = max;
        }
        boolean dirty() { return this == DIRTY_RATIO || this == DIRTY_BACKGROUND_RATIO; }
        public boolean storage() {return storage;}
        /** Explicit manual writes only until device compatibility is established. */
        public boolean experimentalQueue() {return this==NR_REQUESTS||this==NOMERGES;}
    }
    public static final class Scheduler {
        public final String current;
        public final List<String> choices;
        Scheduler(String current, List<String> choices) {
            this.current = current; this.choices = Collections.unmodifiableList(new ArrayList<>(choices));
        }
    }
    public static final class Result {
        public final CpuLimitTransaction.Status status;
        public final String detail, original, requested, observed;
        public final boolean companionChanged;
        /** Only an automatic cpuset transaction with coherent live evidence sets this. */
        public final boolean retryableCpusetConflict;
        /** Proven pre-write WALT value drift with valid live dependencies and access. */
        public final boolean retryableWaltConflict;
        Result(CpuLimitTransaction.Status status, String detail, String original, String requested, String observed) {
            this(status, detail, original, requested, observed, false);
        }
        Result(CpuLimitTransaction.Status status, String detail, String original, String requested,
                String observed, boolean companionChanged) {
            this(status,detail,original,requested,observed,companionChanged,false);
        }
        Result(CpuLimitTransaction.Status status,String detail,String original,String requested,String observed,
                boolean companionChanged,boolean retryableCpusetConflict){
            this(status,detail,original,requested,observed,companionChanged,retryableCpusetConflict,false);
        }
        Result(CpuLimitTransaction.Status status,String detail,String original,String requested,String observed,
                boolean companionChanged,boolean retryableCpusetConflict,boolean retryableWaltConflict){
            this.status = status; this.detail = detail; this.original = original;
            this.requested = requested; this.observed = observed; this.companionChanged = companionChanged;
            this.retryableCpusetConflict=retryableCpusetConflict;
            this.retryableWaltConflict=retryableWaltConflict;
        }
    }
    interface Io extends KernelReadIo {
        boolean writable(String path) throws IOException;
        boolean write(String path, String value) throws IOException;
    }
    private SystemTuningTransaction() {}

    public static boolean supportedQueue(String path) {
        return path != null && path.matches("/sys/block/(sd[a-z]+|mmcblk[0-9]+|nvme[0-9]+n[0-9]+|vd[a-z]+)/queue");
    }
    static boolean validBase(Setting setting, String base) {
        return setting != null && (setting.storage ? supportedQueue(base) : VM.equals(base));
    }
    private static long number(String raw) {
        if (raw == null || !raw.trim().matches("[0-9]{1,19}")) return -1;
        try { return Long.parseLong(raw.trim()); }
        catch (NumberFormatException e) { return -1; }
    }
    public static boolean validValue(Setting setting, String value) {
        if (setting == null) return false;
        if (setting == Setting.SCHEDULER)
            return CpuGovernorTransaction.validName(value) && !"Unavailable".equals(value);
        long n = number(value);
        return n >= setting.min && n <= setting.max && Long.toString(n).equals(value);
    }
    public static Scheduler scheduler(String raw) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        String active = null;
        if (raw == null || raw.trim().isEmpty() || "Unavailable".equals(raw))
            return new Scheduler(null, Collections.emptyList());
        for (String token : raw.trim().split("\\s+")) {
            boolean selected = token.startsWith("[") && token.endsWith("]");
            String name = selected ? token.substring(1, token.length()-1) : token;
            if (!validValue(Setting.SCHEDULER, name) || !names.add(name) || (selected && active != null))
                return new Scheduler(null, Collections.emptyList());
            if (selected) active = name;
        }
        return active == null ? new Scheduler(null, Collections.emptyList()) : new Scheduler(active, new ArrayList<>(names));
    }
    private static boolean ratiosValid(String ratio, String background, String bytes, String backgroundBytes) {
        return validValue(Setting.DIRTY_RATIO, ratio) && validValue(Setting.DIRTY_BACKGROUND_RATIO, background)
                && number(bytes) == 0 && number(backgroundBytes) == 0 && number(background) < number(ratio);
    }
    public static boolean canEdit(HardwareSnapshot.Device d, Setting setting) {
        if (d == null || !validBase(setting, d.path) || !"yes".equals(d.value(setting.node + "_writable")))
            return false;
        if (setting == Setting.SCHEDULER) return scheduler(d.value(setting.node)).choices.size() > 1;
        if (!validValue(setting, d.value(setting.node))) return false;
        if(setting.experimentalQueue() && scheduler(d.value("scheduler")).current==null)return false;
        if (setting.dirty())
            return ratiosValid(d.value("dirty_ratio"), d.value("dirty_background_ratio"),
                    d.value("dirty_bytes"), d.value("dirty_background_bytes"));
        return true;
    }

    /** Snapshot-side choices; the transaction independently validates fresh kernel state. */
    public static List<String> memoryChoices(HardwareSnapshot.Device d, Setting setting) {
        if (setting == null || setting.storage || !canEdit(d, setting)) return Collections.emptyList();
        int low = setting.min, high = setting.max;
        if (setting == Setting.DIRTY_RATIO)
            low = (int) number(d.value("dirty_background_ratio")) + 1;
        if (setting == Setting.DIRTY_BACKGROUND_RATIO)
            high = (int) number(d.value("dirty_ratio")) - 1;
        List<String> values = new ArrayList<>();
        for (int n = low; n <= high; n++) values.add(Integer.toString(n));
        return Collections.unmodifiableList(values);
    }

    /** Common page-aligned read-ahead presets plus the current kernel value. */
    public static List<String> storageChoices(HardwareSnapshot.Device d, Setting setting) {
        if (setting == null || !setting.storage || !canEdit(d, setting)) return Collections.emptyList();
        if (setting == Setting.SCHEDULER) return scheduler(d.value(setting.node)).choices;
        java.util.TreeSet<Integer> values = new java.util.TreeSet<>();
        int[] presets=setting==Setting.NR_REQUESTS?new int[]{4,8,16,32,64,128,256,512,1024,2048,4096}:
                setting==Setting.NOMERGES?new int[]{0,1,2}:
                new int[]{0,32,64,128,256,512,768,1024,1536,2048,3072,4096};
        for(int n:presets)values.add(n);
        values.add(Integer.parseInt(d.value(setting.node)));
        List<String> result = new ArrayList<>();
        for (int n : values) result.add(Integer.toString(n));
        return Collections.unmodifiableList(result);
    }

    public static String currentValue(HardwareSnapshot.Device d, Setting setting) {
        if (d == null || !validBase(setting, d.path)) return null;
        return setting == Setting.SCHEDULER ? scheduler(d.value(setting.node)).current : d.value(setting.node);
    }

    private static final class Live {
        String current, ratio, background, bytes, backgroundBytes, queueScheduler;
        Scheduler scheduler;
        Live(Io io, String base, Setting setting) throws IOException {
            String[] values=setting.dirty()
                    ?io.readMany(base+"/"+setting.node,VM+"/"+(setting==Setting.DIRTY_RATIO?"dirty_background_ratio":"dirty_ratio"),
                            VM+"/dirty_bytes",VM+"/dirty_background_bytes")
                    :setting.experimentalQueue()?io.readMany(base+"/"+setting.node,base+"/scheduler"):
                    new String[]{io.read(base+"/"+setting.node)};
            if(setting.experimentalQueue())queueScheduler=scheduler(values[1]).current;
            String raw=values[0].trim();
            if (setting == Setting.SCHEDULER) {
                scheduler = scheduler(raw); current = scheduler.current;
            } else {
                long n = number(raw); current = n < 0 ? null : Long.toString(n);
            }
            if (setting.dirty()) {
                ratio=setting==Setting.DIRTY_RATIO?current:values[1].trim();
                background=setting==Setting.DIRTY_BACKGROUND_RATIO?current:values[1].trim();
                bytes=values[2].trim(); backgroundBytes=values[3].trim();
            }
        }
        boolean permits(Setting s, String expected, String requested) {
            if (!validValue(s,current) || !expected.equals(current) || !validValue(s,requested)) return false;
            if (s == Setting.SCHEDULER) return scheduler.choices.contains(requested);
            if(s.experimentalQueue() && queueScheduler==null)return false;
            if (s.dirty()) return ratiosValid(ratio, background, bytes, backgroundBytes)
                    && ratiosValid(s == Setting.DIRTY_RATIO ? requested : ratio,
                            s == Setting.DIRTY_BACKGROUND_RATIO ? requested : background, bytes, backgroundBytes);
            return true;
        }
        boolean sameCompanions(Live other, Setting s) {
            if(s.experimentalQueue())return queueScheduler!=null && queueScheduler.equals(other.queueScheduler);
            if (!s.dirty()) return true;
            return (s == Setting.DIRTY_RATIO ? java.util.Objects.equals(background, other.background)
                    : java.util.Objects.equals(ratio, other.ratio))
                    && bytes.equals(other.bytes) && backgroundBytes.equals(other.backgroundBytes);
        }
    }
    static Result run(Io io, String base, Setting setting, String expected, String requested, boolean dryRun) {
        if (!validBase(setting,base) || !validValue(setting,expected) || !validValue(setting,requested))
            return new Result(CpuLimitTransaction.Status.REJECTED,"Unsupported path or value.",null,requested,null);
        String path = base + "/" + setting.node, original = null;
        boolean attempted = false;
        try {
            Live first = new Live(io,base,setting); original = first.current;
            if (setting.dirty() && !ratiosValid(first.ratio, first.background, first.bytes, first.backgroundBytes))
                return new Result(CpuLimitTransaction.Status.REJECTED,
                        "Current dirty-ratio mode or companion state is incompatible. Rescan.",
                        original,requested,original,true);
            if (!expected.equals(original))
                return new Result(CpuLimitTransaction.Status.REJECTED,
                        "Snapshot value " + expected + " differs from live value " + original + ". Rescan.",
                        original,requested,original);
            if (!first.permits(setting,expected,requested))
                return new Result(CpuLimitTransaction.Status.REJECTED,
                        "Live value or requested choice is outside supported bounds, or dirty-ratio mode is incompatible.",
                        original,requested,original);
            if (expected.equals(requested))
                return new Result(CpuLimitTransaction.Status.UNCHANGED,"Already selected.",original,requested,original);
            if (!io.writable(path))
                return new Result(CpuLimitTransaction.Status.REJECTED,"Node is not writable.",original,requested,original);
            Live fresh = new Live(io,base,setting);
            boolean companionChanged = !first.sameCompanions(fresh,setting);
            if (!fresh.permits(setting,expected,requested) || companionChanged)
                return new Result(CpuLimitTransaction.Status.REJECTED,"Kernel state changed during validation. Rescan.",
                        original,requested,fresh.current,companionChanged);
            if (dryRun)
                return new Result(CpuLimitTransaction.Status.READY,"Validated; no write performed.",original,requested,original);
            attempted = true;
            boolean written = io.write(path,requested);
            Live after = new Live(io,base,setting);
            if (written && requested.equals(after.current) && fresh.sameCompanions(after,setting)
                    && after.permits(setting,requested,requested))
                return new Result(CpuLimitTransaction.Status.APPLIED,"Write verified.",original,requested,after.current);
            if (!written && original.equals(after.current) && fresh.sameCompanions(after,setting))
                return new Result(CpuLimitTransaction.Status.REJECTED,"Shell rejected write.",original,requested,after.current);
            return new Result(CpuLimitTransaction.Status.UNCERTAIN,
                    "Effective value or companion state differs from the request. Rescan; no automatic rollback.",
                    original,requested,after.current);
        } catch (IOException | RuntimeException e) {
            return new Result(attempted ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED,
                    attempted ? "Write outcome unknown; rescan." : "Unable to validate kernel state.",
                    original,requested,null);
        }
    }
}
