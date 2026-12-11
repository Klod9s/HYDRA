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
    private static String identity(int cpu,String canonical,String cores,String driver){
        return row(cpu,"canonical_path",canonical)+row(cpu,"related_cpus",cores)
                +row(cpu,"scaling_driver",driver);
    }
    @Test public void coherentAliasesRemainWritable(){
        String path=ROOT+"cpu0/cpufreq";
        HardwareSnapshot s=HardwareSnapshot.parse(identity(1,path,"1 0","test"),
                identity(0,path,"0 1","test"),identity(4,ROOT+"cpu4/cpufreq","4 5","test"));
        assertEquals(2,s.cpu.size());
        assertNotNull(LegacyCpuDiscovery.writableRepresentative(s,path));
        assertNull(LegacyCpuDiscovery.writableRepresentative(s,ROOT+"cpu1/cpufreq"));
    }
    @Test public void contradictoryTransitiveAliasCannotHideConflict(){
        String a=ROOT+"cpu0/cpufreq",b=ROOT+"cpu2/cpufreq";
        HardwareSnapshot s=HardwareSnapshot.parse(identity(0,a,"0 1","test"),
                identity(1,b,"0 1","test"),identity(2,b,"2 3","test"));
        assertEquals(1,s.cpu.size());
        assertEquals("yes",s.cpu.get(0).value("legacy_identity_conflict"));
        assertNull(LegacyCpuDiscovery.writableRepresentative(s,a));
        assertNull(LegacyCpuDiscovery.writableRepresentative(s,b));
    }
    @Test public void overlappingPoliciesAndUnknownPeerStayReadOnly(){
        String a=ROOT+"cpu0/cpufreq",b=ROOT+"cpu2/cpufreq";
        HardwareSnapshot overlapping=HardwareSnapshot.parse(identity(0,a,"0 1","test"),
                identity(2,b,"1 2","test"));
        assertEquals(2,overlapping.cpu.size());
        assertNull(LegacyCpuDiscovery.writableRepresentative(overlapping,a));
        assertNull(LegacyCpuDiscovery.writableRepresentative(overlapping,b));
        HardwareSnapshot unknown=HardwareSnapshot.parse(identity(0,a,"0 1","test"),
                row(2,"canonical_path",b),row(2,"related_cpus","2 3"));
        assertNull(LegacyCpuDiscovery.writableRepresentative(unknown,a));
    }
    @Test public void missingDriverSentinelNeverCountsAsIdentity(){
        String a=ROOT+"cpu0/cpufreq";
        HardwareSnapshot missing=HardwareSnapshot.parse(row(0,"canonical_path",a),
                row(0,"related_cpus","0 1"));
        HardwareSnapshot unavailable=HardwareSnapshot.parse(identity(0,a,"0 1","Unavailable"));
        HardwareSnapshot valid=HardwareSnapshot.parse(identity(0,a,"0 1","test"));
        assertNull(LegacyCpuDiscovery.writableRepresentative(missing,a));
        assertNull(LegacyCpuDiscovery.writableRepresentative(unavailable,a));
        assertFalse(LegacyCpuDiscovery.sameIdentity(missing.cpu.get(0),missing.cpu.get(0)));
        assertFalse(LegacyCpuDiscovery.sameIdentity(unavailable.cpu.get(0),unavailable.cpu.get(0)));
        assertTrue(LegacyCpuDiscovery.sameIdentity(valid.cpu.get(0),valid.cpu.get(0)));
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
