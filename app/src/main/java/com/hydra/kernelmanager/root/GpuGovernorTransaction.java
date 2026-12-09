// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.List;

/** Only the explicitly supported KGSL core devfreq governor may be written. */
public final class GpuGovernorTransaction {
    static final String TARGET = GpuLimitTransaction.PATH + "/governor";
    static final String AVAILABLE = GpuLimitTransaction.PATH + "/available_governors";

    interface Io extends KernelReadIo {
        boolean writable(String path) throws IOException;
        boolean write(String path, String value) throws IOException;
    }

    private GpuGovernorTransaction() {}

    public static List<String> choices(HardwareSnapshot.Device device) {
        return CpuGovernorTransaction.available(device != null && GpuLimitTransaction.PATH.equals(device.path)
                ? device.value("available_governors") : null);
    }

    public static boolean canEdit(HardwareSnapshot.Device device) {
        List<String> choices = choices(device);
        return device != null && choices.size() > 1 && choices.contains(device.value("governor"))
                && "yes".equals(device.value("governor_writable"));
    }

    static CpuGovernorTransaction.Result run(Io io, String expected, String requested) {
        if (!CpuGovernorTransaction.validName(expected) || !CpuGovernorTransaction.validName(requested))
            return result(CpuLimitTransaction.Status.REJECTED, "Invalid GPU governor request.", null, requested, null);
        String original = null;
        boolean attempted = false;
        try {
            String[] initial=io.readMany(AVAILABLE,TARGET);
            List<String> names=CpuGovernorTransaction.available(initial[0]);
            original=initial[1].trim();
            if (!expected.equals(original) || !names.contains(original) || !names.contains(requested))
                return result(CpuLimitTransaction.Status.REJECTED, "Stale or unsupported GPU governor. Rescan.",
                        original, requested, original);
            if (original.equals(requested))
                return result(CpuLimitTransaction.Status.UNCHANGED, "Already selected.", original, requested, original);
            if (!io.writable(TARGET))
                return result(CpuLimitTransaction.Status.REJECTED, "GPU governor node is not writable.",
                        original, requested, original);
            String[] checked=io.readMany(AVAILABLE,TARGET);
            List<String> fresh=CpuGovernorTransaction.available(checked[0]);
            String freshGovernor=checked[1].trim();
            if (!fresh.contains(original) || !fresh.contains(requested) || !original.equals(freshGovernor))
                return result(CpuLimitTransaction.Status.REJECTED, "GPU governor changed during validation. Rescan.",
                        original, requested, freshGovernor);
            attempted = true;
            boolean written = io.write(TARGET, requested);
            String observed = io.read(TARGET).trim();
            if (written && requested.equals(observed))
                return result(CpuLimitTransaction.Status.APPLIED, "GPU governor write verified.", original, requested, observed);
            if (original.equals(observed))
                return result(written ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED, written
                        ? "Write accepted but original GPU governor still active; rescan."
                        : "Shell rejected GPU governor write.", original, requested, observed);
            return result(CpuLimitTransaction.Status.UNCERTAIN,
                    "Unexpected GPU governor after write. No automatic rollback; rescan.", original, requested, observed);
        } catch (IOException | RuntimeException e) {
            return result(attempted ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED,
                    attempted ? "GPU governor write outcome unknown; rescan." : "Unable to validate GPU governor.",
                    original, requested, null);
        }
    }

    private static CpuGovernorTransaction.Result result(CpuLimitTransaction.Status status, String detail,
            String original, String requested, String observed) {
        return new CpuGovernorTransaction.Result(status, detail, original, requested, observed);
    }
}
