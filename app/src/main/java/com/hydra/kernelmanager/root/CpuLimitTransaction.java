// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.io.IOException;
import com.hydra.kernelmanager.hardware.CpuBoost;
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
        public final boolean retryableBeforeWrite,knownUnchangedAfterWrite,acceptedPending,verifiedCompanionDrift;
        public final long pendingCompanion;
        Result(Status status, String detail, long original, long requested, long observed) {
            this(status,detail,original,requested,observed,false,false,false,-1,false);
        }
        Result withTrace(String trace) { return new Result(status,detail+trace,original,requested,observed,retryableBeforeWrite,knownUnchangedAfterWrite,acceptedPending,pendingCompanion,verifiedCompanionDrift); }
        private Result(Status status, String detail, long original, long requested, long observed, boolean retryableBeforeWrite,boolean knownUnchangedAfterWrite,boolean acceptedPending,long pendingCompanion,boolean verifiedCompanionDrift) {
            this.status = status; this.detail = detail; this.original = original;
            this.requested = requested; this.observed = observed;
            this.retryableBeforeWrite=retryableBeforeWrite;this.knownUnchangedAfterWrite=knownUnchangedAfterWrite;
            this.acceptedPending=acceptedPending;this.pendingCompanion=pendingCompanion;
            this.verifiedCompanionDrift=verifiedCompanionDrift;
        }
    }
    interface Io extends KernelReadIo {
        // Only explicit manual frequency edits opt in. Restore and dry runs remain strict.
        default boolean reviewDrift(String path,long hardwareMin,long hardwareMax) throws IOException {return false;}
        boolean write(String path, long value) throws IOException;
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
        if (policy < 0) return result(Status.REJECTED, "Invalid request.", -1, requested, -1);
        return runAt(io,"/sys/devices/system/cpu/cpufreq/policy"+policy,limit,expected,requested,dryRun,automatic,stillCurrent);
    }

    static Result legacy(Io io,String path,Limit limit,long expected,long requested) {
        if (!com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(path))
            return result(Status.REJECTED,"Invalid legacy CPUFreq path.",-1,requested,-1);
        return runAt(io,path,limit,expected,requested,false,false,()->true);
    }

    private static Result runAt(Io io,String path,Limit limit,long expected,long requested,boolean dryRun,
            boolean automatic,java.util.function.BooleanSupplier stillCurrent) {
        if (limit == null || expected <= 0 || requested <= 0)
            return result(Status.REJECTED, "Invalid request.", -1, requested, -1);
        String base = path + "/";
        String target = base + limit.node;
        long original = -1;
        boolean attempted = false;
        try {
            String[] initial=io.readCpuFrequencyPhase(path,base+"cpuinfo_min_freq",base+"cpuinfo_max_freq",
                    base+"scaling_available_frequencies",base+Limit.MIN.node,base+Limit.MAX.node);
            long hardwareMin=positive(initial[0]), hardwareMax=positive(initial[1]);
            Set<Long> steps=steps(CpuBoost.mergedPhase(initial,2,5,0,1));
            long min=positive(initial[3]), max=positive(initial[4]);
            original = limit == Limit.MIN ? min : max;
            // Modern policies can report an effective bound absent from the
            // selectable OPP table. Never authorize such a value as a target.
            boolean originalListed=steps.contains(original);
            if (hardwareMin > hardwareMax || min < hardwareMin || min > max || max > hardwareMax ||
                    requested < hardwareMin || requested > hardwareMax ||
                    !steps.contains(requested) || (!originalListed && !path.startsWith("/sys/devices/system/cpu/cpufreq/policy")))
                return result(Status.REJECTED, "Unsupported frequency step or invalid live bounds. Rescan.", original, requested, original);
            if ((limit == Limit.MIN && requested > max) || (limit == Limit.MAX && requested < min)) {
                // The target is supported, but the effective companion bound can
                // be temporarily overridden by a launch boost or kernel constraint.
                // No write has been attempted. Replan instead of violating min/max.
                if (automatic && !dryRun && min >= hardwareMin && max <= hardwareMax
                        && steps.contains(min) && steps.contains(max))
                    return stale("CPU target blocked by live opposite limit; fresh replan required. "
                            + "Live min/max=" + min + "/" + max + " kHz.",
                            original, requested, original);
                return result(Status.REJECTED, "Unsupported frequency step or invalid live bounds. Rescan.", original, requested, original);
            }
            boolean recovering=false;
            if (original != expected && !automatic) {
                if (dryRun || !io.reviewDrift(path,hardwareMin,hardwareMax))
                    return stale("Snapshot value changed before write: expected="+expected+", live="+original+" kHz.",original,requested,original);
                recovering=true;
            }
            if (original == requested && !recovering)
                return result(Status.UNCHANGED, "Already at requested value.", original, requested, original);
            if (dryRun)
                return result(Status.READY, "Validated; no write performed.", original, requested, original);

            // One revalidation before any write. Pin the new pair so a second
            // movement cannot chase a kernel or vendor service changing limits.
            while (true) {
                String[] checked=io.readCpuFrequencyPhase(path,base+Limit.MIN.node,base+Limit.MAX.node,
                        base+"scaling_available_frequencies",base+"cpuinfo_min_freq",base+"cpuinfo_max_freq");
                long checkedMin=positive(checked[0]), checkedMax=positive(checked[1]);
                boolean supported=positive(checked[3])==hardwareMin && positive(checked[4])==hardwareMax
                        && steps(CpuBoost.mergedPhase(checked,2,5,3,4)).contains(requested);
                if (supported && checkedMin==min && checkedMax==max) break;
                long observed=limit==Limit.MIN?checkedMin:checkedMax;
                if (!automatic && !recovering && supported && checkedMin>=hardwareMin && checkedMax<=hardwareMax
                        && checkedMin<=checkedMax && (limit==Limit.MIN?requested<=checkedMax:requested>=checkedMin)
                        && (steps.contains(observed) || path.startsWith("/sys/devices/system/cpu/cpufreq/policy"))
                        && io.reviewDrift(path,hardwareMin,hardwareMax)) {
                    recovering=true;
                    min=checkedMin;
                    max=checkedMax;
                    original=observed;
                    originalListed=steps.contains(original);
                    continue;
                }
                return stale("Limits or eligible frequency steps changed during validation. Rescan. "
                        + "Initial min/max=" + min + "/" + max
                        + ", rechecked min/max=" + checkedMin + "/" + checkedMax + " kHz.",
                        original, requested, observed);
            }
            if (original==requested)
                return result(Status.UNCHANGED,"Live limit rechecked. Already at requested value.",original,requested,original);

            if(automatic && !stillCurrent.getAsBoolean())
                return stale("Foreground changed before write; obsolete target cancelled.",original,requested,original);
            attempted = true;
            boolean written = io.write(target, requested);
            String other = base + (limit == Limit.MIN ? Limit.MAX.node : Limit.MIN.node);
            long otherOriginal = limit == Limit.MIN ? max : min;
            String[] readback=io.readMany(target,other);
            long actual=positive(readback[0]), otherActual=positive(readback[1]);
            if (otherActual != otherOriginal) {
                long actualMin=limit==Limit.MIN?actual:otherActual;
                long actualMax=limit==Limit.MAX?actual:otherActual;
                // Only an accepted write with exact target read-back and valid
                // paired bounds qualifies for an automatic, read-only replan.
                if(automatic && written && actual==requested &&
                        coherentBounds(hardwareMin,hardwareMax,steps,actualMin,actualMax))
                    return new Result(Status.REJECTED,
                            "CPU write verified but companion limit changed; fresh profile replan required.",
                            original,requested,actual,false,false,false,-1,true);
                return result(Status.UNCERTAIN, "Other limit changed; no blind rollback. Rescan.", original, requested, actual);
            }
            if (written && actual == requested)
                return result(Status.APPLIED, recovering?
                        "Write verified after one manual recheck. Reviewed="+expected+", live="+original+" kHz.":automatic && original!=expected?
                        "Write verified; live snapshot refreshed from "+expected+" to "+original+" kHz.":"Write verified.", original, requested, actual);
            if (actual == original)
                return new Result(Status.REJECTED, written
                        ? "Kernel accepted the write, but effective read-back stayed at the original value."
                        : "Shell rejected the write; original value still verified.", original, requested, actual,false,true,
                        automatic && written,written?otherOriginal:-1,false);

            // A rejected shell write followed by a different value may be an external
            // writer. We have no evidence that our command caused that change.
            if (!written)
                return result(Status.UNCERTAIN, "Shell rejected the write, but the value changed. No blind rollback.", original, requested, actual);

            // An observed vendor limit is not proof of a writable step.
            if(!originalListed)
                return result(Status.UNCERTAIN,"Original limit is not a listed step; no automatic rollback. Rescan.",original,requested,actual);
            // Restore only if both values still match and the original is still listed.
            String[] rollbackCheck=io.readCpuFrequencyPhase(path,target,other,base+"cpuinfo_min_freq",base+"cpuinfo_max_freq",base+"scaling_available_frequencies");
            if (positive(rollbackCheck[0]) != actual || positive(rollbackCheck[1]) != otherOriginal
                    || positive(rollbackCheck[2])!=hardwareMin || positive(rollbackCheck[3])!=hardwareMax
                    || !steps(CpuBoost.mergedPhase(rollbackCheck,4,5,2,3)).contains(original))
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

    private static boolean coherentBounds(long hardwareMin,long hardwareMax,Set<Long> steps,long min,long max){
        return hardwareMin<=min && min<=max && max<=hardwareMax && steps.contains(min) && steps.contains(max);
    }
    static boolean coherentBounds(String hardwareMin,String hardwareMax,String frequencies,String min,String max){
        try {
            return coherentBounds(positive(hardwareMin),positive(hardwareMax),steps(frequencies),positive(min),positive(max));
        } catch(IllegalArgumentException | NullPointerException e){return false;}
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
        return new Result(Status.REJECTED,detail,original,requested,observed,true,false,false,-1,false);
    }

    private static Result result(Status status, String detail, long original, long requested, long observed) {
        return new Result(status, detail, original, requested, observed);
    }
}
