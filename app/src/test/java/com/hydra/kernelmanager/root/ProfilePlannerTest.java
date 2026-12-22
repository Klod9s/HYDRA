// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ProfilePlannerTest {
    private static final String VM="/proc/sys/vm";
    private static final String SWAP=VM+"/swappiness";
    private static HardwareSnapshot memory() {
        return HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.MEMORY,HardwareSnapshot.parse(
                "MEM\t"+VM+"\tswappiness\t60\n"+
                "MEM\t"+VM+"\tswappiness_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_ratio\t20\n"+
                "MEM\t"+VM+"\tdirty_background_ratio\t10\n"+
                "MEM\t"+VM+"\tdirty_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_background_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_ratio_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_background_ratio_writable\tyes\n"));
    }
    @Test public void capturesOnlyLoadedEligibleValues() {
        assertTrue(ProfilePlanner.capture(HardwareSnapshot.empty()).isEmpty());
        Map<String,String> values=ProfilePlanner.capture(memory());
        assertEquals("60",values.get(SWAP));
        assertEquals(3,values.size());
    }
    @Test public void launchRequiresAllSettingsAndTheirCompanions() {
        Map<String,String> values=new LinkedHashMap<>();
        values.put(SWAP,"60");
        values.put(VM+"/dirty_ratio","20");
        TuningProfile p=TuningProfile.create("Game","onyx",values);
        Map<String,String> expected=ProfilePlanner.launchExpected(memory(),p);
        assertNotNull(expected);
        assertEquals("60",expected.get(SWAP));
        assertEquals("20",expected.get(VM+"/dirty_ratio"));
        assertEquals("10",expected.get(VM+"/dirty_background_ratio"));
        assertEquals("0",expected.get(VM+"/dirty_bytes"));
        assertEquals("0",expected.get(VM+"/dirty_background_bytes"));
        values.put(SWAP,"100");
        assertNull(ProfilePlanner.launchExpected(memory(),TuningProfile.create("Game","onyx",values)));
        assertNull(ProfilePlanner.launchExpected(HardwareSnapshot.empty(),p));
    }
    @Test public void captureRespectsExplicitCategorySelection() {
        HardwareSnapshot snapshot=memory();
        assertEquals(3,ProfilePlanner.capture(snapshot,EnumSet.of(HardwareSnapshot.Page.MEMORY)).size());
        assertTrue(ProfilePlanner.capture(snapshot,EnumSet.of(HardwareSnapshot.Page.CPU)).isEmpty());
        assertTrue(ProfilePlanner.capture(snapshot,EnumSet.noneOf(HardwareSnapshot.Page.class)).isEmpty());
    }
    @Test public void distinguishesChangesAlreadySetAndBlocked() {
        Map<String,String> values=new LinkedHashMap<>();
        values.put(SWAP,"100");
        values.put(VM+"/dirty_ratio","20");
        values.put(VM+"/dirty_background_ratio","30");
        values.put("/dev/cpuset/restricted/cpus","7");
        ProfilePlanner.Review r=ProfilePlanner.review(memory(),TuningProfile.create("Gaming","onyx",values));
        assertEquals(1,r.changes.size());
        assertEquals(SWAP,r.changes.get(0).key);
        assertEquals("100",r.changes.get(0).requested);
        assertEquals(Collections.singletonList(VM+"/dirty_ratio"),r.unchanged);
        assertEquals(2,r.blocked.size());
    }

    private static final String CPU="/sys/devices/system/cpu/cpufreq/policy0";
    private static HardwareSnapshot cpu(long min,long max) {
        return HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,HardwareSnapshot.parse(
                "CPU\t"+CPU+"\tcpuinfo_min_freq\t480000\n"+
                "CPU\t"+CPU+"\tcpuinfo_max_freq\t3206400\n"+
                "CPU\t"+CPU+"\tscaling_min_freq\t"+min+"\n"+
                "CPU\t"+CPU+"\tscaling_max_freq\t"+max+"\n"+
                "CPU\t"+CPU+"\tscaling_available_frequencies\t480000 633600 2054400 2956800\n"));
    }
    private static TuningProfile pair(long min,long max,boolean maxFirst) {
        Map<String,String> values=new LinkedHashMap<>();
        if(maxFirst)values.put(CPU+"/scaling_max_freq",Long.toString(max));
        values.put(CPU+"/scaling_min_freq",Long.toString(min));
        values.put(CPU+"/scaling_max_freq",Long.toString(max));
        return TuningProfile.create("Test","onyx",values);
    }
    @Test public void lowerDisjointRangeMinFirst() {
        ProfilePlanner.Review r=ProfilePlanner.review(cpu(2054400,2956800),pair(480000,633600,true));
        assertTrue(r.blocked.isEmpty());
        assertEquals(2,r.changes.size());
        assertEquals(CPU+"/scaling_min_freq",r.changes.get(0).key);
        assertEquals(CPU+"/scaling_max_freq",r.changes.get(1).key);
    }
    @Test public void raiseDisjointRangeMaxFirst() {
        ProfilePlanner.Review r=ProfilePlanner.review(cpu(480000,633600),pair(2054400,2956800,false));
        assertTrue(r.blocked.isEmpty());
        assertEquals(2,r.changes.size());
        assertEquals(CPU+"/scaling_max_freq",r.changes.get(0).key);
        assertEquals(CPU+"/scaling_min_freq",r.changes.get(1).key);
    }
    @Test public void rejectsInvertedOrUnsupportedPair() {
        assertEquals(2,ProfilePlanner.review(cpu(480000,633600),pair(2956800,2054400,false)).blocked.size());
        ProfilePlanner.Review r=ProfilePlanner.review(cpu(2054400,2956800),pair(500000,633600,false));
        assertEquals(2,r.blocked.size());
        assertTrue(r.changes.isEmpty());
    }
    @Test public void loneLimitStillUsesLiveOpposite() {
        TuningProfile p=TuningProfile.create("Test","onyx",Collections.singletonMap(CPU+"/scaling_max_freq","633600"));
        ProfilePlanner.Review r=ProfilePlanner.review(cpu(2054400,2956800),p);
        assertEquals(1,r.blocked.size());
        assertTrue(r.changes.isEmpty());
    }

    @Test public void automaticLoneCpuFloorReductionDoesNotDelayIndependentMemory(){
        HardwareSnapshot s=cpu(2054400,2956800).loadedPage(HardwareSnapshot.Page.MEMORY,memory());
        Map<String,String> values=new LinkedHashMap<>();
        values.put(CPU+"/scaling_min_freq","633600");
        values.put(SWAP,"100");
        TuningProfile p=TuningProfile.create("Gaming","onyx",values);
        ProfilePlanner.Review r=ProfilePlanner.reviewAutomatic(s,p);
        assertTrue(r.blocked.isEmpty());
        assertEquals(2,r.changes.size());
        assertEquals(SWAP,r.changes.get(0).key);
        assertEquals(CPU+"/scaling_min_freq",r.changes.get(1).key);
        assertEquals(CPU+"/scaling_min_freq",ProfilePlanner.review(s,p).changes.get(0).key);
    }
    @Test public void automaticPairedRangeRetainsDependencyOrder(){
        HardwareSnapshot s=cpu(2054400,2956800).loadedPage(HardwareSnapshot.Page.MEMORY,memory());
        Map<String,String> values=new LinkedHashMap<>(pair(480000,633600,true).values);
        values.put(SWAP,"100");
        ProfilePlanner.Review r=ProfilePlanner.reviewAutomatic(s,TuningProfile.create("Gaming","onyx",values));
        assertTrue(r.blocked.isEmpty());
        assertEquals(3,r.changes.size());
        assertEquals(CPU+"/scaling_min_freq",r.changes.get(0).key);
        assertEquals(CPU+"/scaling_max_freq",r.changes.get(1).key);
        assertEquals(SWAP,r.changes.get(2).key);
    }

    @Test public void automaticLaunchReadbackRetainsRequestedCpuPairAfterDrift(){
        HardwareSnapshot s=cpu(2054400,2956800);
        TuningProfile p=pair(633600,2956800,false);
        assertNull(ProfilePlanner.launchExpected(s,p));
        Map<String,String> expected=ProfilePlanner.launchExpected(s,p,true);
        assertNotNull(expected);
        assertEquals("633600",expected.get(CPU+"/scaling_min_freq"));
        assertEquals("2956800",expected.get(CPU+"/scaling_max_freq"));
    }
    @Test public void automaticLaunchCanVerifyDisjointCpuPairWithoutWriting(){
        HardwareSnapshot s=cpu(2054400,2956800);
        Map<String,String> expected=ProfilePlanner.launchExpected(s,pair(480000,633600,true),true);
        assertNotNull(expected);
        assertEquals("480000",expected.get(CPU+"/scaling_min_freq"));
        assertEquals("633600",expected.get(CPU+"/scaling_max_freq"));
        assertNull(ProfilePlanner.launchExpected(s,pair(500000,633600,true),true));
        assertNull(ProfilePlanner.launchExpected(s,pair(2956800,633600,true),true));
    }
    @Test public void automaticLaunchDoesNotRelaxNonCpuMismatches(){
        HardwareSnapshot s=cpu(2054400,2956800).loadedPage(HardwareSnapshot.Page.MEMORY,memory());
        Map<String,String> values=new LinkedHashMap<>(pair(633600,2956800,false).values);
        values.put(SWAP,"100");
        assertNull(ProfilePlanner.launchExpected(s,TuningProfile.create("Game","onyx",values),true));
    }

    private static HardwareSnapshot gpu(String min,String max,String table,boolean writable){
        String path=GpuLimitTransaction.PATH;
        return HardwareSnapshot.parse("GPU\t"+path+"\tmin_freq\t"+min+"\n"+
                "GPU\t"+path+"\tmax_freq\t"+max+"\n"+
                "GPU\t"+path+"\tavailable_frequencies\t"+table+"\n"+
                "GPU\t"+path+"\tmin_freq_writable\t"+(writable?"yes":"no")+"\n"+
                "GPU\t"+path+"\tmax_freq_writable\tyes\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t"+max+"\n");
    }
    @Test public void automaticUnchangedGpuMinimumWithOnlyOneChoiceDoesNotBlock(){
        String key=GpuLimitTransaction.PATH+"/min_freq";
        HardwareSnapshot s=gpu("264000000","264000000","264000000 400000000 600000000",true);
        TuningProfile p=TuningProfile.create("Browser","onyx",Collections.singletonMap(key,"264000000"));
        ProfilePlanner.Review r=ProfilePlanner.reviewAutomatic(s,p);
        assertTrue(r.blocked.isEmpty());
        assertTrue(r.changes.isEmpty());
        assertEquals(Collections.singletonList(key),r.unchanged);
        Map<String,String> expected=ProfilePlanner.launchExpected(s,p,true);
        assertNotNull(expected);
        assertEquals("264000000",expected.get(GpuLimitTransaction.PATH+"/max_freq"));
        assertFalse(ProfilePlanner.capture(s).containsKey(key));
    }
    @Test public void automaticUnchangedReadOnlyGpuLimitCanBeVerifiedButNotChanged(){
        String key=GpuLimitTransaction.PATH+"/min_freq";
        HardwareSnapshot s=gpu("264000000","600000000","264000000 400000000 600000000",false);
        TuningProfile same=TuningProfile.create("Normal","onyx",Collections.singletonMap(key,"264000000"));
        assertEquals(Collections.singletonList(key),ProfilePlanner.reviewAutomatic(s,same).unchanged);
        assertNotNull(ProfilePlanner.launchExpected(s,same,true));
        TuningProfile different=TuningProfile.create("Game","onyx",Collections.singletonMap(key,"400000000"));
        assertEquals(Collections.singletonList(key),ProfilePlanner.reviewAutomatic(s,different).blocked);
        assertNull(ProfilePlanner.launchExpected(s,different,true));
        HardwareSnapshot incomplete=gpu("264000000","600000000","Unavailable",false);
        assertEquals(Collections.singletonList(key),ProfilePlanner.reviewAutomatic(incomplete,same).blocked);
        assertNull(ProfilePlanner.launchExpected(incomplete,same,true));
    }
    @Test public void automaticAndManualPlannerAcceptListedTargetFromUnlistedLiveLimit(){
        HardwareSnapshot s=cpu(633600,3168000);
        TuningProfile p=pair(633600,2054400,false);
        assertTrue(ProfilePlanner.reviewAutomatic(s,p).blocked.isEmpty());
        assertEquals(1,ProfilePlanner.review(s,p).changes.size());
        assertNotNull(ProfilePlanner.launchExpected(s,p,true));
        assertEquals(CPU+"/scaling_max_freq",ProfilePlanner.unrestorableCpuBaseline(s,pair(633600,3168000,false)));
        assertNull(ProfilePlanner.unrestorableCpuBaseline(s,p));
        assertNull(ProfilePlanner.unrestorableCpuBaseline(cpu(2054400,2956800),pair(480000,633600,false)));
        assertFalse(ProfilePlanner.capture(s).containsKey(CPU+"/scaling_max_freq"));
    }

    @Test public void normalBoostBaselineRemainsRestorableOnlyWhileEnabled(){
        HardwareSnapshot base=cpu(633600,3168000);
        HardwareSnapshot fresh=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,HardwareSnapshot.parse(
                "CPU\t"+CPU+"\tcpuinfo_min_freq\t480000\n"+
                "CPU\t"+CPU+"\tcpuinfo_max_freq\t3206400\n"+
                "CPU\t"+CPU+"\tscaling_min_freq\t633600\n"+
                "CPU\t"+CPU+"\tscaling_max_freq\t3168000\n"+
                "CPU\t"+CPU+"\tscaling_available_frequencies\t480000 633600 2054400 2956800\n"+
                "CPU\t"+CPU+"\tscaling_boost_frequencies\t3014400 3168000 3206400\n"+
                "CPU\t"+CPU+"\tboost\t1\nCPU\t"+CPU+"\tglobal_boost\t1\n"));
        TuningProfile normal=pair(633600,3168000,false);
        assertNull(ProfilePlanner.unrestorableCpuBaseline(fresh,normal));
        assertTrue(ProfilePlanner.reviewAutomatic(fresh,normal).blocked.isEmpty());
        assertEquals("3168000",ProfilePlanner.capture(fresh).get(CPU+"/scaling_max_freq"));
        HardwareSnapshot disabled=fresh.withLiveFields(Collections.singletonMap(CPU+"/boost","0"));
        assertEquals(CPU+"/scaling_max_freq",ProfilePlanner.unrestorableCpuBaseline(disabled,normal));
        assertTrue(ProfilePlanner.reviewAutomatic(disabled,pair(633600,2054400,false)).blocked.isEmpty());
        assertNotNull(ProfilePlanner.unrestorableCpuBaseline(base,normal));
    }


    @Test public void auditDirtyRatiosPlanBothDisjointDirections(){
        String lower=VM+"/dirty_background_ratio",upper=VM+"/dirty_ratio";
        Map<String,String> values=new LinkedHashMap<>();
        values.put(lower,"30");values.put(upper,"40");
        ProfilePlanner.Review raise=ProfilePlanner.review(memory(),TuningProfile.create("Raise","onyx",values));
        assertTrue(raise.blocked.toString(),raise.blocked.isEmpty());
        assertEquals(2,raise.changes.size());
        assertEquals(upper,raise.changes.get(0).key);
        assertEquals(lower,raise.changes.get(1).key);
        values.put(lower,"4");values.put(upper,"8");
        ProfilePlanner.Review lowerRange=ProfilePlanner.review(memory(),TuningProfile.create("Lower","onyx",values));
        assertTrue(lowerRange.blocked.toString(),lowerRange.blocked.isEmpty());
        assertEquals(2,lowerRange.changes.size());
        assertEquals(lower,lowerRange.changes.get(0).key);
        assertEquals(upper,lowerRange.changes.get(1).key);
    }
    @Test public void auditGpuPlanOrdersDisjointRanges(){
        String lo=GpuLimitTransaction.PATH+"/min_freq",hi=GpuLimitTransaction.PATH+"/max_freq";
        String table="264000000 400000000 600000000 800000000";
        Map<String,String> values=new LinkedHashMap<>();
        values.put(lo,"600000000");values.put(hi,"800000000");
        ProfilePlanner.Review raise=ProfilePlanner.review(gpu("264000000","400000000",table,true),TuningProfile.create("Raise GPU","onyx",values));
        assertTrue(raise.blocked.toString(),raise.blocked.isEmpty());
        assertEquals(2,raise.changes.size());
        assertEquals(hi,raise.changes.get(0).key);
        assertEquals(lo,raise.changes.get(1).key);
        values.put(lo,"264000000");values.put(hi,"400000000");
        ProfilePlanner.Review lower=ProfilePlanner.review(gpu("600000000","800000000",table,true),TuningProfile.create("Lower GPU","onyx",values));
        assertTrue(lower.blocked.toString(),lower.blocked.isEmpty());
        assertEquals(2,lower.changes.size());
        assertEquals(lo,lower.changes.get(0).key);
        assertEquals(hi,lower.changes.get(1).key);
    }

    private static RootController.BatchItem restoreItem(String key,String value){
        return new RootController.BatchItem(key,key,value,(controller,snapshot)->{
            throw new AssertionError("Selection validation must never dispatch writes");
        });
    }
    private static void assertRestoreDependency(HardwareSnapshot s,RootController.BatchItem prerequisite,RootController.BatchItem dependent){
        assertTrue(RootController.restoreSelectionCompatible(s,Arrays.asList(prerequisite,dependent)));
        assertTrue(RootController.restoreSelectionCompatible(s,Collections.singletonList(prerequisite)));
        assertFalse(RootController.restoreSelectionCompatible(s,Collections.singletonList(dependent)));
        assertFalse(RootController.restoreSelectionCompatible(s,Arrays.asList(dependent,prerequisite)));
    }
    @Test public void restoreSelectionRequiresCpuPrerequisiteInBothDirections(){
        assertRestoreDependency(cpu(480000,633600),
                restoreItem(CPU+"/scaling_max_freq","2956800"),restoreItem(CPU+"/scaling_min_freq","2054400"));
        assertRestoreDependency(cpu(2054400,2956800),
                restoreItem(CPU+"/scaling_min_freq","480000"),restoreItem(CPU+"/scaling_max_freq","633600"));
    }
    @Test public void restoreSelectionRequiresGpuPrerequisiteInBothDirections(){
        String lo=GpuLimitTransaction.PATH+"/min_freq",hi=GpuLimitTransaction.PATH+"/max_freq";
        String steps="264000000 400000000 600000000 800000000";
        assertRestoreDependency(gpu("264000000","400000000",steps,true),
                restoreItem(hi,"800000000"),restoreItem(lo,"600000000"));
        assertRestoreDependency(gpu("600000000","800000000",steps,true),
                restoreItem(lo,"264000000"),restoreItem(hi,"400000000"));
    }
    @Test public void restoreSelectionRequiresDirtyRatioPrerequisiteAndStrictBound(){
        String lo=VM+"/dirty_background_ratio",hi=VM+"/dirty_ratio";
        assertRestoreDependency(memory(),restoreItem(hi,"40"),restoreItem(lo,"30"));
        assertRestoreDependency(memory(),restoreItem(lo,"4"),restoreItem(hi,"8"));
        assertFalse(RootController.restoreSelectionCompatible(memory(),Collections.singletonList(restoreItem(lo,"20"))));
        assertTrue(RootController.restoreSelectionCompatible(memory(),Collections.singletonList(restoreItem(SWAP,"100"))));
    }
    @Test public void restoreSelectionUnderstandsUnlimitedClampAndRejectsMissingCompanion(){
        String p="/dev/cpuctl/top-app",lo=p+"/cpu.uclamp.min",hi=p+"/cpu.uclamp.max";
        HardwareSnapshot limited=HardwareSnapshot.parse("SCHED\t"+p+"\tcpu.uclamp.min\t10.00\n"
                +"SCHED\t"+p+"\tcpu.uclamp.max\t20.00\n");
        assertRestoreDependency(limited,restoreItem(hi,"max"),restoreItem(lo,"60.00"));
        HardwareSnapshot raised=HardwareSnapshot.parse("SCHED\t"+p+"\tcpu.uclamp.min\t60.00\n"
                +"SCHED\t"+p+"\tcpu.uclamp.max\tmax\n");
        assertRestoreDependency(raised,restoreItem(lo,"10.00"),restoreItem(hi,"20.00"));
        assertFalse(RootController.restoreSelectionCompatible(HardwareSnapshot.empty(),Collections.singletonList(restoreItem(lo,"10.00"))));
    }
    @Test public void restoreSelectionAllowsIndependentAndEmptySelectionsButRejectsDuplicateSteps(){
        RootController.BatchItem a=restoreItem(CPU+"/scaling_min_freq","633600");
        RootController.BatchItem b=restoreItem(CPU+"/scaling_max_freq","2054400");
        HardwareSnapshot s=cpu(480000,2956800);
        assertTrue(RootController.restoreSelectionCompatible(s,Collections.emptyList()));
        assertTrue(RootController.restoreSelectionCompatible(s,Collections.singletonList(a)));
        assertTrue(RootController.restoreSelectionCompatible(s,Collections.singletonList(b)));
        assertTrue(RootController.restoreSelectionCompatible(s,Arrays.asList(b,a)));
        assertFalse(RootController.restoreSelectionCompatible(s,Arrays.asList(a,a)));
    }

    @Test public void conflictingStagedLimitsFailBeforeAnyWriteInEitherOrder(){
        HardwareSnapshot s=cpu(480000,2956800);
        RootController.BatchItem min=restoreItem(CPU+"/scaling_min_freq","2054400");
        RootController.BatchItem max=restoreItem(CPU+"/scaling_max_freq","633600");
        assertTrue(RootController.restoreSelectionCompatible(s,List.of(min)));
        assertTrue(RootController.restoreSelectionCompatible(s,List.of(max)));
        assertFalse(RootController.restoreSelectionCompatible(s,List.of(min,max)));
        assertFalse(RootController.restoreSelectionCompatible(s,List.of(max,min)));
    }

    @Test public void unchangedWaltValueStillConflictsWithGovernorSwitch(){
        String g=CPU+"/scaling_governor",w=CPU+"/walt/hispeed_load";
        HardwareSnapshot s=HardwareSnapshot.parse("CPU\t"+CPU+"\tscaling_governor\twalt\n"+
                "CPU\t"+CPU+"\tscaling_available_governors\twalt performance\n"+
                "SCHED\t"+CPU+"/walt\thispeed_load\t80\nSCHED\t"+CPU+"/walt\thispeed_load_writable\tyes\n");
        TuningProfile conflict=TuningProfile.create("Game","onyx",Map.of(g,"performance",w,"80"));
        assertTrue(ProfilePlanner.reviewAutomatic(s,conflict).blocked.contains(w));
        assertTrue(ProfilePlanner.review(s,conflict).blocked.contains(w));
        assertFalse(ProfilePlanner.reviewAutomatic(s,conflict).unchanged.contains(w));
        assertFalse(RootController.restoreSelectionCompatible(s,List.of(restoreItem(w,"75"),restoreItem(g,"performance"))));
        assertFalse(RootController.restoreSelectionCompatible(s,List.of(restoreItem(g,"performance"),restoreItem(w,"75"))));
        assertTrue(RootController.restoreSelectionCompatible(s,List.of(restoreItem(w,"75"),restoreItem(g,"walt"))));
    }

    @Test public void manualReviewRechecksOnlySelectedDependencies(){
        HardwareSnapshot s=cpu(480000,633600).loadedPage(HardwareSnapshot.Page.MEMORY,memory());
        Map<String,String> values=new LinkedHashMap<>(pair(2054400,2956800,false).values);
        values.put(SWAP,"70");
        ProfilePlanner.Review review=ProfilePlanner.review(s,TuningProfile.create("Game","onyx",values));
        assertTrue(review.blocked.isEmpty());
        assertEquals(3,review.changes.size());
        assertNull(ProfilePlanner.selectionProblem(s,review.changes));
        List<RootController.BatchItem> selected=new ArrayList<>(review.changes);
        selected.removeIf(item->item.key.endsWith("/scaling_max_freq"));
        assertNotNull(ProfilePlanner.selectionProblem(s,selected));
        selected.removeIf(item->item.key.endsWith("/scaling_min_freq"));
        assertNull(ProfilePlanner.selectionProblem(s,selected));
    }
    @Test public void pinnedKgslLimitsCanBeReviewedWithoutOfferingAnImpossibleEdit(){
        String path=GpuLimitTransaction.PATH;
        for(String hz:new String[]{"264000000","600000000"}){
            HardwareSnapshot s=gpu(hz,hz,"264000000 400000000 600000000",true);
            String key=path+(hz.startsWith("2")?"/min_freq":"/max_freq");
            TuningProfile same=TuningProfile.create("Pinned","onyx",Collections.singletonMap(key,hz));
            assertEquals(Collections.singletonList(key),ProfilePlanner.review(s,same).unchanged);
            assertNotNull(ProfilePlanner.launchExpected(s,same));
            assertFalse(ProfilePlanner.capture(s).containsKey(key));
            TuningProfile changed=TuningProfile.create("Change","onyx",Collections.singletonMap(key,"400000000"));
            assertEquals(Collections.singletonList(key),ProfilePlanner.review(s,changed).blocked);
        }
    }

    @Test public void snapdragonStillUsesKgslFastPathAndRestoresWithoutGenericScope(){
        String key=GpuLimitTransaction.PATH+"/max_freq",table="264000000 400000000 600000000";
        HardwareSnapshot normal=gpu("264000000","600000000",table,true);
        HardwareSnapshot reduced=gpu("264000000","400000000",table,true);
        TuningProfile cap=TuningProfile.create("Game","onyx",Map.of(key,"400000000"));
        TuningProfile restore=TuningProfile.create("Normal","onyx",Map.of(key,"600000000"));
        assertTrue(ProfilePlanner.sameAutomaticScope(null,normal,cap));
        assertTrue(ProfileLiveNodes.forProfile(normal,cap).contains("/sys/class/kgsl/kgsl-3d0/max_gpuclk"));
        assertEquals(1,ProfilePlanner.reviewAutomatic(normal,cap).changes.size());
        assertEquals(1,ProfilePlanner.reviewAutomatic(reduced,restore).changes.size());
        assertEquals("264000000",ProfilePlanner.launchExpected(reduced,cap,true).get(GpuLimitTransaction.PATH+"/min_freq"));
    }

    private static HardwareSnapshot restrictedGpu(int max,int ceiling,int swap){
        return restrictedGpu(max,ceiling,swap,"200000000 400000000 600000000 800000000");
    }
    private static HardwareSnapshot restrictedGpu(int max,int ceiling,int swap,String steps){
        String p="GPU\t"+GpuLimitTransaction.PATH+"\t";
        return HardwareSnapshot.parse(p+"min_freq\t200000000\n"+p+"max_freq\t"+max+"000000\n"
                +p+"available_frequencies\t"+steps+"\n"
                +p+"min_freq_writable\tyes\n"+p+"max_freq_writable\tyes\n"
                +"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t"+ceiling+"000000\n"
                +"MEM\t"+VM+"\tswappiness\t"+swap+"\nMEM\t"+VM+"\tswappiness_writable\tyes\n");
    }

    @Test public void missingNormalStepBlocksAnotherAppAndOnlyRestoresIndependentValuesOnExit(){
        String key=GpuLimitTransaction.PATH+"/max_freq";
        TuningProfile normal=TuningProfile.create("Normal","onyx",Map.of(key,"800000000",SWAP,"60"));
        TuningProfile next=TuningProfile.create("Game B","onyx",Map.of(key,"200000000",SWAP,"120"));
        HardwareSnapshot active=restrictedGpu(400,600,100,"200000000 400000000 600000000");
        assertTrue(ProfilePlanner.reviewAutomatic(active,next).blocked.isEmpty());
        ProfilePlanner.Review entry=ProfilePlanner.reviewAppTransition(active,next,normal);
        assertEquals(List.of(key),entry.blocked);
        assertNull(entry.partialRestore);
        ProfilePlanner.Review exit=ProfilePlanner.reviewAppTransition(active,normal,normal);
        assertTrue(exit.blocked.isEmpty());
        assertEquals(Map.of(SWAP,"60"),exit.partialRestore.values);
        assertEquals(1,exit.changes.size());
        assertEquals(SWAP,exit.changes.get(0).key);
        assertEquals("60",exit.changes.get(0).requested);
        assertEquals(Map.of(SWAP,"60"),ProfilePlanner.launchExpected(
                restrictedGpu(400,600,60,"200000000 400000000 600000000"),exit.partialRestore,true));
        ProfilePlanner.Review recovered=ProfilePlanner.reviewAppTransition(restrictedGpu(400,400,100),normal,normal);
        assertTrue(recovered.blocked.isEmpty());
        assertNull(recovered.partialRestore);
        assertEquals(2,recovered.changes.size());
    }

    @Test public void missingKgslMinimumNeverPartiallyRestoresGpuOrAnUnrelatedBlockedSetting(){
        String min=GpuLimitTransaction.PATH+"/min_freq",max=GpuLimitTransaction.PATH+"/max_freq";
        HardwareSnapshot active=restrictedGpu(400,400,100,"200000000 400000000 800000000");
        TuningProfile normal=TuningProfile.create("Normal","onyx",Map.of(min,"600000000",max,"800000000",SWAP,"60"));
        ProfilePlanner.Review exit=ProfilePlanner.reviewAppTransition(active,normal,normal);
        assertEquals(min,exit.kgslRestriction);
        assertEquals(Map.of(SWAP,"60"),exit.partialRestore.values);
        assertEquals(1,exit.changes.size());
        assertEquals(SWAP,exit.changes.get(0).key);
        for(Map<String,String> values:List.of(Map.of(min,"600000000",max,"800000000"),
                Map.of(min,"600000000",max,"800000000",VM+"/dirty_ratio","20"))){
            TuningProfile unsafe=TuningProfile.create("Normal","onyx",values);
            ProfilePlanner.Review blocked=ProfilePlanner.reviewAppTransition(active,unsafe,unsafe);
            assertFalse(blocked.blocked.isEmpty());
            assertNull(blocked.partialRestore);
        }
    }

    @Test public void appCannotBorrowKgslLimitAboveAnIndependentReturnCeiling(){
        String key=GpuLimitTransaction.PATH+"/max_freq";
        TuningProfile normal=TuningProfile.create("Normal","onyx",Map.of(key,"800000000",SWAP,"60"));
        TuningProfile game=TuningProfile.create("Game","onyx",Map.of(key,"400000000",SWAP,"100"));
        HardwareSnapshot capped=restrictedGpu(800,600,60);
        ProfilePlanner.Review blocked=ProfilePlanner.reviewAppTransition(capped,game,normal);
        assertEquals(List.of(key),blocked.blocked);
        assertNull(blocked.partialRestore);
        // A one-shot boot profile never promises to restore a game baseline.
        assertTrue(ProfilePlanner.reviewAutomatic(capped,game).blocked.isEmpty());
        assertTrue(ProfilePlanner.reviewAppTransition(capped,normal,normal).blocked.isEmpty());
        assertEquals(2,ProfilePlanner.reviewAppTransition(restrictedGpu(800,800,60),game,normal).changes.size());
        ProfilePlanner.Review mirrored=ProfilePlanner.reviewAppTransition(restrictedGpu(400,400,100),normal,normal);
        assertTrue(mirrored.blocked.isEmpty());
        assertNull(mirrored.partialRestore);
        assertEquals(2,mirrored.changes.size());
    }

    @Test public void vendorCapDuringGameOnlyRestoresUnrelatedNormalSettings(){
        String key=GpuLimitTransaction.PATH+"/max_freq",min=GpuLimitTransaction.PATH+"/min_freq";
        TuningProfile normal=TuningProfile.create("Normal","onyx",Map.of(key,"800000000",min,"400000000",SWAP,"60"));
        HardwareSnapshot active=restrictedGpu(400,600,100);
        ProfilePlanner.Review restore=ProfilePlanner.reviewAppTransition(active,normal,normal);
        assertEquals(key,restore.kgslRestriction);
        assertTrue(restore.blocked.isEmpty());
        assertEquals(Map.of(SWAP,"60"),restore.partialRestore.values);
        assertEquals(1,restore.changes.size());
        assertEquals(SWAP,restore.changes.get(0).key);
        assertEquals("60",restore.changes.get(0).requested);
        assertEquals(3,normal.values.size());
        // Never partially apply a different app or claim a GPU-only restore succeeded.
        TuningProfile other=TuningProfile.create("Other","onyx",normal.values);
        assertNull(ProfilePlanner.reviewAppTransition(active,other,normal).partialRestore);
        TuningProfile gpuOnly=TuningProfile.create("Normal","onyx",Map.of(key,"800000000"));
        assertFalse(ProfilePlanner.reviewAppTransition(active,gpuOnly,gpuOnly).blocked.isEmpty());
        assertNull(ProfilePlanner.reviewAppTransition(active,gpuOnly,gpuOnly).partialRestore);
    }
}
