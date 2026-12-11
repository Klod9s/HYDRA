// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyCpuDiscoveryTest {
    private static final String ROOT="/sys/devices/system/cpu/";
    private static String row(int cpu,String field,String value) {
        return "CPU\t"+ROOT+"cpu"+cpu+"/cpufreq\t"+field+"\t"+value+"\n";
    }
    @Test public void relatedCoresDeduplicateAndKeepRealPaths() {
        HardwareSnapshot s=HardwareSnapshot.parse(row(1,"related_cpus","1 0"),
                row(0,"related_cpus","0 1"),row(4,"related_cpus","4-5"));
        assertEquals(2,s.cpu.size());
        assertEquals(ROOT+"cpu0/cpufreq",s.cpu.get(0).path);
        assertEquals(ROOT+"cpu4/cpufreq",s.cpu.get(1).path);
    }
    @Test public void canonicalAliasesDeduplicateWithoutMasks() {
        HardwareSnapshot s=HardwareSnapshot.parse(row(0,"canonical_path",ROOT+"cpu0/cpufreq"),
                row(1,"canonical_path",ROOT+"cpu0/cpufreq"));
        assertEquals(1,s.cpu.size());
    }
    @Test public void ambiguousMasksDoNotMerge() {
        HardwareSnapshot s=HardwareSnapshot.parse(row(0,"affected_cpus","0 1"),
                row(1,"affected_cpus","0 1"),row(2,"related_cpus","0 1"));
        assertEquals(3,s.cpu.size());
    }
    @Test public void modernWinsAndTargetedRefreshNeverFallsBack() {
        HardwareSnapshot s=HardwareSnapshot.parse(row(0,"related_cpus","0"),
                "CPU\t"+ROOT+"cpufreq/policy0\tinterface\tcpufreq");
        assertEquals(1,s.cpu.size());
        assertEquals(ROOT+"cpufreq/policy0",s.cpu.get(0).path);
        assertFalse(DiscoveryCommands.refreshBatches("CPU",ROOT+"cpufreq/policy0")[0].contains("legacy_cpufreq"));
        assertTrue(DiscoveryCommands.CPU.contains("legacy_cpufreq"));
    }
}
