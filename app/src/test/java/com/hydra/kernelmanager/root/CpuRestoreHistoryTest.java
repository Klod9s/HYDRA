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
}
