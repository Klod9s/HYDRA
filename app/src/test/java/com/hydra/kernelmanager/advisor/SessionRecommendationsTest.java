// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class SessionRecommendationsTest {
    private SessionStatistics pacingRun(int every,int late,boolean gap)throws IOException{
        return pacingRun(180,true,every,late,441,gap?55:-1);
    }
    private SessionStatistics pacingRun(int duration,boolean opening,int every,int late,int hitch,int gapAt)throws IOException{
        return pacingRun(duration,opening,every,late,hitch,gapAt,"");
    }
    private SessionStatistics pacingRun(int duration,boolean opening,int every,int late,int hitch,int gapAt,String extra)throws IOException{
        StringBuilder csv=new StringBuilder(META).append(HEADER.trim()).append(",Frame Intervals (ms),Frame Capture Gaps\n");
        for(int i=0;i<=duration;i++){
            csv.append(i).append(',').append(i*1000).append(',').append(stable(i)).append(',');
            int stall=opening&&i<10?100:0;
            if(i==late)stall=hitch;
            if(every>0 && i%every==0)stall=75;
            if(late==-2 && i>=176)stall=66;
            if(i==150)csv.append(extra);
            if(stall>0)csv.append(stall).append(';');
            for(int j=0;j<120-Math.round(stall/8.33);j++)csv.append("8.33;");
            csv.append(i==gapAt?",1\n":",0\n");
        }
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void unrelatedBadIntervalCannotHideAValidLateHitch()throws Exception{
        for(String extra:new String[]{"0;","NaN;","bad;","10001;"}){
            SessionStatistics s=pacingRun(300,false,0,100,441,-1,extra);
            assertEquals(1,s.invalidIntervals+s.longIntervals);
            assertTrue(s.severeLatePacing);
            assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.FRAME_PACING));
            assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.GPU_HEADROOM));
            for(SessionRecommendations.Objective goal:new SessionRecommendations.Objective[]{
                    SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED}){
                assertFalse(SessionRecommendations.assess(s,LOCAL,supported(),goal).trials.isEmpty());
            }
            SessionStatistics clean=pacingRun(300,false,0,-1,0,-1,extra);
            assertFalse(SessionRecommendations.has(clean,SessionFindings.Kind.FRAME_PACING));
        }
    }

    @Test public void isolatedLongFrameKeepsMeasuredLowAndAllowsEvaluation()throws Exception{
        SessionStatistics s=pacingRun(1008,false,0,1006,266,-1);
        assertEquals(266,s.longestFrameMs,0);
        assertTrue(s.severeLatePacing);
        assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.ISOLATED_HITCH));
        for(SessionRecommendations.Objective o:new SessionRecommendations.Objective[]{
                SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED})
            assertNotNull(SessionRecommendations.assess(s,LOCAL,supported(),o).trial);
    }

    @Test public void fiveMinuteHitchUsesTheGamesOwnCadence()throws Exception{
        for(int fps:new int[]{30,60,90,120,144}){
            StringBuilder csv=new StringBuilder(META).append(HEADER.trim()).append(",Frame Intervals (ms),Frame Capture Gaps\n");
            for(int i=0;i<=300;i++){
                csv.append(i).append(',').append(1000*i).append(',').append(stable(i).replace("120,",fps+",")).append(',');
                int stall=i==155?266:0;
                if(stall>0)csv.append(stall).append(';');
                for(int j=0;j<fps-Math.round(stall*fps/1000.);j++)csv.append(1000./fps).append(';');
                csv.append(",0\n");
            }
            SessionStatistics s=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
            assertTrue("fps="+fps,SessionRecommendations.has(s,SessionFindings.Kind.ISOLATED_HITCH));
            assertNotNull(SessionRecommendations.assess(s,LOCAL,supported()).trial);
        }
    }

    @Test public void gapsAwayFromHitchesAndSparseDipsStillAllowSmallTrials()throws Exception{
        for(int step:new int[]{1,2})for(int badSeconds:new int[]{14,16,24}){
            StringBuilder csv=new StringBuilder(META).append(HEADER.trim()).append(",Frame Intervals (ms),Frame Capture Gaps\n");
            for(int i=0;i<=400;i+=step){
                boolean gap=i==60;
                boolean stall=i>=100&&i<100+badSeconds&&i%(2*step)==0;
                boolean dip=i>=100&&i<100+badSeconds;
                csv.append(i).append(',').append(i*1000).append(',').append(dip?stable(i).replace("120,","105,"):stable(i)).append(',');
                if(stall)csv.append("101;");
                for(int j=0;j<(step*120-(stall?12:0));j++)csv.append("8.33;");
                csv.append(gap?",2\n":",0\n");
            }
            SessionStatistics s=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
            assertEquals(badSeconds<=16,SessionRecommendations.has(s,SessionFindings.Kind.ISOLATED_HITCH));
            assertNotNull(SessionRecommendations.assess(s,LOCAL,supported()).trial);
            if(badSeconds>16){
                assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.FRAME_PACING));
                String slow=csv.toString().replace(",105,",",70,");
                SessionStatistics loss=SessionStatistics.read(new ByteArrayInputStream(slow.getBytes(StandardCharsets.UTF_8)));
                assertTrue(SessionRecommendations.has(loss,SessionFindings.Kind.FPS_VARIATION));
                assertNull(SessionRecommendations.assess(loss,LOCAL,supported()).trial);
            }
        }
    }
    @Test public void mobileLegendsTimingAllowsReviewDespiteTwoUnrelatedCaptureGaps()throws Exception{
        StringBuilder csv=new StringBuilder(META).append(HEADER.trim()).append(",Frame Intervals (ms),Frame Capture Gaps\n");
        for(int i=0;i<=1009;i++){
            boolean hitch=i==1006;
            csv.append(i).append(',').append(i*1000).append(',').append(hitch?stable(i).replace("120,","56.1,"):stable(i)).append(',');
            if(hitch)csv.append("266.42;");
            for(int j=0;j<(hitch?89:i%12==0?90:120);j++)csv.append("8.326;");
            csv.append(i==362||i==908?",2\n":",0\n");
        }
        SessionStatistics s=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(2,s.gapRows);
        assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.ISOLATED_HITCH));
        for(SessionRecommendations.Objective o:new SessionRecommendations.Objective[]{
                SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED})
            assertNotNull(SessionRecommendations.assess(s,LOCAL,supported(),o).trial);
    }
    @Test public void gapOnLongIntervalRequestsRetestWithoutTreatingGapAloneAsAStall()throws Exception{
        SessionStatistics uncertain=pacingRun(300,false,0,100,441,100);
        SessionRecommendations result=SessionRecommendations.assess(uncertain,LOCAL,supported());
        assertFalse(result.trials.isEmpty());
        assertTrue(SessionRecommendations.has(uncertain,SessionFindings.Kind.FRAME_PACING));
        assertFalse(uncertain.severeLatePacing);
        assertNotNull(SessionRecommendations.assess(pacingRun(300,false,0,-1,0,100),LOCAL,supported()).trial);
    }

    @Test public void lateThresholdExcludesStartupAndIsolatedShorterFrames()throws Exception{
        assertNotNull(SessionRecommendations.assess(pacingRun(300,false,0,9,441,-1),LOCAL,supported()).trial);
        assertNotNull(SessionRecommendations.assess(pacingRun(300,false,0,100,99,-1),LOCAL,supported()).trial);
        assertNotNull(SessionRecommendations.assess(pacingRun(300,false,0,10,100,-1),LOCAL,supported()).trial);
    }

    @Test public void startupHitchesCanRecoverWithoutEditingTheOverallLow()throws Exception{
        SessionStatistics s=pacingRun(0,-1,false);
        assertTrue(s.onePercentLow<84);
        assertEquals(100,s.longestFrameMs,0);
        assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.PACING_RECOVERED));
        assertFalse(SessionRecommendations.has(s,SessionFindings.Kind.FRAME_PACING));
        assertNotNull(SessionRecommendations.assess(s,LOCAL,supported()).trial);
    }

    @Test public void repeatedOrLateHitchesWarnWithoutBlockingStableFps()throws Exception{
        for(SessionStatistics s:new SessionStatistics[]{pacingRun(4,-1,false),pacingRun(10,-1,true),
                pacingRun(0,179,false),pacingRun(0,-2,false)}){
            assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.FRAME_PACING));
            assertFalse(SessionRecommendations.assess(s,LOCAL,supported()).trials.isEmpty());
        }
    }
    @Test public void advisorLabelsKeepTheOriginalObjectiveOrder(){
        SessionRecommendations.Objective[] options=SessionRecommendations.Objective.values();
        assertEquals("Eco",options[0].label);
        assertEquals("Balanced",options[1].label);
        assertEquals("Performance",options[2].label);
        assertEquals(SessionRecommendations.Objective.BATTERY,options[0]);
    }

    private static final SessionRecommendations.Identity LOCAL=
            new SessionRecommendations.Identity("Test Phone","Test Phone (Test SoC)","vendor/test/build","6.1-test");
    private static final String META="SESSION INFO\nDevice,Test Phone (Test SoC)\nMode,ROOT\n"+
            "Meta Build fingerprint,vendor/test/build\nMeta Kernel,6.1-test\nPERFORMANCE READINGS\n";
    private static final String HEADER="Time,Time (ms),App,FPS,FPS Source,Access Mode,GPU Load (%),GPU Frequency (MHz),"+
            "CPU 0 (%),Thermal Status,Power (W),Power Valid\n";
    interface Row {String at(int i);}
    private SessionStatistics read(String meta,Row rows)throws IOException{
        StringBuilder csv=new StringBuilder(meta).append(HEADER);
        for(int i=0;i<=180;i++)csv.append(i).append(',').append(i*1000).append(',').append(rows.at(i)).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private String stable(int i){
        return "game,120,SF Counter,ROOT,45,"+(i%10==0?600:400)+",30,0,-4,1";
    }
    private String slow(int i){
        return "game,"+(i<90?"120,SF Counter,ROOT,50,400":"75,SF Counter,ROOT,98,600")+",30,0,-4,1";
    }
    private HardwareSnapshot hardware(String min,String max,String steps,boolean writable,String ceiling){
        String path=GpuLimitTransaction.PATH;
        return HardwareSnapshot.parse("GPU\t"+path+"\tmin_freq\t"+min+"\n"+
                "GPU\t"+path+"\tmax_freq\t"+max+"\n"+
                "GPU\t"+path+"\tavailable_frequencies\t"+steps+"\n"+
                "GPU\t"+path+"\tmax_freq_writable\t"+(writable?"yes":"no")+"\n"+
                "GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t"+ceiling+"\n");
    }
    private HardwareSnapshot supported(){
        return hardware("400000000","600000000","400000000 550000000 600000000 650000000",true,"600000000");
    }
    private HardwareSnapshot genericGpu(String name,String driver){
        String path="/sys/class/devfreq/"+name;
        String canonical="/sys/devices/platform/"+name+"/devfreq/"+name;
        return HardwareSnapshot.parse("GPU\t"+path+"\tinterface\tdevfreq\n"+
                "GPU\t"+path+"\tcanonical_path\t"+canonical+"\n"+
                "GPU\t"+path+"\tdriver\t"+driver+"\n"+
                "GPU\t"+path+"\tmin_freq\t400000000\n"+
                "GPU\t"+path+"\tmax_freq\t600000000\n"+
                "GPU\t"+path+"\tavailable_frequencies\t400000000 550000000 600000000 650000000\n"+
                "GPU\t"+path+"\tmax_freq_writable\tyes\n"+
                "GPU\t"+path+"\tgovernor\tsimple_ondemand\n"+
                "GPU\t"+path+"\tavailable_governors\tsimple_ondemand performance\n");
    }
    @Test public void uniqueGenericGpuTrialUsesHzAndSavesManualProfile()throws Exception{
        HardwareSnapshot s=genericGpu("13000000.mali","mali");
        SessionRecommendations.Trial trial=SessionRecommendations.assess(read(META,this::stable),LOCAL,s).trial;
        assertNotNull(trial);
        assertEquals("/sys/class/devfreq/13000000.mali/max_freq",trial.key);
        assertEquals(550000000L,trial.requested);
        assertEquals("550000000",AdvisorTrialProfile.createSelected("Trial","test",java.util.Collections.singletonList(trial),s).values.get(trial.key));
        assertNull(SessionRecommendations.assess(read(META,this::stable),LOCAL,genericGpu("13000000.mali","unknown")).trial);
    }
    @Test public void offersSingleLowerSupportedStepOnlyAfterHardwareCheck()throws Exception{
        SessionStatistics stats=read(META,this::stable);
        assertEquals(SessionRecommendations.Status.CHECK_HARDWARE,SessionRecommendations.assess(stats,LOCAL,null).status);
        SessionRecommendations result=SessionRecommendations.assess(stats,LOCAL,supported());
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,result.status);
        assertEquals(SessionRecommendations.Direction.LOWER,result.trial.direction);
        assertEquals(600000000L,result.trial.expected);
        assertEquals(550000000L,result.trial.requested);
        assertEquals(GpuLimitTransaction.PATH+"/max_freq",result.trial.key);
    }
    @Test public void reviewedTrialCreatesExactlyOneTypedProfileSetting()throws Exception{
        SessionStatistics stats=read(META,this::stable);
        HardwareSnapshot snapshot=supported();
        SessionRecommendations.Trial trial=SessionRecommendations.assess(stats,LOCAL,snapshot).trial;
        assertNotNull(trial);
        com.hydra.kernelmanager.profiles.TuningProfile profile=AdvisorTrialProfile.createSelected("Trial","test | kernel",java.util.Collections.singletonList(trial),snapshot);
        assertEquals(1,profile.values.size());
        assertEquals("550000000",profile.values.get(GpuLimitTransaction.PATH+"/max_freq"));
    }
    @Test public void gpuAlreadyAtTargetCanBeSavedButInvalidBoundsCannot()throws Exception{
        SessionRecommendations.Trial lower=SessionRecommendations.assess(read(META,this::stable),LOCAL,supported()).trial;
        assertNotNull(lower);
        java.util.List<SessionRecommendations.Trial> selected=java.util.Collections.singletonList(lower);
        assertEquals("550000000",AdvisorTrialProfile.createSelected("Trial","test | kernel",selected,
                hardware("400000000","550000000","400000000 550000000 600000000 650000000",true,"550000000")).values.get(lower.key));
        try{
            AdvisorTrialProfile.createSelected("Trial","test | kernel",selected,
                    hardware("600000000","650000000","400000000 550000000 600000000 650000000",true,"650000000"));
            fail("Target below minimum must reject profile");
        }catch(IllegalArgumentException expected){}
        try{
            AdvisorTrialProfile.createSelected("Trial","test | kernel",selected,
                    hardware("400000000","600000000","400000000 550000000 600000000 650000000",true,"400000000"));
            fail("Independent GPU ceiling must reject incompatible target");
        }catch(IllegalArgumentException expected){}
    }
    @Test public void fastBusySceneAndIdleStallInSameWindowsDoNotJustifyBoosting()throws Exception{
        SessionStatistics run=read(META,i->i<90?stable(i):i%10<=6?
                "game,120,SF Counter,ROOT,98,600,30,0,-4,1":"game,30,SF Counter,ROOT,20,400,25,0,-4,1");
        assertTrue(run.findings.slowSeconds>=20);
        assertFalse(SessionRecommendations.has(run,SessionFindings.Kind.GPU_PRESSURE));
        for(SessionRecommendations.Objective goal:SessionRecommendations.Objective.values())
            assertTrue(new AdvisorPlan(run,LOCAL,KernelRecord.EMPTY,goal,supported()).items.isEmpty());
    }
    @Test public void sameNumberOfFpsOnlyDipsHasLessWeightInLongerRuns()throws Exception{
        assertEquals(SessionRecommendations.Status.NOT_ELIGIBLE,
                SessionRecommendations.assess(null,LOCAL,supported()).status);
        StringBuilder csv=new StringBuilder(META).append(HEADER);
        for(int i=0;i<=600;i++)csv.append(i).append(',').append(i*1000).append(',')
                .append(i==45||i==95||i==145?stable(i).replace("120,","70,"):stable(i)).append('\n');
        SessionStatistics s=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
        assertFalse(SessionRecommendations.has(s,SessionFindings.Kind.FPS_VARIATION));
        assertNotNull(SessionRecommendations.assess(s,LOCAL,supported()).trial);
    }
    @Test public void recurringLightLoadDipsProtectCapsButAnIsolatedDipDoesNot()throws Exception{
        SessionStatistics repeated=read(META,i->i==45||i==95||i==145?stable(i).replace("120,","70,"):stable(i));
        SessionStatistics once=read(META,i->i==45?stable(i).replace("120,","70,"):stable(i));
        assertTrue(SessionRecommendations.has(repeated,SessionFindings.Kind.FPS_VARIATION));
        assertFalse(SessionRecommendations.has(once,SessionFindings.Kind.FPS_VARIATION));
        assertNotNull(SessionRecommendations.assess(once,LOCAL,supported()).trial);
        for(SessionRecommendations.Objective goal:SessionRecommendations.Objective.values())
            assertTrue(new AdvisorPlan(repeated,LOCAL,KernelRecord.EMPTY,goal,supported()).items.isEmpty());
    }
    @Test public void offersHigherStepOnlyForSaturatedSlowPeriodsNearCap()throws Exception{
        SessionRecommendations result=SessionRecommendations.assess(read(META,this::slow),LOCAL,supported());
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,result.status);
        assertEquals(SessionRecommendations.Direction.RAISE,result.trial.direction);
        assertEquals(650000000L,result.trial.requested);
        SessionStatistics lowClock=read(META,i->slow(i).replace(",98,600,",",98,400,"));
        assertNull(SessionRecommendations.assess(lowClock,LOCAL,supported()).trial);
    }
    @Test public void rejectsForeignAndIncompleteMetadataEvenWithSameDeviceName()throws Exception{
        assertEquals(SessionRecommendations.Status.NOT_ELIGIBLE,SessionRecommendations.assess(
                read(META.replace("vendor/test/build","vendor/other/build"),this::stable),LOCAL,supported()).status);
        assertNull(SessionRecommendations.assess(read(META.replace("Meta Kernel,6.1-test\n",""),this::stable),LOCAL,supported()).trial);
    }
    @Test public void refusesMissingClockAndThermalReadingsButAllowsMissingPower()throws Exception{
        assertNull(SessionRecommendations.assess(read(META,i->stable(i).replace(",45,"+(i%10==0?600:400)+",",",45,,")),LOCAL,supported()).trial);
        assertNull(SessionRecommendations.assess(read(META,i->stable(i).replace(",30,0,-4,1",",30,,-4,1")),LOCAL,supported()).trial);
        SessionStatistics missing=read(META,i->stable(i).replace(",-4,1",",-4,0"));
        assertNotNull(SessionRecommendations.assess(missing,LOCAL,supported()).trial);
        assertFalse(SessionRecommendations.canEvaluateDischarge(missing));
        assertFalse(SessionRecommendations.powerCaveat(missing).isEmpty());
    }
    @Test public void isolatedPositivePowerDoesNotRejectDischargeTrial()throws Exception{
        SessionStatistics stats=read(META,i->i==35||i==90?stable(i).replace(",-4,1",",0.1,1"):stable(i));
        assertEquals(2,stats.chargingSamples);
        assertFalse(stats.sustainedPositivePower);
        assertEquals(0,stats.positivePowerSeconds,0);
        assertEquals(176,stats.dischargeSeconds,1e-9);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,SessionRecommendations.assess(stats,LOCAL,supported()).status);
    }
    @Test public void sustainedPositivePowerAllowsTrialButNotEfficiencyVerification()throws Exception{
        SessionStatistics stats=read(META,i->i>=50&&i<=60?stable(i).replace(",-4,1",",2,1"):stable(i));
        assertEquals(10,stats.longestPositivePowerRun,1e-9);
        assertTrue(stats.sustainedPositivePower);
        assertNotNull(SessionRecommendations.assess(stats,LOCAL,supported()).trial);
        assertFalse(SessionRecommendations.canEvaluateDischarge(stats));
        assertFalse(SessionRecommendations.powerCaveat(stats).isEmpty());
    }
    @Test public void pluggedInGpuTrialsStillRequireLowThermalStatus()throws Exception{
        SessionStatistics stablePlugged=read(META,i->stable(i).replace(",-4,1",",4,1"));
        for(SessionRecommendations.Objective objective:new SessionRecommendations.Objective[]{
                SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED}){
            assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,SessionRecommendations.assess(stablePlugged,LOCAL,supported(),objective).status);
        }
        assertFalse(SessionRecommendations.canEvaluateDischarge(stablePlugged));
        assertNull(SessionRecommendations.assess(stablePlugged,LOCAL,supported(),SessionRecommendations.Objective.PERFORMANCE).trial);
        SessionStatistics slowPlugged=read(META,i->slow(i).replace(",-4,1",",4,1"));
        assertEquals(SessionRecommendations.Direction.RAISE,SessionRecommendations.assess(slowPlugged,LOCAL,supported(),SessionRecommendations.Objective.PERFORMANCE).trial.direction);
        assertNull(SessionRecommendations.assess(read(META,i->slow(i).replace(",30,0,-4,1",",30,3,4,1")),LOCAL,supported()).trial);
    }
    @Test public void refusesUnsupportedReadOnlyAndOversizedSteps()throws Exception{
        SessionStatistics stats=read(META,this::stable);
        assertNull(SessionRecommendations.assess(stats,LOCAL,HardwareSnapshot.empty().loadedPage(
                HardwareSnapshot.Page.GPU,HardwareSnapshot.parse(""))).trial);
        assertNull(SessionRecommendations.assess(stats,LOCAL,hardware("400000000","600000000","400000000 550000000 600000000",false,"600000000")).trial);
        assertNull(SessionRecommendations.assess(stats,LOCAL,hardware("400000000","600000000","400000000 600000000",true,"600000000")).trial);
        assertNull(SessionRecommendations.assess(stats,LOCAL,hardware("400000000","550000000","400000000 550000000 600000000 650000000",true,"550000000")).trial);
    }
    @Test public void lightGpuWorkloadDoesNotNeedToReachMaximumRegardlessOfCharging()throws Exception{
        SessionStatistics unplugged=read(META,i->stable(i).replace(",45,600,",",45,400,"));
        SessionStatistics plugged=read(META,i->stable(i).replace(",45,600,",",45,400,").replace(",-4,1",",4,1"));
        for(SessionStatistics stats:new SessionStatistics[]{unplugged,plugged}){
            for(SessionRecommendations.Objective objective:new SessionRecommendations.Objective[]{
                    SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED}){
                SessionRecommendations r=SessionRecommendations.assess(stats,LOCAL,supported(),objective);
                assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
                assertEquals(objective==SessionRecommendations.Objective.BATTERY?400000000L:550000000L,r.trial.requested);
                assertTrue(r.trial.reason.contains("recorded peak"));
            }
        }
    }
    @Test public void lightGpuWorkloadCanSkipUnusedFrequencySteps()throws Exception{
        SessionStatistics stats=read(META,i->stable(i).replace(",45,600,",",45,400,"));
        HardwareSnapshot h=hardware("400000000","1100000000",
                "400000000 500000000 550000000 650000000 800000000 1000000000 1100000000",true,"1100000000");
        SessionRecommendations r=SessionRecommendations.assess(stats,LOCAL,h,SessionRecommendations.Objective.BATTERY);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
        assertEquals(550000000L,r.trial.requested);
        SessionRecommendations balanced=SessionRecommendations.assess(stats,LOCAL,h,SessionRecommendations.Objective.BALANCED);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,balanced.status);
        assertEquals(800000000L,balanced.trial.requested);
    }
    @Test public void utilizationTargetUsesSupportedStepsAndReductionBudget(){
        java.util.List<Long> steps=java.util.Arrays.asList(400L,500L,600L,700L,800L,900L,1000L);
        assertEquals(500L,SessionRecommendations.demandTarget(steps,1000,300,SessionRecommendations.Objective.BATTERY));
        assertEquals(700L,SessionRecommendations.demandTarget(steps,1000,300,SessionRecommendations.Objective.BALANCED));
        assertEquals(800L,SessionRecommendations.demandTarget(steps,1000,750,SessionRecommendations.Objective.BATTERY));
        assertEquals(-1L,SessionRecommendations.demandTarget(steps,1000,901,SessionRecommendations.Objective.BATTERY));
        assertEquals(-1L,SessionRecommendations.demandTarget(steps,1000,300,SessionRecommendations.Objective.PERFORMANCE));
    }
    @Test public void demandUsesPairedEndpointsAndProtectsHighLoad(){
        WorkloadDemand demand=new WorkloadDemand();
        for(int i=0;i<100;i++)demand.add(70,2200,70,2200,1);
        assertEquals(1925,demand.required(.95,.80),1e-8);
        assertEquals(1540/.65,demand.required(.99,.65),1e-8);
        demand.add(95,3000,95,3000,1);
        assertEquals(3000,demand.required(.95,.80),1e-8);
    }
    @Test public void demandingIntervalsAndPolicyTailAreNotAveragedAway(){
        WorkloadDemand demand=new WorkloadDemand();
        for(int i=0;i<97;i++)demand.add(20,1000,20,1000,1);
        for(int i=0;i<3;i++)demand.add(70,2200,70,2200,1);
        assertEquals(250,demand.required(.95,.80),1e-8);
        assertEquals(1925,demand.required(WorkloadDemand.corePercentile(.95,2),.80),1e-8);
        assertEquals(1540/.65,demand.required(.99,.65),1e-8);
    }
    @Test public void sustainedSeventyPercentGpuCanReceiveBatteryButNotBalancedReduction()throws Exception{
        SessionStatistics s=read(META,i->"game,120,SF Counter,ROOT,70,600,30,0,-4,1");
        HardwareSnapshot h=hardware("400000000","600000000","400000000 550000000 600000000",true,"600000000");
        assertEquals(550000000L,SessionRecommendations.assess(s,LOCAL,h,SessionRecommendations.Objective.BATTERY).trial.requested);
        assertNull(SessionRecommendations.assess(s,LOCAL,h,SessionRecommendations.Objective.BALANCED).trial);
    }
    @Test public void rejectsIndependentCeilingAndNoHigherStep()throws Exception{
        SessionStatistics stats=read(META,this::slow);
        assertNull(SessionRecommendations.assess(stats,LOCAL,hardware("400000000","600000000","400000000 550000000 600000000 650000000",true,"550000000")).trial);
        assertNull(SessionRecommendations.assess(stats,LOCAL,hardware("400000000","600000000","400000000 550000000 600000000",true,"600000000")).trial);
    }
    @Test public void busyCoreIsNotEnoughForGpuTrial()throws Exception{
        SessionStatistics stats=read(META,i->i<90?stable(i):"game,75,SF Counter,ROOT,45,600,98,0,-4,1");
        assertEquals(SessionRecommendations.Status.NOT_ELIGIBLE,SessionRecommendations.assess(stats,LOCAL,supported()).status);
    }
    @Test public void governorAdviceUsesOnlyTheIdentifiedGpu()throws Exception{
        SessionStatistics stats=read(META,this::stable);
        String gpu="GPU\t"+GpuLimitTransaction.PATH+"\t";
        String fields=gpu+"min_freq\t400000000\n"+gpu+"max_freq\t600000000\n"
                +gpu+"available_frequencies\t400000000 550000000 600000000\n";
        HardwareSnapshot unrelated=HardwareSnapshot.parse(fields+"GPU\t/sys/class/devfreq/memory\tgovernor\tperformance\n");
        assertTrue(SchedulingAdvice.assess(stats,LOCAL,unrelated,SessionRecommendations.Objective.BATTERY).checks.isEmpty());
        HardwareSnapshot fixed=HardwareSnapshot.parse(fields+gpu+"governor\tperformance\n");
        assertEquals(1,SchedulingAdvice.assess(stats,LOCAL,fixed,SessionRecommendations.Objective.BATTERY).checks.size());
    }
    @Test public void gpuGovernorRequiresKnownDynamicChoiceAndUnlockedRange()throws Exception{
        String gpu="GPU\t"+GpuLimitTransaction.PATH+"\t";
        String fields=gpu+"min_freq\t400000000\n"+gpu+"max_freq\t600000000\n"
                +gpu+"available_frequencies\t400000000 550000000 600000000\n"+gpu+"governor\tperformance\n"
                +gpu+"available_governors\tperformance msm-adreno-tz\n"+gpu+"governor_writable\tyes\n";
        String path=GpuLimitTransaction.PATH;
        String raw=path+"/min_freq\t400000000\n"+path+"/max_freq\t600000000\n"+path+"/governor\tperformance\n";
        KernelRecord pair=new KernelRecord(raw+"@elapsed\t0",raw+"@elapsed\t180000",raw,180);
        SessionStatistics stats=read(META,this::stable);
        KernelTrials result=KernelTrials.assess(stats,LOCAL,pair,SessionRecommendations.Objective.BATTERY,HardwareSnapshot.parse(fields));
        assertEquals(1,result.options.size());
        assertEquals("msm-adreno-tz",result.options.get(0).after);
        for(String bad:new String[]{fields.replace("yes","no"),fields.replace("msm-adreno-tz","custom"),fields.replace("400000000","600000000")})
            assertTrue(KernelTrials.assess(stats,LOCAL,pair,SessionRecommendations.Objective.BATTERY,HardwareSnapshot.parse(bad)).options.isEmpty());
    }
    @Test public void gpuFloorRequiresLightObservedClocksAndLowerWritableStep()throws Exception{
        String path=GpuLimitTransaction.PATH, gpu="GPU\t"+path+"\t";
        String fields=gpu+"min_freq\t400000000\n"+gpu+"max_freq\t600000000\n"
                +gpu+"available_frequencies\t300000000 400000000 550000000 600000000\n"
                +gpu+"min_freq_writable\tyes\n"+gpu+"governor\tmsm-adreno-tz\n";
        String raw=path+"/min_freq\t400000000\n"+path+"/max_freq\t600000000\n";
        KernelRecord record=new KernelRecord(raw+"@elapsed\t0",raw+"@elapsed\t180000",raw,180);
        SessionStatistics stats=read(META,i->stable(i).replace(",45,",",30,"));
        HardwareSnapshot hw=HardwareSnapshot.parse(fields+"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t600000000\n");
        KernelTrials result=KernelTrials.assess(stats,LOCAL,record,SessionRecommendations.Objective.BATTERY,hw);
        assertEquals(1,result.options.size());
        assertEquals("300000000",result.options.get(0).after);
        assertTrue(result.options.get(0).transition().contains("300.0 MHz"));
        assertTrue(KernelTrials.assess(stats,LOCAL,record,SessionRecommendations.Objective.BALANCED,hw).options.isEmpty());
        assertTrue(KernelTrials.assess(stats,LOCAL,record,SessionRecommendations.Objective.BATTERY,
                HardwareSnapshot.parse(fields.replace("yes","no"))).options.isEmpty());
    }

    @Test public void optionalGpuCapRespectsReductionBudgetSpikeAndTrialMode()throws Exception{
        HardwareSnapshot hw=hardware("300000000","937000000",
                "300000000 400000000 510000000 700000000 880000000 937000000",true,"937000000");
        SessionStatistics light=read(META,i->"game,120,SF Counter,ROOT,40,"+(i==80?510:400)+",30,0,-4,1");
        SessionRecommendations.Objective battery=SessionRecommendations.Objective.BATTERY;
        AdvisorPlan batteryPlan=new AdvisorPlan(light,LOCAL,KernelRecord.EMPTY,battery,hw);
        AdvisorPlan.Item gpu=batteryPlan.items.get(0);
        assertEquals("510000000",gpu.after);
        assertTrue(gpu.optionalGpuCap());
        assertTrue(gpu.details().contains("510.0 MHz"));
        assertTrue(gpu.details().contains("468.5 MHz"));
        AdvisorPlan balanced=new AdvisorPlan(light,LOCAL,KernelRecord.EMPTY,SessionRecommendations.Objective.BALANCED,hw);
        assertEquals("700000000",balanced.items.get(0).after);
        assertTrue(balanced.items.get(0).optionalGpuCap());
        assertTrue(new AdvisorPlan(light,LOCAL,KernelRecord.EMPTY,battery,hw,false,true).items.isEmpty());
        SessionStatistics spike=read(META,i->"game,120,SF Counter,ROOT,"+(i==80?"96,700":"40,400")+",30,0,-4,1");
        assertEquals("700000000",new AdvisorPlan(spike,LOCAL,KernelRecord.EMPTY,battery,hw).items.get(0).after);
        SessionStatistics active=read(META,i->"game,120,SF Counter,ROOT,40,"+(i==80?700:400)+",30,0,-4,1");
        AdvisorPlan.Item activeGpu=new AdvisorPlan(active,LOCAL,KernelRecord.EMPTY,battery,hw).items.get(0);
        assertFalse(activeGpu.optionalGpuCap());
        assertEquals("510000000",activeGpu.after);
    }

    @Test public void stableAverageWithMidRunStallsStillChecksHardware()throws Exception{
        StringBuilder csv=new StringBuilder(META).append(HEADER.trim()).append(",Frame Intervals (ms)\n");
        for(int i=0;i<=185;i++){
            csv.append(i).append(',').append(577+i*1000).append(',').append(stable(i)).append(',');
            if(i==100)csv.append("441.258;");
            for(int j=0;j<120;j++)csv.append(i%5==0&&j==0?"66.6;":"8.33;");
            csv.append('\n');
        }
        SessionStatistics s=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
        assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.STABLE_RELATIVE_FPS));
        assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.FRAME_PACING));
        for(SessionRecommendations.Objective goal:new SessionRecommendations.Objective[]{
                SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED}){
            SessionRecommendations decision=SessionRecommendations.assess(s,LOCAL,supported(),goal);
            assertFalse(decision.trials.isEmpty());
            assertTrue(SessionRecommendations.pages(s,LOCAL,goal).contains(HardwareSnapshot.Page.GPU));
        }
        // A second recording of the same game is evaluated independently.
        assertNotNull(SessionRecommendations.assess(read(META,this::stable),LOCAL,supported()).trial);
    }

    @Test public void unrelatedCaptureGapCannotHideALateStallOrCluster() throws Exception {
        for(int late:new int[]{179,-2}){
            SessionStatistics s=pacingRun(0,late,true);
            assertFalse(s.pacingRecovered);
            assertTrue(SessionRecommendations.has(s,SessionFindings.Kind.FRAME_PACING));
            assertFalse(SessionRecommendations.assess(s,LOCAL,supported()).trials.isEmpty());
        }
        // A gap by itself isn't evidence of a late hitch.
        assertFalse(SessionRecommendations.has(pacingRun(0,-1,true),SessionFindings.Kind.FRAME_PACING));
    }

    @Test public void standardGpuFamiliesUseReportedHzStepsAndRejectUnknownDrivers()throws Exception{
        SessionStatistics s=read(META,this::stable);
        for(String[] gpu:new String[][]{{"13000000.mali","mali_kbase"},{"1c500000.gpu","sgpu"},
                {"gpu","exynos-amdgpu"},{"gpu","panfrost"},{"gpu","panthor"},{"powervr","pvrsrvkm"}}){
            HardwareSnapshot hw=genericGpu(gpu[0],gpu[1]);
            SessionRecommendations.Trial t=SessionRecommendations.assess(s,LOCAL,hw).trial;
            assertNotNull(gpu[1],t);
            assertEquals("/sys/class/devfreq/"+gpu[0]+"/max_freq",t.key);
            assertEquals(550000000L,t.requested);
            assertEquals("550000000",AdvisorTrialProfile.createSelected("Trial","local",
                    java.util.Collections.singletonList(t),hw).values.get(t.key));
        }
        assertNull(SessionRecommendations.assess(s,LOCAL,genericGpu("gpu-bus","mali")).trial);
        assertNull(SessionRecommendations.assess(s,LOCAL,genericGpu("gpu","unknown")).trial);
    }

    @Test public void ambiguousOrPartialGpuDiscoveryBlocksKgslAdviceAndSave()throws Exception{
        SessionStatistics s=read(META,this::stable);
        SessionRecommendations.Trial original=SessionRecommendations.assess(s,LOCAL,supported()).trial;
        String k="GPU\t"+GpuLimitTransaction.PATH+"\t";
        String base=k+"min_freq\t400000000\n"+k+"max_freq\t600000000\n"+k+"max_freq_writable\tyes\n"
                +k+"available_frequencies\t400000000 550000000 600000000\n";
        String g="GPU\t/sys/class/devfreq/1c500000.gpu\t";
        for(String data:new String[]{base+"GPU\t/sys/class/devfreq\tscan_status\ttruncated\n",
                base.replace("550000000","invalid 550000000"),
                base+g+"interface\tdevfreq\n"+g+"driver\tsgpu\n"
                    +g+"canonical_path\t/sys/devices/platform/1c500000.gpu/devfreq/1c500000.gpu\n"
                    +g+"min_freq\t400000000\n"+g+"max_freq\t600000000\n"
                    +g+"available_frequencies\t400000000 600000000\n"}){
            HardwareSnapshot hw=HardwareSnapshot.parse(data);
            assertNull(SessionRecommendations.assess(s,LOCAL,hw).trial);
            assertThrows(IllegalArgumentException.class,()->AdvisorTrialProfile.createSelected(
                    "Trial","local",java.util.Collections.singletonList(original),hw));
        }
    }

    @Test public void efficiencyGovernorNeedsMeasuredHeadroomAndPlausibleClocks()throws Exception{
        String path=GpuLimitTransaction.PATH,gpu="GPU\t"+path+"\t";
        String fields=gpu+"min_freq\t400000000\n"+gpu+"max_freq\t600000000\n"
                +gpu+"available_frequencies\t400000000 550000000 600000000\n"+gpu+"governor\tperformance\n"
                +gpu+"available_governors\tperformance msm-adreno-tz\n"+gpu+"governor_writable\tyes\n";
        String raw=path+"/min_freq\t400000000\n"+path+"/max_freq\t600000000\n"+path+"/governor\tperformance\n";
        KernelRecord pair=new KernelRecord(raw+"@elapsed\t0",raw+"@elapsed\t180000",raw,180);
        for(int load:new int[]{45,98})for(int mhz:new int[]{600,900}){
            SessionStatistics run=read(META,i->"game,120,SF Counter,ROOT,"+load+","+mhz+",30,0,-4,1");
            AdvisorPlan plan=new AdvisorPlan(run,LOCAL,pair,SessionRecommendations.Objective.BATTERY,HardwareSnapshot.parse(fields));
            assertEquals(load+"% at "+mhz,load==45&&mhz==600,plan.items.stream().anyMatch(i->i.key.equals(path+"/governor")));
        }
    }

    private SessionStatistics gpuBursts(int duration,int every,int width,String event)throws Exception{
        StringBuilder csv=new StringBuilder(META).append(HEADER.trim())
                .append(",Frame Intervals (ms),Frame Capture Gaps\n");
        String frames=String.join(";",java.util.Collections.nCopies(120,"8.333"));
        for(int i=0;i<=duration;i++){
            boolean busy=i>=40&&(i-40)%every<width;
            boolean next=i==41;
            int fps=next&&event.contains("drop")?90:120;
            csv.append(i).append(',').append(i*1000).append(",game,").append(fps)
                    .append(",SF Counter,ROOT,").append(busy?(event.equals("moderate")?75:95):50).append(",600,30,0,-4,1,");
            if(!event.startsWith("fpsOnly")&&!event.equals("missing")&&!(next&&event.equals("partial")))
                csv.append(next&&event.equals("hitch")?"25;"+frames:frames);
            csv.append(next&&event.contains("gap")?",1\n":",0\n");
        }
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private String gpuCap(SessionStatistics s,SessionRecommendations.Objective goal){
        HardwareSnapshot hw=hardware("300000000","600000000",
                "300000000 400000000 500000000 550000000 600000000",true,"600000000");
        AdvisorPlan plan=new AdvisorPlan(s,LOCAL,KernelRecord.EMPTY,goal,hw);
        for(AdvisorPlan.Item item:plan.items)if(item.key.equals(GpuLimitTransaction.PATH+"/max_freq"))return item.after;
        return "keep";
    }

    @Test public void rareSmoothGpuBurstsAllowOnlyOneStepBelowBusyClock()throws Exception{
        SessionStatistics light=gpuBursts(180,500,0,"smooth");
        assertEquals("400000000",gpuCap(light,SessionRecommendations.Objective.BATTERY));
        assertEquals("500000000",gpuCap(light,SessionRecommendations.Objective.BALANCED));
        SessionStatistics moderate=gpuBursts(180,500,1,"moderate");
        assertEquals("400000000",gpuCap(moderate,SessionRecommendations.Objective.BATTERY));
        assertEquals("500000000",gpuCap(moderate,SessionRecommendations.Objective.BALANCED));
        SessionStatistics single=gpuBursts(180,500,1,"smooth"),few=gpuBursts(360,120,1,"smooth");
        for(SessionRecommendations.Objective goal:new SessionRecommendations.Objective[]{
                SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED}){
            assertEquals("550000000",gpuCap(single,goal));
            assertEquals("550000000",gpuCap(few,goal));
        }
        assertEquals("keep",gpuCap(few,SessionRecommendations.Objective.PERFORMANCE));
        for(String driver:new String[]{"mali_kbase","sgpu","panfrost","panthor","pvrsrvkm"}){
            HardwareSnapshot hw=genericGpu("gpu",driver);
            AdvisorPlan plan=new AdvisorPlan(few,LOCAL,KernelRecord.EMPTY,SessionRecommendations.Objective.BALANCED,hw);
            assertEquals(driver,1,plan.items.size());
            assertEquals("550000000",plan.items.get(0).after);
        }
    }

    @Test public void gpuBurstBudgetScalesWithMeasuredTimeAndGoal()throws Exception{
        SessionStatistics twoPercent=gpuBursts(300,50,1,"smooth");
        assertEquals("550000000",gpuCap(twoPercent,SessionRecommendations.Objective.BATTERY));
        assertEquals("keep",gpuCap(twoPercent,SessionRecommendations.Objective.BALANCED));
        SessionStatistics rare=gpuBursts(180,500,1,"smooth");
        HardwareSnapshot sparse=hardware("300000000","600000000",
                "300000000 400000000 500000000 600000000",true,"600000000");
        assertTrue(new AdvisorPlan(rare,LOCAL,KernelRecord.EMPTY,SessionRecommendations.Objective.BATTERY,sparse).items.isEmpty());
    }

    @Test public void busyGpuWithDroppedOrUnverifiedFramesKeepsClock()throws Exception{
        for(String event:new String[]{"drop","hitch","missing","partial","gap"}){
            SessionStatistics stats=gpuBursts(360,120,1,event);
            assertEquals(event,"keep",gpuCap(stats,SessionRecommendations.Objective.BATTERY));
            assertEquals(event,"keep",gpuCap(stats,SessionRecommendations.Objective.BALANCED));
        }
    }

    @Test public void fpsOnlyRequiresLongCleanIsolatedPeaksAndSmallSteps()throws Exception{
        SessionStatistics clean=gpuBursts(360,500,1,"fpsOnly");
        for(SessionRecommendations.Objective goal:new SessionRecommendations.Objective[]{
                SessionRecommendations.Objective.BATTERY,SessionRecommendations.Objective.BALANCED}){
            assertEquals("550000000",gpuCap(clean,goal));
            assertEquals("keep",gpuCap(gpuBursts(180,500,1,"fpsOnly"),goal));
            assertEquals("keep",gpuCap(gpuBursts(360,500,1,"fpsOnly-drop"),goal));
            assertEquals("keep",gpuCap(gpuBursts(360,500,1,"fpsOnly-gap"),goal));
            assertEquals("keep",gpuCap(gpuBursts(900,1000,2,"fpsOnly"),goal));
            HardwareSnapshot sparse=hardware("300000000","600000000",
                    "300000000 400000000 525000000 600000000",true,"600000000");
            assertTrue(new AdvisorPlan(clean,LOCAL,KernelRecord.EMPTY,goal,sparse).items.isEmpty());
            HardwareSnapshot fine=hardware("300000000","600000000",
                    "300000000 400000000 550000000 600000000",true,"600000000");
            assertTrue(new AdvisorPlan(clean,LOCAL,KernelRecord.EMPTY,goal,fine).items.get(0).limited());
        }
    }
    @Test public void fasterUpdatesRequireHeadroomDuringDrops(){
        assertTrue(KernelTrials.belowLimitDuringDrops(1200,2000000));
        assertFalse(KernelTrials.belowLimitDuringDrops(1900,2000000));
        assertFalse(KernelTrials.belowLimitDuringDrops(Double.NaN,2000000));
    }
    @Test public void sustainedOrFrequentBusyGpuKeepsClockEvenWhenFramesAreSmooth()throws Exception{
        for(SessionStatistics stats:new SessionStatistics[]{gpuBursts(600,900,4,"smooth"),gpuBursts(360,20,1,"smooth")}){
            assertEquals("keep",gpuCap(stats,SessionRecommendations.Objective.BATTERY));
            assertEquals("keep",gpuCap(stats,SessionRecommendations.Objective.BALANCED));
        }
    }
}
