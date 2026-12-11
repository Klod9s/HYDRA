// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Manual governor writes to a fixed CPU policy node only. */
public final class CpuGovernorTransaction {
    public static final class Result {
        public final CpuLimitTransaction.Status status;
        public final String detail;
        public final String original, requested, observed;
        Result(CpuLimitTransaction.Status status, String detail, String original, String requested, String observed) {
            this.status = status; this.detail = detail; this.original = original;
            this.requested = requested; this.observed = observed;
        }
    }

    interface Io extends KernelReadIo {
        boolean write(String path, String value) throws IOException;
    }

    private CpuGovernorTransaction() {}

    public static boolean validName(String name) {
        return name != null && name.matches("[A-Za-z0-9_-]{1,63}");
    }

    public static List<String> available(String raw) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (raw != null && !"Unavailable".equals(raw)) {
            for (String name : raw.trim().split("\\s+"))
                if (validName(name)) names.add(name);
        }
        return Collections.unmodifiableList(new ArrayList<>(names));
    }

    static Result run(Io io, int policy, String expected, String requested) {
        if(policy<0)return new Result(CpuLimitTransaction.Status.REJECTED,"Invalid governor request.",null,requested,null);
        return runAt(io,"/sys/devices/system/cpu/cpufreq/policy"+policy,expected,requested);
    }

    static Result legacy(Io io,String path,String expected,String requested) {
        if(!com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(path))
            return new Result(CpuLimitTransaction.Status.REJECTED,"Invalid legacy CPUFreq path.",null,requested,null);
        return runAt(io,path,expected,requested);
    }

    private static Result runAt(Io io,String path,String expected,String requested) {
        if (!validName(expected) || !validName(requested))
            return new Result(CpuLimitTransaction.Status.REJECTED, "Invalid governor request.", null, requested, null);
        String base = path + "/";
        String target = base + "scaling_governor";
        String original = null;
        boolean attempted = false;
        try {
            String[] initial=io.readMany(base+"scaling_available_governors",target);
            List<String> names=available(initial[0]);
            original=initial[1].trim();
            if (!expected.equals(original) || !names.contains(original) || !names.contains(requested))
                return new Result(CpuLimitTransaction.Status.REJECTED,
                        "Stale governor or unsupported choice. Rescan.", original, requested, original);
            if (original.equals(requested))
                return new Result(CpuLimitTransaction.Status.UNCHANGED, "Already selected.", original, requested, original);
            String[] fresh=io.readMany(base+"scaling_available_governors",target);
            if (!available(fresh[0]).contains(requested) || !original.equals(fresh[1].trim()))
                return new Result(CpuLimitTransaction.Status.REJECTED,
                        "Governor availability or current value changed. Rescan.", original, requested, null);

            attempted = true;
            boolean written = io.write(target, requested);
            String observed = io.read(target).trim();
            if (written && requested.equals(observed))
                return new Result(CpuLimitTransaction.Status.APPLIED, "Governor write verified.", original, requested, observed);
            if (original.equals(observed))
                return new Result(CpuLimitTransaction.Status.REJECTED, written
                        ? "Write accepted but original governor still active."
                        : "Shell rejected governor write.", original, requested, observed);
            // A third governor could be an external writer. Do not overwrite it blindly.
            return new Result(CpuLimitTransaction.Status.UNCERTAIN,
                    "Unexpected governor after write. Rescan before further changes.",
                    original, requested, observed);
        } catch (IOException | RuntimeException e) {
            return new Result(attempted ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED,
                    attempted ? "Governor write outcome unknown; rescan." : "Unable to validate governor.",
                    original, requested, null);
        }
    }
}
