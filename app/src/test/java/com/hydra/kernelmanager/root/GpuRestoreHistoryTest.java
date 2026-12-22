// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.CpuRestoreHistory.Field.*;

public class GpuRestoreHistoryTest {
    private static final String PATH = GpuLimitTransaction.PATH;
    private static GpuLimitTransaction.Result applied(long from, long to) {
        return new GpuLimitTransaction.Result(APPLIED, "", from, to, to);
    }
    private HardwareSnapshot snapshot(String path, long min, long max, String governor) {
        return HardwareSnapshot.parse(
                "GPU\t" + path + "\tmin_freq\t" + min + "\n" +
                "GPU\t" + path + "\tmax_freq\t" + max + "\n" +
                "GPU\t" + path + "\tavailable_frequencies\t264000000 362000000 510000000 644000000 873000000\n" +
                "GPU\t" + path + "\tmin_freq_writable\tyes\n" +
                "GPU\t" + path + "\tmax_freq_writable\tyes\n" +
                "GPU\t" + path + "\tgovernor\t" + governor + "\n" +
                "GPU\t" + path + "\tavailable_governors\tmsm-adreno-tz performance\n" +
                "GPU\t" + path + "\tgovernor_writable\tyes\n");
    }

    @Test public void pickerOnlyRestoresProvenRangeWhenKgslMirrorsOurCap() {
        GpuLimitTransaction.Capabilities caps = GpuLimitTransaction.inspect(
                snapshot(PATH, 264000000, 510000000, "performance").gpu.get(0));
        GpuRestoreHistory history = new GpuRestoreHistory();
        assertEquals(510000000L, GpuLimitTransaction.pickerCeiling(caps, caps.max, null));
        history.record(GpuLimitTransaction.Limit.MAX, applied(644000000, 510000000));
        assertEquals(644000000L, GpuLimitTransaction.pickerCeiling(caps, caps.max, history.get(MAX)));
        assertEquals(362000000L, GpuLimitTransaction.pickerCeiling(caps, 362000000, history.get(MAX)));
        history.invalidate(MAX);
        assertEquals(510000000L, GpuLimitTransaction.pickerCeiling(caps, caps.max, history.get(MAX)));
    }

    @Test public void firstOriginalPersistsAndVerifiedRestoreClearsEntry() {
        GpuRestoreHistory h = new GpuRestoreHistory();
        h.record(GpuLimitTransaction.Limit.MAX, applied(873000000, 644000000));
        h.record(GpuLimitTransaction.Limit.MAX, applied(644000000, 510000000));
        assertEquals("873000000", h.get(MAX).original);
        assertTrue(GpuRestoreHistory.eligible(snapshot(PATH,264000000,510000000,"msm-adreno-tz").gpu.get(0), MAX, h.get(MAX)));
        h.record(GpuLimitTransaction.Limit.MAX, applied(510000000,873000000));
        assertNull(h.get(MAX));
    }
    @Test public void fieldsAndCpuHistoryAreIndependent() {
        GpuRestoreHistory h = new GpuRestoreHistory();
        CpuRestoreHistory cpu = new CpuRestoreHistory();
        cpu.record(0, MAX, APPLIED,"100","200","200");
        h.record(GpuLimitTransaction.Limit.MIN, applied(264000000,362000000));
        h.record(GpuLimitTransaction.Limit.MAX, applied(873000000,644000000));
        h.recordGovernor(new CpuGovernorTransaction.Result(APPLIED,"","msm-adreno-tz","performance","performance"));
        assertEquals("264000000",h.get(MIN).original);
        assertEquals("873000000",h.get(MAX).original);
        assertEquals("msm-adreno-tz",h.get(GOVERNOR).original);
        assertEquals("100",cpu.get(0,MAX).original);
        assertTrue(GpuRestoreHistory.eligible(snapshot(PATH,362000000,644000000,"performance").gpu.get(0),GOVERNOR,h.get(GOVERNOR)));
        h.recordGovernor(new CpuGovernorTransaction.Result(APPLIED,"","performance","msm-adreno-tz","msm-adreno-tz"));
        assertNull(h.get(GOVERNOR));
    }
    @Test public void failedWritesDoNotCreateHistoryAndUncertainWritesBlockExistingEntry() {
        GpuRestoreHistory h = new GpuRestoreHistory();
        h.record(GpuLimitTransaction.Limit.MAX,new GpuLimitTransaction.Result(REJECTED,"",873000000,644000000,873000000));
        assertNull(h.get(MAX));
        h.record(GpuLimitTransaction.Limit.MAX,applied(873000000,644000000));
        h.record(GpuLimitTransaction.Limit.MAX,new GpuLimitTransaction.Result(UNCERTAIN,"",644000000,873000000,644000000));
        assertTrue(h.get(MAX).uncertain);
        assertFalse(h.get(MAX).canRestore("644000000"));
    }
    @Test public void observedDriftAndMissingCoreInvalidateHistory() {
        GpuRestoreHistory h = new GpuRestoreHistory();
        h.record(GpuLimitTransaction.Limit.MAX,applied(873000000,644000000));
        h.observe(snapshot(PATH,264000000,510000000,"msm-adreno-tz"));
        h.observe(snapshot(PATH,264000000,644000000,"msm-adreno-tz"));
        assertFalse(h.get(MAX).canRestore("644000000"));
        h.record(GpuLimitTransaction.Limit.MAX,applied(644000000,510000000));
        h.observe(snapshot("/sys/class/devfreq/kgsl-busmon",264000000,510000000,"msm-adreno-tz"));
        assertTrue(h.get(MAX).uncertain);
    }
    @Test public void missingFieldDoesNotReenableHistoryAfterReappearance() {
        GpuRestoreHistory h = new GpuRestoreHistory();
        h.record(GpuLimitTransaction.Limit.MAX, applied(873000000,644000000));
        h.record(GpuLimitTransaction.Limit.MIN, applied(264000000,362000000));
        h.observe(HardwareSnapshot.parse("GPU\t" + PATH + "\tmin_freq\t362000000\n"));
        h.observe(snapshot(PATH,362000000,644000000,"msm-adreno-tz"));
        assertTrue(h.get(MAX).uncertain);
        assertFalse(h.get(MIN).uncertain);
    }

