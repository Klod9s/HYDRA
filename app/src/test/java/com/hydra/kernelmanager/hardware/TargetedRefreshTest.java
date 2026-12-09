package com.hydra.kernelmanager.hardware;

import org.junit.Test;
import static org.junit.Assert.*;

public class TargetedRefreshTest {
    private static final String P0="/sys/devices/system/cpu/cpufreq/policy0";
    private static final String P4="/sys/devices/system/cpu/cpufreq/policy4";
    @Test public void refreshOnlyTargetPolicyAndRemoveMissingFields() {
        HardwareSnapshot before=HardwareSnapshot.parse(
                "CPU\t"+P0+"\tscaling_min_freq\t100\nCPU\t"+P0+"\tscaling_max_freq\t200\n"+
                "CPU\t"+P4+"\tscaling_min_freq\t300\nMEM\t/proc/sys/vm\tswappiness\t60\n");
        HardwareSnapshot fresh=HardwareSnapshot.parse("CPU\t"+P0+"\tscaling_min_freq\t120\n");
        HardwareSnapshot after=before.refreshed(fresh,"CPU",P0);
        assertTrue(after.partial);
        assertEquals("120",after.cpu.get(0).value("scaling_min_freq"));
        assertEquals("Unavailable",after.cpu.get(0).value("scaling_max_freq"));
        assertSame(before.cpu.get(1),after.cpu.get(1));
        assertSame(before.memory,after.memory);
        assertEquals(before.capturedAtMillis,after.capturedAtMillis);
    }
    @Test public void missingQueueIsRemovedWithoutRemovingOtherQueues() {
        String a="/sys/block/sda/queue",b="/sys/block/sdb/queue";
        HardwareSnapshot before=HardwareSnapshot.parse("IO\t"+a+"\tscheduler\t[none]\nIO\t"+b+"\tscheduler\t[none]\n");
        HardwareSnapshot after=before.refreshed(HardwareSnapshot.parse(""),"IO",a);
        assertEquals(1,after.storage.size());
        assertSame(before.storage.get(1),after.storage.get(0));
    }
    @Test public void groupRefreshDoesNotReplaceOtherGroups() {
        String a="/dev/cpuset/top-app",b="/dev/cpuset/background";
        HardwareSnapshot before=HardwareSnapshot.parse("SCHED\t"+a+"\tcpus\t0-7\nSCHED\t"+b+"\tcpus\t0-3\n");
        HardwareSnapshot after=before.refreshed(HardwareSnapshot.parse("SCHED\t"+a+"\tcpus\t4-7\n"),"CPUSET",a);
        assertEquals("4-7",after.scheduling.get(0).value("cpus"));
        assertSame(before.scheduling.get(1),after.scheduling.get(1));
    }
    @Test public void restrictedCpusetRefreshIsScoped() {
        String cmd=DiscoveryCommands.refreshBatches("CPUSET","/dev/cpuset/restricted")[0];
        assertTrue(cmd.contains("for dir in '/dev/cpuset/restricted'; do"));
        assertFalse(cmd.contains("/dev/cpuset/top-app"));
    }
    @Test public void commandPathsAreScopedAndValidated() {
        String cpu=DiscoveryCommands.refreshBatches("CPU",P4)[0];
        assertTrue(cpu.contains("for p in '"+P4+"'; do"));
        assertFalse(cpu.contains("policy[0-9]*"));
        String gpu=DiscoveryCommands.refreshBatches("GPU",null)[0];
        assertFalse(gpu.contains("for p in /sys/class/devfreq/*"));
        try { DiscoveryCommands.refreshBatches("CPU",P4+"; id"); fail(); }
        catch (IllegalArgumentException expected) {}
    }
}
