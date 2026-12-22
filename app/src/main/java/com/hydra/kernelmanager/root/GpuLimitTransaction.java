// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** K3.1: only the known Qualcomm GPU core devfreq interface is eligible. */
public final class GpuLimitTransaction {
    public static final String PATH = "/sys/class/kgsl/kgsl-3d0/devfreq";
    static final String MAX_CLOCK = "/sys/class/kgsl/kgsl-3d0/max_gpuclk";
    public enum Limit {
        MIN("min_freq"), MAX("max_freq");
        final String node;
        Limit(String node) { this.node = node; }
    }
    public static final class Capabilities {
        public final long min, max;
        public final List<Long> steps;
        public final boolean minWritable, maxWritable;
        private Capabilities(long min, long max, List<Long> steps, boolean minWritable, boolean maxWritable) {
            this.min = min; this.max = max;
            this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
            this.minWritable = minWritable; this.maxWritable = maxWritable;
        }

        public boolean supported() {
            return min > 0 && max >= min && steps.contains(min) && steps.contains(max);
        }

        public List<Long> choices(Limit limit) {
            return choices(limit, null);
        }

        /** For a reviewed profile only: opposite limit after an earlier validated step. */
        public List<Long> choices(Limit limit, Long plannedOpposite) {
            if (!supported() || limit == null) return Collections.emptyList();
            long bound = plannedOpposite != null ? plannedOpposite : (limit == Limit.MIN ? max : min);
            if (plannedOpposite != null && !steps.contains(bound)) return Collections.emptyList();
            List<Long> result = new ArrayList<>();
            for (long step : steps) {
                if (limit == Limit.MIN ? step <= bound : step >= bound) result.add(step);
            }
            return Collections.unmodifiableList(result);
        }

        public boolean canEdit(Limit limit) {
            return canEdit(limit, null);
        }

        public boolean canEdit(Limit limit, Long plannedOpposite) {
            return supported() && limit != null && (limit == Limit.MIN ? minWritable : maxWritable)
                    && choices(limit, plannedOpposite).size() > 1;
        }
    }

    public static final class Result {
        public final CpuLimitTransaction.Status status;
        public final String detail;
        public final long original, requested, observed;
        Result(CpuLimitTransaction.Status status, String detail, long original, long requested, long observed) {
            this.status = status; this.detail = detail;
            this.original = original; this.requested = requested; this.observed = observed;
        }
    }

    interface Io extends KernelReadIo {
        boolean writable(String path) throws IOException;
        boolean write(String path, long value) throws IOException;
    }

    private GpuLimitTransaction() {}

    public static Capabilities inspect(HardwareSnapshot.Device device) {
        if (device == null || !PATH.equals(device.path))
            return capabilities("", "", "", false, false);
        return capabilities(device.value("min_freq"), device.value("max_freq"),
                device.value("available_frequencies"), "yes".equals(device.value("min_freq_writable")),
                "yes".equals(device.value("max_freq_writable")));
    }

    /** The vendor KGSL maximum can reflect a separate constraint or the user limit. */
    public static long reportedCeiling(HardwareSnapshot.Device kgsl, Capabilities caps) {
        if (kgsl == null || caps == null || !"/sys/class/kgsl/kgsl-3d0".equals(kgsl.path)
                || caps.steps.isEmpty()) return -1;
        long reported = number(kgsl.value("max_gpuclk"));
        return caps.steps.contains(reported) && reported < caps.steps.get(caps.steps.size() - 1)
                ? reported : -1;
    }

    /** A matching configured maximum is ambiguous, not an independent ceiling. */
    public static long warningCeiling(Capabilities caps,long reported){
        return caps!=null && caps.supported() && reported>0 && reported!=caps.max?reported:-1;
    }

    /** A mirrored maximum alone does not establish that a higher table step works.
     * Keep the verified pre-edit range available while we own the lower cap. */
    public static long pickerCeiling(Capabilities caps, long reported, CpuRestoreHistory.Entry previous) {
        if (reported <= 0 || reported != caps.max || previous == null
                || !previous.canRestore(Long.toString(caps.max))) return reported;
        long original = number(previous.original);
        return caps.steps.contains(original) ? Math.max(reported, original) : reported;
    }

