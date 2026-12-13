package com.hydra.kernelmanager.hardware;

import org.junit.Test;
import static org.junit.Assert.*;

public class TargetedRefreshTest {
    private static final String P0="/sys/devices/system/cpu/cpufreq/policy0";
    private static final String P4="/sys/devices/system/cpu/cpufreq/policy4";
    @Test public void fullScanIncludesUnifiedCapabilitiesBeforeGenericGroupDiagnostics(){
        String[] batches=DiscoveryCommands.schedulingBatches();
        int unified=-1,generic=-1;
        for(int i=0;i<batches.length;i++){
            if(batches[i].contains("cpuset2_verified")&&batches[i].contains("cgroup2_verified"))unified=i;
            if(batches[i].contains("root='/sys/fs/cgroup';"))generic=i;
        }
        assertTrue(unified>=0&&generic>unified);
        assertTrue(batches[unified].contains("/proc/self/mountinfo"));
        assertTrue(batches[unified].contains("/sys/fs/cgroup/restricted"));
        String guard=CgroupV2.cpusetGuard("/sys/fs/cgroup/top-app");
        assertTrue(guard.contains("|/sys/fs/cgroup/cpuset.cpus.effective) exit 1"));
        assertTrue(guard.contains("-f /sys/fs/cgroup/cpuset.cpus.effective"));
    }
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
    @Test public void lazyPagesStartEmptyAndRetainIndependentData() {
        HardwareSnapshot blank=HardwareSnapshot.empty();
        assertEquals(0L,blank.capturedAtMillis);
        assertFalse(blank.loaded(HardwareSnapshot.Page.CPU));
        HardwareSnapshot cpu=blank.loadedPage(HardwareSnapshot.Page.CPU,
                HardwareSnapshot.parse("CPU\t"+P0+"\tscaling_min_freq\t100\n"));
        assertTrue(cpu.loaded(HardwareSnapshot.Page.CPU));
        assertFalse(cpu.loaded(HardwareSnapshot.Page.GPU));
        HardwareSnapshot memory=cpu.loadedPage(HardwareSnapshot.Page.MEMORY,HardwareSnapshot.parse(
                "MEM\t/proc/sys/vm\tswappiness\t60\n"));
        assertSame(cpu.cpu,memory.cpu);
        assertTrue(memory.loaded(HardwareSnapshot.Page.MEMORY));
        HardwareSnapshot gpu=memory.loadedPage(HardwareSnapshot.Page.GPU,HardwareSnapshot.parse(""));
        assertTrue(gpu.loaded(HardwareSnapshot.Page.GPU));
        assertFalse(gpu.allPagesLoaded());
        assertEquals("60",gpu.memory.get(0).value("swappiness"));
    }
    @Test public void zramReadPreservesVirtualMemoryAndStorage() {
        HardwareSnapshot before=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.MEMORY,
                HardwareSnapshot.parse("MEM\t/proc/sys/vm\tswappiness\t60\nMEM\t/proc/meminfo\tMemTotal\t100 kB\n"));
        HardwareSnapshot after=before.loadedPage(HardwareSnapshot.Page.ZRAM,HardwareSnapshot.parse(
                "MEM\t/proc/meminfo\tMemTotal\t100 kB\nMEM\t/sys/block/zram0\tinitstate\t1\n"));
        assertTrue(after.loaded(HardwareSnapshot.Page.ZRAM));
        assertSame(before.memory.get(0),after.memory.get(0));
        assertSame(before.storage,after.storage);
        assertFalse(after.loaded(HardwareSnapshot.Page.STORAGE));
    }
    @Test public void lazyGovernorReadsCpuDependencyAndPreservesOtherGroups() {
        String path="/dev/cpuset/top-app";
        HardwareSnapshot before=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPUSET,
                HardwareSnapshot.parse("SCHED\t"+path+"\tcpus\t0-7\n"));
        HardwareSnapshot after=before.loadedPage(HardwareSnapshot.Page.GOVERNOR,HardwareSnapshot.parse(
                "CPU\t"+P0+"\tscaling_governor\twalt\nSCHED\t"+P0+"/walt\thispeed_load\t90\n"));
        assertTrue(after.loaded(HardwareSnapshot.Page.CPU));
        assertTrue(after.loaded(HardwareSnapshot.Page.GOVERNOR));
        assertSame(before.scheduling.get(0),after.scheduling.get(0));
        assertFalse(after.loaded(HardwareSnapshot.Page.ADVANCED));
    }
    @Test public void pageCommandsDoNotReadUnrelatedSubsystems() {
        String memory=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.MEMORY)[0];
        String zram=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.ZRAM)[0];
        String storage=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.STORAGE)[0];
        assertTrue(memory.contains("/proc/sys/vm/"));
        assertFalse(memory.contains("/sys/block/"));
        assertFalse(zram.contains("/proc/sys/vm/"));
        assertFalse(zram.contains("/sys/block/*"));
        assertFalse(storage.contains("/proc/meminfo"));
        assertFalse(storage.contains("/proc/sys/vm/"));
        assertTrue(HardwareSnapshot.parse("").allPagesLoaded());
    }
    @Test public void governorDiscoveryAndAdvancedUseDisjointGovernorPaths() {
        String walt=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.GOVERNOR)[1];
        String[] advanced=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.ADVANCED);
        assertTrue(walt.contains("for dir in /sys/devices/system/cpu/cpufreq/policy[0-9]*/walt;"));
        assertTrue(walt.contains("/sys/devices/system/cpu/cpufreq/policy[0-9]*/schedutil"));
        assertTrue(walt.contains("for dir in /sys/devices/system/cpu/cpufreq/schedutil "));
        assertFalse(advanced[advanced.length-1].contains("/sys/devices/system/cpu/cpufreq/policy[0-9]*/walt "));
        assertFalse(advanced[advanced.length-1].contains("/sys/devices/system/cpu/cpufreq/policy[0-9]*/schedutil"));
        assertFalse(advanced[advanced.length-1].contains("/sys/devices/system/cpu/cpufreq/schedutil"));
        assertTrue(advanced[advanced.length-1].contains("for dir in /sys/devices/system/cpu/cpufreq/walt;"));
        String narrow=DiscoveryCommands.refreshBatches("WALT_TUNABLE",null)[1];
        assertFalse(narrow.contains("/sys/devices/system/cpu/cpufreq/schedutil"));
        assertFalse(narrow.contains("/sys/devices/system/cpu/cpufreq/policy[0-9]*/schedutil"));
        assertTrue(advanced[1].contains("top-app|foreground|background|system-background|restricted|uid_*"));
        assertTrue(walt.contains("IFS= read -r sf_value"));
        assertTrue(walt.contains("/proc/*|*/target_loads|*/zone_max_util_pct"));
    }
    @Test public void narrowWaltRefreshPreservesSchedutilAdvancedAndOtherPages() {
        String walt=P0+"/walt",schedutil=P4+"/schedutil";
        HardwareSnapshot before=HardwareSnapshot.parse("SCHED\t"+walt+"\thispeed_load\t90\n"+
                "SCHED\t"+schedutil+"\trate_limit_us\t1000\n"+
                "SCHED\t/sys/devices/system/cpu/cpufreq/walt\tboost\t0\n"+
                "SCHED\t/dev/cpuset/top-app\tcpus\t0-7\n");
        HardwareSnapshot fresh=HardwareSnapshot.parse("SCHED\t"+walt+"\thispeed_load\t95\n");
        HardwareSnapshot after=before.refreshed(fresh,"WALT_TUNABLE",null);
        assertEquals("95",after.scheduling.get(0).value("hispeed_load"));
        assertSame(before.scheduling.get(1),after.scheduling.get(1));
        assertSame(before.scheduling.get(2),after.scheduling.get(2));
        assertSame(before.scheduling.get(3),after.scheduling.get(3));
        assertTrue(after.loaded(HardwareSnapshot.Page.GOVERNOR));
        assertTrue(after.loaded(HardwareSnapshot.Page.ADVANCED));
    }
    @Test public void coreRefreshReplacesAllCpuAndSchedulingDataButKeepsIndependentPages(){
        String info="/sys/devices/system/cpu/hydra_core_control";
        HardwareSnapshot before=HardwareSnapshot.parse(
                "CPU\t"+P0+"\tscaling_governor\twalt\nCPU\t"+P4+"\tscaling_governor\tschedutil\n"+
                "SCHED\t"+P4+"/schedutil\trate_limit_us\t1000\n"+
                "SCHED\t/dev/cpuctl/top-app\tcpu.uclamp.min\t0\n"+
                "SCHED\t/dev/cpuset/top-app\tcpus\t0-7\n"+
                "SCHED\t"+info+"\tonline\t0-7\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0\tgovernor\tmsm-adreno-tz\n"+
                "MEM\t/proc/sys/vm\tswappiness\t60\nIO\t/sys/block/sda/queue\tscheduler\t[none]\n");
        HardwareSnapshot fresh=HardwareSnapshot.parse(
                "CPU\t"+P0+"\tscaling_governor\twalt\n"+
                "SCHED\t/dev/cpuset/top-app\tcpus\t0-3\n"+
                "SCHED\t"+info+"\tonline\t0-3\n");
        HardwareSnapshot after=before.afterCoreControlRefresh(fresh);
        assertEquals(1,after.cpu.size());
        assertEquals(2,after.scheduling.size());
        assertEquals("0-3",after.scheduling.get(0).value("cpus"));
        assertSame(before.gpu,after.gpu);
        assertSame(before.memory,after.memory);
        assertSame(before.storage,after.storage);
        assertTrue(after.loaded(HardwareSnapshot.Page.GOVERNOR));
        assertTrue(after.loaded(HardwareSnapshot.Page.CPUSET));
        assertFalse(after.loaded(HardwareSnapshot.Page.UCLAMP));
        assertFalse(after.loaded(HardwareSnapshot.Page.ADVANCED));
        assertFalse(after.allPagesLoaded());
        assertEquals(before.pageReadMillis.get(HardwareSnapshot.Page.GPU),after.pageReadMillis.get(HardwareSnapshot.Page.GPU));
        assertFalse(after.sectionRefreshMillis.containsKey("SCHED"));
        HardwareSnapshot lazy=HardwareSnapshot.empty().afterCoreControlRefresh(fresh);
        assertFalse(lazy.loaded(HardwareSnapshot.Page.GPU));
        assertFalse(lazy.loaded(HardwareSnapshot.Page.MEMORY));
    }
    @Test public void coreRefreshBatchesExcludeIndependentAndAdvancedSubsystems(){
        String[] batches=DiscoveryCommands.coreRefreshBatches();
        assertEquals(3,batches.length);
        String command=String.join(";",batches);
        assertTrue(command.contains("/dev/cpuset"));
        assertTrue(command.contains("scaling_governor"));
        assertTrue(command.contains("/schedutil"));
        assertFalse(command.contains("/sys/class/kgsl"));
        assertFalse(command.contains("/sys/block/"));
        assertFalse(command.contains("/proc/sys/vm"));
        assertFalse(command.contains("/dev/cpuctl"));
        assertTrue(DiscoveryCommands.CORE_CONTROL.contains("IFS= read -r v"));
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
    @Test public void modernCpuDiscoveryAndTargetedRefreshIncludeBoostMetadata(){
        String cpu=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.CPU)[0];
        String refresh=DiscoveryCommands.refreshBatches("CPU",P0)[0];
        for(String command:new String[]{cpu,refresh}){
            assertTrue(command.contains("scaling_boost_frequencies"));
            assertTrue(command.contains("/sys/devices/system/cpu/cpufreq/boost global_boost"));
            assertTrue(command.contains("boost_field"));
        }
    }

    @Test public void experimentalQueueNodesAreDiscoveredAndRefreshed(){
        String full=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.STORAGE)[0];
        String narrow=DiscoveryCommands.refreshBatches("IO","/sys/block/sda/queue")[0];
        for(String command:new String[]{full,narrow}){
            assertTrue(command.contains("nr_requests nomerges"));
            assertTrue(command.contains("scheduler read_ahead_kb nr_requests nomerges rotational rq_affinity iostats add_random;"));
            assertTrue(command.contains("read_lat_nsec write_lat_nsec"));
            assertTrue(command.contains("iosched/"));
        }
    }

    @Test public void advancedVmDiscoveryAndTargetedRefreshIncludeOptionalNodes(){
        for(String command:new String[]{DiscoveryCommands.pageBatches(HardwareSnapshot.Page.MEMORY)[0],
                DiscoveryCommands.refreshBatches("VM",null)[0]}){
            assertTrue(command.contains("vfs_cache_pressure dirty_expire_centisecs dirty_writeback_centisecs page-cluster compaction_proactiveness"));
            assertTrue(command.contains("min_free_kbytes watermark_scale_factor watermark_boost_factor"));
            assertTrue(command.contains("/sys/kernel/mm/swap/vma_ra_enabled"));
        }
    }

}
