// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import com.hydra.kernelmanager.profiles.*;
import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.StandardGpuTransaction.Field.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;

public class StandardGpuTransactionTest {
    private static final String PATH="/sys/class/devfreq/13000000.mali";
    private static final String REAL="/sys/devices/platform/13000000.mali/devfreq/13000000.mali";
    private static final String TABLE="200000000 400000000 600000000 800000000";
    private static String row(String p,String k,String v){return "GPU\t"+p+"\t"+k+"\t"+v+"\n";}
    private static HardwareSnapshot snapshot(String min,String max,String governor,String driver,String real,String table,boolean writable){
        return snapshot(min,max,governor,driver,real,table,writable,"");
    }
    private static HardwareSnapshot snapshot(String min,String max,String governor,String driver,String real,String table,boolean writable,String reports){
        String w=writable?"yes":"no";
        return HardwareSnapshot.parse(row(PATH,"interface","devfreq")+row(PATH,"canonical_path",real)
                +row(PATH,"driver",driver)+row(PATH,"min_freq",min)+row(PATH,"max_freq",max)
                +row(PATH,"available_frequencies",table)+row(PATH,"governor",governor)
                +row(PATH,"available_governors","simple_ondemand performance powersave")
                +row(PATH,"min_freq_writable",w)+row(PATH,"max_freq_writable",w)+row(PATH,"governor_writable",w),reports);
    }
    private static HardwareSnapshot normal(){return snapshot("200000000","800000000","simple_ondemand","mali",REAL,TABLE,true);}
    private static class Fake implements StandardGpuTransaction.Io{
        final List<HardwareSnapshot> reads;
        int discoveries,writes,probes;
        String path,value;
        boolean writable=true,accepted=true,failWrite=false;
        Fake(HardwareSnapshot... reads){this.reads=Arrays.asList(reads);}
        public HardwareSnapshot discover() throws IOException{
            if(discoveries>=reads.size())throw new IOException("No further snapshot");
            return reads.get(discoveries++);
        }
        public boolean writable(String path){probes++;return writable;}
        public boolean write(String path,String value)throws IOException{
            writes++;this.path=path;this.value=value;
            if(failWrite)throw new IOException("Unknown write outcome");
            return accepted;
        }
    }
    @Test public void genericProfileReviewUsesExactEndpointAndRejectsIdentityDrift(){
        HardwareSnapshot a=normal();
        String key=PATH+"/max_freq";
        com.hydra.kernelmanager.profiles.TuningProfile profile=com.hydra.kernelmanager.profiles.TuningProfile.create(
                "Manual GPU","device",Collections.singletonMap(key,"600000000"));
        assertEquals("800000000",ProfilePlanner.capture(a).get(key));
        assertEquals(1,ProfilePlanner.review(a,profile).changes.size());
        assertEquals(1,ProfilePlanner.reviewAutomatic(a,profile).changes.size());
        assertNull(ProfileLiveNodes.forProfile(a,profile));
        assertFalse(StandardGpuTransaction.sameProfileScope(a,
                snapshot("200000000","800000000","simple_ondemand","mali_kbase",REAL,TABLE,true),PATH));
        assertFalse(StandardGpuTransaction.sameProfileScope(a,a,"/sys/class/devfreq/other"));
    }
    @Test public void validatesAndWritesOnlyTheCanonicalTypedLimit(){
        HardwareSnapshot a=normal(),b=snapshot("200000000","600000000","simple_ondemand","mali",REAL,TABLE,true);
        Fake io=new Fake(a,a,b);
        StandardGpuTransaction.Result r=StandardGpuTransaction.run(io,a,MAX,"600000000",false);
        assertEquals(APPLIED,r.status);assertEquals(1,io.writes);
        assertEquals(REAL+"/max_freq",io.path);assertEquals("600000000",io.value);
        assertEquals("800000000",r.original);assertEquals("600000000",r.observed);
    }
    @Test public void governorSwitchVerifiesUnchangedCompanionBounds(){
        HardwareSnapshot a=normal(),b=snapshot("200000000","800000000","performance","mali",REAL,TABLE,true);
        Fake io=new Fake(a,a,b);
        assertEquals(APPLIED,StandardGpuTransaction.run(io,a,GOVERNOR,"performance",false).status);
        assertEquals(REAL+"/governor",io.path);
        HardwareSnapshot changed=snapshot("400000000","800000000","performance","mali",REAL,TABLE,true);
        assertEquals(UNCERTAIN,StandardGpuTransaction.run(new Fake(a,a,changed),a,GOVERNOR,"performance",false).status);
    }
    @Test public void dryRunAndUnchangedPerformNoWrites(){
        HardwareSnapshot a=normal();Fake dry=new Fake(a,a),same=new Fake(a);
        assertEquals(READY,StandardGpuTransaction.run(dry,a,MIN,"400000000",true).status);
        assertEquals(UNCHANGED,StandardGpuTransaction.run(same,a,MAX,"800000000",false).status);
        assertEquals(0,dry.writes+same.writes);
    }
    @Test public void staleIdentityCompanionOrTableRejectBeforeWriting(){
        HardwareSnapshot a=normal();
        for(HardwareSnapshot b:new HardwareSnapshot[]{
                snapshot("200000000","800000000","simple_ondemand","mali_kbase",REAL,TABLE,true),
                snapshot("200000000","800000000","simple_ondemand","mali","/sys/devices/platform/14000000.mali/devfreq/14000000.mali",TABLE,true),
                snapshot("400000000","800000000","simple_ondemand","mali",REAL,TABLE,true),
                snapshot("200000000","800000000","simple_ondemand","mali",REAL,"200000000 600000000 800000000",true),
                snapshot("200000000","800000000","simple_ondemand","mali",REAL,TABLE,false)}){
            Fake io=new Fake(a,b);
            assertEquals(REJECTED,StandardGpuTransaction.run(io,a,MAX,"600000000",false).status);
            assertEquals(0,io.writes);
        }
    }
    @Test public void invalidUnitsBoundsAndCommandsAreRejected(){
        HardwareSnapshot a=normal();
        for(String requested:new String[]{"0","-1","600000001","900000000","600000000;echo",""}){
            Fake io=new Fake();
            assertEquals(REJECTED,StandardGpuTransaction.run(io,a,MAX,requested,false).status);
            assertEquals(0,io.discoveries);assertEquals(0,io.writes);
        }
        HardwareSnapshot odd=snapshot("200000000","800000000","simple_ondemand","mali",REAL,"200000000 666666666 800000000",true);
        assertFalse(StandardGpuTransaction.choices(odd,MAX).contains("666666666"));
        HardwareSnapshot zero=snapshot("0","800000000","simple_ondemand","mali",REAL,TABLE,true);
        assertTrue(StandardGpuTransaction.choices(zero,MAX).isEmpty());
        HardwareSnapshot small=snapshot("200000","800000","simple_ondemand","mali",REAL,"200000 800000",true);
        assertTrue(StandardGpuTransaction.choices(small,MIN).isEmpty());
        assertEquals(REJECTED,StandardGpuTransaction.run(new Fake(),a,GOVERNOR,"performance;echo",false).status);
    }
    @Test public void acceptedButUnchangedAndExceptionsAreUncertainNotRetried(){
        HardwareSnapshot a=normal();Fake clamped=new Fake(a,a,a);
        assertEquals(UNCERTAIN,StandardGpuTransaction.run(clamped,a,MAX,"600000000",false).status);
        assertEquals(1,clamped.writes);
        Fake failed=new Fake(a,a);failed.failWrite=true;
        assertEquals(UNCERTAIN,StandardGpuTransaction.run(failed,a,MAX,"600000000",false).status);
        assertEquals(1,failed.writes);
        Fake rejected=new Fake(a,a,a);rejected.accepted=false;
        assertEquals(REJECTED,StandardGpuTransaction.run(rejected,a,MAX,"600000000",false).status);
        assertEquals(1,rejected.writes);
    }
    @Test public void unexpectedCompanionChangesNeverTriggerRollback(){
        HardwareSnapshot a=normal(),b=snapshot("400000000","600000000","simple_ondemand","mali",REAL,TABLE,true);
        Fake io=new Fake(a,a,b);
        assertEquals(UNCERTAIN,StandardGpuTransaction.run(io,a,MAX,"600000000",false).status);
        assertEquals(1,io.writes);
    }
    @Test public void ambiguousKgslOrUnwritableDevicesNeverReachWrite(){
        HardwareSnapshot a=normal();Fake io=new Fake(a);io.writable=false;
        assertEquals(REJECTED,StandardGpuTransaction.run(io,a,MAX,"600000000",false).status);
        assertEquals(0,io.writes);
        HardwareSnapshot kgsl=HardwareSnapshot.parse(row("/sys/class/kgsl/kgsl-3d0/devfreq","min_freq","200000000")
                +row("/sys/class/kgsl/kgsl-3d0/devfreq","max_freq","800000000")
                +row("/sys/class/kgsl/kgsl-3d0/devfreq","available_frequencies",TABLE)
                +row("/sys/class/kgsl/kgsl-3d0/devfreq","max_freq_writable","yes"));
        assertTrue(StandardGpuTransaction.choices(kgsl,MAX).isEmpty());
        assertEquals(REJECTED,StandardGpuTransaction.run(new Fake(),kgsl,MAX,"600000000",false).status);
    }

