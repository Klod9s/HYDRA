// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.HashMap;
import java.util.Map;

/** In-memory ownership history, independent for every supported system node. */
public final class SystemRestoreHistory {
    private final Map<String, Map<SystemTuningTransaction.Setting, CpuRestoreHistory.Entry>> entries = new HashMap<>();
    private final Map<String,String> queueSchedulers=new HashMap<>();

    public synchronized CpuRestoreHistory.Entry get(String base, SystemTuningTransaction.Setting setting) {
        Map<SystemTuningTransaction.Setting, CpuRestoreHistory.Entry> fields = entries.get(base);
        return fields == null ? null : fields.get(setting);
    }

    public synchronized void invalidate(String base, SystemTuningTransaction.Setting setting) {
        CpuRestoreHistory.Entry previous = get(base, setting);
        if (previous != null && !previous.uncertain)
            entries.get(base).put(setting, new CpuRestoreHistory.Entry(previous.original, previous.lastApplied, true));
    }

    /** Dirty-ratio writes can interact with both ratio settings and byte-mode state. */
    public synchronized void invalidateAffected(String base, SystemTuningTransaction.Setting setting) {
        invalidate(base, setting);
        if(setting==SystemTuningTransaction.Setting.SCHEDULER){
            for(SystemTuningTransaction.Setting field:SystemTuningTransaction.Setting.values())
                if(field.experimentalQueue())invalidate(base,field);
        }
        if (setting != null && setting.dirty()) {
            invalidate(base, SystemTuningTransaction.Setting.DIRTY_RATIO);
            invalidate(base, SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO);
        }
    }

    private void observeValue(String base, SystemTuningTransaction.Setting setting, String value) {
        CpuRestoreHistory.Entry previous = get(base, setting);
        if (previous != null && (!SystemTuningTransaction.validValue(setting, value)
                || !previous.lastApplied.equals(value))) invalidate(base, setting);
    }

    public synchronized void record(String base, SystemTuningTransaction.Setting setting,
            SystemTuningTransaction.Result result) {
        if (!SystemTuningTransaction.validBase(setting, base) || result == null) return;
        if (result.companionChanged || result.status == CpuLimitTransaction.Status.UNCERTAIN) {
            invalidateAffected(base, setting);
            return;
        }
        if (result.status != CpuLimitTransaction.Status.APPLIED) {
            if (result.original != null) observeValue(base, setting, result.original);
            if (result.observed != null) observeValue(base, setting, result.observed);
            return;
        }
        if (!SystemTuningTransaction.validValue(setting, result.original)
                || !SystemTuningTransaction.validValue(setting, result.requested)
                || !result.requested.equals(result.observed)) {
            invalidateAffected(base, setting);
            return;
        }
        if (result.original.equals(result.observed)) return;
        if(setting==SystemTuningTransaction.Setting.SCHEDULER){
            for(SystemTuningTransaction.Setting field:SystemTuningTransaction.Setting.values())
                if(field.experimentalQueue())invalidate(base,field);
        }
        CpuRestoreHistory.Entry previous = get(base, setting);
        String original = previous != null && !previous.uncertain && previous.lastApplied.equals(result.original)
                ? previous.original : result.original;
        if (original.equals(result.observed)) {
            Map<SystemTuningTransaction.Setting, CpuRestoreHistory.Entry> fields = entries.get(base);
            if (fields != null) {
                fields.remove(setting);
                if(fields.keySet().stream().noneMatch(SystemTuningTransaction.Setting::experimentalQueue))queueSchedulers.remove(base);
                if (fields.isEmpty()) entries.remove(base);
            }
        } else {
            entries.computeIfAbsent(base, key -> new HashMap<>()).put(setting,
                    new CpuRestoreHistory.Entry(original, result.observed, false));
        }
    }

    public synchronized void observe(HardwareSnapshot snapshot) {
        if (snapshot == null) return;
        for (Map.Entry<String, Map<SystemTuningTransaction.Setting, CpuRestoreHistory.Entry>> item : entries.entrySet()) {
            String base = item.getKey();
            HardwareSnapshot.Device device = find(snapshot, base);
            if(item.getValue().keySet().stream().anyMatch(SystemTuningTransaction.Setting::experimentalQueue)){
                String scheduler=device==null?null:SystemTuningTransaction.scheduler(device.value("scheduler")).current;
                String previous=queueSchedulers.put(base,scheduler);
                if(scheduler==null || previous!=null && !previous.equals(scheduler)){
                    for(SystemTuningTransaction.Setting field:SystemTuningTransaction.Setting.values())
                        if(field.experimentalQueue())invalidate(base,field);
                }
            }
            for (SystemTuningTransaction.Setting setting : item.getValue().keySet()) {
                if (device == null || (setting.dirty() &&
                        (!"0".equals(device.value("dirty_bytes")) ||
                         !"0".equals(device.value("dirty_background_bytes"))))) {
                    invalidate(base, setting);
                } else observeValue(base, setting, SystemTuningTransaction.currentValue(device, setting));
            }
        }
    }

    public static HardwareSnapshot.Device find(HardwareSnapshot snapshot, String base) {
        if (snapshot == null || base == null) return null;
        for (HardwareSnapshot.Device d : SystemTuningTransaction.VM.equals(base) ? snapshot.memory : snapshot.storage)
            if (base.equals(d.path)) return d;
        return null;
    }

    public static boolean eligible(HardwareSnapshot.Device device, SystemTuningTransaction.Setting setting,
            CpuRestoreHistory.Entry entry) {
        return eligible(device, setting, entry, null);
    }

    public static boolean eligible(HardwareSnapshot.Device device, SystemTuningTransaction.Setting setting,
            CpuRestoreHistory.Entry entry, Integer plannedOpposite) {
        if (device == null || setting == null || entry == null
                || !SystemTuningTransaction.canEdit(device, setting)
                || !entry.canRestore(SystemTuningTransaction.currentValue(device, setting))
                || !SystemTuningTransaction.validValue(setting, entry.original)) return false;
        // A previously observed non-preset read-ahead is still a valid restoration target.
        if (setting == SystemTuningTransaction.Setting.READ_AHEAD || setting==SystemTuningTransaction.Setting.NR_REQUESTS
                || setting.schedulerTunable()) return true;
        return setting.storage ? SystemTuningTransaction.storageChoices(device, setting).contains(entry.original)
                : SystemTuningTransaction.canSetMemory(device, setting, entry.original, plannedOpposite);
    }
}
