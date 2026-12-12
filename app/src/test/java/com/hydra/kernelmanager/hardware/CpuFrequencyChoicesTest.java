// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import com.hydra.kernelmanager.root.CpuLimitTransaction.Limit;
import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class CpuFrequencyChoicesTest {
    private HardwareSnapshot.Device policy(String path, String table, String min, String max) {
        return HardwareSnapshot.parse(
                "CPU\t" + path + "\tcpuinfo_min_freq\t480000\n" +
                "CPU\t" + path + "\tcpuinfo_max_freq\t3206400\n" +
                "CPU\t" + path + "\tscaling_min_freq\t" + min + "\n" +
                "CPU\t" + path + "\tscaling_max_freq\t" + max + "\n" +
                "CPU\t" + path + "\tscaling_available_frequencies\t" + table + "\n"
        ).cpu.get(0);
    }

    @Test public void limitsUseActualStepsAndOppositeBound() {
        HardwareSnapshot.Device d = policy("/sys/devices/system/cpu/cpufreq/policy7",
                "2956800 2054400 633600 480000 633600 787200", "633600", "2054400");
        CpuFrequencyChoices min = CpuFrequencyChoices.from(d, Limit.MIN);
        CpuFrequencyChoices max = CpuFrequencyChoices.from(d, Limit.MAX);
        assertEquals(7, min.policy);
        assertEquals(633600L, min.current);
        assertEquals(2054400L, max.current);
        assertEquals(Arrays.asList(480000L, 633600L, 787200L, 2054400L), min.values);
        assertEquals(Arrays.asList(633600L, 787200L, 2054400L, 2956800L), max.values);
        assertFalse(max.values.contains(3206400L));
    }

    @Test public void rejectsUnsupportedPathsAndMissingTable() {
        assertTrue(CpuFrequencyChoices.from(policy("/sys/other/policy7",
                "480000 633600 2054400", "633600", "2054400"), Limit.MAX).values.isEmpty());
        assertTrue(CpuFrequencyChoices.from(policy("/sys/devices/system/cpu/cpufreq/policy7",
                "", "633600", "2054400"), Limit.MAX).values.isEmpty());
        assertTrue(CpuFrequencyChoices.from(policy("/sys/devices/system/cpu/cpufreq/policy7",
                "480000 633600 2956800", "633600", "3300000"), Limit.MAX).values.isEmpty());
    }

    @Test public void ignoresOutOfHardwareRangeAndMalformedSteps() {
        HardwareSnapshot.Device d = policy("/sys/devices/system/cpu/cpufreq/policy0",
                "bad -1 100 480000 633600 2054400 2956800 4000000",
                "633600", "2054400");
        assertEquals(Arrays.asList(633600L, 2054400L, 2956800L),
                CpuFrequencyChoices.from(d, Limit.MAX).values);
    }
    @Test public void unlistedEffectiveMaximumIsObservationNotChoice(){
        HardwareSnapshot.Device d=policy("/sys/devices/system/cpu/cpufreq/policy7",
                "480000 633600 2054400 2956800","633600","3168000");
        CpuFrequencyChoices max=CpuFrequencyChoices.from(d,Limit.MAX);
        assertEquals(3168000L,max.current);
        assertTrue(max.values.contains(2054400L));
        assertFalse(max.values.contains(3168000L));
        assertTrue(CpuFrequencyChoices.from(d,Limit.MIN).values.contains(2054400L));
        assertFalse(CpuFrequencyChoices.from(d,Limit.MIN,3168000L).values.contains(2054400L));
    }

}