    @Test public void driftSeenDuringRejectedTransactionRemainsInvalidated() {
        GpuRestoreHistory h = new GpuRestoreHistory();
        h.record(GpuLimitTransaction.Limit.MAX, applied(873000000,644000000));
        h.record(GpuLimitTransaction.Limit.MAX,
                new GpuLimitTransaction.Result(REJECTED,"",644000000,510000000,763000000));
        h.observe(snapshot(PATH,264000000,644000000,"msm-adreno-tz"));
        assertTrue(h.get(MAX).uncertain);
        h.recordGovernor(new CpuGovernorTransaction.Result(APPLIED,"","msm-adreno-tz","performance","performance"));
        h.recordGovernor(new CpuGovernorTransaction.Result(REJECTED,"","performance","msm-adreno-tz","powersave"));
        h.observe(snapshot(PATH,264000000,644000000,"performance"));
        assertTrue(h.get(GOVERNOR).uncertain);
    }

    @Test public void crossedLimitsAndAuxiliaryDevicesAreNotEligible() {
        GpuRestoreHistory h = new GpuRestoreHistory();
        h.record(GpuLimitTransaction.Limit.MAX,applied(510000000,873000000));
        assertFalse(GpuRestoreHistory.eligible(snapshot(PATH,644000000,873000000,"msm-adreno-tz").gpu.get(0), MAX,h.get(MAX)));
        assertFalse(GpuRestoreHistory.eligible(snapshot("/sys/class/devfreq/kgsl-busmon",264000000,873000000,"msm-adreno-tz").gpu.get(0),MAX,h.get(MAX)));
        assertTrue(GpuRestoreHistory.eligible(snapshot(PATH,264000000,873000000,"msm-adreno-tz").gpu.get(0),MAX,h.get(MAX)));
    }

    @Test public void plannedOppositeAllowsDisjointRestoreButDoesNotAuthorizeStandaloneWrite(){
        GpuRestoreHistory h=new GpuRestoreHistory();
        h.record(GpuLimitTransaction.Limit.MIN,applied(510000000,264000000));
        HardwareSnapshot.Device d=snapshot(PATH,264000000,362000000,"msm-adreno-tz").gpu.get(0);
        assertFalse(GpuRestoreHistory.eligible(d,MIN,h.get(MIN)));
        assertTrue(GpuRestoreHistory.eligible(d,MIN,h.get(MIN),644000000L));
        assertFalse(GpuRestoreHistory.eligible(d,MIN,h.get(MIN),600000000L));
        assertFalse(GpuRestoreHistory.eligible(d,MIN,new CpuRestoreHistory.Entry("510000000","264000000",true),644000000L));
    }
}
