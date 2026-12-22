// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.GpuLimitTransaction.Limit.*;

public class GpuLimitTransactionTest {
    private static final String PATH = GpuLimitTransaction.PATH;
    private static class Fake implements GpuLimitTransaction.Io {
        long min = 264000000, max = 644000000;
        String table = "1150000000 644000000 510000000 362000000 264000000";
        int writes, tableReads;
        String ceiling = "";
        boolean denied, rejected, lost, clamp, otherChanged, ineffective, tableChanged;
        @Override public String read(String path) throws IOException {
            if (path.equals("/sys/class/kgsl/kgsl-3d0/max_gpuclk")) return ceiling;
            if (path.equals(PATH + "/min_freq")) return Long.toString(min);
            if (path.equals(PATH + "/max_freq")) return Long.toString(max);
            if (path.equals(PATH + "/available_frequencies")) {
                if (tableChanged && ++tableReads == 2) return "264000000 362000000 644000000";
                return table;
            }
            throw new IOException("Unexpected node");
        }
        @Override public boolean writable(String path) { return !denied; }
        @Override public boolean write(String path, long value) throws IOException {
            writes++;
            if (rejected) return false;
            if (ineffective) return true;
            if (path.equals(PATH + "/max_freq")) max = clamp ? 362000000 : value;
            else if (path.equals(PATH + "/min_freq")) min = value;
            else throw new IOException("Unexpected write");
            if (otherChanged) min = 362000000;
            if (lost) throw new IOException("lost");
            return true;
        }
        HardwareSnapshot refresh() {
            return HardwareSnapshot.parse("GPU\t"+PATH+"\tmin_freq\t"+min+"\n"+
                    "GPU\t"+PATH+"\tmax_freq\t"+max+"\n"+
                    "GPU\t"+PATH+"\tavailable_frequencies\t"+table+"\n");
        }
        GpuLimitTransaction.Result max(long expected, long value, boolean dry) {
            return GpuLimitTransaction.run(this, MAX, expected, value, dry);
        }
    }

    @Test public void mirroredCapAllowsReturningToHighestStep() {
        Fake io = new Fake();
        io.max = 1150000000;
        io.ceiling = Long.toString(io.max);
        assertEquals(APPLIED, io.max(io.max, 510000000, false).status);
        io.ceiling = Long.toString(io.max);
        assertEquals(APPLIED, io.max(io.max, 1150000000, false).status);
        assertEquals(1150000000L, io.max);
    }

    @Test public void independentCeilingBlocksBothBoundsBeforeWriting() {
        Fake io = new Fake();
        io.ceiling = "510000000";
        assertEquals(REJECTED, io.max(io.max, 1150000000, false).status);
        assertEquals(REJECTED, GpuLimitTransaction.run(io, MIN, io.min, 644000000, false).status);
        assertEquals(0, io.writes);
        assertEquals(APPLIED, io.max(io.max, 510000000, false).status);
        assertEquals(APPLIED, io.max(io.max, 644000000, false).status);
    }

    @Test public void supportedLimitsAndDryRun() {
        Fake io = new Fake();
        assertEquals(READY, io.max(644000000, 510000000, true).status);
        assertEquals(0, io.writes);
        assertEquals(APPLIED, io.max(644000000, 510000000, false).status);
        assertEquals(510000000L, io.max);
        assertEquals(APPLIED, GpuLimitTransaction.run(io, MIN, 264000000, 362000000, false).status);
        assertEquals(362000000L, io.min);
    }

    @Test public void staleInvalidAndCrossedLimitsAreRejected() {
        Fake io = new Fake();
        assertEquals(REJECTED, io.max(510000000, 362000000, false).status);
        assertEquals(REJECTED, io.max(644000000, 600000000, false).status);
        assertEquals(REJECTED, GpuLimitTransaction.run(io, MIN, 264000000, 1150000000, false).status);
        assertEquals(UNCHANGED, io.max(644000000, 644000000, false).status);
        assertEquals(0, io.writes);
    }

    @Test public void missingTableOrZeroDefaultIsReadOnly() {
        Fake io = new Fake(); io.table = "";
        assertEquals(REJECTED, io.max(644000000, 510000000, false).status);
        io.table = "264000000 510000000 644000000";
        io.min = 0;
        assertEquals(REJECTED, io.max(644000000, 510000000, false).status);
        assertEquals(0, io.writes);
    }

    @Test public void deniedAndRejectedWrites() {
        Fake io = new Fake(); io.denied = true;
        assertEquals(REJECTED, io.max(644000000, 510000000, false).status);
        assertEquals(0, io.writes);
        io.denied = false; io.rejected = true;
        assertEquals(REJECTED, io.max(644000000, 510000000, false).status);
        assertEquals(1, io.writes);
    }

    @Test public void changedFrequencyTablePreventsWrite() {
        Fake io = new Fake(); io.tableChanged = true;
        assertEquals(REJECTED, io.max(644000000, 510000000, false).status);
        assertEquals(0, io.writes);
        assertEquals(644000000L, io.max);
    }

    @Test public void manualConstraintKeepsConfirmedReadbackWithoutClaimingSuccess() {
        Fake io = new Fake();
        io.ineffective = true;
        GpuLimitTransaction.Result result = io.max(io.max, 1150000000, false).withTrace("test");
        assertEquals(UNCERTAIN, result.status);
        assertTrue(RootController.confirmedGpuConstraint(result,io.refresh(),true,false));
        assertFalse(RootController.confirmedGpuConstraint(result,io.refresh(),true,true));
        assertFalse(RootController.confirmedGpuConstraint(result,io.refresh(),false,false));
        assertFalse(RootController.confirmedGpuConstraint(result,null,true,false));
        io.max = 510000000;
        assertFalse(RootController.confirmedGpuConstraint(result,io.refresh(),true,false));
        assertEquals(1, io.writes);
    }