    @Test public void guardedTransportUsesOnlyCanonicalTypedNodesAndQuotedValues(){
        HardwareSnapshot a=normal();
        String command=StandardGpuTransaction.guardedWriteCommand(a,MAX,REAL+"/max_freq","600000000");
        assertTrue(command.contains("readlink -f '"+PATH+"'"));
        assertTrue(command.contains("readlink -f '"+REAL+"/max_freq'"));
        assertTrue(command.contains("test -w '"+REAL+"/max_freq'"));
        assertTrue(command.endsWith(" > '"+REAL+"/max_freq'"));
        assertTrue(command.contains("'600000000'"));
        String governor=StandardGpuTransaction.guardedWriteCommand(a,GOVERNOR,REAL+"/governor","performance");
        assertTrue(governor.endsWith(" > '"+REAL+"/governor'"));
        for(String path:new String[]{PATH+"/max_freq",REAL+"/min_freq",REAL+"/../max_freq","/proc/sys/vm/swappiness",null}){
            try{
                StandardGpuTransaction.guardedWriteCommand(a,MAX,path,"600000000");
                fail("Unexpected target accepted: "+path);
            }catch(IllegalArgumentException expected){}
        }
        for(String value:new String[]{"600000000;echo","600000000'","0",null}){
            try{
                StandardGpuTransaction.guardedWriteCommand(a,MAX,REAL+"/max_freq",value);
                fail("Unexpected value accepted: "+value);
            }catch(IllegalArgumentException expected){}
        }
    }
    @Test public void finalRefreshMustConfirmIdentityAndCompanionState(){
        HardwareSnapshot a=normal();
        HardwareSnapshot good=snapshot("200000000","600000000","simple_ondemand","mali",REAL,TABLE,true);
        assertTrue(StandardGpuTransaction.confirms(a,good,MAX,"600000000"));
        assertFalse(StandardGpuTransaction.confirms(a,good,MAX,"800000000"));
        assertFalse(StandardGpuTransaction.confirms(a,snapshot("400000000","600000000","simple_ondemand","mali",REAL,TABLE,true),MAX,"600000000"));
        assertFalse(StandardGpuTransaction.confirms(a,snapshot("200000000","600000000","simple_ondemand","mali_kbase",REAL,TABLE,true),MAX,"600000000"));
        assertFalse(StandardGpuTransaction.confirms(a,snapshot("200000000","600000000","performance","mali",REAL,TABLE,true),MAX,"600000000"));
        assertFalse(StandardGpuTransaction.confirms(a,null,MAX,"600000000"));
    }
    @Test public void missingGovernorEvidenceWithholdsAllExperimentalWrites(){
        HardwareSnapshot a=snapshot("200000000","800000000","Unavailable","mali",REAL,TABLE,true);
        for(StandardGpuTransaction.Field field:StandardGpuTransaction.Field.values())
            assertTrue(StandardGpuTransaction.choices(a,field).isEmpty());
        Fake io=new Fake();
        assertEquals(REJECTED,StandardGpuTransaction.run(io,a,MAX,"600000000",false).status);
        assertEquals(0,io.writes);
    }
    @Test public void draftCanMoveBothBoundsWithoutChangingLiveWriteChoices(){
        HardwareSnapshot low=snapshot("200000000","400000000","simple_ondemand","mali",REAL,TABLE,true);
        assertTrue(StandardGpuTransaction.draftChoices(low,MIN,800000000L).contains("600000000"));
        assertFalse(StandardGpuTransaction.choices(low,MIN).contains("600000000"));
        assertTrue(StandardGpuTransaction.draftChoices(low,MAX,600000000L).contains("800000000"));
        assertFalse(StandardGpuTransaction.draftChoices(low,MAX,600000000L).contains("400000000"));
        assertTrue(StandardGpuTransaction.choices(low,MAX,600000000L).isEmpty());
        assertTrue(StandardGpuTransaction.draftChoices(low,MAX,123456L).isEmpty());
    }

