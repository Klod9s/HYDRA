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
        public final boolean retryableBeforeWrite,knownUnchangedAfterWrite,acceptedPending;
        public final long pendingCompanion;
        Result(Status status, String detail, long original, long requested, long observed) {
            this(status,detail,original,requested,observed,false,false,false,-1);
        }
        Result withTrace(String trace) { return new Result(status,detail+trace,original,requested,observed,retryableBeforeWrite,knownUnchangedAfterWrite,acceptedPending,pendingCompanion); }
        private Result(Status status, String detail, long original, long requested, long observed, boolean retryableBeforeWrite,boolean knownUnchangedAfterWrite,boolean acceptedPending,long pendingCompanion) {
            this.status = status; this.detail = detail; this.original = original;
            this.requested = requested; this.observed = observed;
            this.retryableBeforeWrite=retryableBeforeWrite;this.knownUnchangedAfterWrite=knownUnchangedAfterWrite;
            this.acceptedPending=acceptedPending;this.pendingCompanion=pendingCompanion;
        }
    }
    interface Io extends KernelReadIo {
        boolean write(String path, long value) throws IOException;
        default void awaitReadback(long millis) throws IOException {
            try { Thread.sleep(millis); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted during effective limit verification",e);
            }
        }
    }
    private CpuLimitTransaction() {}

    static Result run(Io io, int policy, Limit limit, long expected, long requested, boolean dryRun) {
        return run(io,policy,limit,expected,requested,dryRun,false);
    }

    /** Automatic profiles authorize the target, not a stale discovery value.
     * Still validate the fresh live bounds and recheck both before writing. */
    static Result run(Io io, int policy, Limit limit, long expected, long requested, boolean dryRun, boolean automatic) {
        return run(io,policy,limit,expected,requested,dryRun,automatic,()->true);
    }
    static Result run(Io io, int policy, Limit limit, long expected, long requested, boolean dryRun, boolean automatic,
            java.util.function.BooleanSupplier stillCurrent) {
        if (policy < 0 || limit == null || expected <= 0 || requested <= 0)
            return result(Status.REJECTED, "Invalid request.", -1, requested, -1);
        String base = "/sys/devices/system/cpu/cpufreq/policy" + policy + "/";
        String target = base + limit.node;
        long original = -1;
        boolean attempted = false;
        try {
            String[] initial=io.readMany(base+"cpuinfo_min_freq",base+"cpuinfo_max_freq",
                    base+"scaling_available_frequencies",base+Limit.MIN.node,base+Limit.MAX.node);
            long hardwareMin=positive(initial[0]), hardwareMax=positive(initial[1]);
            Set<Long> steps=steps(initial[2]);
            long min=positive(initial[3]), max=positive(initial[4]);
            original = limit == Limit.MIN ? min : max;
            if (hardwareMin > hardwareMax || min > max ||
                    requested < hardwareMin || requested > hardwareMax ||
                    original < hardwareMin || original > hardwareMax ||
                    !steps.contains(requested) || !steps.contains(original) ||
                    (limit == Limit.MIN && requested > max) ||
                    (limit == Limit.MAX && requested < min))
                return result(Status.REJECTED, "Unsupported frequency step or invalid live bounds. Rescan.", original, requested, original);
            if (original != expected && !automatic)
                return stale("Snapshot value changed before write: expected="+expected+", live="+original+" kHz.",original,requested,original);
            if (original == requested)
                return result(Status.UNCHANGED, "Already at requested value.", original, requested, original);
            if (dryRun)
                return result(Status.READY, "Validated; no write performed.", original, requested, original);

            // Check both limits again immediately before attempting a write.
            String[] checked=io.readMany(base+Limit.MIN.node,base+Limit.MAX.node);
            long checkedMin=positive(checked[0]), checkedMax=positive(checked[1]);
            if (checkedMin != min || checkedMax != max)
                return stale("Limits changed during validation. Rescan. "
                        + "Initial min/max=" + min + "/" + max
                        + ", rechecked min/max=" + checkedMin + "/" + checkedMax + " kHz.",
                        original, requested, limit == Limit.MIN ? checkedMin : checkedMax);

            if(automatic && !stillCurrent.getAsBoolean())
                return stale("Foreground changed before write; obsolete target cancelled.",original,requested,original);
            attempted = true;
            boolean written = io.write(target, requested);
            String other = base + (limit == Limit.MIN ? Limit.MAX.node : Limit.MIN.node);
            long otherOriginal = limit == Limit.MIN ? max : min;
            String[] readback=io.readMany(target,other);
            long actual=positive(readback[0]), otherActual=positive(readback[1]);
            if (otherActual != otherOriginal)
                return result(Status.UNCERTAIN, "Other limit changed; no blind rollback. Rescan.", original, requested, actual);
            if (written && actual == requested)
                return result(Status.APPLIED, automatic && original!=expected?
                        "Write verified; live snapshot refreshed from "+expected+" to "+original+" kHz.":"Write verified.", original, requested, actual);
            // Manual writes used to stop at the first unchanged read-back.
            // Permit bounded, read-only verification of an accepted request.
            // Never rewrite, override an external constraint, or mark a mismatch
            // as successful. Automatic profiles retain their existing deferred path.
            if(written && actual==original && !automatic){
                for(long delay:new long[]{100,250,750}){
                    io.awaitReadback(delay);
                    String[] later=io.readMany(target,other);
                    actual=positive(later[0]);
                    otherActual=positive(later[1]);
                    if(otherActual!=otherOriginal)
                        return result(Status.UNCERTAIN,"Other limit changed during delayed verification; no blind rollback. Rescan.",original,requested,actual);
                    if(actual==requested)
                        return result(Status.APPLIED,"Write verified after delayed effective read-back.",original,requested,actual);
                    if(actual!=original)
                        return result(Status.UNCERTAIN,"Different effective limit during delayed verification; no blind rollback. Rescan.",original,requested,actual);
                }
                return new Result(Status.REJECTED,
                        "Kernel accepted the write, but the effective limit stayed unchanged after bounded verification. A device constraint or external writer may be active.",
                        original,requested,actual,false,true,false,-1);
            }
            if (actual == original)
                return new Result(Status.REJECTED, written
                        ? "Kernel accepted the write, but effective read-back stayed at the original value."
                        : "Shell rejected the write; original value still verified.", original, requested, actual,false,true,
                        automatic && written,automatic && written?otherOriginal:-1);

            // A rejected shell write followed by a different value may be an external
            // writer. We have no evidence that our command caused that change.
            if (!written)
                return result(Status.UNCERTAIN, "Shell rejected the write, but the value changed. No blind rollback.", original, requested, actual);

            // Restore only if both values still match our last observations.
            String[] rollbackCheck=io.readMany(target,other);
            if (positive(rollbackCheck[0]) != actual || positive(rollbackCheck[1]) != otherOriginal)
                return result(Status.UNCERTAIN, "Concurrent change detected. Rescan.", original, requested, actual);
            boolean restored = io.write(target, original);
            String[] restoredValues=io.readMany(target,other);
            long finalValue=positive(restoredValues[0]), finalOther=positive(restoredValues[1]);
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

    private static Result stale(String detail,long original,long requested,long observed) {
        return new Result(Status.REJECTED,detail,original,requested,observed,true,false,false,-1);
    }

    private static Result result(Status status, String detail, long original, long requested, long observed) {
        return new Result(status, detail, original, requested, observed);
    }
}