    @Test public void clampMustBeStableAndWithinUnchangedBoundsAndTable() {
        Fake io = new Fake();
        io.clamp = true;
        GpuLimitTransaction.Result result = io.max(io.max, 510000000, false);
        assertTrue(RootController.confirmedGpuConstraint(result,io.refresh(),true,false));
        io.min = 362000000;
        assertFalse(RootController.confirmedGpuConstraint(result,io.refresh(),true,false));
        io.min = 264000000;
        io.table = "264000000 362000000 510000000";
        assertFalse(RootController.confirmedGpuConstraint(result,io.refresh(),true,false));
        assertEquals(1, io.writes);
    }

    @Test public void rejectedMinimumCanBeDisplayedButLostWritesAndCompanionDriftCannot() {
        Fake io = new Fake();
        io.rejected = true;
        GpuLimitTransaction.Result rejected = GpuLimitTransaction.run(io, MIN, io.min, 362000000, false);
        assertEquals(REJECTED, rejected.status);
        assertTrue(RootController.confirmedGpuConstraint(rejected,io.refresh(),true,false));
        Fake lost = new Fake();
        lost.lost = true;
        GpuLimitTransaction.Result unknown = lost.max(lost.max, 510000000, false);
        assertFalse(RootController.confirmedGpuConstraint(unknown,lost.refresh(),true,false));
        Fake drift = new Fake();
        drift.otherChanged = drift.clamp = true;
        GpuLimitTransaction.Result changed = drift.max(drift.max, 510000000, false);
        assertFalse(RootController.confirmedGpuConstraint(changed,drift.refresh(),true,false));
    }

    @Test public void acceptedButIneffectiveWriteIsUncertain() {
        Fake io = new Fake(); io.ineffective = true;
        assertEquals(UNCERTAIN, io.max(644000000, 1150000000, false).status);
        assertEquals(644000000L, io.max);
        assertEquals(1, io.writes);
    }

    @Test public void unexpectedReadbackNeverBlindlyRollsBack() {
        Fake io = new Fake(); io.clamp = true;
        assertEquals(UNCERTAIN, io.max(644000000, 510000000, false).status);
        assertEquals(1, io.writes);
        Fake lost = new Fake(); lost.lost = true;
        assertEquals(UNCERTAIN, lost.max(644000000, 510000000, false).status);
        assertEquals(1, lost.writes);
        Fake other = new Fake(); other.otherChanged = true;
        assertEquals(UNCERTAIN, other.max(644000000, 510000000, false).status);
        assertEquals(1, other.writes);
    }

    @Test public void kgslTableRetainsRawStepsForValidation() {
        String base = "/sys/class/kgsl/kgsl-3d0";
        HardwareSnapshot snapshot = HardwareSnapshot.parse(
                "GPU\t" + base + "\tmax_gpuclk\t873000000\n" +
                "GPU\t" + PATH + "\tmin_freq\t264000000\n" +
                "GPU\t" + PATH + "\tmax_freq\t644000000\n" +
                "GPU\t" + PATH + "\tavailable_frequencies\t264000000 644000000 873000000 1150000000\n" +
                "GPU\t" + PATH + "\tmax_freq_writable\tyes\n");
        GpuLimitTransaction.Capabilities caps = GpuLimitTransaction.inspect(snapshot.gpu.get(1));
        assertEquals(873000000L, GpuLimitTransaction.reportedCeiling(snapshot.gpu.get(0), caps));
        assertTrue(caps.choices(MAX).contains(873000000L));
        assertTrue(caps.choices(MAX).contains(1150000000L));
        assertEquals(-1L, GpuLimitTransaction.reportedCeiling(snapshot.gpu.get(1), caps));
        assertEquals(-1L, GpuLimitTransaction.reportedCeiling(null, caps));
    }

    @Test public void onlyExactKgslPathIsSupported() {
        HardwareSnapshot s = HardwareSnapshot.parse(
                "GPU\t" + PATH + "\tmin_freq\t264000000\n" +
                "GPU\t" + PATH + "\tmax_freq\t644000000\n" +
                "GPU\t" + PATH + "\tavailable_frequencies\t644000000 264000000 362000000 1150000000\n" +
                "GPU\t" + PATH + "\tmin_freq_writable\tyes\n" +
                "GPU\t" + PATH + "\tmax_freq_writable\tno\n" +
                "GPU\t/sys/class/devfreq/kgsl-busmon\tmin_freq\t264000000\n" +
                "GPU\t/sys/class/devfreq/kgsl-busmon\tmax_freq\t644000000\n" +
                "GPU\t/sys/class/devfreq/kgsl-busmon\tavailable_frequencies\t264000000 644000000\n");
        GpuLimitTransaction.Capabilities c = GpuLimitTransaction.inspect(s.gpu.get(0));
        assertTrue(c.supported());
        assertTrue(c.canEdit(MIN));
        assertFalse(c.canEdit(MAX));
        assertEquals(Arrays.asList(264000000L, 362000000L, 644000000L), c.choices(MIN));
        assertFalse(GpuLimitTransaction.inspect(s.gpu.get(1)).supported());
    }
}
