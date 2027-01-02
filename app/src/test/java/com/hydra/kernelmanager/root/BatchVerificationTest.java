// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import static org.junit.Assert.*;

public class BatchVerificationTest {
    @Test public void preflightUsesBothOriginalLimitsForEverySelectedPolicy(){
        String root="/sys/devices/system/cpu/cpufreq/policy";
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "CPU\t"+root+"7\tscaling_max_freq\t3014400\n"+
                "CPU\t"+root+"7\tscaling_min_freq\t633600\n"+
                "CPU\t"+root+"5\tscaling_max_freq\t2611200\n"+
                "CPU\t"+root+"5\tscaling_min_freq\t480000\n");
        java.util.Map<String,String> limits=RootController.reviewedCpuLimits(snapshot,java.util.Arrays.asList(
                new RootController.BatchItem(root+"7/scaling_max_freq","Max","3168000",null),
                new RootController.BatchItem(root+"7/scaling_min_freq","Min","480000",null),
                new RootController.BatchItem(root+"5/scaling_max_freq","Max","2803200",null),
                new RootController.BatchItem("/proc/sys/vm/swappiness","Swap","70",null)));
        assertEquals(4,limits.size());
        assertEquals("3014400",limits.get(root+"7/scaling_max_freq"));
        assertEquals("633600",limits.get(root+"7/scaling_min_freq"));
        assertEquals("2611200",limits.get(root+"5/scaling_max_freq"));
        assertEquals("480000",limits.get(root+"5/scaling_min_freq"));
    }

    @Test public void onlyAppliedAndCleanOutcomesCanContinue() {
        assertTrue(RootController.isVerifiedBatchDetail("CPU policy0 / MAX: APPLIED — Verified."));
        assertFalse(RootController.isVerifiedBatchDetail("CPU policy0 / MAX: REJECTED — No write."));
        assertFalse(RootController.isVerifiedBatchDetail("CPU policy0 / MAX: UNCERTAIN — Lost response."));
        assertFalse(RootController.isVerifiedBatchDetail("CPU policy0 / MAX: APPLIED — Verified.\nRefresh failed"));
        assertFalse(RootController.isVerifiedBatchDetail("WALT / path: APPLIED — Verified.\nAnother policy changed"));
        assertFalse(RootController.isVerifiedBatchDetail("Memory / swappiness: APPLIED — Verified.\nValue changed after verification"));
        assertFalse(RootController.isVerifiedBatchDetail("Rejected.\nCPU policy0 / MAX: APPLIED — old trace"));
    }

    @Test public void refreshedValuesAreCanonicalAndExactPathScoped() {
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_max_freq\t2016000\n"+
                "CPU\t/sys/devices/system/cpu/cpufreq/policy2\tscaling_max_freq\t2323200\n"+
                "IO\t/sys/block/sda/queue\tscheduler\tnone [mq-deadline] bfq\n"+
                "SCHED\t/dev/cpuset/top-app\tcpus\t0,1-6\n"+
                "SCHED\t/dev/cpuset/top-app\teffective_cpus\t0-6\n"+
                "SCHED\t/dev/cpuctl/top-app\tcpu.uclamp.max\t100.00\n");
        assertEquals("2016000",RootController.batchValue(snapshot,"/sys/devices/system/cpu/cpufreq/policy0/scaling_max_freq"));
        assertEquals("2323200",RootController.batchValue(snapshot,"/sys/devices/system/cpu/cpufreq/policy2/scaling_max_freq"));
        assertEquals("mq-deadline",RootController.batchValue(snapshot,"/sys/block/sda/queue/scheduler"));
        assertEquals("0-6",RootController.batchValue(snapshot,"/dev/cpuset/top-app/cpus"));
        assertEquals("max",RootController.batchValue(snapshot,"/dev/cpuctl/top-app/cpu.uclamp.max"));
        assertNull(RootController.batchValue(snapshot,"/sys/block/sdb/queue/scheduler"));
    }

    @Test public void effectiveMaskMismatchCannotVerifyBatchWrite() {
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "SCHED\t/dev/cpuset/top-app\tcpus\t0-7\n"+
                "SCHED\t/dev/cpuset/top-app\teffective_cpus\t0-6\n");
        assertNull(RootController.batchValue(snapshot,"/dev/cpuset/top-app/cpus"));
    }

    @Test public void gpuCeilingAdvisoryIsNotBypassedByBatch() {
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t873000000\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0/devfreq\tmin_freq\t264000000\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0/devfreq\tmax_freq\t873000000\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0/devfreq\tavailable_frequencies\t264000000 873000000 1150000000\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0/devfreq\tmin_freq_writable\tyes\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0/devfreq\tmax_freq_writable\tyes\n");
        assertTrue(RootController.batchGpuFrequencyAllowed(snapshot,873000000));
        assertFalse(RootController.batchGpuFrequencyAllowed(snapshot,1150000000));
        assertFalse(RootController.batchGpuFrequencyAllowed(null,873000000));
        assertTrue(RootController.batchGpuFrequencyReviewed(snapshot,1150000000,873000000));
        assertFalse(RootController.batchGpuFrequencyReviewed(snapshot,1150000000,0));
        assertFalse(RootController.batchGpuFrequencyReviewed(snapshot,1150000000,900000000));
    }

    @Test public void onlyValidCpuLimitMismatchesCanBeClassifiedAsDrift() {
        String key="/sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq";
        assertTrue(RootSession.isCpuLimitDrift(key,"614400","441600"));
        assertFalse(RootSession.isCpuLimitDrift(key,"614400","614400"));
        assertFalse(RootSession.isCpuLimitDrift(key,"614400",null));
        assertFalse(RootSession.isCpuLimitDrift(key,"614400","Unavailable"));
        assertFalse(RootSession.isCpuLimitDrift(key,"614400","0"));
        assertFalse(RootSession.isCpuLimitDrift("/proc/sys/vm/swappiness","151","60"));
        assertFalse(RootSession.isCpuLimitDrift("/sys/devices/system/cpu/cpufreq/policy0/scaling_governor","walt","performance"));
    }

    @Test public void automaticGpuNoOpDoesNotRequireCeilingOverride() {
        String path=GpuLimitTransaction.PATH;
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t873000000\n"+
                "GPU\t"+path+"\tmin_freq\t264000000\n"+
                "GPU\t"+path+"\tmax_freq\t1150000000\n"+
                "GPU\t"+path+"\tavailable_frequencies\t264000000 873000000 1150000000\n");
        assertTrue(RootController.automaticGpuTargetAllowed(snapshot,path+"/max_freq","1150000000"));
        assertFalse(RootController.automaticGpuTargetAllowed(snapshot,path+"/min_freq","1150000000"));
        assertTrue(RootController.automaticGpuTargetAllowed(snapshot,path+"/min_freq","873000000"));
        assertFalse(RootController.automaticGpuTargetAllowed(null,path+"/max_freq","1150000000"));
    }

    @Test public void automaticGpuCanRaiseConfiguredMaxButNotIndependentCeiling() {
        String p=GpuLimitTransaction.PATH;
        String common="GPU\t"+p+"\tmin_freq\t362000000\n"+
                "GPU\t"+p+"\tmax_freq\t510000000\n"+
                "GPU\t"+p+"\tavailable_frequencies\t362000000 510000000 763000000 873000000\n"+
                "GPU\t"+p+"\tmax_freq_writable\tyes\n";
        HardwareSnapshot matching=HardwareSnapshot.parse(common+"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t510000000\n");
        HardwareSnapshot independent=HardwareSnapshot.parse(common+"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t362000000\n");
        assertTrue(RootController.automaticGpuTargetAllowed(matching,p+"/max_freq","763000000"));
        assertFalse(RootController.automaticGpuTargetAllowed(matching,p+"/max_freq","800000000"));
        assertFalse(RootController.automaticGpuTargetAllowed(independent,p+"/max_freq","763000000"));
        assertFalse(RootController.automaticGpuTargetAllowed(matching,p+"/min_freq","763000000"));
    }

    @Test public void matchingConfiguredGpuMaximumIsNotAnIndependentWarning(){
        String p=GpuLimitTransaction.PATH;
        String common="GPU\t"+p+"\tmin_freq\t264000000\n"+
                "GPU\t"+p+"\tmax_freq\t644000000\n"+
                "GPU\t"+p+"\tavailable_frequencies\t264000000 510000000 644000000 763000000 873000000 1150000000\n"+
                "GPU\t"+p+"\tmax_freq_writable\tyes\n";
        HardwareSnapshot matching=HardwareSnapshot.parse(common+"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t644000000\n");
        HardwareSnapshot separate=HardwareSnapshot.parse(common+"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t873000000\n");
        assertFalse(RootController.batchGpuWarningRequired(matching,763000000));
        assertFalse(RootController.batchGpuWarningRequired(separate,763000000));
        assertTrue(RootController.batchGpuWarningRequired(separate,1150000000));
        assertFalse(RootController.batchGpuFrequencyReviewed(separate,1150000000,873000000));
        assertTrue(RootController.batchGpuFrequencyReviewed(separate,873000000,873000000));
        // Suppressing presentation warnings does not relax existing write validation.
        assertFalse(RootController.batchGpuFrequencyAllowed(matching,763000000));
        assertFalse(RootController.batchGpuFrequencyReviewed(matching,763000000,0));
        assertTrue(RootController.batchGpuFrequencyReviewed(matching,763000000,644000000));
    }

    private static HardwareSnapshot cpusetDriftSnapshot(String effective){
        return HardwareSnapshot.parse(
                "SCHED\t/sys/devices/system/cpu\tpossible\t0-7\n"+
                "SCHED\t/sys/devices/system/cpu\tonline\t0-7\n"+
                "SCHED\t/dev/cpuset\tcpus\t0-7\n"+
                "SCHED\t/dev/cpuset\teffective_cpus\t0-7\n"+
                "SCHED\t/dev/cpuset/background\tcpus\t0-1\n"+
                "SCHED\t/dev/cpuset/background\teffective_cpus\t"+effective+"\n"+
                "SCHED\t/dev/cpuset/background\tleaf\tyes\n"+
                "SCHED\t/dev/cpuset/background\tcpus_writable\tyes\n");
    }
    @Test public void coherentPostVerifiedCpusetDriftIsRecoverable(){
        String detail="Cpuset / background: APPLIED — Configured and effective masks verified.\nCpuset changed after verification.";
        assertTrue(RootController.recoverableCpusetDrift(cpusetDriftSnapshot("0-1"),"/dev/cpuset/background/cpus","0-2",detail));
        assertFalse(RootController.recoverableCpusetDrift(cpusetDriftSnapshot("0-1"),"/dev/cpuset/background/cpus","0-1",detail));
        assertFalse(RootController.recoverableCpusetDrift(cpusetDriftSnapshot("0-1"),"/dev/cpuset/background/cpus","0-8",detail));
    }
    @Test public void uncertainOrIncoherentCpusetIsNeverRetried(){
        String detail="Cpuset / background: APPLIED — Configured and effective masks verified.\nCpuset changed after verification.";
        String key="/dev/cpuset/background/cpus";
        assertFalse(RootController.recoverableCpusetDrift(cpusetDriftSnapshot("0"),key,"0-2",detail));
        assertFalse(RootController.recoverableCpusetDrift(cpusetDriftSnapshot("0-1"),key,"0-2",detail.replace("APPLIED","UNCERTAIN")));
        assertFalse(RootController.recoverableCpusetDrift(null,key,"0-2",detail));
    }

    private static HardwareSnapshot kgsl(String maximum,String reported,String writable){
        String base="GPU\t"+GpuLimitTransaction.PATH+"\t";
        return HardwareSnapshot.parse(base+"min_freq\t264000000\n"+base+"max_freq\t"+maximum+"\n"+
                base+"available_frequencies\t264000000 400000000 600000000 800000000\n"+
                base+"min_freq_writable\tyes\n"+base+"max_freq_writable\t"+writable+"\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t"+reported+"\n");
    }
    @Test public void automaticStopCanRestoreDisjointRangeAfterVerifiedMaximum(){
        String lo=GpuLimitTransaction.PATH+"/min_freq",hi=GpuLimitTransaction.PATH+"/max_freq";
        java.util.Map<String,String> pair=java.util.Map.of(lo,"600000000",hi,"800000000");
        HardwareSnapshot low=kgsl("400000000","400000000","yes");
        ProfilePlanner.Review plan=ProfilePlanner.reviewAutomatic(low,
                com.hydra.kernelmanager.profiles.TuningProfile.create("Normal","onyx",pair));
        assertTrue(plan.blocked.isEmpty());
        assertEquals(hi,plan.changes.get(0).key);
        assertEquals(lo,plan.changes.get(1).key);
        assertTrue(RootController.automaticGpuPlanAllowed(low,lo,pair));
        assertTrue(RootController.automaticGpuPlanAllowed(low,hi,pair));
        assertFalse(RootController.automaticGpuTargetAllowed(low,lo,pair.get(lo)));
        assertFalse(RootController.automaticGpuTargetAllowed(kgsl("800000000","400000000","yes"),lo,pair.get(lo)));
        assertTrue(RootController.automaticGpuTargetAllowed(kgsl("800000000","800000000","yes"),lo,pair.get(lo)));
    }
    @Test public void pairedGpuPreflightDoesNotAuthorizeIndependentCapsOrInvalidSteps(){
        String lo=GpuLimitTransaction.PATH+"/min_freq",hi=GpuLimitTransaction.PATH+"/max_freq";
        java.util.Map<String,String> pair=java.util.Map.of(lo,"600000000",hi,"800000000");
        HardwareSnapshot low=kgsl("400000000","400000000","yes");
        assertFalse(RootController.automaticGpuPlanAllowed(kgsl("400000000","264000000","yes"),lo,pair));
        assertFalse(RootController.automaticGpuPlanAllowed(kgsl("400000000","400000000","no"),lo,pair));
        assertFalse(RootController.automaticGpuPlanAllowed(low,lo,java.util.Map.of(lo,"600000000")));
        assertFalse(RootController.automaticGpuPlanAllowed(low,lo,java.util.Map.of(lo,"500000000",hi,"800000000")));
        assertFalse(RootController.automaticGpuPlanAllowed(low,lo,java.util.Map.of(lo,"800000000",hi,"600000000")));
    }

    @Test public void bootAndAutomaticPreflightBlockIndependentCapBeforeFirstWrite(){
        String lo=GpuLimitTransaction.PATH+"/min_freq",hi=GpuLimitTransaction.PATH+"/max_freq";
        com.hydra.kernelmanager.profiles.TuningProfile p=com.hydra.kernelmanager.profiles.TuningProfile.create(
                "Game","onyx",java.util.Map.of(lo,"600000000",hi,"800000000"));
        ProfilePlanner.Review r=ProfilePlanner.reviewAutomatic(kgsl("400000000","264000000","yes"),p);
        assertTrue(r.blocked.contains(hi));
        assertTrue(r.blocked.contains(lo));
        assertTrue(r.changes.isEmpty());
    }

    private static final String CPU="/sys/devices/system/cpu/cpufreq/policy";
    private static HardwareSnapshot policies(String driver,int[][] limits){
        StringBuilder data=new StringBuilder();
        for(int[] p:limits){
            String prefix="CPU\t"+CPU+p[0]+"\t";
            data.append(prefix+"scaling_driver\t"+driver+"\n"+prefix+"related_cpus\t"+p[0]+"\n"
                    +prefix+"scaling_governor\tschedutil\n"+prefix+"cpuinfo_min_freq\t364800\n"
                    +prefix+"cpuinfo_max_freq\t3052800\n"+prefix+"scaling_min_freq\t"+p[1]+"\n"
                    +prefix+"scaling_max_freq\t"+p[2]+"\n"+prefix+"scaling_available_frequencies\t364800 480000 672000 1190400 1497600 1804800 2112000 2438400 3052800\n");
        }
        HardwareSnapshot raw=HardwareSnapshot.parse(data.toString());
        return raw.loadedPage(HardwareSnapshot.Page.CPU,raw);
    }
    private static RootController.BatchItem bound(int id,String side,int target){
        return new RootController.BatchItem(CPU+id+"/scaling_"+side+"_freq",side,Integer.toString(target),null);
    }
    @Test public void honorBoostAndReleasePreserveTargetsAcrossPolicies(){
        int[][] normal={{7,480000,2112000},{2,614400,2131200},{0,672000,1804800},{5,499200,2131200}};
        int[][] boost={{7,1363200,3052800},{2,1497600,2956800},{0,1344000,2035200},{5,1497600,2956800}};
        int[][] release={{7,480000,2438400},{2,614400,2956800},{0,672000,2035200},{5,499200,2899200}};
        for(String driver:new String[]{"qcom-cpufreq-hw","cpufreq-dt","mtk-cpufreq"}){
            java.util.List<RootController.BatchItem> selected=new java.util.ArrayList<>();
            for(int[] p:normal){
                selected.add(bound(p[0],"min",672000));
                selected.add(bound(p[0],"max",1804800));
            }
            for(int[][] live:new int[][][]{boost,release}){
                java.util.List<RootController.BatchItem> plan=ProfilePlanner.replanManualCpu(
                        policies(driver,live==boost?normal:boost),policies(driver,live),selected);
                assertNotNull(plan);
                for(int i=0;i<8;i++){
                    assertEquals(selected.get(i).key,plan.get(i).key);
                    assertEquals(selected.get(i).requested,plan.get(i).requested);
                }
            }
        }
    }

    @Test public void rangeMovesReorderOnlyTheSelectedPair(){
        HardwareSnapshot old=policies("driver",new int[][]{{7,480000,3052800}});
        HardwareSnapshot low=policies("driver",new int[][]{{7,480000,1190400}});
        HardwareSnapshot high=policies("driver",new int[][]{{7,2112000,3052800}});
        RootController.BatchItem min=bound(7,"min",1497600),max=bound(7,"max",1804800);
        assertEquals(max.key,ProfilePlanner.replanManualCpu(old,low,java.util.Arrays.asList(min,max)).get(0).key);
        assertEquals(min.key,ProfilePlanner.replanManualCpu(old,high,java.util.Arrays.asList(max,min)).get(0).key);
        assertNull(ProfilePlanner.replanManualCpu(old,high,java.util.Arrays.asList(max)));
        assertNull(ProfilePlanner.replanManualCpu(old,low,java.util.Arrays.asList(min)));
        assertNull(ProfilePlanner.replanManualCpu(old,low,java.util.Arrays.asList(bound(7,"max",1700000))));
        assertNull(ProfilePlanner.replanManualCpu(old,policies("other",new int[][]{{7,480000,1190400}}),
                java.util.Arrays.asList(min,max)));
    }

    @Test public void unchangedFloorStillAllowsSupportedMaximum(){
        for(String driver:new String[]{"qcom-cpufreq-hw","mtk-cpufreq","cpufreq-dt"}){
            HardwareSnapshot live=policies(driver,new int[][]{{0,672000,1804800}});
            java.util.Set<String> floor=java.util.Collections.singleton(bound(0,"min",364800).key);
            assertNull(ProfilePlanner.manualDependencyReason(live,bound(0,"max",1190400),floor));
            assertNull(ProfilePlanner.manualDependencyReason(live,bound(0,"max",672000),floor));
            assertEquals("below effective MIN 672000 kHz",
                    ProfilePlanner.manualDependencyReason(live,bound(0,"max",480000),floor));
            assertNotNull(ProfilePlanner.manualDependencyReason(live,bound(0,"max",1234000),floor));
            assertNotNull(ProfilePlanner.manualDependencyReason(null,bound(0,"max",1190400),floor));
            assertTrue(PendingCpuBatch.defer(bound(0,"max",1190400).key,floor));
        }
    }

    @Test public void unchangedCeilingStillAllowsSupportedMinimumButKeepsOtherDependencies(){
        HardwareSnapshot live=policies("driver",new int[][]{{7,480000,1497600}});
        java.util.Set<String> ceiling=java.util.Collections.singleton(bound(7,"max",2112000).key);
        assertNull(ProfilePlanner.manualDependencyReason(live,bound(7,"min",1190400),ceiling));
        assertEquals("above effective MAX 1497600 kHz",
                ProfilePlanner.manualDependencyReason(live,bound(7,"min",1804800),ceiling));
        assertNotNull(ProfilePlanner.manualDependencyReason(live,new RootController.BatchItem(
                CPU+"7/scaling_governor","Governor","performance",null),ceiling));
        assertNull(ProfilePlanner.manualDependencyReason(live,bound(0,"max",1804800),ceiling));
    }

    @Test public void constraintCountsSeparateAttemptsFromSkippedSteps(){
        assertTrue(RootController.constraintSummary(1,0).contains("Dependent settings skipped: 0"));
        assertTrue(RootController.constraintSummary(2,3).contains("CPU limits unchanged: 2"));
    }

    private CpuLimitTransaction.Result heldLimit(boolean accepted,CpuLimitTransaction.Limit side){
        return CpuLimitTransaction.run(new CpuLimitTransaction.Io(){
            public String read(String path){
                if(path.endsWith("/cpuinfo_min_freq"))return "364800";
                if(path.endsWith("/cpuinfo_max_freq"))return "2035200";
                if(path.endsWith("/scaling_available_frequencies"))return "364800 672000 1574400 1804800 2035200";
                if(path.endsWith("/scaling_min_freq"))return "672000";
                if(path.endsWith("/scaling_max_freq"))return "1804800";
                return null;
            }
            public boolean write(String path,long value){return accepted;}
        },0,side,side==CpuLimitTransaction.Limit.MIN?672000:1804800,
                side==CpuLimitTransaction.Limit.MIN?364800:1574400,false);
    }

    @Test public void recentWarningMatchesPolicySideAndExactTargetOnly(){
        for(String driver:new String[]{"qcom-cpufreq-hw","cpufreq-dt","mtk-cpufreq"}){
            HardwareSnapshot live=policies(driver,new int[][]{{0,672000,1804800}});
            CpuConstraintNotes notes=new CpuConstraintNotes();
            String key=CPU+"0/scaling_min_freq";
            String message=notes.record(live,key,heldLimit(true,CpuLimitTransaction.Limit.MIN),0);
            assertTrue(message.contains("364.8 MHz"));
            assertTrue(message.contains("672 MHz"));
            assertNull(notes.warning(live,CPU+"2/scaling_min_freq","364800",1));
            assertNull(notes.warning(live,CPU+"0/scaling_max_freq","364800",1));
            assertNull(notes.warning(live,key,"556800",1));
            assertTrue(notes.warning(live,key,"364800",1).contains("temporary"));
            assertNull(notes.warning(live,key,"364800",CpuConstraintNotes.WINDOW_MS));
        }
    }

    @Test public void rejectedCommandAndInconsistentRefreshNeverImplyConstraint(){
        CpuConstraintNotes notes=new CpuConstraintNotes();
        HardwareSnapshot live=policies("driver",new int[][]{{0,672000,1804800}});
        String key=CPU+"0/scaling_max_freq";
        assertNull(notes.record(live,key,heldLimit(false,CpuLimitTransaction.Limit.MAX),0));
        assertNull(notes.record(policies("driver",new int[][]{{0,480000,1804800}}),
                key,heldLimit(true,CpuLimitTransaction.Limit.MAX),0));
        assertNull(notes.warning(live,key,"1574400",1));
    }

    @Test public void observedSuccessAndDriverReplacementClearRecentWarning(){
        CpuConstraintNotes notes=new CpuConstraintNotes();
        HardwareSnapshot live=policies("driver",new int[][]{{0,672000,1804800}});
        String key=CPU+"0/scaling_max_freq";
        for(HardwareSnapshot changed:new HardwareSnapshot[]{policies("other",new int[][]{{0,672000,1804800}}),
                policies("driver",new int[][]{{0,672000,1574400}})}){
            assertNotNull(notes.record(live,key,heldLimit(true,CpuLimitTransaction.Limit.MAX),0));
            assertNotNull(notes.warning(live,key,"1574400",1));
            assertNull(notes.warning(changed,key,"1574400",2));
            assertNull(notes.warning(live,key,"1574400",3));
        }
    }
}
