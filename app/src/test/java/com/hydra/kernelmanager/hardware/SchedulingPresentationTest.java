// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class SchedulingPresentationTest {
    @Test public void sparseAndOverlappingCpuListsAreNormalized() {
        assertEquals(Arrays.asList(0,1,2,4,7),
                SchedulingPresentation.cpuList("0-2,4,7,2"));
        assertEquals(Arrays.asList(0,7),SchedulingPresentation.cpuList("7,0"));
        assertEquals("0-3 (4 CPUs)",SchedulingPresentation.cpuSummary("0-3"));
    }

    @Test public void policyCoresAreReadableWithoutInventingTopology() {
        assertEquals("0–1",SchedulingPresentation.policyCores("0 1"));
        assertEquals("2–4",SchedulingPresentation.policyCores("2 3 4"));
        assertEquals("5–6",SchedulingPresentation.policyCores("5 6"));
        assertEquals("7",SchedulingPresentation.policyCores("7"));
        assertEquals("0–1, 4, 7",SchedulingPresentation.policyCores("7 1 0 4"));
        assertEquals("0–2, 5",SchedulingPresentation.policyCores("0-2, 5"));
        assertEquals("Unavailable",SchedulingPresentation.policyCores("Unavailable"));
    }

    @Test public void malformedAndUnboundedListsAreRejected() {
        for (String value : new String[]{"", "Unavailable", "4-2", "0-999999",
                "0,","-1","0-1024","1;id","1,,2","<empty>"})
            assertTrue(value,SchedulingPresentation.cpuList(value).isEmpty());
        assertTrue(SchedulingPresentation.cpuList(null).isEmpty());
        assertEquals("Empty / inherited where applicable",SchedulingPresentation.cpuSummary("<empty>"));
    }

    @Test public void schedulingSnapshotKeepsConfiguredAndEffectiveValuesSeparate() {
        HardwareSnapshot s = HardwareSnapshot.parse(
                "CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_governor\twalt\n",
                "SCHED\t/dev/cpuset/top-app\tcpus\t0-7\n"+
                "SCHED\t/dev/cpuset/top-app\teffective_cpus\t0-6\n"+
                "SCHED\t/sys/fs/cgroup/background\tcpuset.cpus\t<empty>\n"+
                "SCHED\t/sys/fs/cgroup/background\tcpu.uclamp.max\tmax\n"+
                "SCHED\t/proc/sys/walt\tsched_upmigrate\t95 95\n");
        assertEquals(1,s.cpu.size());
        assertEquals(3,s.scheduling.size());
        assertEquals("0-7",s.scheduling.get(0).value("cpus"));
        assertEquals("0-6",s.scheduling.get(0).value("effective_cpus"));
        assertEquals("<empty>",s.scheduling.get(1).value("cpuset.cpus"));
        assertEquals("max",s.scheduling.get(1).value("cpu.uclamp.max"));
        String diagnostic = HardwarePresentation.diagnostic(s);
        assertTrue(diagnostic.contains("[SCHEDULING]"));
        assertTrue(diagnostic.contains("sched_upmigrate: 95 95"));
    }

    @Test public void excessivelyLongCpuListsAreRejected() {
        StringBuilder list=new StringBuilder("0");
        for (int i=0;i<5000;i++) list.append(",0");
        assertTrue(SchedulingPresentation.cpuList(list.toString()).isEmpty());
    }

    @Test public void absentSchedulingIsNotInvented() {
        HardwareSnapshot s = HardwareSnapshot.parse(
                "SCHED\t/dev/cpuset/top-app\tcpus\t\n"+
                "UNKNOWN\t/dev/cpuset/top-app\tcpus\t0-7\n");
        assertTrue(s.scheduling.isEmpty());
    }
}
