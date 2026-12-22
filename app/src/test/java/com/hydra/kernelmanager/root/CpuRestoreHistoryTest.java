// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuRestoreHistory.Field.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;

public class CpuRestoreHistoryTest {
    @Test public void keepsFirstOriginalAcrossSuccessiveVerifiedWrites() {
        CpuRestoreHistory h = new CpuRestoreHistory();
        h.record(0, MAX, APPLIED, "1516800", "1401600", "1401600");
        h.record(0, MAX, APPLIED, "1401600", "1286400", "1286400");
        assertEquals("1516800", h.get(0, MAX).original);
        assertEquals("1286400", h.get(0, MAX).lastApplied);
        assertTrue(h.get(0, MAX).canRestore("1286400"));
        h.record(0, MAX, APPLIED, "1286400", "1516800", "1516800");
        assertNull(h.get(0, MAX));
    }

    @Test public void policiesAndFieldsAreIndependent() {
        CpuRestoreHistory h = new CpuRestoreHistory();
        h.record(0, MAX, APPLIED, "1516800", "1401600", "1401600");
        h.record(0, MIN, APPLIED, "441600", "614400", "614400");
        h.record(2, MAX, APPLIED, "1824000", "1728000", "1728000");
        h.record(0, GOVERNOR, APPLIED, "walt", "schedutil", "schedutil");
        assertEquals("1516800", h.get(0, MAX).original);
        assertEquals("441600", h.get(0, MIN).original);
        assertEquals("1824000", h.get(2, MAX).original);
        assertEquals("walt", h.get(0, GOVERNOR).original);
        assertNull(h.get(7, MAX));
    }

    @Test public void failedAndUnverifiedWritesDoNotCreateHistory() {
        CpuRestoreHistory h = new CpuRestoreHistory();
        h.record(0, MAX, REJECTED, "100", "200", "100");
        h.record(0, MAX, ROLLED_BACK, "100", "200", "100");
        h.record(0, MAX, UNCERTAIN, "100", "200", null);
        h.record(0, MAX, APPLIED, "100", "200", "150");
        h.record(0, MAX, UNCHANGED, "100", "100", "100");
        assertNull(h.get(0, MAX));
    }

    @Test public void externalChangeBlocksRestoreAndExplicitEditRebases() {
        CpuRestoreHistory h = new CpuRestoreHistory();
        h.record(0, MAX, APPLIED, "100", "200", "200");
        assertFalse(h.get(0, MAX).canRestore("150"));
        assertFalse(h.get(0, MAX).canRestore("100"));
        h.record(0, MAX, APPLIED, "150", "300", "300");
        assertEquals("150", h.get(0, MAX).original);
        assertTrue(h.get(0, MAX).canRestore("300"));
    }

    @Test public void observedDriftCannotReenableRestoreByCoincidentalMatch() {
        CpuRestoreHistory h = new CpuRestoreHistory();
        h.record(0, MAX, APPLIED, "100", "200", "200");
        h.observe(0, MAX, "Unavailable");
        assertTrue(h.get(0, MAX).canRestore("200"));
        h.observe(0, MAX, "150");
        h.observe(0, MAX, "200");
        assertFalse(h.get(0, MAX).canRestore("200"));
        h.record(0, MAX, APPLIED, "200", "300", "300");
        assertEquals("200", h.get(0, MAX).original);
        assertTrue(h.get(0, MAX).canRestore("300"));
    }

    @Test public void uncertainWriteBlocksExistingHistoryUntilNewVerifiedEdit() {
        CpuRestoreHistory h = new CpuRestoreHistory();
        h.record(0, GOVERNOR, APPLIED, "walt", "schedutil", "schedutil");
        h.record(0, GOVERNOR, UNCERTAIN, "schedutil", "performance", null);
        assertTrue(h.get(0, GOVERNOR).uncertain);
        assertFalse(h.get(0, GOVERNOR).canRestore("schedutil"));
        h.record(0, GOVERNOR, APPLIED, "schedutil", "powersave", "powersave");
        assertEquals("schedutil", h.get(0, GOVERNOR).original);
        assertTrue(h.get(0, GOVERNOR).canRestore("powersave"));
        h.invalidate(0, GOVERNOR);
        assertFalse(h.get(0, GOVERNOR).canRestore("powersave"));
    }

    private static com.hydra.kernelmanager.hardware.HardwareSnapshot snapshot(String max){
        return com.hydra.kernelmanager.hardware.HardwareSnapshot.parse("CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_max_freq\t"+max+"\n");
    }
    @Test public void verificationDistinguishesDriftFromMissingAndUncertain(){
        CpuRestoreHistory h=new CpuRestoreHistory();
        assertFalse(h.hasTrackedSettings());
        assertTrue(h.verificationReport(snapshot("100")).contains("no tracked settings"));
        h.record(0,MAX,APPLIED,"100","200","200");
        assertTrue(h.hasTrackedSettings());
        assertTrue(h.verificationReport(snapshot("200")).contains("1 matched, 0 changed, 0 unavailable"));
        assertTrue(h.verificationReport(snapshot("150")).contains("0 matched, 1 changed, 0 unavailable"));
        h.observe(0,MAX,"150");
        assertTrue(h.verificationReport(snapshot("200")).contains("Changed earlier; now matches"));
        assertFalse(h.get(0,MAX).canRestore("200"));
        assertTrue(h.verificationReport(snapshot("Unavailable")).contains("0 matched, 0 changed, 1 unavailable"));
        h.record(0,MAX,APPLIED,"200","300","300");
        h.invalidateTopology();
        assertTrue(h.verificationReport(snapshot("250")).contains("Uncertain ownership"));
    }

    @Test public void driftLoggedOnceAndDoesNotResurrectRestoration(){
        CpuRestoreHistory history=new CpuRestoreHistory();
        history.record(7,MAX,APPLIED,"3206400","2284800","2284800");
        assertNull(history.observe(7,MAX,"2284800"));
        assertNull(history.observe(7,MAX,"Unavailable"));
        String event=history.observe(7,MAX,"1920000");
        assertNotNull(event);assertTrue(event.contains("policy7 MAX"));
        assertTrue(event.contains("expected 2284800, observed 1920000"));
        assertNull(history.observe(7,MAX,"1920000"));
        assertNull(history.observe(7,MAX,"2284800"));
        assertFalse(history.get(7,MAX).canRestore("2284800"));
        history.record(7,MAX,APPLIED,"1920000","2956800","2956800");
        assertNotNull(history.observe(7,MAX,"2284800"));
    }
}
