// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class PendingCpuBatchTest {
    @Test public void onlyIndependentStepsContinue(){
        String p="/sys/devices/system/cpu/cpufreq/policy0/";
        Set<String> pending=Collections.singleton(p+"scaling_min_freq");
        assertTrue(PendingCpuBatch.defer(p+"scaling_max_freq",pending));
        assertTrue(PendingCpuBatch.defer(p+"scaling_governor",pending));
        assertFalse(PendingCpuBatch.defer("/sys/devices/system/cpu/cpufreq/policy1/scaling_min_freq",pending));
        assertFalse(PendingCpuBatch.defer(GpuLimitTransaction.PATH+"/max_freq",pending));
        assertFalse(PendingCpuBatch.defer("/proc/sys/vm/swappiness",pending));
        assertFalse(PendingCpuBatch.defer(p+"scaling_max_freq",Collections.emptySet()));
    }
}
