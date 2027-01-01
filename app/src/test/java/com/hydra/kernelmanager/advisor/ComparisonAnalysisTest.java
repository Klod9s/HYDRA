// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.Objective.*;
import static com.hydra.kernelmanager.advisor.TrialHistory.*;
import static org.junit.Assert.*;

public class ComparisonAnalysisTest {
    private static final SessionRecommendations.Identity LOCAL=new SessionRecommendations.Identity("Phone","Phone","build","kernel");
    private static final String GPU=GpuLimitTransaction.PATH;
    private static final String KEY=GPU+"/max_freq";
    private static final long NOW=1800000000000L;

    private SessionStatistics session(String app,int fps,int watts,int heat,int frameMs)throws IOException{
        return session(app,fps,watts,heat,frameMs,300);
    }
    private SessionStatistics session(String app,int fps,int watts,int heat,int frameMs,int seconds)throws IOException{
        return workload(app,fps,watts,heat,frameMs,seconds,35);
    }
    private SessionStatistics workload(String app,int fps,int watts,int heat,int frameMs,int seconds,int load)throws IOException{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Phone\nMeta Build fingerprint,build\nMeta Kernel,kernel\n")
                .append("Meta HYDRA recording,").append(UUID.randomUUID()).append("\nPERFORMANCE READINGS\n")
                .append("Time,Time (ms),App,FPS,FPS Source,Access Mode,Thermal Status,GPU Load (%),GPU Frequency (MHz),GPU Temperature (°C),")
                .append("Power (W),Power Valid,Frame Intervals (ms)\n");
        String frames=frameMs==0?"":String.join(";",Collections.nCopies(fps,String.valueOf(frameMs)));
        for(int i=0;i<=seconds;i++)csv.append(i).append(',').append(i*1000).append(',').append(app).append(',').append(fps)
                .append(",SF Counter,ROOT,").append(heat).append(',').append(load).append(",600,").append(35+watts).append(',').append(-watts).append(',')
                .append(watts==0?0:1).append(',').append(frames).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private KernelRecord record(int cap){
        String value=KEY+"\t"+cap+"000000\n";
        return new KernelRecord(value+"@elapsed\t100",value+"@elapsed\t300100",value,300);
    }
    private Run run(int cap,int fps,int watts)throws IOException{
        return new Run(session("game",fps,watts,0,0),record(cap),NOW);
    }
    private ComparisonAnalysis analysis(Run a,Run b,Run... more){
        TrialHistory h=new TrialHistory();
        h.add(a);h.add(b);
        for(Run r:more)h.add(r);
        return new ComparisonAnalysis(a,b,h,true);
    }
    private HardwareSnapshot hardware(){
        String prefix="GPU\t"+GPU+"\t";
        return HardwareSnapshot.parse(prefix+"min_freq\t300000000\n"+prefix+"max_freq\t600000000\n"+
                prefix+"available_frequencies\t300000000 450000000 550000000 600000000 650000000\n"+
                prefix+"max_freq_writable\tyes\nGPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t600000000\n");
    }
    @Test public void singleSessionShowsHistoryOnlyForSimilarWorkAndExactChange()throws Exception{
        File dir=Files.createTempDirectory("context").toFile();
        try{
            SessionStatistics light=session("game",60,4,0,0);
            long now=System.currentTimeMillis();
            TrialHistory.remember(dir,new Run(light,record(600),now),
                    new Run(session("game",56,5,0,0),record(450),now));
            TrialContext matched=TrialContext.read(dir,light,record(600));
            assertTrue(matched.note(KEY,"600000000","450000000",BALANCED).contains("Worse"));
            assertNull(matched.note(KEY,"600000000","550000000",BALANCED));
            assertNull(matched.note(KEY,"650000000","450000000",BALANCED));
            for(SessionStatistics other:Arrays.asList(workload("game",60,4,0,0,300,88),
                    session("other",60,4,0,0),session("game",120,4,0,0),session("game",60,4,2,0))){
                assertNull(TrialContext.read(dir,other,record(600)).note(KEY,"600000000","450000000",BALANCED));
            }
            assertEquals(2,TrialHistory.read(dir,System.currentTimeMillis()).size());
            assertSame(TrialContext.EMPTY,TrialContext.read(dir,light,KernelRecord.EMPTY));
        }finally{TrialHistory.clear(dir);Files.delete(dir.toPath());}
    }
    @Test public void sameGameDifferentLoadCannotSupplyAnEarlierWinner()throws Exception{
        Run changed=new Run(workload("game",60,2,0,0,300,90),record(550),NOW);
        ComparisonAnalysis c=analysis(run(650,60,6),run(600,60,5),changed);
        assertEquals(2,c.model.size());
        assertTrue(c.decide(BATTERY,false).proceed);
    }
    @Test public void recordingCountersNeverBecomeProfileSettings()throws Exception{
        String value=KEY+"\t600000000\n";
        KernelRecord r=new KernelRecord(value+"@elapsed\t10\n@cpu\t11",value+"@elapsed\t300010\n@cpu\t29",value,300);
        Run tuned=new Run(session("game",60,4,0,0),r,NOW);
        assertEquals(Collections.singletonMap(KEY,"600000000"),tuned.settings);
        ComparisonAnalysis c=analysis(run(650,60,5),tuned);
        assertTrue(c.matchesLive(r));
        assertFalse(c.matchesLive(record(550)));
    }
    @Test public void unequalRunsShowChangesWithoutTeachingAnUnmatchedTrial()throws Exception{
        File directory=Files.createTempDirectory("unequal").toFile();
        try{
            SessionStatistics a=session("game",60,5,0,0),b=session("game",60,4,0,0,180);
            String value=KEY+"\t600000000\n";
            KernelRecord second=new KernelRecord(value+"@elapsed\t100",value+"@elapsed\t180100",value,180);
            List<KernelRecord> pair=Arrays.asList(record(650),second);
            assertNull(ComparisonAnalysis.blocker(a,b,SessionComparison.assess(a,b),LOCAL,true,pair));
            ComparisonAnalysis c=ComparisonAnalysis.learn(directory,a,b,pair);
            assertFalse(c.saved);
            assertFalse(TrialHistory.exists(directory));
            ComparisonAnalysis.Decision decision=c.decide(BALANCED,false);
            assertFalse(decision.proceed);
            assertTrue(decision.summary.contains("80%"));
            assertTrue(decision.notes.stream().anyMatch(note->note.contains("Recorded changes")));
        }finally{TrialHistory.clear(directory);Files.delete(directory.toPath());}
    }
    @Test public void onlyOriginalStableMatchedPairsCanTeachSettings()throws Exception{
        SessionStatistics a=session("game",60,5,0,0),b=session("game",60,4,0,0);
        List<KernelRecord> pair=Arrays.asList(record(650),record(600));
        SessionComparison c=SessionComparison.assess(a,b);
        assertNull(ComparisonAnalysis.blocker(a,b,c,LOCAL,true,pair));
        assertNotNull(ComparisonAnalysis.blocker(a,b,c,LOCAL,false,pair));
        assertNotNull(ComparisonAnalysis.blocker(a,a,SessionComparison.assess(a,a),LOCAL,true,pair));
        assertNotNull(ComparisonAnalysis.blocker(a,b,c,LOCAL,true,Collections.emptyList()));
        KernelRecord drift=new KernelRecord(KEY+"\t600000000\n@elapsed\t1",KEY+"\t550000000\n@elapsed\t300001",KEY+"\t550000000",300);
        assertNotNull(ComparisonAnalysis.blocker(a,b,c,LOCAL,true,Arrays.asList(record(650),drift)));
        for(SessionStatistics other:Arrays.asList(session("other",60,5,0,0),session("game",60,5,4,0),session("game",60,5,-1,0)))
            assertNotNull(ComparisonAnalysis.blocker(a,other,SessionComparison.assess(a,other),LOCAL,true,pair));
    }
    @Test public void deduplicatesSwapsPersistsAndExpires()throws Exception{
        File dir=Files.createTempDirectory("trials").toFile();
        try{
            Run a=run(650,60,5),b=run(600,60,4);
            TrialHistory.remember(dir,a,b);
            TrialHistory.remember(dir,b,a);
            TrialHistory h=TrialHistory.read(dir,NOW);
            assertEquals(2,h.size());
            assertEquals(4,h.estimates(b).get(b.settings).watts,1e-6);
            ComparisonAnalysis c=new ComparisonAnalysis(a,b,h,true);
            assertTrue(c.decide(BALANCED,false).notes.toString().contains("GPU -1.0°C"));
            assertEquals(0,TrialHistory.read(dir,NOW+91L*86400000).size());
            TrialHistory.clear(dir);
            assertEquals(0,TrialHistory.read(dir,NOW).size());
        }finally{TrialHistory.clear(dir);Files.delete(dir.toPath());}
    }
    @Test public void repeatedTrialsUseMedianAndStopAtPlateau()throws Exception{
        Run a=run(650,60,5),b=run(600,60,5);
        assertTrue(analysis(a,b).decide(BALANCED,false).proceed);
        ComparisonAnalysis repeated=analysis(a,b,run(650,60,5),run(600,60,5),run(600,60,9));
        assertEquals(5,repeated.model.get(b.settings).watts,1e-6);
        assertFalse(repeated.decide(BALANCED,false).proceed);
    }
    @Test public void missingPowerIsNotARegressionOrSavings()throws Exception{
        ComparisonAnalysis c=analysis(run(650,60,0),run(600,60,0));
        assertTrue(c.decide(BATTERY,false).proceed);
        assertTrue(c.decide(BATTERY,false).notes.toString().contains("unverified"));
        assertFalse(c.decide(BATTERY,false).summary.contains("improved"));
    }
    @Test public void earlierBetterResultStopsSearchAndShowsTarget()throws Exception{
        ComparisonAnalysis c=analysis(run(650,60,6),run(600,60,5),run(550,60,4));
        ComparisonAnalysis.Decision d=c.decide(BATTERY,false);
        assertFalse(d.proceed);
        assertTrue(d.notes.toString().contains("550.0 MHz"));
    }
    @Test public void pacingLossVetoesLowerPowerEvenWithStableFps()throws Exception{
        Run a=new Run(session("game",60,5,0,16),record(650),NOW);
        Run b=new Run(session("game",60,4,0,20),record(600),NOW);
        assertFalse(analysis(a,b).decide(BATTERY,false).proceed);
    }
    @Test public void goalsHandlePowerCostAndPerformanceDifferently()throws Exception{
        ComparisonAnalysis c=analysis(run(650,58,4),run(600,60,5));
        assertTrue(c.decide(PERFORMANCE,false).proceed);
        assertFalse(c.decide(BALANCED,false).proceed);
        assertFalse(c.decide(BATTERY,false).proceed);
    }
    @Test public void higherHeatAndFpsLossStopFurtherSteps()throws Exception{
        Run a=run(650,60,5);
        Run b=new Run(session("game",60,4,2,0),record(600),NOW);
        assertFalse(analysis(a,b).decide(BALANCED,false).proceed);
        assertFalse(analysis(a,run(600,57,4)).decide(BATTERY,false).proceed);
        assertFalse(analysis(a,run(600,30,4)).decide(BATTERY,false).proceed);
        assertFalse(analysis(a,run(650,60,3)).decide(BATTERY,false).proceed);
    }
    @Test public void conflictsAcrossGamesAreReportedSeparately()throws Exception{
        Run otherA=new Run(session("other",90,5,0,0),record(650),NOW);
        Run otherB=new Run(session("other",85,4,0,0),record(600),NOW);
        ComparisonAnalysis c=analysis(run(650,60,5),run(600,60,4),otherA,otherB);
        assertEquals(2,c.model.size());
        assertEquals(1,c.model.get(c.tuned.settings).count);
        assertTrue(c.decide(BATTERY,false).notes.toString().contains("app-specific"));
        assertTrue(c.decide(BATTERY,false).proceed);
    }
    @Test public void followUpOnlyUsesAdjacentValidatedStepAndRejectsDrift()throws Exception{
        SessionStatistics s=session("game",60,4,0,0);
        KernelRecord r=record(600);
        AdvisorPlan follow=new AdvisorPlan(s,LOCAL,r,BATTERY,hardware(),false,true);
        AdvisorPlan normal=new AdvisorPlan(s,LOCAL,r,BATTERY,hardware());
        assertEquals("550000000",follow.items.get(0).after);
        assertEquals("300000000",normal.items.get(0).after);
        Run a=run(650,60,5),b=new Run(s,r,NOW);
        ComparisonAnalysis c=analysis(a,b);
        c.validate(r,follow,follow.items,BATTERY,false);
        assertEquals(1,follow.applyChanges(follow.items,"local",hardware()).size());
        assertThrows(IllegalArgumentException.class,()->c.validate(record(550),follow,follow.items,BATTERY,false));
        assertThrows(IllegalArgumentException.class,()->c.validate(r,follow,normal.items,BATTERY,false));
        assertNull(analysis(a,b,run(550,56,4)).next(follow.items));
    }

    @Test public void fullHistoryRetainsBothReanalyzedRunsWithoutExtraVotes()throws Exception{
        TrialHistory h=new TrialHistory();
        Run oldest=run(650,60,5);
        h.add(oldest);
        for(int i=0;i<95;i++)h.add(run(600,60,4));
        h.add(oldest);
        Run latest=run(550,60,3);
        h.add(latest);
        assertEquals(96,h.size());
        assertEquals(1,h.estimates(latest).get(oldest.settings).count);
        assertEquals(1,h.estimates(latest).get(latest.settings).count);
    }
    @Test public void idleBoostMaySettleButCapDriftStillBlocksTrial()throws Exception{
        String boost="/proc/sys/walt/sched_boost\t",prefix=KEY+"\t600000000\n";
        String active=prefix+boost+"1\n";
        KernelRecord idle=new KernelRecord(active+"@elapsed\t1",active+"@elapsed\t300001",prefix+boost+"0",300);
        Run a=new Run(session("game",60,5,0,0),idle,NOW);
        Run b=new Run(session("game",60,5,0,0),idle,NOW);
        ComparisonAnalysis c=analysis(a,b);
        assertTrue(c.matchesLive(idle));
        KernelRecord drift=new KernelRecord(active+"@elapsed\t1",active+"@elapsed\t300001",KEY+"\t550000000\n"+boost+"0",300);
        assertFalse(c.matchesLive(drift));
    }
    @Test public void severeRunNeverBecomesAnEarlierWinner()throws Exception{
        Run severe=new Run(session("game",60,2,3,0),record(550),NOW);
        ComparisonAnalysis c=analysis(run(650,60,5),run(600,60,4),severe);
        assertTrue(c.decide(BATTERY,false).proceed);
    }
    @Test public void corruptHistoryFallsBackToPairAndCanBeCleared()throws Exception{
        File directory=Files.createTempDirectory("invalid").toFile();
        try{
            TrialHistory.remember(directory,run(650,60,5),run(600,60,4));
            Files.write(Objects.requireNonNull(directory.listFiles())[0].toPath(),new byte[]{1});
            ComparisonAnalysis c=ComparisonAnalysis.learn(directory,session("game",60,5,0,0),
                    session("game",60,4,0,0),Arrays.asList(record(650),record(600)));
            assertFalse(c.saved);
            assertTrue(c.decide(BATTERY,false).proceed);
        }finally{TrialHistory.clear(directory);Files.delete(directory.toPath());}
    }

    @Test public void rejectedFpsPairNeverTeachesAFutureComparison()throws Exception{
        File dir=Files.createTempDirectory("fps-mismatch").toFile();
        try{
            SessionStatistics a=session("game",60,2,0,0),b=session("game",120,7,0,0);
            List<KernelRecord> records=Arrays.asList(record(550),record(700));
            assertNull(ComparisonAnalysis.blocker(a,b,SessionComparison.assess(a,b),LOCAL,true,records));
            ComparisonAnalysis refused=ComparisonAnalysis.learn(dir,a,b,records);
            assertFalse(refused.saved);
            assertFalse(TrialHistory.exists(dir));
            assertFalse(refused.decide(BALANCED,false).proceed);
            assertTrue(refused.decide(BALANCED,false).summary.contains("FPS"));
            assertFalse(refused.decide(BALANCED,false).notes.toString().contains("History unavailable"));
            ComparisonAnalysis later=ComparisonAnalysis.learn(dir,session("game",60,5,0,0),
                    session("game",60,4,0,0),Arrays.asList(record(650),record(600)));
            assertTrue(later.saved);
            assertEquals(2,later.model.size());
            assertTrue(later.decide(BALANCED,false).proceed);
            assertFalse(ComparisonAnalysis.learn(dir,b,a,Arrays.asList(record(700),record(550))).saved);
            assertEquals(2,TrialHistory.read(dir,System.currentTimeMillis()).size());
        }finally{TrialHistory.clear(dir);Files.delete(dir.toPath());}
    }

    @Test public void historyMustMatchBothRunsRegardlessOfComparisonOrder()throws Exception{
        Run a=run(650,54,5),b=run(600,60,4),outside=run(550,66,2);
        assertTrue(a.comparable(b));
        assertTrue(b.comparable(outside));
        assertFalse(a.comparable(outside));
        assertEquals(2,analysis(a,b,outside).model.size());
        assertEquals(2,analysis(b,a,outside).model.size());
    }

    @Test public void exactWorstLowThresholdCountsAsRegression(){
        assertEquals(-10,SessionComparison.change(50,45),0);
    }

    @Test public void legacyObservationsStayIsolatedAndClearRemovesBothVersions()throws Exception{
        File dir=Files.createTempDirectory("legacy").toFile();
        try{
            Run a=run(650,60,5),b=run(600,60,4);
            TrialHistory.remember(dir,a,b);
            File legacy=new File(dir,"advisor-trials-v1.bin");
            Files.move(new File(dir,"advisor-trials-v3.bin").toPath(),legacy.toPath());
            try(RandomAccessFile out=new RandomAccessFile(legacy,"rw")){out.writeInt(1);}
            assertTrue(TrialHistory.exists(dir));
            assertEquals(0,TrialHistory.read(dir,NOW).size());
            assertEquals(2,TrialHistory.remember(dir,run(650,60,5),run(550,60,3)).size());
            TrialHistory.clear(dir);
            assertFalse(TrialHistory.exists(dir));
        }finally{TrialHistory.clear(dir);Files.delete(dir.toPath());}
    }

    @Test public void otherAppsExcludeRunsOutsideEitherSideOfTheMatch()throws Exception{
        TrialHistory history=new TrialHistory();
        Run a=run(650,54,5),b=run(600,60,4);
        history.add(a);history.add(b);history.add(run(600,49,8));
        Run anchor=new Run(session("other",60,5,0,0),record(650),NOW);
        List<TrialHistory.Estimate[]> pairs=history.otherApps(anchor,a.settings,b.settings);
        assertEquals(1,pairs.size());
        assertEquals(1,pairs.get(0)[1].count);
        assertEquals(4,pairs.get(0)[1].watts,0.001);
    }

    @Test public void lowerWattsWithoutMatchedFpsCannotWinATrial()throws Exception{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Phone\nMeta Build fingerprint,build\nMeta Kernel,kernel\n")
                .append("Meta HYDRA recording,").append(UUID.randomUUID()).append("\nPERFORMANCE READINGS\n")
                .append("Time,Time (ms),App,FPS,FPS Source,Access Mode,Thermal Status,GPU Load (%),GPU Frequency (MHz),")
                .append("Power (W),Power Valid,Frame Capture Gaps\n");
        // Both have 260 seconds of coverage, but only 220 seconds overlap.
        for(int i=0;i<=300;i++)csv.append(i).append(',').append(i*1000)
                .append(",game,60,SF Counter,ROOT,0,35,600,-3,").append(i<=260?1:0).append(',').append(i<40?1:0).append('\n');
        SessionStatistics b=SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
        SessionStatistics a=session("game",60,5,0,0);
        assertTrue(SessionRecommendations.canEvaluateDischarge(b));
        assertTrue(SessionComparison.assess(a,b).performanceComparable);
        assertFalse(SessionComparison.assess(a,b).powerComparable);
        ComparisonAnalysis c=analysis(new Run(a,record(650),NOW),new Run(b,record(600),NOW));
        assertTrue(c.decide(BATTERY,false).summary.contains("No clear winner"));
    }
}
