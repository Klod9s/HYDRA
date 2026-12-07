// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;

public class GpuGovernorTransactionTest {
    private static class Fake implements GpuGovernorTransaction.Io {
        String current = "msm-adreno-tz", available = "msm-adreno-tz performance powersave";
        int writes, reads;
        boolean denied, rejected, unchanged, lost, drift, changedBefore;
        @Override public String read(String path) throws IOException {
            if (GpuGovernorTransaction.AVAILABLE.equals(path)) return available;
            if (GpuGovernorTransaction.TARGET.equals(path)) {
                if (changedBefore && ++reads == 2) current = "powersave";
                return current;
            }
            throw new IOException("Unexpected node");
        }
        @Override public boolean writable(String path) { return !denied; }
        @Override public boolean write(String path, String value) throws IOException {
            if (!GpuGovernorTransaction.TARGET.equals(path)) throw new IOException("Unexpected target");
            writes++;
            if (rejected) return false;
            if (!unchanged) current = drift ? "powersave" : value;
            if (lost) throw new IOException("Lost reply");
            return true;
        }
        CpuGovernorTransaction.Result apply(String expected, String requested) {
            return GpuGovernorTransaction.run(this, expected, requested);
        }
    }
    @Test public void changesAndRestoresSupportedGovernor() {
        Fake io = new Fake();
        assertEquals(APPLIED, io.apply("msm-adreno-tz", "performance").status);
        assertEquals("performance", io.current);
        assertEquals(APPLIED, io.apply("performance", "msm-adreno-tz").status);
        assertEquals("msm-adreno-tz", io.current);
        assertEquals(2, io.writes);
    }
    @Test public void singleGovernorAndInvalidRequestsNeverWrite() {
        Fake io = new Fake();
        io.available = "msm-adreno-tz";
        assertEquals(REJECTED, io.apply("msm-adreno-tz", "performance").status);
        assertEquals(UNCHANGED, io.apply("msm-adreno-tz", "msm-adreno-tz").status);
        assertEquals(REJECTED, io.apply("performance", "msm-adreno-tz").status);
        assertEquals(REJECTED, io.apply("msm-adreno-tz", "bad';id").status);
        assertEquals(0, io.writes);
    }
    @Test public void permissionAndConcurrentChangePreventWrite() {
        Fake io = new Fake(); io.denied = true;
        assertEquals(REJECTED, io.apply("msm-adreno-tz", "performance").status);
        assertEquals(0, io.writes);
        Fake changed = new Fake(); changed.changedBefore = true;
        assertEquals(REJECTED, changed.apply("msm-adreno-tz", "performance").status);
        assertEquals(0, changed.writes);
    }
    @Test public void distinguishesRejectedAndAcceptedButUnchangedWrites() {
        Fake io = new Fake(); io.rejected = true;
        assertEquals(REJECTED, io.apply("msm-adreno-tz", "performance").status);
        Fake unchanged = new Fake(); unchanged.unchanged = true;
        assertEquals(UNCERTAIN, unchanged.apply("msm-adreno-tz", "performance").status);
        assertEquals(1, unchanged.writes);
    }
    @Test public void uncertainWritesNeverRetryOrRollback() {
        Fake io = new Fake(); io.drift = true;
        assertEquals(UNCERTAIN, io.apply("msm-adreno-tz", "performance").status);
        assertEquals("powersave", io.current);
        assertEquals(1, io.writes);
        Fake lost = new Fake(); lost.lost = true;
        assertEquals(UNCERTAIN, lost.apply("msm-adreno-tz", "performance").status);
        assertEquals(1, lost.writes);
    }
    private HardwareSnapshot.Device device(String path, String list, String writable) {
        return HardwareSnapshot.parse("GPU\t" + path + "\tgovernor\tmsm-adreno-tz\n"
                + "GPU\t" + path + "\tavailable_governors\t" + list + "\n"
                + "GPU\t" + path + "\tgovernor_writable\t" + writable + "\n").gpu.get(0);
    }
    @Test public void onlyWritableCoreInterfaceWithAlternativesIsEditable() {
        String core = GpuLimitTransaction.PATH;
        assertFalse(GpuGovernorTransaction.canEdit(device(core, "msm-adreno-tz", "yes")));
        assertFalse(GpuGovernorTransaction.canEdit(device(core, "msm-adreno-tz performance", "no")));
        assertFalse(GpuGovernorTransaction.canEdit(device(core, "performance powersave", "yes")));
        assertFalse(GpuGovernorTransaction.canEdit(device("/sys/class/devfreq/kgsl-busmon",
                "msm-adreno-tz performance", "yes")));
        assertTrue(GpuGovernorTransaction.canEdit(device(core, "msm-adreno-tz performance", "yes")));
    }
}
