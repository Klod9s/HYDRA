// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.IntFunction;
import org.junit.Test;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.Objective.*;
import static org.junit.Assert.*;

public class ThermalAdvisorTest {
    private static final SessionRecommendations.Identity LOCAL=
            new SessionRecommendations.Identity("Phone","Phone","build","kernel");
    private static final String GPU=GpuLimitTransaction.PATH;
    private static final String CPU="/sys/devices/system/cpu/cpufreq/policy0";
    private static final String LIGHT_LOAD="120,40,30,35,40";
    private static final String GPU_BOUND="70,98,30,35,40";
    private SessionStatistics read(int seconds,IntFunction<String> status,IntFunction<String> load)throws IOException{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Phone\nMeta Build fingerprint,build\nMeta Kernel,kernel\n")
                .append("Meta HYDRA recording,").append(UUID.randomUUID()).append("\nPERFORMANCE READINGS\n")
                .append("Time,Time (ms),App,FPS Source,Access Mode,Thermal Status,FPS,GPU Load (%),CPU 0 (%),CPU 1 (%),")
                .append("CPU Temperature (°C),GPU Frequency (MHz),CPU 0 Frequency (MHz),CPU 1 Frequency (MHz)\n");
        for(int i=0;i<=seconds;i++)csv.append(i).append(',').append(i*1000).append(",game,SF Counter,ROOT,")
                .append(status.apply(i)).append(',').append(load.apply(i)).append(",600,2000,2000\n");
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private SessionStatistics stable(int seconds,int hot)throws IOException{
        return read(seconds,i->i>=seconds-hot?"3":"0",i->LIGHT_LOAD);
    }
    private HardwareSnapshot hardware(){
        String cpu="CPU\t"+CPU+"\t",gpu="GPU\t"+GPU+"\t";
        return HardwareSnapshot.parse(cpu+"related_cpus\t0 1\n"+cpu+"scaling_min_freq\t500000\n"+
                cpu+"scaling_max_freq\t2000000\n"+cpu+"cpuinfo_min_freq\t500000\n"+cpu+"cpuinfo_max_freq\t2200000\n"+
                cpu+"scaling_available_frequencies\t500000 1500000 1800000 2000000 2200000\n"+
                cpu+"scaling_max_freq_writable\tyes\n"+gpu+"min_freq\t300000000\n"+gpu+"max_freq\t600000000\n"+
                gpu+"available_frequencies\t300000000 450000000 550000000 600000000 650000000\n"+
                gpu+"max_freq_writable\tyes\nGPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t600000000\n");
    }
    private AdvisorPlan thermal(SessionStatistics s){
        return new AdvisorPlan(s,LOCAL,KernelRecord.EMPTY,BATTERY,hardware(),true);
    }
    @Test public void thresholdsUseElapsedTimeAndBothHotLevels()throws Exception{
        for(SessionStatistics s:Arrays.asList(stable(299,100),stable(300,29),stable(600,59)))
            assertFalse(s.thermal.eligible(s));
        SessionStatistics mixed=read(300,i->i<270?"1":i<280?"2":"3",i->LIGHT_LOAD);
        assertEquals(30,mixed.thermal.hot,1e-9);
        assertTrue(mixed.thermal.eligible(mixed));
        assertTrue(mixed.thermal.details(mixed).contains("CPU 40"));
    }
    @Test public void missingOrInvalidStatusNeverEarnsTime()throws Exception{
        for(String bad:new String[]{"","2.5","-1","7"}){
            SessionStatistics s=read(300,i->i%6==0?bad:"2",i->LIGHT_LOAD);
            assertFalse(s.thermal.eligible(s));
            assertTrue(thermal(s).items.isEmpty());
        }
        SessionStatistics gap=read(300,i->i<270||i==285?"":"2",i->LIGHT_LOAD);
        assertEquals(28,gap.thermal.hot,1e-9);
    }
    @Test public void oneCriticalSampleVetoesEveryPlan()throws Exception{
        for(String level:new String[]{"4","5","6"}){
            SessionStatistics s=read(300,i->i==0?level:"2",i->LIGHT_LOAD);
            assertFalse(s.thermal.eligible(s));
            for(SessionRecommendations.Objective goal:SessionRecommendations.Objective.values()){
                AdvisorPlan p=new AdvisorPlan(s,LOCAL,KernelRecord.EMPTY,goal,hardware());
                assertTrue(p.items.isEmpty());
                assertEquals(ThermalEvidence.COOL,p.frequencies.message);
            }
        }
    }
    @Test public void adjacentStepsOnlyAndIndependentOfStandardPlan()throws Exception{
        SessionStatistics s=read(300,i->"2",i->LIGHT_LOAD);
        AdvisorPlan p=thermal(s);
        assertEquals(2,p.items.size());
        assertEquals("1800000",p.items.get(0).after);
        assertEquals("550000000",p.items.get(1).after);
        assertEquals(-1L,SessionRecommendations.thermalTarget(2000000,1799999,1));
        assertEquals(-1L,SessionRecommendations.thermalTarget(2000000,1800000,1800001));
        assertTrue(new AdvisorPlan(s,LOCAL,KernelRecord.EMPTY,PERFORMANCE,hardware(),true).items.isEmpty());
        assertEquals("1500000",new AdvisorPlan(s,LOCAL,KernelRecord.EMPTY,BATTERY,hardware()).items.get(0).after);
    }
    @Test public void sharedCoreAndGpuSpikeAreIndependentVetoes()throws Exception{
        AdvisorPlan gpuOnly=thermal(read(300,i->"3",i->i<4?"120,40,30,99,40":LIGHT_LOAD));
        assertEquals(1,gpuOnly.items.size());
        assertEquals(GPU+"/max_freq",gpuOnly.items.get(0).key);
        AdvisorPlan cpuOnly=thermal(read(300,i->"3",i->i==55?"120,99,30,35,40":LIGHT_LOAD));
        assertEquals(1,cpuOnly.items.size());
        assertEquals(CPU+"/scaling_max_freq",cpuOnly.items.get(0).key);
    }
    @Test public void earlierDemandCannotBeDilutedByThrottledClocks()throws Exception{
        SessionStatistics s=read(600,i->i<60?"0":"3",i->i<10?"120,85,85,30,40":LIGHT_LOAD);
        assertTrue(s.thermal.eligible(s));
        assertTrue(s.findings.gpuDemand.required(.95,.80)<550);
        assertTrue(s.thermal.earlyGpu.required(.95,.80)>550);
        assertTrue(thermal(s).items.isEmpty());
    }
    @Test public void jointExposureBeforePressureCanVetoAnOtherwiseSafePair()throws Exception{
        SessionStatistics s=read(600,i->i<101?"1":"3",i->{
            if(i==10)return "120,40,85,30,40";
            if(i>=20&&i<=22)return "120,85,30,35,40";
            return LIGHT_LOAD;
        });
        AdvisorPlan p=thermal(s);
        assertEquals(2,p.frequencies.trials.size());
        assertEquals(1,p.items.size());
    }
    @Test public void moderateNeedsPressureAndNoHeatLinkedFpsLoss()throws Exception{
        for(String level:new String[]{"0","1","2"}){
            SessionStatistics s=read(300,i->level,i->i<150?LIGHT_LOAD:GPU_BOUND);
            assertEquals(650000000L,SessionRecommendations.assess(s,LOCAL,hardware(),PERFORMANCE).trial.requested);
        }
        SessionStatistics cpu=read(300,i->"2",i->i<150?LIGHT_LOAD:"70,40,97,35,40");
        assertEquals(2200000L,SessionRecommendations.assess(cpu,LOCAL,hardware(),PERFORMANCE).trial.requested);
        SessionStatistics decline=read(300,i->i<150?"0":"2",i->i<150?LIGHT_LOAD:GPU_BOUND);
        SessionStatistics warming=read(300,i->"2",i->i<150?LIGHT_LOAD:"70,98,30,35,55");
        for(SessionStatistics s:Arrays.asList(decline,warming,stable(300,300),read(300,i->"2",i->LIGHT_LOAD),
                read(300,i->i==50?"3":"2",i->i<150?LIGHT_LOAD:GPU_BOUND)))
            assertTrue(new AdvisorPlan(s,LOCAL,KernelRecord.EMPTY,PERFORMANCE,hardware()).items.isEmpty());
    }
    private KernelRecord record(){
        String values=GPU+"/max_freq\t600000000\n"+CPU+"/scaling_max_freq\t2000000\n";
        return new KernelRecord(values+"@elapsed\t100",values+"@elapsed\t300100",values,300);
    }
    private BatchAnalysis batch(SessionStatistics a,SessionStatistics b){
        return new BatchAnalysis(Arrays.asList(a,b),Arrays.asList(record(),record()),Arrays.asList("A","B"));
    }
    @Test public void severeBatchRequiresIndependentEligibilityAndHeadroom()throws Exception{
        SessionStatistics a=stable(300,90);
        BatchAnalysis good=batch(a,stable(300,31));
        assertTrue(good.assess(LOCAL,BALANCED,hardware()).items.isEmpty());
        BatchAnalysis.Plan plan=good.assess(LOCAL,BALANCED,hardware(),true);
        assertEquals(2,plan.items.size());
        assertEquals(2,plan.applyChanges(plan.items,"local",hardware()).size());
        assertTrue(batch(a,stable(300,29)).assess(LOCAL,BALANCED,hardware(),true).items.isEmpty());
        SessionStatistics busy=read(300,i->"3",i->"120,97,95,35,40");
        assertTrue(batch(a,busy).assess(LOCAL,BALANCED,hardware(),true).items.isEmpty());
    }
    @Test public void performanceBatchCannotAverageAwayModerateSlowdown()throws Exception{
        SessionStatistics a=read(300,i->"2",i->i<150?LIGHT_LOAD:GPU_BOUND);
        SessionStatistics b=read(300,i->"1",i->i<150?LIGHT_LOAD:GPU_BOUND);
        SessionStatistics c=read(300,i->i<150?"0":"2",i->i<150?LIGHT_LOAD:GPU_BOUND);
        assertEquals(1,batch(a,b).assess(LOCAL,PERFORMANCE,hardware()).items.size());
        assertTrue(batch(a,c).assess(LOCAL,PERFORMANCE,hardware()).items.isEmpty());
    }
    @Test public void rejectConflictingPlansAndStaleBoundaries()throws Exception{
        AdvisorPlan p=thermal(stable(300,60));
        SessionStatistics slow=read(300,i->"2",i->i<150?LIGHT_LOAD:GPU_BOUND);
        AdvisorPlan raise=new AdvisorPlan(slow,LOCAL,KernelRecord.EMPTY,PERFORMANCE,hardware());
        assertNotNull(AdvisorPlan.conflict(Arrays.asList(p.items.get(0),raise.items.get(0)),null));
        assertTrue(thermal(slow).items.isEmpty());
        try{
            p.applyChanges(raise.items,"local",hardware());
            fail("Performance item revalidated in a thermal trial");
        }catch(IllegalArgumentException expected){}
        KernelRecord changed=new KernelRecord(GPU+"/max_freq\t600000000\n@elapsed\t0",
                GPU+"/max_freq\t550000000\n@elapsed\t300000",GPU+"/max_freq\t550000000",300);
        assertTrue(new AdvisorPlan(stable(300,60),LOCAL,changed,BALANCED,hardware(),true).items.isEmpty());
    }
}
