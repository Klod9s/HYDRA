// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** Single-policy, single-limit transaction. No arbitrary paths or commands. */
public final class CpuLimitTransaction {
    public enum Limit {
        MIN("scaling_min_freq"), MAX("scaling_max_freq");
        final String node;
        Limit(String node) { this.node = node; }
    }
    public enum Status { READY, UNCHANGED, APPLIED, REJECTED, ROLLED_BACK, UNCERTAIN }
    public static final class Result {
        public final Status status;
        public final String detail;
        public final long original, requested, observed;
        Result(Status status, String detail, long original, long requested, long observed) {
            this.status = status; this.detail = detail; this.original = original;
            this.requested = requested; this.observed = observed;
        }
    }
    interface Io {
        String read(String path) throws IOException;
        boolean write(String path, long value) throws IOException;
    }
    private CpuLimitTransaction() {}

    static Result run(Io io, int policy, Limit limit, long expected, long requested, boolean dryRun) {
        if (policy < 0 || limit == null || expected <= 0 || requested <= 0)
            return result(Status.REJECTED, "Invalid request.", -1, requested, -1);
        String base = "/sys/devices/system/cpu/cpufreq/policy" + policy + "/";
        String target = base + limit.node;
        long original = -1;
        boolean attempted = false;
        try {
            long hardwareMin = positive(io.read(base + "cpuinfo_min_freq"));
            long hardwareMax = positive(io.read(base + "cpuinfo_max_freq"));
            Set<Long> steps = steps(io.read(base + "scaling_available_frequencies"));
            long min = positive(io.read(base + Limit.MIN.node));
            long max = positive(io.read(base + Limit.MAX.node));
            original = limit == Limit.MIN ? min : max;
            if (hardwareMin > hardwareMax || min > max || original != expected ||
                    requested < hardwareMin || requested > hardwareMax ||
                    original < hardwareMin || original > hardwareMax ||
                    !steps.contains(requested) || !steps.contains(original) ||
                    (limit == Limit.MIN && requested > max) ||
                    (limit == Limit.MAX && requested < min))
                return result(Status.REJECTED, "Stale value, unsupported step or invalid bounds. Rescan.", original, requested, original);
            if (original == requested)
                return result(Status.UNCHANGED, "Already at requested value.", original, requested, original);
            if (dryRun)
                return result(Status.READY, "Validated; no write performed.", original, requested, original);

            // Check both limits again immediately before attempting a write.
            long checkedMin = positive(io.read(base + Limit.MIN.node));
            long checkedMax = positive(io.read(base + Limit.MAX.node));
            if (checkedMin != min || checkedMax != max)
                return result(Status.REJECTED, "Limits changed during validation. Rescan. "
                        + "Initial min/max=" + min + "/" + max
                        + ", rechecked min/max=" + checkedMin + "/" + checkedMax + " kHz.",
                        original, requested, limit == Limit.MIN ? checkedMin : checkedMax);

            attempted = true;
            boolean written = io.write(target, requested);
            long actual = positive(io.read(target));
            String other = base + (limit == Limit.MIN ? Limit.MAX.node : Limit.MIN.node);
            long otherOriginal = limit == Limit.MIN ? max : min;
            long otherActual = positive(io.read(other));
            if (otherActual != otherOriginal)
                return result(Status.UNCERTAIN, "Other limit changed; no blind rollback. Rescan.", original, requested, actual);
            if (written && actual == requested)
                return result(Status.APPLIED, "Write verified.", original, requested, actual);
            if (actual == original)
                return result(Status.REJECTED, written
                        ? "Shell accepted the write, but read-back stayed at the original value."
                        : "Shell rejected the write; original value still verified.", original, requested, actual);

            // A rejected shell write followed by a different value may be an external
            // writer. We have no evidence that our command caused that change.
            if (!written)
                return result(Status.UNCERTAIN, "Shell rejected the write, but the value changed. No blind rollback.", original, requested, actual);

            // Restore only if both values still match our last observations.
            if (positive(io.read(target)) != actual || positive(io.read(other)) != otherOriginal)
                return result(Status.UNCERTAIN, "Concurrent change detected. Rescan.", original, requested, actual);
            boolean restored = io.write(target, original);
            long finalValue = positive(io.read(target));
            long finalOther = positive(io.read(other));
            if (restored && finalValue == original && finalOther == otherOriginal)
                return result(Status.ROLLED_BACK, "Requested value not accepted; original restored.", original, requested, finalValue);
            return result(Status.UNCERTAIN, "Rollback not verified. Rescan before any further change.", original, requested, finalValue);
        } catch (IOException | IllegalArgumentException e) {
            return result(attempted ? Status.UNCERTAIN : Status.REJECTED,
                    attempted ? "Write outcome unknown; rescan before further changes." : "Unable to validate kernel values.",
                    original, requested, -1);
        }
    }

    private static long positive(String text) {
        long n = Long.parseLong(text.trim());
        if (n <= 0) throw new IllegalArgumentException("non-positive");
        return n;
    }

    private static Set<Long> steps(String text) {
        Set<Long> result = new HashSet<>();
        for (String token : text.trim().split("\\s+")) {
            try { result.add(positive(token)); } catch (IllegalArgumentException ignored) {}
        }
        return result;
    }

    private static Result result(Status status, String detail, long original, long requested, long observed) {
        return new Result(status, detail, original, requested, observed);
    }
}