    private static TuningProfile limits(String max){
        return TuningProfile.create("Gaming","device",Map.of(PATH+"/max_freq",max));
    }
    @Test public void automaticLimitsRestoreActualNormalAndRequireFreshIdentity(){
        TuningProfile game=limits("600000000");
        AutoProfilePlan plan=AutoProfilePlan.fromBaseline(List.of(game),Map.of("com.game",game.id),
                "device","com.hydra.kernelmanager",ProfilePlanner.capture(normal()));
        HardwareSnapshot reduced=snapshot("200000000","600000000","simple_ondemand","mali",REAL,TABLE,true);
        assertEquals(game.values,plan.forPackage("com.game").values);
        assertEquals(limits("800000000").values,plan.forPackage(null).values);
        assertTrue(ProfilePlanner.sameAutomaticScope(normal(),reduced,game));
        assertTrue(BootProfileSettings.eligible(game));
        assertEquals(1,ProfilePlanner.reviewAutomatic(reduced,plan.fallback).changes.size());
        Fake io=new Fake(reduced,reduced,normal());
        assertEquals(APPLIED,StandardGpuTransaction.run(io,reduced,MAX,"800000000",false).status);
        assertEquals(REAL+"/max_freq",io.path);
        assertEquals(1,io.writes);
    }
    @Test public void restoreCannotFollowNewDriverTableGovernorAliasOrUnmanagedMinimum(){
        for(HardwareSnapshot other:List.of(
                snapshot("200000000","600000000","simple_ondemand","mali",REAL,TABLE,false),
                snapshot("200000000","600000000","simple_ondemand","mali_kbase",REAL,TABLE,true),
                snapshot("200000000","600000000","simple_ondemand","mali",REAL.replace("1300","1400"),TABLE,true),
                snapshot("200000000","600000000","simple_ondemand","mali",REAL,TABLE.replace(" 800000000",""),true),
                snapshot("200000000","600000000","performance","mali",REAL,TABLE,true),
                snapshot("400000000","600000000","simple_ondemand","mali",REAL,TABLE,true)))
            assertFalse(ProfilePlanner.sameAutomaticScope(normal(),other,limits("600000000")));
    }
    @Test public void genericPairsExpandFirstAndRestoreInReverse(){
        HardwareSnapshot low=snapshot("200000000","400000000","simple_ondemand","mali",REAL,TABLE,true);
        HardwareSnapshot high=snapshot("600000000","800000000","simple_ondemand","mali",REAL,TABLE,true);
        TuningProfile up=TuningProfile.create("Up","device",Map.of(PATH+"/min_freq","600000000",PATH+"/max_freq","800000000"));
        TuningProfile down=TuningProfile.create("Down","device",Map.of(PATH+"/min_freq","200000000",PATH+"/max_freq","400000000"));
        assertTrue(ProfilePlanner.sameAutomaticScope(low,high,up));
        ProfilePlanner.Review raise=ProfilePlanner.reviewAutomatic(low,up),lower=ProfilePlanner.reviewAutomatic(high,down);
        assertEquals(2,raise.changes.size());assertEquals(PATH+"/max_freq",raise.changes.get(0).key);
        assertEquals(2,lower.changes.size());assertEquals(PATH+"/min_freq",lower.changes.get(0).key);
    }
    @Test public void rejectUnrestorableBoundsAndAllowVerifiedGovernor(){
        HardwareSnapshot odd=snapshot("200000000","800000001","simple_ondemand","mali",REAL,TABLE.replace("800000000","800000001"),true);
        assertFalse(ProfilePlanner.reviewAutomatic(odd,limits("600000000")).blocked.isEmpty());
        TuningProfile gov=TuningProfile.create("Manual","device",Map.of(PATH+"/governor","performance"));
        assertEquals(1,ProfilePlanner.review(normal(),gov).changes.size());
        assertEquals(1,ProfilePlanner.reviewAutomatic(normal(),gov).changes.size());
        assertTrue(BootProfileSettings.eligible(gov));
        assertTrue(ProfilePlanner.sameAutomaticScope(normal(),normal(),gov));
        assertFalse(ProfilePlanner.sameAutomaticScope(normal(),snapshot("200000000","600000000","performance","mali",REAL,TABLE,true),gov));
    }
    @Test public void automaticLimitsNeedPositiveIdentityEvenWhenAliasMatches(){
        for(String driver:List.of("sgpu","exynos-amdgpu","mali_kbase","panthor","panfrost")){
            HardwareSnapshot s=snapshot("200000000","800000000","simple_ondemand",driver,REAL,TABLE,true);
            assertEquals(1,ProfilePlanner.reviewAutomatic(s,limits("400000000")).changes.size());
        }
        for(String driver:List.of("unknown","kgsl","adreno","kgsl-3d0")){
            HardwareSnapshot s=snapshot("200000000","800000000","simple_ondemand",driver,REAL,TABLE,true);
            assertEquals(1,ProfilePlanner.reviewAutomatic(s,limits("400000000")).blocked.size());
        }
    }

