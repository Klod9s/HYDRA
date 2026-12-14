// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;

/** Separate history namespace for the single supported KGSL core device. */
public final class GpuRestoreHistory {
    private final CpuRestoreHistory entries = new CpuRestoreHistory();
    private static final int CORE = 0;

    public static CpuRestoreHistory.Field field(GpuLimitTransaction.Limit limit) {
        return limit == GpuLimitTransaction.Limit.MIN ? CpuRestoreHistory.Field.MIN : CpuRestoreHistory.Field.MAX;
    }

    public static String node(CpuRestoreHistory.Field field) {
        switch (field) {
            case MIN: return "min_freq";
            case MAX: return "max_freq";
            default: return "governor";
        }
    }

    public synchronized CpuRestoreHistory.Entry get(CpuRestoreHistory.Field field) {
        return entries.get(CORE, field);
    }

    public synchronized void record(GpuLimitTransaction.Limit limit, GpuLimitTransaction.Result result) {
        CpuRestoreHistory.Field field = field(limit);
        if (result.status != CpuLimitTransaction.Status.APPLIED) {
            if (result.original > 0) entries.observe(CORE, field, Long.toString(result.original));
            if (result.observed > 0) entries.observe(CORE, field, Long.toString(result.observed));
        }
        entries.record(CORE, field, result.status, Long.toString(result.original),
                Long.toString(result.requested), Long.toString(result.observed));
    }

    public synchronized void recordGovernor(CpuGovernorTransaction.Result result) {
        if (result.status != CpuLimitTransaction.Status.APPLIED) {
            if (CpuGovernorTransaction.validName(result.original))
                entries.observe(CORE, CpuRestoreHistory.Field.GOVERNOR, result.original);
            if (CpuGovernorTransaction.validName(result.observed))
                entries.observe(CORE, CpuRestoreHistory.Field.GOVERNOR, result.observed);
        }
        entries.record(CORE, CpuRestoreHistory.Field.GOVERNOR, result.status,
                result.original, result.requested, result.observed);
    }

    public synchronized void invalidate(CpuRestoreHistory.Field field) {
        entries.invalidate(CORE, field);
    }

    public synchronized void observe(HardwareSnapshot snapshot) {
        if (snapshot == null) return;
        HardwareSnapshot.Device core = null;
        for (HardwareSnapshot.Device d : snapshot.gpu) {
            if (GpuLimitTransaction.PATH.equals(d.path)) { core = d; break; }
        }
        for (CpuRestoreHistory.Field field : CpuRestoreHistory.Field.values()) {
            if (core == null || !validValue(field, core.value(node(field)))) invalidate(field);
            else entries.observe(CORE, field, core.value(node(field)));
        }
    }

    private static boolean validValue(CpuRestoreHistory.Field field, String value) {
        if (field == CpuRestoreHistory.Field.GOVERNOR)
            return !"Unavailable".equals(value) && CpuGovernorTransaction.validName(value);
        try { return Long.parseLong(value) > 0; }
        catch (NumberFormatException e) { return false; }
    }

    public static boolean eligible(HardwareSnapshot.Device device, CpuRestoreHistory.Field field,
            CpuRestoreHistory.Entry entry) {
        return eligible(device, field, entry, null);
    }

    public static boolean eligible(HardwareSnapshot.Device device, CpuRestoreHistory.Field field,
            CpuRestoreHistory.Entry entry, Long plannedOpposite) {
        if (device == null || field == null || entry == null || !GpuLimitTransaction.PATH.equals(device.path)
                || !entry.canRestore(device.value(node(field)))) return false;
        if (field == CpuRestoreHistory.Field.GOVERNOR)
            return GpuGovernorTransaction.canEdit(device) && GpuGovernorTransaction.choices(device).contains(entry.original);
        GpuLimitTransaction.Limit limit = field == CpuRestoreHistory.Field.MIN ?
                GpuLimitTransaction.Limit.MIN : GpuLimitTransaction.Limit.MAX;
        GpuLimitTransaction.Capabilities caps = GpuLimitTransaction.inspect(device);
        try { return caps.canEdit(limit, plannedOpposite) && caps.choices(limit, plannedOpposite).contains(Long.parseLong(entry.original)); }
        catch (NumberFormatException e) { return false; }
    }
}