    private static Capabilities capabilities(String min, String max, String table, boolean minWritable, boolean maxWritable) {
        TreeSet<Long> steps = new TreeSet<>();
        for (String token : table.trim().split("\\s+")) {
            long value = number(token);
            if (value > 0) steps.add(value);
        }
        return new Capabilities(number(min), number(max), new ArrayList<>(steps), minWritable, maxWritable);
    }

    static Result run(Io io, Limit limit, long expected, long requested, boolean dryRun) {
        if (limit == null || expected <= 0 || requested <= 0)
            return result(CpuLimitTransaction.Status.REJECTED, "Invalid GPU frequency request.", -1, requested, -1);
        String target = PATH + "/" + limit.node;
        String other = PATH + "/" + (limit == Limit.MIN ? Limit.MAX.node : Limit.MIN.node);
        long original = -1;
        boolean attempted = false;
        try {
            String[] initial=io.readMany(PATH+"/min_freq",PATH+"/max_freq",PATH+"/available_frequencies");
            Capabilities live=capabilities(initial[0],initial[1],initial[2],false,false);
            original = limit == Limit.MIN ? live.min : live.max;
            long opposite = limit == Limit.MIN ? live.max : live.min;
            if (!live.supported() || original != expected || !live.choices(limit).contains(requested))
                return result(CpuLimitTransaction.Status.REJECTED,
                        "Stale value, unavailable frequency table or invalid bounds. Rescan.", original, requested, original);
            if (original == requested)
                return result(CpuLimitTransaction.Status.UNCHANGED, "Already selected.", original, requested, original);
            if (!io.writable(target))
                return result(CpuLimitTransaction.Status.REJECTED, "GPU limit node is not writable.", original, requested, original);
            String[] checked=io.readMany(PATH+"/min_freq",PATH+"/max_freq",PATH+"/available_frequencies");
            Capabilities fresh=capabilities(checked[0],checked[1],checked[2],false,false);
            long freshTarget = limit == Limit.MIN ? fresh.min : fresh.max;
            long freshOther = limit == Limit.MIN ? fresh.max : fresh.min;
            if (!fresh.supported() || freshTarget != original || freshOther != opposite
                    || !fresh.choices(limit).contains(requested))
                return result(CpuLimitTransaction.Status.REJECTED,
                        "GPU limits or frequency table changed during validation. Rescan.",
                        original, requested, freshTarget);
            long reported = number(io.read(MAX_CLOCK));
            if (fresh.steps.contains(reported) && warningCeiling(fresh, reported) > 0 && requested > reported)
                return result(CpuLimitTransaction.Status.REJECTED,
                        "Frequency exceeds the KGSL maximum. No change made.", original, requested, original);
            if (dryRun)
                return result(CpuLimitTransaction.Status.READY, "Validated; no write performed.", original, requested, original);
            attempted = true;
            boolean written = io.write(target, requested);
            String[] readback=io.readMany(target,other);
            long actual=number(readback[0]),otherActual=number(readback[1]);
            if (actual <= 0 || otherActual != opposite)
                return result(CpuLimitTransaction.Status.UNCERTAIN,
                        "GPU limit read-back incomplete or opposite limit changed. Rescan.", original, requested, actual);
            if (written && actual == requested)
                return result(CpuLimitTransaction.Status.APPLIED, "GPU frequency write verified.", original, requested, actual);
            if (actual == original)
                return result(written ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED, written ?
                        "Shell accepted the request, but the effective limit is unchanged. A kernel/vendor constraint may be active; a stored request could take effect later." : "Shell rejected GPU frequency write.",
                        original, requested, actual);
            // GPU thermal/QoS constraints or external services can affect read-back.
            // Do not guess ownership of an unexpected value or automatically overwrite it.
            return result(CpuLimitTransaction.Status.UNCERTAIN,
                    "Unexpected GPU frequency after write. No automatic rollback; rescan.", original, requested, actual);
        } catch (IOException | RuntimeException e) {
            return result(attempted ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED,
                    attempted ? "GPU write outcome unknown; rescan." : "Unable to validate GPU limits.",
                    original, requested, -1);
        }
    }

    private static long number(String raw) {
        try { return Long.parseLong(raw.trim()); }
        catch (NumberFormatException | NullPointerException e) { return -1; }
    }

    private static Result result(CpuLimitTransaction.Status status, String detail, long original, long requested, long observed) {
        return new Result(status, detail, original, requested, observed);
    }
}