    @Test public void supportedDriverFamiliesVerifyLimitsAndRestore(){
        for(String driver:List.of("mali_kbase","panfrost","panthor","sgpu","exynos-amdgpu","amdgpu","pvrsrvkm")){
            String real="/sys/devices/platform/1234.gpu/devfreq/1234.gpu";
            HardwareSnapshot before=snapshot("200000000","800000000","simple_ondemand",driver,real,TABLE,true);
            HardwareSnapshot after=snapshot("200000000","600000000","simple_ondemand",driver,real,TABLE,true);
            assertTrue(StandardGpuTransaction.automaticLimit(before,PATH,MAX));
            assertEquals(APPLIED,StandardGpuTransaction.run(new Fake(before,before,after),before,MAX,"600000000",false).status);
            assertTrue(new StandardGpuTransaction.Undo(after,MAX,"800000000").available(after));
            assertEquals(APPLIED,StandardGpuTransaction.run(new Fake(after,after,before),after,MAX,"800000000",false).status);
        }
    }
    @Test public void undoOnlyOffersVerifiedReachableStepsOnTheSameSnapshot(){
        HardwareSnapshot s=normal();
        StandardGpuTransaction.Undo undo=new StandardGpuTransaction.Undo(s,MAX,"600000000");
        assertTrue(undo.available(s));
        assertFalse(undo.available(normal()));
        assertFalse(new StandardGpuTransaction.Undo(s,MIN,"123").available(s));
        assertFalse(new StandardGpuTransaction.Undo(s,MAX,"800000000").available(s));
        assertFalse(undo.available(null));
    }

