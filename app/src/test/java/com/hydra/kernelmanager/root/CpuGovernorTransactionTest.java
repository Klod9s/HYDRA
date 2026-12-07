// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;

public class CpuGovernorTransactionTest {
    private static final String BASE = "/sys/devices/system/cpu/cpufreq/policy0/";
    private static class Fake implements CpuGovernorTransaction.Io {
        String current = "walt", names = "walt conservative powersave performance schedutil";
        int writes, reads;
        boolean reject, unchanged, lost, changedBefore, unexpected;
        @Override public String read(String path) throws IOException {
            if (path.equals(BASE + "scaling_available_governors")) return names;
            if (path.equals(BASE + "scaling_governor")) {
                if (changedBefore && ++reads == 2) current = "conservative";
                return current;
            }
            throw new IOException("unexpected node");
        }
        @Override public boolean write(String path, String value) throws IOException {
            if (!path.equals(BASE + "scaling_governor")) throw new IOException("unexpected node");
            writes++;
            if (reject) return false;
            if (!unchanged) current = unexpected ? "performance" : value;
            if (lost) throw new IOException("transport lost");
            return true;
        }
        CpuGovernorTransaction.Result apply(String expected, String requested) {
            return CpuGovernorTransaction.run(this, 0, expected, requested);
        }
    }

    @Test public void verifiesSupportedWriteAndRestore() {
        Fake io = new Fake();
        assertEquals(APPLIED, io.apply("walt", "schedutil").status);
        assertEquals("schedutil", io.current);
        assertEquals(APPLIED, io.apply("schedutil", "walt").status);
        assertEquals("walt", io.current);
        assertEquals(2, io.writes);
    }

    @Test public void rejectsUnsupportedStaleAndUnsafeRequests() {
        Fake io = new Fake();
        assertEquals(REJECTED, io.apply("walt", "unknown").status);
        assertEquals(REJECTED, io.apply("schedutil", "powersave").status);
        assertEquals(REJECTED, io.apply("walt", "x';id").status);
        assertEquals(UNCHANGED, io.apply("walt", "walt").status);
        assertEquals(0, io.writes);
    }

    @Test public void rejectsConcurrentChangeBeforeWriting() {
        Fake io = new Fake(); io.changedBefore = true;
        assertEquals(REJECTED, io.apply("walt", "schedutil").status);
        assertEquals(0, io.writes);
    }

    @Test public void distinguishesRejectionAndUnchangedReadback() {
        Fake io = new Fake(); io.reject = true;
        assertEquals(REJECTED, io.apply("walt", "schedutil").status);
        Fake unchanged = new Fake(); unchanged.unchanged = true;
        assertEquals(REJECTED, unchanged.apply("walt", "schedutil").status);
        assertEquals(1, unchanged.writes);
    }

    @Test public void uncertainResultsNeverBlindlyOverwriteThirdGovernor() {
        Fake io = new Fake(); io.unexpected = true;
        assertEquals(UNCERTAIN, io.apply("walt", "schedutil").status);
        assertEquals("performance", io.current);
        assertEquals(1, io.writes);
        Fake lost = new Fake(); lost.lost = true;
        assertEquals(UNCERTAIN, lost.apply("walt", "schedutil").status);
        assertEquals(1, lost.writes);
    }

    @Test public void availableNamesAreDynamicAndDeduplicated() {
        assertEquals(Arrays.asList("walt", "schedutil", "custom_gov"),
                CpuGovernorTransaction.available("walt schedutil walt custom_gov bad;name"));
        assertTrue(CpuGovernorTransaction.available("Unavailable").isEmpty());
    }
}
