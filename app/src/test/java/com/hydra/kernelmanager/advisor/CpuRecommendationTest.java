// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Arrays;
import java.util.Set;
import java.util.List;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.Objective.*;

public class CpuRecommendationTest {
    private static final String ROOT="/sys/devices/system/cpu/cpufreq/policy";
    private static final SessionRecommendations.Identity LOCAL=
            new SessionRecommendations.Identity("Test Phone","Test Phone","test/fingerprint","test-kernel");
    private static final String HEADER="SESSION INFO\nDevice,Test Phone\nMeta Build fingerprint,test/fingerprint\n"+
            "Meta Kernel,test-kernel\nPERFORMANCE READINGS\n"+
            "Time,Time (ms),App,FPS,FPS Source,Access Mode,GPU Load (%),CPU 0 (%),CPU 0 Frequency (MHz),"+
            "CPU 1 (%),CPU 1 Frequency (MHz),CPU 2 (%),CPU 2 Frequency (MHz),Thermal Status,Power (W),Power Valid\n";
    interface Rows {String at(int second);}
    private SessionStatistics read(Rows values)throws Exception{
        StringBuilder csv=new StringBuilder(HEADER);
        for(int i=0;i<=180;i++)csv.append(i).append(',').append(i*1000).append(',').append(values.at(i)).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private String stable(int i){
        int clock=i%10==0?2000:1400;
        return "game,120,SF Counter,ROOT,45,30,"+clock+",25,"+clock+",70,1800,0,-4,1";
    }
    private String pressure(int i){
        return "game,"+(i<90?"120":"75")+",SF Counter,ROOT,50,"+
                (i<90?"40,1400":"98,2000")+",30,2000,40,1800,0,-4,1";
    }
    private String policy(int id,String cores,String min,String max,String steps){
        String p=ROOT+id;
        StringBuilder b=new StringBuilder();
        String[][] values={{"related_cpus",cores},{"cpuinfo_min_freq","1000000"},{"cpuinfo_max_freq","2200000"},
                {"scaling_min_freq",min},{"scaling_max_freq",max},{"scaling_available_frequencies",steps}};
        for(String[] pair:values)b.append("CPU\t").append(p).append('\t').append(pair[0]).append('\t').append(pair[1]).append('\n');
        return b.toString();
    }
    private HardwareSnapshot supported(){
        return HardwareSnapshot.parse(policy(0,"0 1","1000000","2000000","1000000 1800000 2000000 2200000")
                +policy(2,"2","1000000","2000000","1000000 1800000 2000000 2200000"));
    }
    private SessionStatistics allHeadroom(String power)throws Exception{
        StringBuilder csv=new StringBuilder(HEADER.trim()).append(",GPU Frequency (MHz)\n");
        for(int i=0;i<=180;i++){
            csv.append(i).append(',').append(i*1000).append(',')
                    .append(stable(i).replace(",70,1800,",",25,1400,").replace(",-4,1",","+power+",1"))
                    .append(',').append(i%10==0?600:400).append('\n');
        }
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private HardwareSnapshot allHardware(boolean gpuWritable){
        return allHardware(gpuWritable,"1000000 1800000 2000000 2200000");
    }
    private HardwareSnapshot allHardware(boolean gpuWritable,String firstPolicySteps){
        String path=GpuLimitTransaction.PATH;
        return HardwareSnapshot.parse(policy(0,"0 1","1000000","2000000",firstPolicySteps)
                +policy(2,"2","1000000","2000000","1000000 1800000 2000000 2200000")
                +"GPU\t"+path+"\tmin_freq\t400000000\n"
                +"GPU\t"+path+"\tmax_freq\t600000000\n"
                +"GPU\t"+path+"\tavailable_frequencies\t400000000 550000000 600000000 650000000\n"
                +"GPU\t"+path+"\tmax_freq_writable\t"+(gpuWritable?"yes":"no")+"\n"
                +"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t600000000\n");
    }
    @Test public void allEligibleCpuAndGpuTrialsAreVisibleRegardlessOfCharging()throws Exception{
        Set<String> expected=new HashSet<>(Arrays.asList(ROOT+"0/scaling_max_freq",
                ROOT+"2/scaling_max_freq",GpuLimitTransaction.PATH+"/max_freq"));
        for(String power:new String[]{"-4","4"}){
            SessionStatistics stats=allHeadroom(power);
            for(SessionRecommendations.Objective objective:new SessionRecommendations.Objective[]{BATTERY,BALANCED}){
                assertEquals(EnumSet.of(HardwareSnapshot.Page.CPU,HardwareSnapshot.Page.GPU),
                        SessionRecommendations.pages(stats,LOCAL,objective));
                SessionRecommendations recommendations=SessionRecommendations.assess(stats,LOCAL,allHardware(true),objective);
                assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,recommendations.status);
                assertEquals(3,recommendations.trials.size());
                Set<String> actual=new HashSet<>();
                for(SessionRecommendations.Trial trial:recommendations.trials)actual.add(trial.key);
                assertEquals(expected,actual);
                assertTrue(SessionRecommendations.assess(stats,LOCAL,allHardware(true),PERFORMANCE).trials.isEmpty());
            }
        }
    }
    @Test public void displayOrderGroupsCpuBeforeGpuWithoutDroppingTrials()throws Exception{
        SessionRecommendations r=SessionRecommendations.assess(allHeadroom("-4"),LOCAL,allHardware(true),BATTERY);
        assertEquals(3,r.displayTrials().size());
        assertEquals(ROOT+"0/scaling_max_freq",r.displayTrials().get(0).key);
        assertEquals(ROOT+"2/scaling_max_freq",r.displayTrials().get(1).key);
        assertEquals(GpuLimitTransaction.PATH+"/max_freq",r.displayTrials().get(2).key);
        assertEquals(3,r.trials.size());
    }
    @Test public void matchingCpuEvidenceSharesOneGroupWithoutLosingTargets()throws Exception{
        SessionStatistics stats=read(i->stable(i).replace(",70,1800,",",25,"+(i%10==0?2000:1400)+","));
        SessionRecommendations r=SessionRecommendations.assess(stats,LOCAL,supported(),BATTERY);
        assertEquals(2,r.trials.size());
        assertEquals(1,r.displayGroups().size());
        assertEquals(2,r.displayGroups().get(0).size());
        assertEquals(ROOT+"0/scaling_max_freq",r.displayGroups().get(0).get(0).key);
        assertEquals(ROOT+"2/scaling_max_freq",r.displayGroups().get(0).get(1).key);
    }
    @Test public void matchingExplanationsGroupOnlyWithinHardware()throws Exception{
        SessionRecommendations r=SessionRecommendations.assess(allHeadroom("4"),LOCAL,allHardware(true),BATTERY);
        assertEquals(3,r.trials.size());
        assertEquals(2,r.displayGroups().size());
        assertEquals(ROOT+"0/scaling_max_freq",r.displayGroups().get(0).get(0).key);
        assertEquals(ROOT+"2/scaling_max_freq",r.displayGroups().get(0).get(1).key);
        assertEquals(GpuLimitTransaction.PATH+"/max_freq",r.displayGroups().get(1).get(0).key);
    }
    @Test public void skippedPolicyIsExplainedEvenWithOtherEligibleRecommendations()throws Exception{
        SessionRecommendations r=SessionRecommendations.assess(
                read(i->stable(i).replace(",70,1800,",",95,1800,")),LOCAL,supported(),BATTERY);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
        assertEquals(1,r.trials.size());
        assertTrue(r.skipped.stream().anyMatch(s->s.startsWith("CPU policy 2")));
    }
    @Test public void ineligibleGpuDoesNotHideEligibleCpuPolicies()throws Exception{
        SessionRecommendations r=SessionRecommendations.assess(allHeadroom("-4"),LOCAL,allHardware(false),BATTERY);
        assertEquals(2,r.trials.size());
        assertTrue(r.trials.stream().allMatch(t->t.key.startsWith(ROOT)));
    }
    @Test public void nonFirstTrialCanBeReviewedAndSavedAfterFreshDiscovery()throws Exception{
        SessionStatistics stats=allHeadroom("-4");
        HardwareSnapshot snapshot=allHardware(true);
        SessionRecommendations r=SessionRecommendations.assess(stats,LOCAL,snapshot,BATTERY);
        assertEquals(3,r.trials.size());
        SessionRecommendations.Trial reviewed=r.trials.get(2);
        assertNotEquals(r.trial.key,reviewed.key);
        com.hydra.kernelmanager.profiles.TuningProfile profile=AdvisorTrialProfile.createSelected(
                "Trial","test | kernel",java.util.Collections.singletonList(reviewed),allHardware(true));
        assertEquals(1,profile.values.size());
        assertEquals(Long.toString(reviewed.requested),profile.values.get(reviewed.key));
    }
    @Test public void combinedProfileContainsEverySelectedSettingAndRejectsIncompatibleSubset()throws Exception{
        SessionStatistics stats=allHeadroom("-4");
        HardwareSnapshot snapshot=allHardware(true);
        SessionRecommendations r=SessionRecommendations.assess(stats,LOCAL,snapshot,BATTERY);
        assertEquals(3,r.trials.size());
        com.hydra.kernelmanager.profiles.TuningProfile profile=AdvisorTrialProfile.createSelected(
                "Combined","test | kernel",r.trials,snapshot);
        assertEquals(3,profile.values.size());
        for(SessionRecommendations.Trial trial:r.trials)
            assertEquals(Long.toString(trial.requested),profile.values.get(trial.key));
        java.util.List<SessionRecommendations.Trial> subset=r.trials.subList(1,3);
        assertEquals(2,AdvisorTrialProfile.createSelected("Subset","test | kernel",subset,snapshot).values.size());
        try{
            AdvisorTrialProfile.createSelected("Unsupported","test | kernel",r.trials,allHardware(false));
            fail("Read-only selected GPU must reject entire profile");
        }catch(IllegalArgumentException expected){}
        try{
            AdvisorTrialProfile.createSelected("Duplicate","test | kernel",Arrays.asList(r.trial,r.trial),snapshot);
            fail("Duplicate selection must reject entire profile");
        }catch(IllegalArgumentException expected){}
        try{
            AdvisorTrialProfile.createSelected("Empty","test | kernel",java.util.Collections.emptyList(),snapshot);
            fail("Empty selection must reject profile");
        }catch(IllegalArgumentException expected){}
    }
    private SessionRecommendations.Trial policyTrial(SessionRecommendations result,int policy){
        return result.trials.stream().filter(t->t.key.equals(ROOT+policy+"/scaling_max_freq"))
                .findFirst().orElseThrow(()->new AssertionError("Missing trial for CPU policy "+policy));
    }
    @Test public void cpuLimitDriftDoesNotInvalidateSavedIntent()throws Exception{
        SessionStatistics stats=read(this::stable);
        HardwareSnapshot before=supported();
        SessionRecommendations.Trial trial=policyTrial(SessionRecommendations.assess(stats,LOCAL,before,BATTERY),0);
        assertNotNull(trial);
        java.util.List<SessionRecommendations.Trial> selected=java.util.Collections.singletonList(trial);
        for(String max:new String[]{"2200000","1800000",Long.toString(trial.requested)}){
            HardwareSnapshot drifted=HardwareSnapshot.parse(policy(0,"0 1","1000000",max,
                    "1000000 1800000 2000000 2200000"));
            com.hydra.kernelmanager.profiles.TuningProfile profile=AdvisorTrialProfile.createSelected(
                    "Drift","test | kernel",selected,drifted);
            assertEquals(Long.toString(trial.requested),profile.values.get(trial.key));
        }
        try{
            AdvisorTrialProfile.createSelected("Topology","test | kernel",selected,
                    HardwareSnapshot.parse(policy(0,"0","1000000","2000000","1000000 1800000 2000000 2200000")));
            fail("Changed policy topology must reject profile");
        }catch(IllegalArgumentException expected){}
        try{
            AdvisorTrialProfile.createSelected("Bounds","test | kernel",selected,
                    HardwareSnapshot.parse(policy(0,"0 1","2000000","2200000","1000000 1800000 2000000 2200000")));
            fail("Target below current minimum must reject profile");
        }catch(IllegalArgumentException expected){}
    }
    @Test public void cpuLightLoadCanSkipSeveralSupportedSteps()throws Exception{
        SessionStatistics stats=read(i->stable(i).replace(",2000,",",1000,").replace(",1400,",",1000,"));
        HardwareSnapshot hardware=HardwareSnapshot.parse(policy(0,"0 1","1000000","2200000",
                "1000000 1200000 1400000 1800000 2000000 2200000"));
        SessionRecommendations r=SessionRecommendations.assess(stats,LOCAL,hardware,BATTERY);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
        assertEquals(1200000L,r.trial.requested);
        assertTrue(r.trial.unusedHeadroom);
        assertTrue(r.trial.shortReason().contains("savings are unverified"));
        SessionRecommendations balanced=SessionRecommendations.assess(stats,LOCAL,hardware,BALANCED);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,balanced.status);
        assertEquals(1800000L,balanced.trial.requested);
    }
    @Test public void batteryUsesSharedPolicyAndNativeKhz()throws Exception{
        SessionStatistics s=read(this::stable);
        assertTrue(s.findings.findings.stream().anyMatch(f->f.kind==SessionFindings.Kind.CPU_HEADROOM));
        assertEquals(SessionRecommendations.Status.CHECK_HARDWARE,SessionRecommendations.assess(s,LOCAL,null,BATTERY).status);
        assertEquals(EnumSet.of(HardwareSnapshot.Page.CPU),SessionRecommendations.pages(s,LOCAL,BATTERY));
        SessionRecommendations r=SessionRecommendations.assess(s,LOCAL,supported(),BATTERY);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
        SessionRecommendations.Trial policy0=policyTrial(r,0);
        assertEquals(2000000L,policy0.expected);
        assertEquals(1000000L,policy0.requested);
        assertEquals(1000,policy0.mhz(policy0.requested),0);
        assertEquals(SessionRecommendations.Direction.LOWER,policy0.direction);
        assertEquals(SessionRecommendations.Confidence.MODERATE,policy0.confidence);
        assertEquals(2,r.trials.size());
        SessionRecommendations.Trial policy2=policyTrial(r,2);
        assertEquals(1800000L,policy2.requested);
        assertSame(policy2,r.trial); // Smaller relative reduction ranks first.
        assertFalse(policy0.unusedHeadroom);
        assertFalse(policy0.shortReason().contains("Recorded peak already fits"));
        assertNull(SessionRecommendations.assess(s,LOCAL,supported(),PERFORMANCE).trial);
    }
    @Test public void briefPositivePowerStillAllowsCpuEfficiencyTrial()throws Exception{
        SessionStatistics s=read(i->i==40?stable(i).replace(",-4,1",",0.1,1"):stable(i));
        assertFalse(s.sustainedPositivePower);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,SessionRecommendations.assess(s,LOCAL,supported(),BATTERY).status);
    }
    @Test public void pluggedInCpuTrialsRemainAvailableWithoutVerifiedSavings()throws Exception{
        SessionStatistics stablePlugged=read(i->stable(i).replace(",-4,1",",4,1"));
        SessionRecommendations r=SessionRecommendations.assess(stablePlugged,LOCAL,supported(),BATTERY);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
        assertEquals(SessionRecommendations.Confidence.MODERATE,r.trial.confidence);
        assertFalse(SessionRecommendations.canEvaluateDischarge(stablePlugged));
        assertNotNull(SessionRecommendations.assess(stablePlugged,LOCAL,supported(),BALANCED).trial);
        SessionStatistics slowPlugged=read(i->pressure(i).replace(",-4,1",",4,1"));
        assertEquals(SessionRecommendations.Direction.RAISE,
                SessionRecommendations.assess(slowPlugged,LOCAL,supported(),PERFORMANCE).trial.direction);
        SessionStatistics hotPlugged=read(i->pressure(i).replace(",1800,0,-4,1",",1800,3,4,1"));
        assertNull(SessionRecommendations.assess(hotPlugged,LOCAL,supported(),PERFORMANCE).trial);
    }
    @Test public void lightCpuWorkloadDoesNotNeedToReachMaximumRegardlessOfCharging()throws Exception{
        for(String power:new String[]{"-4","4"}){
            SessionStatistics stats=read(i->stable(i).replace(",2000,",",1400,").replace(",-4,1",","+power+",1"));
            for(SessionRecommendations.Objective objective:new SessionRecommendations.Objective[]{BATTERY,BALANCED}){
                SessionRecommendations r=SessionRecommendations.assess(stats,LOCAL,supported(),objective);
                assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
                SessionRecommendations.Trial policy0=policyTrial(r,0);
                assertEquals(objective==BATTERY?1000000L:1800000L,policy0.requested);
                assertEquals(SessionRecommendations.Confidence.MODERATE,policy0.confidence);
                assertEquals(objective==BALANCED,policy0.unusedHeadroom);
            }
        }
    }
    @Test public void recordedCpuClockAboveCurrentCapStillRejectsTrial()throws Exception{
        SessionStatistics stats=read(i->stable(i).replace(",2000,",",2200,"));
        assertFalse(SessionRecommendations.assess(stats,LOCAL,supported(),BATTERY).trials.stream().anyMatch(t->t.key.equals(ROOT+"0/scaling_max_freq")));
    }
    @Test public void performanceUsesSaturatedCorePolicyAndNotOtherCores()throws Exception{
        SessionStatistics s=read(this::pressure);
        SessionRecommendations r=SessionRecommendations.assess(s,LOCAL,supported(),PERFORMANCE);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,r.status);
        assertEquals(ROOT+"0/scaling_max_freq",r.trial.key);
        assertEquals(2200000L,r.trial.requested);
        assertEquals(SessionRecommendations.Direction.RAISE,r.trial.direction);
        assertNull(SessionRecommendations.assess(s,LOCAL,supported(),BATTERY).trial);
        assertEquals(SessionRecommendations.Status.TRIAL_AVAILABLE,SessionRecommendations.assess(s,LOCAL,supported(),BALANCED).status);
    }
    @Test public void missingOrBusySiblingBlocksSharedPolicyReduction()throws Exception{
        SessionStatistics missing=read(i->stable(i).replace(",25,"+(i%10==0?2000:1400)+",",",25,,"));
        SessionStatistics busy=read(i->stable(i).replace(",25,",",85,"));
        assertFalse(SessionRecommendations.assess(missing,LOCAL,supported(),BATTERY).trials.stream().anyMatch(t->t.key.equals(ROOT+"0/scaling_max_freq")));
        assertFalse(SessionRecommendations.assess(busy,LOCAL,supported(),BATTERY).trials.stream().anyMatch(t->t.key.equals(ROOT+"0/scaling_max_freq")));
    }
    @Test public void overlappingPoliciesAndMissingTopologyBlockSuggestions()throws Exception{
        SessionStatistics s=read(this::stable);
        HardwareSnapshot overlapping=HardwareSnapshot.parse(policy(0,"0 1","1000000","2000000","1000000 1800000 2000000 2200000")
                +policy(1,"1 2","1000000","2000000","1000000 1800000 2000000 2200000"));
        assertNull(SessionRecommendations.assess(s,LOCAL,overlapping,BATTERY).trial);
        assertNull(SessionRecommendations.assess(s,LOCAL,HardwareSnapshot.parse(policy(0,"Unavailable","1000000","2000000","1000000 1800000 2000000")),BATTERY).trial);
    }
    @Test public void supportsLargerBudgetedStepsAndRefusesThermalRisk()throws Exception{
        SessionStatistics s=read(this::stable);
        HardwareSnapshot coarse=HardwareSnapshot.parse(policy(0,"0 1","1000000","2000000","1000000 1400000 2000000 2200000"));
        assertEquals(1000000L,policyTrial(SessionRecommendations.assess(s,LOCAL,coarse,BATTERY),0).requested);
        HardwareSnapshot higherMin=HardwareSnapshot.parse(policy(0,"0 1","1400000","2000000","1000000 1400000 2000000 2200000"));
        assertEquals(1400000L,policyTrial(SessionRecommendations.assess(s,LOCAL,higherMin,BATTERY),0).requested);
        SessionStatistics hot=read(i->pressure(i).replace(",1800,0,-4,1",",1800,3,-4,1"));
        assertNull(SessionRecommendations.assess(hot,LOCAL,supported(),PERFORMANCE).trial);
    }
    @Test public void refusesTwoPlausiblePressurePolicies()throws Exception{
        SessionStatistics s=read(i->pressure(i).replace(",40,1800,0,-4,1",i<90?",40,1800,0,-4,1":",98,2000,0,-4,1"));
        assertNull(SessionRecommendations.assess(s,LOCAL,supported(),PERFORMANCE).trial);
    }

    @Test public void advisorUpdatePreservesIdentityAndUnselectedSettings()throws Exception{
        HardwareSnapshot snapshot=supported();
        SessionRecommendations r=SessionRecommendations.assess(read(this::stable),LOCAL,snapshot,BATTERY);
        SessionRecommendations.Trial first=policyTrial(r,0),second=policyTrial(r,2);
        java.util.Map<String,String> original=new java.util.LinkedHashMap<>();
        original.put(first.key,"1800000");
        original.put(ROOT+"0/scaling_min_freq","1000000");
        original.put("/proc/sys/vm/swappiness","60");
        com.hydra.kernelmanager.profiles.TuningProfile existing=com.hydra.kernelmanager.profiles.TuningProfile.create("Gaming","test | kernel",original);
        com.hydra.kernelmanager.profiles.TuningProfile updated=AdvisorTrialProfile.updateSelected(existing,existing.device,
                Arrays.asList(first,second),snapshot);
        assertEquals(existing.id,updated.id);
        assertEquals(existing.name,updated.name);
        assertEquals(existing.device,updated.device);
        assertEquals(Long.toString(first.requested),updated.values.get(first.key));
        assertEquals(Long.toString(second.requested),updated.values.get(second.key));
        assertEquals("1000000",updated.values.get(ROOT+"0/scaling_min_freq"));
        assertEquals("60",updated.values.get("/proc/sys/vm/swappiness"));
        assertEquals(original,existing.values);
        assertTrue(AdvisorTrialProfile.stillCurrent(existing,java.util.Collections.singletonList(existing)));
        assertFalse(AdvisorTrialProfile.stillCurrent(existing,java.util.Collections.singletonList(updated)));
        assertFalse(AdvisorTrialProfile.stillCurrent(existing,java.util.Collections.emptyList()));
    }
    @Test public void advisorUpdateRejectsConflictWithSavedMinimumAndForeignDevice()throws Exception{
        HardwareSnapshot snapshot=supported();
        SessionRecommendations.Trial trial=policyTrial(SessionRecommendations.assess(read(this::stable),LOCAL,snapshot,BATTERY),0);
        java.util.Map<String,String> original=new java.util.LinkedHashMap<>();
        original.put(ROOT+"0/scaling_min_freq","1800000");
        original.put(trial.key,"2000000");
        com.hydra.kernelmanager.profiles.TuningProfile existing=com.hydra.kernelmanager.profiles.TuningProfile.create("Gaming","test | kernel",original);
        for(String device:new String[]{existing.device,"other | kernel"}){
            try{
                AdvisorTrialProfile.updateSelected(existing,device,java.util.Collections.singletonList(trial),snapshot);
                fail("Incompatible merge must be rejected");
            }catch(IllegalArgumentException expected){}
        }
        assertEquals(original,existing.values);
    }

    private String clamp(String min,String max){
        String g="SCHED\t/dev/cpuctl/top-app\t";
        return g+"leaf\tyes\n"+g+"cpu.uclamp.min\t"+min+"\n"+g+"cpu.uclamp.max\t"+max+"\n"
                +g+"cpu.uclamp.min_writable\tyes\n"+g+"cpu.uclamp.max_writable\tyes\n";
    }
    private HardwareSnapshot scheduling(String extra){
        return HardwareSnapshot.parse(policy(0,"0 1","1000000","2000000","1000000 1800000 2000000 2200000")
                +policy(2,"2","1000000","2000000","1000000 1800000 2000000 2200000")+extra);
    }
    @Test public void pressureRelaxesClampEvenWithoutHigherClock()throws Exception{
        HardwareSnapshot hw=HardwareSnapshot.parse(policy(0,"0 1 2","1000000","2000000","1000000 1800000 2000000")+clamp("0","95.50"));
        SessionStatistics stats=read(this::pressure);
        SessionRecommendations.Trial trial=SchedulingAdvice.assess(stats,LOCAL,hw,PERFORMANCE).clamp;
        assertNotNull(trial);
        assertEquals("95.50%",trial.display(trial.expected));
        assertEquals("max",trial.encoded(trial.requested));
        assertEquals("max",AdvisorTrialProfile.createSelected("Clamp","test",Arrays.asList(trial),hw).values.get("/dev/cpuctl/top-app/cpu.uclamp.max"));
        for(String changed:new String[]{clamp("0","90"),clamp("0","95.50").replace("max_writable\tyes","max_writable\tno")}){
            try{
                AdvisorTrialProfile.createSelected("Clamp","test",Arrays.asList(trial),scheduling(changed));
                fail();
            }catch(IllegalArgumentException expected){}
        }
    }
    @Test public void batteryFloorRequiresAllCoresLightAndStable()throws Exception{
        HardwareSnapshot hw=scheduling(clamp("17","max"));
        SessionStatistics light=allHeadroom("-4");
        SessionRecommendations.Trial trial=SchedulingAdvice.assess(light,LOCAL,hw,BATTERY).clamp;
        assertNotNull(trial);
        assertEquals("15.00",AdvisorTrialProfile.createSelected("Clamp","test",Arrays.asList(trial),hw).values.get(trial.key));
        assertNull(SchedulingAdvice.assess(light,LOCAL,hw,BALANCED).clamp);
        assertNull(SchedulingAdvice.assess(read(this::stable),LOCAL,hw,BATTERY).clamp);
        assertNull(SchedulingAdvice.assess(light,LOCAL,scheduling(clamp("0","max")),BATTERY).clamp);
    }
    @Test public void schedulingRejectsUntrustedOrUnsupportedTargets()throws Exception{
        SessionStatistics slow=read(this::pressure);
        String v1=clamp("0","80"),v2=v1.replace("/dev/cpuctl","/sys/fs/cgroup");
        String verified=v2+"SCHED\t/sys/fs/cgroup/top-app\tcgroup2_verified\tyes\nSCHED\t/sys/fs/cgroup/top-app\tcgroup.type\tdomain\n";
        assertNotNull(SchedulingAdvice.assess(slow,LOCAL,scheduling(verified),PERFORMANCE).clamp);
        for(String bad:new String[]{v2,v1+verified,v1.replace("leaf\tyes","leaf\tno"),v1.replace("max_writable\tyes","max_writable\tno"),
                clamp("90","80"),clamp("0","max"),clamp("0","bad"),v1.replace("top-app","foreground")})
            assertNull(SchedulingAdvice.assess(slow,LOCAL,scheduling(bad),PERFORMANCE).clamp);
        assertNull(SchedulingAdvice.assess(slow,null,scheduling(v1),PERFORMANCE).clamp);
        assertNull(SchedulingAdvice.assess(slow,LOCAL,scheduling(v1),BATTERY).clamp);
        assertNull(SchedulingAdvice.assess(read(i->pressure(i).replace(",1800,0,-4,1",",1800,3,-4,1")),LOCAL,scheduling(v1),PERFORMANCE).clamp);
    }
    @Test public void cpusetAndGovernorAreChecksOnly()throws Exception{
        String mask="SCHED\t/dev/cpuset/top-app\t";
        HardwareSnapshot hw=scheduling("CPU\t"+ROOT+"0\tscaling_governor\tpowersave\n"
                +"SCHED\t/sys/devices/system/cpu\tpossible\t0-2\nSCHED\t/sys/devices/system/cpu\tonline\t0-2\n"
                +"SCHED\t/dev/cpuset\tcpus\t0-2\nSCHED\t/dev/cpuset\teffective_cpus\t0-2\n"
                +mask+"leaf\tyes\n"+mask+"cpus_writable\tyes\n"+mask+"cpus\t0-1\n"+mask+"effective_cpus\t0-1\n");
        SchedulingAdvice advice=SchedulingAdvice.assess(read(this::pressure),LOCAL,hw,PERFORMANCE);
        assertEquals(2,advice.checks.size());
        assertNull(advice.clamp);
    }

    private KernelRecord boundaries(String settings,String before,String after){
        return new KernelRecord(settings+"@elapsed\t1000\n"+before,settings+"@elapsed\t181000\n"+after,settings,180);
    }
    @Test public void snapshotPairingAndCounterReset(){
        String field="/proc/sys/vm/swappiness\t120\n";
        KernelRecord valid=boundaries(field,"@io\t1000\n@memory\t10\n","@io\t3601000\n@memory\t1\n");
        assertTrue(valid.comparable());
        assertEquals(2.0,valid.pressure("io"),.001);
        assertTrue(Double.isNaN(valid.pressure("memory")));
        assertFalse(new KernelRecord(field+"@elapsed\t1000",field+"@elapsed\t13000",field,180).paired);
        assertFalse(boundaries(field,"/sys/block/zram0/disksize\t1000\n","").allows("/proc/sys/vm/swappiness"));
        assertFalse(new KernelRecord(field+"@elapsed\t1000",field+"@elapsed\t181000",field.replace("120","100"),180).allows("/proc/sys/vm/swappiness"));
        assertTrue(KernelRecord.validId(java.util.UUID.randomUUID().toString()));
        assertFalse(KernelRecord.validId("../not-a-record"));
    }
    @Test public void activePerPolicyRatesAndDynamicGovernorAreSeparateTrials()throws Exception{
        SessionStatistics stats=read(this::pressure);
        for(String governor:new String[]{"schedutil","walt","powersave"}){
            String path=ROOT+"0",node=governor.equals("walt")?"up_rate_limit_us":"rate_limit_us";
            String group=path+"/"+governor,field=path+"/scaling_governor";
            String cpu="CPU\t"+path+"\t",dir="SCHED\t"+group+"\t";
            String fields=cpu+"related_cpus\t0 1 2\n"+cpu+"scaling_driver\tqcom\n"+cpu+"scaling_governor\t"+governor+"\n"
                    +cpu+"scaling_available_governors\tpowersave schedutil walt\n"+dir+node+"\t20000\n"+dir+node+"_writable\tyes\n";
            HardwareSnapshot hw=HardwareSnapshot.parse(fields);
            String raw="@"+path+"/governor_writable\tyes\n"+path+"/related_cpus\t0 1 2\n"+field+"\t"+governor+"\n"+group+"/"+node+"\t20000\n";
            KernelRecord r=boundaries(raw,"","");
            KernelTrials trials=KernelTrials.assess(stats,LOCAL,r,PERFORMANCE,hw);
            assertEquals(governor,1,trials.options.size());
            KernelTrials.Option trial=trials.options.get(0);
            assertEquals(governor.equals("powersave")?"schedutil":"10000",trial.after);
            assertEquals(1,trial.validate(hw,"Single","device").values.size());
            assertTrue(KernelTrials.assess(stats,LOCAL,boundaries(raw,"/sys/a\t1\n","/sys/a\t2\n"),PERFORMANCE,hw).options.isEmpty());
            assertTrue(KernelTrials.assess(stats,LOCAL,r,BATTERY,hw).options.isEmpty());
        }
    }
    @Test public void memoryAndStorageRequireIndependentPressureAndTraffic()throws Exception{
        SessionStatistics stats=read(this::pressure);
        String vm="/proc/sys/vm",queue="/sys/block/sda/queue";
        String settings=vm+"/swappiness\t120\n"+queue+"/scheduler\t[none] mq-deadline\n"+queue+"/read_ahead_kb\t1024\n";
        String io="IO\t"+queue+"\t";
        String nodes="MEM\t"+vm+"\tswappiness\t120\nMEM\t"+vm+"\tswappiness_writable\tyes\n"
                +io+"scheduler\t[none] mq-deadline\n"+io+"scheduler_writable\tyes\n"+io+"read_ahead_kb\t1024\n"+io+"read_ahead_kb_writable\tyes\n";
        HardwareSnapshot hw=HardwareSnapshot.parse(nodes);
        String first="@memory\t0\n@io\t0\n@pswpin\t0\n@pswpout\t0\n@/dev/block/zram0/used_kb\t0\n@/sys/block/sda/reads\t0\n@/sys/block/sda/sectors\t0\n";
        String last="@memory\t3600000\n@io\t7200000\n@pswpin\t4000\n@pswpout\t5000\n@/dev/block/zram0/used_kb\t800\n@/sys/block/sda/reads\t5000\n@/sys/block/sda/sectors\t20000\n";
        KernelRecord r=boundaries(settings,first,last);
        KernelTrials trials=KernelTrials.assess(stats,LOCAL,r,BALANCED,hw);
        assertEquals(3,trials.options.size());
        Set<String> values=new HashSet<>();
        for(KernelTrials.Option trial:trials.options)values.add(trial.after);
        assertEquals(new HashSet<>(Arrays.asList("115","768","mq-deadline")),values);
        assertTrue(KernelTrials.assess(stats,LOCAL,r,PERFORMANCE,hw).options.stream().anyMatch(o->"110".equals(o.after)));
        assertEquals(2,KernelTrials.assess(stats,LOCAL,boundaries(settings,first,last.replace("zram0","other")),BALANCED,hw).options.size());
        assertTrue(KernelTrials.assess(stats,LOCAL,boundaries(settings,first,first),BALANCED,hw).options.isEmpty());
        assertTrue(KernelTrials.assess(stats,null,r,BALANCED,hw).options.isEmpty());
        assertTrue(KernelTrials.assess(stats,LOCAL,r,BALANCED,HardwareSnapshot.parse(nodes.replace("yes","no"))).options.isEmpty());
        assertTrue(KernelTrials.assess(read(this::stable),LOCAL,r,BALANCED,hw).options.isEmpty());
        try{
            trials.options.get(0).validate(HardwareSnapshot.parse(nodes.replace("120","100")),"Test","device");
            fail();
        }catch(IllegalArgumentException expected){}
    }
    @Test public void postGameWaltChangeKeepsFrequencyTrials()throws Exception{
        SessionRecommendations base=SessionRecommendations.assess(allHeadroom("-4"),LOCAL,allHardware(true),BALANCED);
        assertEquals(3,base.trials.size());
        String boost="/proc/sys/walt/sched_boost\t";
        String settings=ROOT+"0/scaling_max_freq\t2000000\n"+ROOT+"2/scaling_max_freq\t2000000\n"
                +GpuLimitTransaction.PATH+"/max_freq\t600000000\n"+ROOT+"0/walt/boost\t25\n";
        String start=settings+boost+"2\n@elapsed\t1000",stop=settings+boost+"2\n@elapsed\t181000";
        KernelRecord record=new KernelRecord(start,stop,settings+boost+"1",180);
        assertTrue(record.summary().contains("2 → 2 → 1"));
        assertTrue(record.summary().contains("1 setting differs only"));
        assertEquals(3,base.forRecord(record).trials.size());
        KernelRecord corrected=new KernelRecord(start+"\n/proc/sys/vm/swappiness\t1",stop+"\n/proc/sys/vm/swappiness\t1",
                settings+boost+"1\n/proc/sys/vm/swappiness\t151",180);
        assertEquals(3,base.forRecord(corrected).trials.size());
        assertFalse(corrected.allows("/proc/sys/vm/swappiness"));
        assertFalse(record.allows(ROOT+"0/walt/boost"));
        KernelRecord changed=new KernelRecord(start,stop.replace(boost+"2",boost+"1"),settings+boost+"1",180);
        assertEquals(1,base.forRecord(changed).trials.size());
        assertEquals(GpuLimitTransaction.PATH+"/max_freq",base.forRecord(changed).trial.key);
        assertEquals(3,base.forRecord(KernelRecord.EMPTY).trials.size());
    }
    @Test public void changedSettingsAffectOnlyRelatedTrials(){
        String cpu=ROOT+"0/scaling_max_freq",other=ROOT+"2/scaling_max_freq",gpu=GpuLimitTransaction.PATH+"/max_freq";
        String vm="/proc/sys/vm/swappiness",disk="/sys/block/sda/queue/scheduler",disk2="/sys/block/sdb/queue/scheduler";
        String settings=cpu+"\t1000\n"+other+"\t1000\n"+gpu+"\t600000000\n"+vm+"\t120\n"+disk+"\t[none]\n"+disk2+"\t[none]\n";
        for(String target:Arrays.asList(cpu,other,gpu,vm,disk,disk2)){
            KernelRecord r=new KernelRecord(settings+"@elapsed\t0",settings+"@elapsed\t180000",settings.replace(target+"\t",target+"\t9"),180);
            for(String key:Arrays.asList(cpu,other,gpu,vm,disk,disk2))assertEquals(!target.equals(key),r.allows(key));
        }
        KernelRecord partial=new KernelRecord(settings+"@elapsed\t0","",settings,180);
        assertFalse(partial.allows(gpu));
    }
    @Test public void directApplyIncludesOnlyReviewedTargetsAndRejectsStaleHardware()throws Exception{
        HardwareSnapshot hw=allHardware(true);
        SessionStatistics stats=allHeadroom("-4");
        AdvisorPlan plan=new AdvisorPlan(stats,LOCAL,KernelRecord.EMPTY,BALANCED,hw);
        AdvisorPlan.Item gpu=plan.items.get(1);
        java.util.List<com.hydra.kernelmanager.root.RootController.BatchItem> changes=
                plan.applyChanges(java.util.Collections.singletonList(gpu),"test",hw);
        assertEquals(1,changes.size());
        assertEquals(GpuLimitTransaction.PATH+"/max_freq",changes.get(0).key);
        assertEquals(gpu.after,changes.get(0).requested);
        assertEquals(2,plan.applyChanges(plan.items,"test",hw).size());
        HardwareSnapshot stale=allHardware(false);
        try{
            new AdvisorPlan(stats,LOCAL,KernelRecord.EMPTY,BALANCED,stale).applyChanges(plan.items,"test",stale);
            fail("A blocked target must reject the entire selection");
        }catch(IllegalArgumentException expected){assertTrue(expected.getMessage().contains("changed"));}
    }

    @Test public void jointPlanOmitsUnusedCapsAndSavesBothActiveLimits()throws Exception{
        HardwareSnapshot hw=allHardware(true);
        AdvisorPlan plan=new AdvisorPlan(allHeadroom("-4"),LOCAL,KernelRecord.EMPTY,BALANCED,hw);
        assertEquals(3,plan.frequencies.trials.size());
        assertEquals(2,plan.items.size());
        TuningProfile profile=plan.profile(plan.items,null,"Plan","test",hw);
        assertTrue(profile.values.containsKey(ROOT+"0/scaling_max_freq"));
        assertFalse(profile.values.containsKey(ROOT+"2/scaling_max_freq"));
        assertTrue(profile.values.containsKey(GpuLimitTransaction.PATH+"/max_freq"));
    }

    @Test public void separateBurstsCannotEachSpendTheBalancedAllowance()throws Exception{
        StringBuilder csv=new StringBuilder(HEADER.trim()).append(",GPU Frequency (MHz)\n");
        for(int i=0;i<=180;i++){
            // Each endpoint contributes one second out of 180. Together they exceed 1%.
            String row=stable(i).replace(",70,1800,",",25,1400,").replace(",2000,",",1400,");
            if(i==0)row=row.replace(",25,1400,0,",",65,2000,0,");
            if(i==180)row=row.replace(",45,30,1400,",",65,30,1400,");
            csv.append(i).append(',').append(i*1000).append(',').append(row).append(",600\n");
        }
        SessionStatistics stats=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
        HardwareSnapshot hw=allHardware(true);
        AdvisorPlan plan=new AdvisorPlan(stats,LOCAL,KernelRecord.EMPTY,BALANCED,hw);
        assertEquals(2,plan.frequencies.trials.stream().filter(t->!t.unusedHeadroom).count());
        assertEquals(1,plan.items.size());
        assertEquals(ROOT+"2/scaling_max_freq",plan.items.get(0).key);
    }

    @Test public void sharedBurstAndCoverageLimitsApplyToTheWholePlan(){
        WorkloadDemand samples=new WorkloadDemand();
        for(int i=0;i<100;i++)samples.add(i<3?85:80,1000,80,1000,1);
        AdvisorPlan.Exposure cpu=new AdvisorPlan.Exposure(),gpu=new AdvisorPlan.Exposure();
        cpu.add(samples,100,1000,.80);
        gpu.add(samples,100,1000,.80);
        assertTrue(cpu.fits(new AdvisorPlan.Exposure(),true));
        assertFalse(cpu.fits(new AdvisorPlan.Exposure(),false));
        assertFalse(gpu.fits(cpu,true));
        cpu.above=gpu.above=0;
        cpu.missing=.15;
        gpu.missing=.06;
        assertFalse(gpu.fits(cpu,true));
    }

    @Test public void policyFiveRejectsIncompatibleSavedHispeed(){
        String policy=ROOT+"5/";
        AdvisorPlan.Item speed=new AdvisorPlan.Item(new KernelTrials.Option(policy+"walt/hispeed_freq","1190400","1056000","hispeed",""));
        AdvisorPlan.Item rate=new AdvisorPlan.Item(new KernelTrials.Option(policy+"walt/up_rate_limit_us","0","100","rate",""));
        AdvisorPlan.Item other=new AdvisorPlan.Item(new KernelTrials.Option(ROOT+"2/scaling_max_freq","2073600","1824000","cap",""));
        for(String target:Arrays.asList("940800","787200")){
            AdvisorPlan.Item cap=new AdvisorPlan.Item(new KernelTrials.Option(policy+"scaling_max_freq","1056000",target,"cap",""));
            List<AdvisorPlan.Item> all=Arrays.asList(other,cap,rate,speed);
            assertTrue(AdvisorPlan.conflict(all,null).contains("Policy 5"));
            assertNull(AdvisorPlan.conflict(Arrays.asList(other,rate,speed),null));
            TuningProfile old=TuningProfile.create("Old","test",java.util.Collections.singletonMap(speed.key,speed.after));
            assertNotNull(AdvisorPlan.conflict(Arrays.asList(cap),old));
        }
        assertNotNull(AdvisorPlan.conflict(Arrays.asList(rate,rate),null));
    }

    @Test public void stablePolicyOffersIndependentWaltStepsWithPostGameBoostDrift()throws Exception{
        String path=ROOT+"0",gov=path+"/walt";
        String nodes=policy(0,"0 1 2","1000000","2000000","1000000 1400000 1600000 1800000 2000000 2200000")
                +"CPU\t"+path+"\tscaling_governor\twalt\n";
        String raw=path+"/related_cpus\t0 1 2\n"+path+"/scaling_governor\twalt\n"
                +path+"/scaling_max_freq\t2000000\n"+path+"/scaling_min_freq\t1000000\n";
        for(String[] pair:new String[][]{{"hispeed_freq","1800000"},{"hispeed_load","90"},{"rtg_boost_freq","1600000"},{"up_rate_limit_us","0"}}){
            nodes+="SCHED\t"+gov+"\t"+pair[0]+"\t"+pair[1]+"\nSCHED\t"+gov+"\t"+pair[0]+"_writable\tyes\n";
            raw+=gov+"/"+pair[0]+"\t"+pair[1]+"\n";
        }
        String boost="/proc/sys/walt/sched_boost\t";
        KernelRecord r=new KernelRecord(raw+boost+"2\n@elapsed\t0",raw+boost+"2\n@elapsed\t180000",raw+boost+"1",180);
        HardwareSnapshot hw=HardwareSnapshot.parse(nodes);
        SessionStatistics s=allHeadroom("-4");
        AdvisorPlan plan=new AdvisorPlan(s,LOCAL,r,BATTERY,hw);
        List<AdvisorPlan.Item> picked=plan.items;
        TuningProfile saved=plan.profile(picked,null,"Mixed","test",hw);
        assertTrue(saved.values.containsKey(path+"/scaling_max_freq"));
        assertEquals(1,picked.size());
        assertEquals(4,plan.retained.size());
        HardwareSnapshot fixed=HardwareSnapshot.parse(nodes+"CPU\t"+path+"\tscaling_max_freq_writable\tno\n");
        AdvisorPlan governorOnly=new AdvisorPlan(s,LOCAL,r,BATTERY,fixed);
        assertEquals(1,governorOnly.items.size());
        assertEquals(gov+"/hispeed_freq",governorOnly.items.get(0).key);
        assertEquals("1600000",governorOnly.profile(governorOnly.items,null,"WALT","test",fixed)
                .values.get(gov+"/hispeed_freq"));
        assertEquals(picked.size(),saved.values.size());
        TuningProfile old=TuningProfile.create("Old","test",java.util.Collections.singletonMap(path+"/scaling_min_freq","1000000"));
        TuningProfile merged=plan.profile(picked,old,"Ignored","test",hw);
        assertEquals(old.id,merged.id);
        assertEquals(old.name,merged.name);
        assertEquals("1000000",merged.values.get(path+"/scaling_min_freq"));
        assertEquals(picked.size()+1,merged.values.size());
        TuningProfile stacked=TuningProfile.create("Stacked","test",java.util.Collections.singletonMap(gov+"/hispeed_load","95"));
        try{
            plan.profile(picked,stacked,"Ignored","test",hw);
            fail("Retained boost changes must not bypass the joint plan");
        }catch(IllegalArgumentException expected){assertTrue(expected.getMessage().contains("other CPU"));}

        HardwareSnapshot changed=HardwareSnapshot.parse(nodes.replace("scaling_max_freq\t2000000","scaling_max_freq\t1800000"));
        try{
            new AdvisorPlan(s,LOCAL,r,BATTERY,changed).profile(picked,null,"Stale","test",changed);
            fail("Expected stale plan rejection");
        }catch(IllegalArgumentException expected){assertTrue(expected.getMessage().contains("changed"));}
        KernelTrials trials=KernelTrials.assess(s,LOCAL,r,BATTERY,hw);
        Set<String> targets=new HashSet<>();
        for(KernelTrials.Option item:trials.options){
            assertEquals(1,item.validate(hw,"Trial","test").values.size());
            targets.add(item.after);
        }
        assertEquals(new HashSet<>(Arrays.asList("1600000","95","1400000","100")),targets);
        assertEquals(2,KernelTrials.assess(s,LOCAL,r,BALANCED,hw).options.size());
        assertTrue(KernelTrials.assess(s,LOCAL,r,PERFORMANCE,hw).options.isEmpty());
        assertTrue(KernelTrials.assess(s,LOCAL,r,BATTERY,HardwareSnapshot.parse(nodes.replace("yes","no"))).options.isEmpty());
        KernelReview review=new KernelReview(r,BATTERY,SessionRecommendations.assess(s,LOCAL,hw,BATTERY).forRecord(r),trials,null,hw);
        assertTrue(review.missing.stream().anyMatch(x->x.contains("governor")));
        assertFalse(review.keep.stream().anyMatch(x->x.contains("hispeed frequency")));
        assertTrue(review.missing.stream().anyMatch(x->x.contains("cpuset")));
        assertTrue(KernelTrials.assess(s,LOCAL,boundaries(raw,boost+"2\n",boost+"1\n"),BATTERY,hw).options.isEmpty());
    }

    @Test public void cpuMaskRequiresVeryLightSingletonAndVerifiedGroup()throws Exception{
        String group="SCHED\t/dev/cpuset/top-app\t";
        String raw=ROOT+"0/related_cpus\t0 1 2\n"+ROOT+"3/related_cpus\t3\n/dev/cpuset/top-app/cpus\t0-3\n";
        String nodes=policy(0,"0 1 2","1000000","2000000","1000000 2000000")
                +policy(3,"3","1000000","2000000","1000000 2000000").replace("2200000","2600000")
                +"SCHED\t/sys/devices/system/cpu\tpossible\t0-3\nSCHED\t/sys/devices/system/cpu\tonline\t0-3\n"
                +"SCHED\t/dev/cpuset\tcpus\t0-3\nSCHED\t/dev/cpuset\teffective_cpus\t0-3\n"
                +group+"leaf\tyes\n"+group+"cpus_writable\tyes\n"+group+"cpus\t0-3\n"+group+"effective_cpus\t0-3\n";
        KernelRecord record=boundaries(raw,"","");
        StringBuilder csv=new StringBuilder(HEADER.trim()).append(",CPU 3 (%),CPU 3 Frequency (MHz)\n");
        for(int i=0;i<=180;i++)csv.append(i+","+i*1000+","+stable(i).replace(",70,1800,",",25,1400,")+",5,1400\n");
        SessionStatistics stats=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
        HardwareSnapshot hw=HardwareSnapshot.parse(nodes);
        KernelTrials battery=KernelTrials.assess(stats,LOCAL,record,BATTERY,hw);
        assertEquals(1,battery.options.size());
        assertEquals("0-2",battery.options.get(0).after);
        assertTrue(KernelTrials.assess(stats,LOCAL,record,BALANCED,hw).options.isEmpty());
        assertTrue(KernelTrials.assess(stats,LOCAL,record,BATTERY,HardwareSnapshot.parse(nodes.replace("yes","no"))).options.isEmpty());
    }
    @Test public void reviewExplainsReadOnlyAndUnavailableSettings()throws Exception{
        SessionStatistics stats=allHeadroom("-4");
        String walt=ROOT+"0/walt";
        String raw=walt+"/hispeed_load\t90\n/proc/sys/vm/swappiness\t100\n/sys/block/sda/queue/read_ahead_kb\t512\n";
        HardwareSnapshot hw=scheduling("CPU\t"+ROOT+"0\tscaling_governor\twalt\nSCHED\t"+walt+"\thispeed_load_writable\tno\n");
        KernelRecord record=boundaries(raw,"","");
        KernelReview report=new KernelReview(record,BATTERY,SessionRecommendations.assess(stats,LOCAL,hw,BATTERY).forRecord(record),
                KernelTrials.assess(stats,LOCAL,record,BATTERY,hw),null,hw);
        assertTrue(report.keep.stream().anyMatch(line->line.contains("hispeed load")&&line.contains("Read-only")));
        assertTrue(report.missing.stream().anyMatch(line->line.contains("Memory pressure counters")));
        assertTrue(report.missing.stream().anyMatch(line->line.contains("I/O pressure counters")));
    }

    private SessionStatistics batchSession(String id,Rows rows)throws Exception{
        StringBuilder csv=new StringBuilder(HEADER.replace("PERFORMANCE READINGS",
                "Meta HYDRA recording,"+id+"\nPERFORMANCE READINGS").trim()).append(",GPU Frequency (MHz)\n");
        for(int second=0;second<=180;second++)
            csv.append(second).append(',').append(second*1000).append(',').append(rows.at(second))
                    .append(',').append(second%10==0?600:400).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private String batchLight(int second){
        return stable(second).replace(",70,1800,",",25,1400,");
    }
    private static final String ID_ONE="11111111-1111-4111-8111-111111111111";
    private static final String ID_TWO="22222222-2222-4222-8222-222222222222";
    private static final String BATCH_SETTINGS=ROOT+"0/scaling_max_freq\t2000000\n"
            +ROOT+"2/scaling_max_freq\t2000000\n"+GpuLimitTransaction.PATH+"/max_freq\t600000000\n";
    private BatchAnalysis batch(SessionStatistics a,SessionStatistics b,KernelRecord first,KernelRecord second){
        return new BatchAnalysis(Arrays.asList(a,b),Arrays.asList(first,second),Arrays.asList("First","Second"));
    }
    @Test public void batchKeepsTheWholeUnitedPlanAndUsesExistingApplyValidation()throws Exception{
        SessionStatistics a=batchSession(ID_ONE,this::batchLight),b=batchSession(ID_TWO,this::batchLight);
        KernelRecord r=boundaries(BATCH_SETTINGS,"","");
        BatchAnalysis batch=batch(a,b,r,r);
        assertTrue(batch.blockers(LOCAL).toString(),batch.blockers(LOCAL).isEmpty());
        HardwareSnapshot hw=allHardware(true);
        BatchAnalysis.Plan p=batch.assess(LOCAL,BALANCED,hw);
        assertEquals(2,p.items.size());
        assertEquals(2,p.applyChanges(p.items,"test",hw).size());
        assertEquals(2,p.profile(p.items,null,"Batch","test",hw).values.size());
        assertEquals(1,p.profile(java.util.Collections.singletonList(p.items.get(0)),null,"Subset","test",hw).values.size());
        try{
            batch.assess(LOCAL,BALANCED,allHardware(false)).applyChanges(p.items,"test",allHardware(false));
            fail("A stale GPU target must block the selected plan");
        }catch(IllegalArgumentException expected){}
    }
    @Test public void batchDoesNotVoteAwayPressureOrAcceptConflictingBaselines()throws Exception{
        SessionStatistics a=batchSession(ID_ONE,this::batchLight),b=batchSession(ID_TWO,this::pressure);
        KernelRecord r=boundaries(BATCH_SETTINGS,"","");
        assertTrue(batch(a,b,r,r).assess(LOCAL,BATTERY,allHardware(true)).items.isEmpty());
        SessionStatistics duplicate=batchSession(ID_ONE,this::batchLight);
        assertFalse(batch(a,duplicate,r,r).blockers(LOCAL).isEmpty());
        assertFalse(batch(a,b,r,KernelRecord.EMPTY).blockers(LOCAL).isEmpty());
        KernelRecord changed=boundaries(BATCH_SETTINGS.replace("2000000","1800000"),"","");
        assertFalse(batch(a,b,r,changed).blockers(LOCAL).isEmpty());
        try{
            batch(a,b,r,r).refreshed(Arrays.asList(r,changed));
            fail("Modified boundaries must block application");
        }catch(IllegalArgumentException expected){}
    }
    @Test public void batchIntersectsCompletePlansNotIndividualCandidates()throws Exception{
        AdvisorPlan full=new AdvisorPlan(allHeadroom("-4"),LOCAL,KernelRecord.EMPTY,BALANCED,allHardware(true));
        assertEquals(2,full.items.size());
        AdvisorPlan.Item first=full.items.get(0),second=full.items.get(1);
        assertEquals(1,BatchAnalysis.common(Arrays.asList(full.items,java.util.Collections.singletonList(first))).size());
        assertTrue(BatchAnalysis.common(Arrays.asList(java.util.Collections.singletonList(first),
                java.util.Collections.singletonList(second))).isEmpty());
        SessionRecommendations.Trial original=first.limit;
        AdvisorPlan.Item conflicting=new AdvisorPlan.Item(new SessionRecommendations.Trial(
                SessionRecommendations.Direction.RAISE,original.key,original.targetLabel,original.expected,original.expected+200000,
                original.reason,original.risk,original.confidence,false));
        assertTrue(BatchAnalysis.common(Arrays.asList(java.util.Collections.singletonList(first),
                java.util.Collections.singletonList(conflicting))).isEmpty());
    }

    @Test public void batchUsesHighestEligibleLowerCapAndRerunsUnitedPlan()throws Exception{
        HardwareSnapshot hw=allHardware(true,"1000000 1400000 1600000 1800000 2000000 2200000");
        SessionStatistics light=batchSession(ID_ONE,this::batchLight);
        SessionStatistics heavy=batchSession(ID_TWO,i->batchLight(i).replace(",45,30,",",45,55,"));
        KernelRecord r=boundaries(BATCH_SETTINGS,"","");
        String key=ROOT+"0/scaling_max_freq";
        AdvisorPlan low=new AdvisorPlan(light,LOCAL,r,BALANCED,hw);
        AdvisorPlan high=new AdvisorPlan(heavy,LOCAL,r,BALANCED,hw);
        assertEquals("1400000",low.items.stream().filter(item->item.key.equals(key)).findFirst().get().after);
        assertEquals("1800000",high.items.stream().filter(item->item.key.equals(key)).findFirst().get().after);
        BatchAnalysis.Plan common=batch(light,heavy,r,r).assess(LOCAL,BALANCED,hw);
        assertEquals(common.notes.toString(),2,common.items.size());
        TuningProfile profile=common.profile(common.items,null,"Batch","test",hw);
        assertEquals("1800000",profile.values.get(key));
        assertTrue(profile.values.containsKey(GpuLimitTransaction.PATH+"/max_freq"));
        assertEquals(2,common.applyChanges(common.items,"test",hw).size());
        assertTrue(common.details(common.items.stream().filter(item->item.key.equals(key)).findFirst().get())
                .contains("rather than"));
        BatchAnalysis.Plan reversed=batch(heavy,light,r,r).assess(LOCAL,BALANCED,hw);
        assertEquals(profile.values,reversed.profile(reversed.items,null,"Batch","test",hw).values);
        for(AdvisorPlan validated:common.plans)
            assertEquals(profile.values,validated.profile(common.items,null,"Batch","test",hw).values);
        try{
            high.forBatch(low.items,heavy,BALANCED,hw);
            fail("A more aggressive cap than the recording supports must be rejected");
        }catch(IllegalArgumentException expected){}
        AdvisorPlan.Item original=low.items.stream().filter(item->item.key.equals(key)).findFirst().get();
        SessionRecommendations.Trial limit=original.limit;
        AdvisorPlan.Item unsupported=new AdvisorPlan.Item(new SessionRecommendations.Trial(
                limit.direction,limit.key,limit.targetLabel,limit.expected,1500000,
                limit.reason,limit.risk,limit.confidence,false));
        try{
            low.forBatch(java.util.Collections.singletonList(unsupported),light,BALANCED,hw);
            fail("An unsupported step must fail hardware validation");
        }catch(IllegalArgumentException expected){}
    }
    @Test public void batchNeverCompromisesNonFrequencyTargets()throws Exception{
        String key="/proc/sys/vm/swappiness";
        KernelTrials.Option a=new KernelTrials.Option(key,"120","115","Swappiness","First evidence");
        KernelTrials.Option b=new KernelTrials.Option(key,"120","110","Swappiness","Second evidence");
        assertTrue(BatchAnalysis.common(Arrays.asList(
                java.util.Collections.singletonList(new AdvisorPlan.Item(a)),
                java.util.Collections.singletonList(new AdvisorPlan.Item(b)))).isEmpty());
    }

    @Test public void batchWithholdsMemoryAndIoTrialsWhenOneRecordingLacksTheirEvidence()throws Exception{
        Rows varying=second->batchLight(second).replace("game,120,",second<90?"game,120,":"game,75,");
        SessionStatistics a=batchSession(ID_ONE,varying),b=batchSession(ID_TWO,varying);
        assertTrue(SessionRecommendations.has(a,SessionFindings.Kind.FPS_VARIATION));
        assertFalse(SessionRecommendations.has(a,SessionFindings.Kind.CPU_PRESSURE));
        String vm="/proc/sys/vm",queue="/sys/block/sda/queue";
        String settings=vm+"/swappiness\t120\n"+queue+"/scheduler\t[none] mq-deadline\n"+queue+"/read_ahead_kb\t1024\n";
        String io="IO\t"+queue+"\t";
        HardwareSnapshot hw=HardwareSnapshot.parse("MEM\t"+vm+"\tswappiness\t120\nMEM\t"+vm+"\tswappiness_writable\tyes\n"
                +io+"scheduler\t[none] mq-deadline\n"+io+"scheduler_writable\tyes\n"+io+"read_ahead_kb\t1024\n"+io+"read_ahead_kb_writable\tyes\n");
        String first="@memory\t0\n@io\t0\n@pswpin\t0\n@pswpout\t0\n@/dev/block/zram0/used_kb\t0\n@/sys/block/sda/reads\t0\n@/sys/block/sda/sectors\t0\n";
        String last="@memory\t3600000\n@io\t7200000\n@pswpin\t4000\n@pswpout\t5000\n@/dev/block/zram0/used_kb\t800\n@/sys/block/sda/reads\t5000\n@/sys/block/sda/sectors\t20000\n";
        KernelRecord pressure=boundaries(settings,first,last),quiet=boundaries(settings,first,first);
        BatchAnalysis.Plan agreed=batch(a,b,pressure,pressure).assess(LOCAL,BALANCED,hw);
        assertTrue(agreed.notes.toString(),agreed.items.stream().anyMatch(item->item.key.equals(vm+"/swappiness")));
        assertTrue(agreed.items.stream().anyMatch(item->item.key.startsWith(queue+"/")));
        assertEquals(1,agreed.items.stream().filter(item->item.key.startsWith(queue+"/")).count());
        assertTrue(batch(a,b,pressure,quiet).assess(LOCAL,BALANCED,hw).items.isEmpty());
    }
    @Test public void batchRejectsDifferentAppsChargingAndThermalConditions()throws Exception{
        SessionStatistics first=batchSession(ID_ONE,this::batchLight);
        KernelRecord r=boundaries(BATCH_SETTINGS,"","");
        for(Rows rows:Arrays.<Rows>asList(
                second->batchLight(second).replace("game,","other,"),
                second->batchLight(second).replace(",-4,1",",4,1"),
                second->batchLight(second).replace(",0,-4,1",",3,-4,1"))){
            BatchAnalysis batch=batch(first,batchSession(ID_TWO,rows),r,r);
            assertFalse(batch.blockers(LOCAL).isEmpty());
            assertTrue(batch.assess(LOCAL,BALANCED,allHardware(true)).items.isEmpty());
        }
    }

    private static KernelRecord observations(String start,String stop,String live){
        return new KernelRecord(start+"@elapsed\t0",stop+"@elapsed\t180000",live,180);
    }
    @Test public void sharedSnapshotBlockerIsExplainedOnce()throws Exception{
        String path=ROOT+"0";
        String settings=path+"/scaling_max_freq\t2000000\n"+path+"/scaling_governor\twalt\n"
                +path+"/walt/hispeed_load\t90\n"+ROOT+"2/scaling_max_freq\t2000000\n"
                +"/dev/cpuset/top-app/cpus\t0-7\n";
        KernelRecord r=observations(settings,settings.replace("0-7","0-5"),settings);
        HardwareSnapshot hw=HardwareSnapshot.parse(policy(0,"0 1","1000000","2000000","1000000 1800000 2000000")
                +policy(2,"2","1000000","2000000","1000000 1800000 2000000")+"CPU\t"+path+"\tscaling_governor\twalt\n");
        AdvisorPlan plan=new AdvisorPlan(allHeadroom("-4"),LOCAL,r,BALANCED,hw);
        assertTrue(plan.items.isEmpty());
        KernelReview review=new KernelReview(r,BALANCED,plan.frequencies,plan.extra,null,hw);
        assertEquals(1,review.missing.stream().filter(x->x.contains("top-app/cpus")&&x.contains("0-7 → 0-5 → 0-7")).count());
        assertFalse(review.missing.toString().contains("related setting changed"));
    }
}
