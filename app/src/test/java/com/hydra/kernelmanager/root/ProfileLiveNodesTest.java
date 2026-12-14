// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import org.junit.Test;
import java.util.*;
import java.io.*;
import static org.junit.Assert.*;

public class ProfileLiveNodesTest {
    private static final String P="/sys/devices/system/cpu/cpufreq/policy0";
    private HardwareSnapshot cpu(){
        return HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,HardwareSnapshot.parse(
                "CPU\t"+P+"\tscaling_min_freq\t441600\n"+
                "CPU\t"+P+"\tscaling_max_freq\t1286400\n"+
                "CPU\t"+P+"\tcpuinfo_min_freq\t441600\n"+
                "CPU\t"+P+"\tcpuinfo_max_freq\t1286400\n"+
                "CPU\t"+P+"\tscaling_available_frequencies\t441600 614400 1286400\n"));
    }
    @Test public void readsOnlyRelevantCpuPolicyAndLiveDependencies(){
        HardwareSnapshot h=cpu();
        TuningProfile p=TuningProfile.create("Gaming","onyx",Collections.singletonMap(P+"/scaling_min_freq","614400"));
        Set<String> paths=ProfileLiveNodes.forProfile(h,p);
        assertEquals(5,paths.size());
        assertTrue(paths.contains(P+"/scaling_max_freq"));
        assertTrue(paths.contains(P+"/scaling_available_frequencies"));
        assertNull(ProfileLiveNodes.forProfile(HardwareSnapshot.empty(),p));
    }
    @Test public void liveMergePreservesCapabilitiesAndDiscoveryAge(){
        HardwareSnapshot h=cpu(),next=h.withLiveFields(Collections.singletonMap(P+"/scaling_min_freq","614400"));
        assertEquals("614400",next.cpu.get(0).value("scaling_min_freq"));
        assertEquals("441600",h.cpu.get(0).value("scaling_min_freq"));
        assertEquals(h.pageReadMillis,next.pageReadMillis);
        assertEquals(h.cpu.get(0).value("scaling_available_frequencies"),next.cpu.get(0).value("scaling_available_frequencies"));
    }
    @Test(expected=IllegalArgumentException.class) public void unknownNodeCannotEnterSnapshot(){
        cpu().withLiveFields(Collections.singletonMap(P+"/unknown","1"));
    }
    @Test public void directReadHandlesShortReadsAndRejectsMultiline()throws IOException{
        assertEquals("441600",DirectKernelIo.readValue(new ByteArrayInputStream("441600\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        try{
            DirectKernelIo.readValue(new ByteArrayInputStream("1\n2\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            fail("multiline");
        }catch(IOException expected){}
    }

    private static String row(String group,String path,String field,String value){
        return group+"\t"+path+"\t"+field+"\t"+value+"\n";
    }
    private static final String SET="/dev/cpuset/background",CLAMP="/dev/cpuctl/top-app",
            WALT=P+"/walt",QUEUE="/sys/block/sda/queue";
    private HardwareSnapshot cpuset(){
        return cpu().loadedPage(HardwareSnapshot.Page.CPUSET,HardwareSnapshot.parse(
                row("SCHED","/sys/devices/system/cpu","possible","0-7")+
                row("SCHED","/sys/devices/system/cpu","online","0-7")+
                row("SCHED","/dev/cpuset","cpus","0-7")+
                row("SCHED","/dev/cpuset","effective_cpus","0-7")+
                row("SCHED",SET,"cpus","0-3")+
                row("SCHED",SET,"effective_cpus","0-3")+
                row("SCHED",SET,"leaf","yes")+
                row("SCHED",SET,"cpus_writable","yes")));
    }
    @Test public void mixedCpuAndCpusetPreflightReadsOnlyRequiredNodes(){
        Map<String,String> values=new LinkedHashMap<>();
        values.put(P+"/scaling_min_freq","614400");values.put(SET+"/cpus","0-2");
        Set<String> nodes=ProfileLiveNodes.forProfile(cpuset(),TuningProfile.create("Game","onyx",values));
        assertNotNull(nodes);assertEquals(11,nodes.size());
        assertTrue(nodes.contains(SET+"/effective_cpus"));
        assertTrue(nodes.contains("/dev/cpuset/effective_cpus"));
        assertTrue(nodes.contains("/sys/devices/system/cpu/online"));
        assertFalse(nodes.contains(SET+"/leaf"));
        assertNull(ProfileLiveNodes.forProfile(cpu(),TuningProfile.create("Game","onyx",values)));
    }
    @Test public void finalCpusetDriftRequiresPairedCoherentMasksAndStableTopology(){
        HardwareSnapshot before=cpuset();
        Map<String,String> expected=new LinkedHashMap<>();
        expected.put(SET+"/cpus","0-3");expected.put(SET+"/effective_cpus","0-3");
        expected.put(P+"/scaling_min_freq","441600");
        Map<String,String> observed=new LinkedHashMap<>(expected);
        observed.put(SET+"/cpus","0-2");observed.put(SET+"/effective_cpus","0-2");
        Map<String,String> changed=new LinkedHashMap<>();
        changed.put(SET+"/cpus","0-2");changed.put(SET+"/effective_cpus","0-2");
        HardwareSnapshot fresh=before.withLiveFields(changed);
        assertTrue(RootSession.coherentFinalCpusetDrift(before,fresh,expected,observed));
        assertFalse(RootSession.coherentFinalCpusetDrift(before,before,expected,observed));
        assertFalse(RootSession.coherentFinalCpusetDrift(before,
                fresh.withLiveFields(Collections.singletonMap("/sys/devices/system/cpu/online","0-6")),expected,observed));
        assertFalse(RootSession.coherentFinalCpusetDrift(before,
                fresh.withLiveFields(Collections.singletonMap(SET+"/leaf","no")),expected,observed));
        observed.put(SET+"/effective_cpus","0-1");
        assertTrue(RootSession.finalCpusetConflictGroups(expected,observed).isEmpty());
        observed.put(SET+"/effective_cpus","0-2");
        observed.put(P+"/scaling_min_freq","614400");
        assertTrue(RootSession.finalCpusetConflictGroups(expected,observed).isEmpty());
    }
    @Test public void missingCpusetDependencyFallsBack(){
        HardwareSnapshot h=HardwareSnapshot.parse(row("SCHED",SET,"cpus","0-3"));
        TuningProfile p=TuningProfile.create("Game","onyx",Collections.singletonMap(SET+"/cpus","0-2"));
        assertNull(ProfileLiveNodes.forProfile(h,p));
    }
    @Test public void unifiedManualProfilesNeverUseCachedAutomaticPreflight(){
        String path="/sys/fs/cgroup/top-app";
        HardwareSnapshot h=HardwareSnapshot.parse(row("SCHED",path,"cpu.uclamp.min","0.00")+
                row("SCHED",path,"cpu.uclamp.max","max")+row("SCHED",path,"cpuset.cpus","0-3")+
                row("SCHED",path,"cpuset.cpus.effective","0-3"));
        TuningProfile p=TuningProfile.create("Manual","onyx",Collections.singletonMap(path+"/cpu.uclamp.min","25.00"));
        assertNull(ProfileLiveNodes.forProfile(h,p));
        assertNull(ProfileLiveNodes.forScope(h,"PROFILE_UCLAMP",path));
        assertNull(ProfileLiveNodes.forScope(h,"PROFILE_CPUSET",path));
    }
    @Test public void clampReadsBothBoundsEvenForSingleRequestedSetting(){
        HardwareSnapshot h=HardwareSnapshot.parse(row("SCHED",CLAMP,"cpu.uclamp.min","0.00")+
                row("SCHED",CLAMP,"cpu.uclamp.max","max"));
        TuningProfile p=TuningProfile.create("Game","onyx",Collections.singletonMap(CLAMP+"/cpu.uclamp.min","25.00"));
        assertEquals(new HashSet<>(Arrays.asList(CLAMP+"/cpu.uclamp.min",CLAMP+"/cpu.uclamp.max")),ProfileLiveNodes.forProfile(h,p));
    }
    @Test public void governorReadsActiveGovernorAndFrequencyTable(){
        HardwareSnapshot h=HardwareSnapshot.parse(row("CPU",P,"scaling_governor","walt")+
                row("CPU",P,"cpuinfo_min_freq","441600")+row("CPU",P,"cpuinfo_max_freq","1286400")+
                row("CPU",P,"scaling_available_frequencies","441600 614400 1286400")+
                row("SCHED",WALT,"hispeed_load","85")+row("SCHED",WALT,"boost","0"));
        TuningProfile p=TuningProfile.create("Game","onyx",Collections.singletonMap(WALT+"/hispeed_load","90"));
        Set<String> nodes=ProfileLiveNodes.forProfile(h,p);
        assertNotNull(nodes);assertEquals(5,nodes.size());assertTrue(nodes.contains(P+"/scaling_governor"));
        assertTrue(nodes.contains(P+"/scaling_available_frequencies"));assertFalse(nodes.contains(WALT+"/boost"));
    }
    private HardwareSnapshot waltPeers(boolean peerDependencies){
        String peer=P.replace("policy0","policy2");
        String rows=row("CPU",P,"scaling_governor","walt")+
                row("CPU",P,"cpuinfo_min_freq","441600")+row("CPU",P,"cpuinfo_max_freq","1286400")+
                row("CPU",P,"scaling_available_frequencies","441600 614400 1286400")+
                row("SCHED",WALT,"hispeed_load","85")+row("SCHED",WALT,"hispeed_load_writable","yes")+
                row("SCHED",WALT,"boost","0")+row("SCHED",peer+"/walt","hispeed_load","90");
        if(peerDependencies)rows+=row("CPU",peer,"scaling_governor","walt")+
                row("CPU",peer,"cpuinfo_min_freq","441600")+row("CPU",peer,"cpuinfo_max_freq","1286400")+
                row("CPU",peer,"scaling_available_frequencies","441600 614400 1286400");
        return HardwareSnapshot.parse(rows);
    }
    @Test public void postWriteGovernorReadsAllKnownPeersAndDependencies(){
        HardwareSnapshot h=waltPeers(true);
        Set<String> nodes=ProfileLiveNodes.afterGovernorWrite(h,WALT,GovernorTunableTransaction.Setting.HISPEED_LOAD);
        assertNotNull(nodes);assertEquals(10,nodes.size());
        assertTrue(nodes.contains(WALT+"/hispeed_load"));
        assertTrue(nodes.contains(P.replace("policy0","policy2")+"/walt/hispeed_load"));
        assertFalse(nodes.contains(WALT+"/boost"));
        assertNull(ProfileLiveNodes.afterGovernorWrite(waltPeers(false),WALT,GovernorTunableTransaction.Setting.HISPEED_LOAD));
        assertTrue(ProfileLiveNodes.governorWriteStillValid(h,WALT,GovernorTunableTransaction.Setting.HISPEED_LOAD,"85"));
        assertFalse(ProfileLiveNodes.governorWriteStillValid(h,WALT,GovernorTunableTransaction.Setting.HISPEED_LOAD,"90"));
        HardwareSnapshot inactive=h.withLiveFields(Collections.singletonMap(P+"/scaling_governor","schedutil"));
        assertFalse(ProfileLiveNodes.governorWriteStillValid(inactive,WALT,GovernorTunableTransaction.Setting.HISPEED_LOAD,"85"));
    }
    @Test public void manualWaltReviewAndPeerReadUseTypedScope(){
        HardwareSnapshot h=waltPeers(true);
        TuningProfile p=TuningProfile.create("Game","onyx",Collections.singletonMap(WALT+"/hispeed_load","90"));
        Set<String> selected=ProfileLiveNodes.forManualWaltProfile(h,p);
        assertEquals(new HashSet<>(Arrays.asList(P+"/scaling_governor",WALT+"/hispeed_load")),selected);
        Set<String> peers=ProfileLiveNodes.manualWaltPeers(h,WALT,GovernorTunableTransaction.Setting.HISPEED_LOAD);
        assertEquals(4,peers.size());
        assertTrue(peers.contains(P.replace("policy0","policy2")+"/walt/hispeed_load"));
        assertFalse(peers.contains(WALT+"/boost"));
        Set<String> verified=ProfileLiveNodes.manualWaltVerificationNodes(h,WALT,
                GovernorTunableTransaction.Setting.HISPEED_LOAD,Collections.singleton(WALT+"/boost"));
        assertEquals(5,verified.size());
        assertTrue(verified.contains(WALT+"/boost"));
        assertNull(ProfileLiveNodes.manualWaltVerificationNodes(h,WALT,
                GovernorTunableTransaction.Setting.HISPEED_LOAD,Collections.singleton(WALT+"/adaptive_level_1")));
    }
    @Test public void postWriteClampRequiresBothVerifiedBounds(){
        HardwareSnapshot h=HardwareSnapshot.parse(row("SCHED",CLAMP,"cpu.uclamp.min","25.00")+
                row("SCHED",CLAMP,"cpu.uclamp.max","max"));
        assertTrue(ProfileLiveNodes.clampWriteStillValid(h,CLAMP,UclampTransaction.Setting.MIN,"25.00","max"));
        assertFalse(ProfileLiveNodes.clampWriteStillValid(h,CLAMP,UclampTransaction.Setting.MIN,"30.00","max"));
        assertFalse(ProfileLiveNodes.clampWriteStillValid(h,CLAMP,UclampTransaction.Setting.MIN,"25.00","75.00"));
    }
    @Test public void storageReadsOnlyRequestedQueueField(){
        HardwareSnapshot h=HardwareSnapshot.parse(row("IO",QUEUE,"scheduler","[none] mq-deadline")+
                row("IO",QUEUE,"read_ahead_kb","128"));
        TuningProfile p=TuningProfile.create("Game","onyx",Collections.singletonMap(QUEUE+"/scheduler","mq-deadline"));
        assertEquals(Collections.singleton(QUEUE+"/scheduler"),ProfileLiveNodes.forProfile(h,p));
    }
    @Test public void mixedSchedulingLiveMergePreservesDiscoveryFlags(){
        HardwareSnapshot h=cpuset();
        Map<String,String> values=new LinkedHashMap<>();values.put(SET+"/cpus","0-2");values.put(SET+"/effective_cpus","0-2");
        HardwareSnapshot next=h.withLiveFields(values);
        assertEquals("0-2",CpusetTransaction.find(next,SET).value("cpus"));
        assertEquals("yes",CpusetTransaction.find(next,SET).value("leaf"));
        assertEquals("0-3",CpusetTransaction.find(h,SET).value("cpus"));
        assertEquals(h.pageReadMillis,next.pageReadMillis);
    }
    @Test public void boostMetadataIsIncludedInTargetedCpuRefresh(){
        HardwareSnapshot h=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,HardwareSnapshot.parse(
                "CPU\t"+P+"\tscaling_min_freq\t441600\n"+
                "CPU\t"+P+"\tscaling_max_freq\t1286400\n"+
                "CPU\t"+P+"\tcpuinfo_min_freq\t441600\n"+
                "CPU\t"+P+"\tcpuinfo_max_freq\t1286400\n"+
                "CPU\t"+P+"\tscaling_available_frequencies\t441600 614400 1286400\n"+
                "CPU\t"+P+"\tscaling_boost_frequencies\tAbsent\n"+
                "CPU\t"+P+"\tboost\tAbsent\nCPU\t"+P+"\tglobal_boost\tUnavailable\n"));
        Set<String> nodes=ProfileLiveNodes.forScope(h,"CPU",P);
        assertEquals(8,nodes.size());
        assertTrue(nodes.contains(P+"/scaling_boost_frequencies"));
        assertTrue(nodes.contains(P+"/boost"));
        assertTrue(nodes.contains(P+"/global_boost"));
        assertEquals("0",h.withLiveFields(Collections.singletonMap(P+"/global_boost","0")).cpu.get(0).value("global_boost"));
    }


    @Test public void extrasUseCatalogCommandsOnlyAndKeepOtherLiveDependencies(){
        String key="/hydra/extras/window";
        HardwareSnapshot h=cpu().loadedPage(HardwareSnapshot.Page.EXTRAS,HardwareSnapshot.parse("EXTRA\t"+key+"\tvalue\t1\n"));
        TuningProfile mixed=TuningProfile.create("Mixed","onyx",Map.of(key,"0",P+"/scaling_min_freq","614400"));
        assertNull(ProfileLiveNodes.forProfile(cpu(),mixed));
        Set<String> nodes=ProfileLiveNodes.forProfile(h,mixed);
        assertEquals(5,nodes.size());
        assertFalse(nodes.contains(key));
        assertTrue(nodes.contains(P+"/scaling_max_freq"));
        assertTrue(ProfileLiveNodes.forProfile(h,TuningProfile.create("Extra","onyx",Map.of(key,"0"))).isEmpty());
        String[] batch=com.hydra.kernelmanager.hardware.ExtraControls.discoveryForKeys(
                Set.of(key,"/hydra/extras/tcp","/hydra/extras/unknown",P+"/scaling_min_freq"));
        assertEquals(1,batch.length);
        assertTrue(batch[0].contains("tcp_window_scaling"));
        assertTrue(batch[0].contains("tcp_available_congestion_control"));
        assertFalse(batch[0].contains("tcp_sack"));
        assertFalse(batch[0].contains("unknown"));
        assertFalse(batch[0].contains(P));
    }
}