    @Test public void vendorControlsNeverReachTransportOrProfileCapture(){
        for(String path:new String[]{"/proc/gpufreq/gpufreq_opp_max_freq","/proc/gpufreq/gpufreq_opp_freq",
                "/proc/gpufreqv2/limit_table","/proc/gpufreqv2/fix_target_opp_index",
                "/sys/kernel/ged/hal/custom_upbound_gpu_freq","/sys/kernel/ged/hal/custom_boost_gpu_freq"}){
            try{
                StandardGpuTransaction.guardedWriteCommand(normal(),MAX,path,"600000000");
                fail(path);
            }catch(IllegalArgumentException expected){}
            HardwareSnapshot vendor=HardwareSnapshot.parse(row(path,"interface","mediatek_proc")
                    +row(path,"max_freq_writable","yes")+row(path,"max_freq","800000000"));
            Fake io=new Fake();
            assertEquals(REJECTED,StandardGpuTransaction.run(io,vendor,MAX,"600000000",false).status);
            assertEquals(0,io.discoveries+io.probes+io.writes);
            assertFalse(ProfilePlanner.capture(vendor).containsKey(path));
        }
    }

    @Test public void randomizedSwitchesWithVendorReportsHaveBoundedIoAndNoFallback(){
        String[] drivers={"mali","mali_kbase","panfrost","panthor","sgpu","exynos-amdgpu","amdgpu","pvrsrvkm"};
        Random random=new Random(6895);
        for(int i=0;i<1000;i++){
            String driver=drivers[random.nextInt(drivers.length)];
            String reports=row("/proc/gpufreqv2","interface","mediatek_proc")
                    +row("/proc/gpufreqv2","gpu_working_opp_table_present","yes")
                    +row("/proc/gpufreqv2","gpu_working_opp_table_line_1","[00] freq: "+random.nextInt(1500000))
                    +row("/proc/gpufreq","interface","mediatek_proc");
            HardwareSnapshot before=snapshot("200000000","800000000","simple_ondemand",driver,REAL,TABLE,true,reports);
            HardwareSnapshot after=snapshot("200000000","600000000","simple_ondemand",driver,REAL,TABLE,true,reports);
            HardwareSnapshot missing=HardwareSnapshot.parse(reports);
            int mode=i%5;
            boolean restoring=mode==0;
            HardwareSnapshot start=restoring?after:before;
            String target=restoring?"800000000":"600000000";
            Fake io=new Fake(start,mode==2?missing:start,mode==3?start:restoring?before:after);
            io.failWrite=mode==4;
            assertTrue(StandardGpuTransaction.automaticLimit(start,PATH,MAX));
            StandardGpuTransaction.Result result=StandardGpuTransaction.run(io,start,MAX,target,false);
            assertEquals(mode<2?APPLIED:mode==2?REJECTED:UNCERTAIN,result.status);
            assertEquals(mode==2?0:1,io.writes);
            assertEquals(mode==2||mode==4?2:3,io.discoveries);
            assertEquals(1,io.probes);
            if(io.writes>0)assertEquals(REAL+"/max_freq",io.path);
        }
    }
}
