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
        assertEquals("0-3",SchedulingPresentation.cpuSummary("0-3"));
        assertEquals("7",SchedulingPresentation.cpuSummary("7"));
        assertEquals("0,4,7",SchedulingPresentation.cpuSummary("0,4,7"));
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

    private static final String GOV_ROOT="/sys/devices/system/cpu/cpufreq/";
    private static String govRow(int policy,String governor){
        return "SCHED\t"+GOV_ROOT+"policy"+policy+"/"+governor+"\trate_limit_us\t1000\n";
    }
    private static java.util.List<String> governorPaths(HardwareSnapshot snapshot){
        java.util.List<String> paths=new java.util.ArrayList<>();
        for(HardwareSnapshot.Device d:SchedulingPresentation.governorCards(snapshot))paths.add(d.path);
        return paths;
    }
    @Test public void governorCardsKeepNumericPolicyOrderAcrossSwitches(){
        HardwareSnapshot original=HardwareSnapshot.parse(govRow(0,"walt"),govRow(2,"walt"),
                govRow(5,"walt"),govRow(7,"walt"),govRow(10,"walt"));
        HardwareSnapshot changed=HardwareSnapshot.parse(govRow(2,"walt"),govRow(5,"walt"),
                govRow(7,"walt"),govRow(10,"walt"),govRow(0,"schedutil"));
        HardwareSnapshot after=original.refreshed(changed,"WALT",null)
                .loadedPage(HardwareSnapshot.Page.GOVERNOR,changed);
        assertEquals(Arrays.asList(GOV_ROOT+"policy0/schedutil",GOV_ROOT+"policy2/walt",
                GOV_ROOT+"policy5/walt",GOV_ROOT+"policy7/walt",GOV_ROOT+"policy10/walt"),governorPaths(after));
        HardwareSnapshot restored=after.refreshed(original,"WALT",null)
                .loadedPage(HardwareSnapshot.Page.GOVERNOR,original);
        assertEquals(governorPaths(original),governorPaths(restored));
    }
    @Test public void sharedGovernorFollowsLocalPoliciesAndAdvancedIsExcluded(){
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "SCHED\t"+GOV_ROOT+"schedutil\trate_limit_us\t1000\n",
                govRow(10,"walt"),govRow(2,"schedutil"),govRow(0,"walt"),
                "SCHED\t"+GOV_ROOT+"walt\tboost\t0\n",
                "SCHED\t/dev/cpuset/top-app\tcpus\t0-7\n");
        assertEquals(Arrays.asList(GOV_ROOT+"policy0/walt",GOV_ROOT+"policy2/schedutil",
                GOV_ROOT+"policy10/walt",GOV_ROOT+"schedutil"),governorPaths(snapshot));
        assertEquals(6,snapshot.scheduling.size());
    }

    @Test public void absentSchedulingIsNotInvented() {
        HardwareSnapshot s = HardwareSnapshot.parse(
                "SCHED\t/dev/cpuset/top-app\tcpus\t\n"+
                "UNKNOWN\t/dev/cpuset/top-app\tcpus\t0-7\n");
        assertTrue(s.scheduling.isEmpty());
    }
    @Test public void combinedPoliciesKeepLocalAndSharedGovernorScopesSeparate(){
        HardwareSnapshot snapshot=HardwareSnapshot.parse(govRow(0,"walt"),govRow(10,"schedutil"),
                "SCHED\t"+GOV_ROOT+"schedutil\trate_limit_us\t1000\n",
                "SCHED\t"+GOV_ROOT+"walt\tboost\t0\n");
        assertEquals(1,SchedulingPresentation.policyGovernorCards(snapshot,GOV_ROOT+"policy0").size());
        assertEquals(GOV_ROOT+"policy0/walt",SchedulingPresentation.policyGovernorCards(snapshot,GOV_ROOT+"policy0").get(0).path);
        assertEquals(GOV_ROOT+"policy10/schedutil",SchedulingPresentation.policyGovernorCards(snapshot,GOV_ROOT+"policy10").get(0).path);
        assertTrue(SchedulingPresentation.policyGovernorCards(snapshot,GOV_ROOT+"policy1").isEmpty());
        assertEquals(1,SchedulingPresentation.sharedGovernorCards(snapshot).size());
        assertEquals(GOV_ROOT+"schedutil",SchedulingPresentation.sharedGovernorCards(snapshot).get(0).path);
    }

    @Test public void gearUsesOnlyActiveGovernorWithDiscoveredSettings(){
        String policy=GOV_ROOT+"policy7";
        for(String active:new String[]{"walt","schedutil","conservative","performance","powersave"}){
            HardwareSnapshot snapshot=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.GOVERNOR,
                    HardwareSnapshot.parse("CPU\t"+policy+"\tscaling_governor\t"+active+"\n",
                            govRow(7,"walt"),govRow(7,"schedutil"),
                            "SCHED\t"+GOV_ROOT+"conservative\tup_threshold\t80\n",
                            "SCHED\t"+GOV_ROOT+"policy0/walt\thispeed_load\t90\n"));
            java.util.List<HardwareSnapshot.Device> cards=SchedulingPresentation.activeGovernorCards(snapshot,policy,active);
            boolean supported=SchedulingPresentation.configurableGovernor(active);
            assertEquals(supported?1:0,cards.size());
            if(supported)assertEquals("conservative".equals(active)?GOV_ROOT+active:policy+"/"+active,cards.get(0).path);
            assertTrue(SchedulingPresentation.activeGovernorCards(snapshot,policy,"performance").isEmpty());
            if(!"walt".equals(active))assertTrue(SchedulingPresentation.activeGovernorCards(snapshot,policy,"walt").isEmpty());
        }
    }
    @Test public void emptyOrUnloadedGovernorDoesNotOfferGear(){
        String policy=GOV_ROOT+"policy7";
        HardwareSnapshot raw=HardwareSnapshot.parse("CPU\t"+policy+"\tscaling_governor\tschedutil\n",
                "SCHED\t"+policy+"/schedutil\tinterface\tschedutil\n");
        HardwareSnapshot loaded=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.GOVERNOR,raw);
        assertTrue(SchedulingPresentation.activeGovernorCards(loaded,policy,"schedutil").isEmpty());
        HardwareSnapshot cpuOnly=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,raw);
        assertTrue(SchedulingPresentation.activeGovernorCards(cpuOnly,policy,"schedutil").isEmpty());
    }
    @Test public void policySeparatorsDoNotRelaxCpusetMasks(){
        assertEquals(java.util.Arrays.asList(0,1,2,3),SchedulingPresentation.policyCpuList("0, 1, 2 3"));
        assertTrue(SchedulingPresentation.policyCpuList("0,,1").isEmpty());
        assertTrue(SchedulingPresentation.cpuList("0, 1").isEmpty());
    }
}
