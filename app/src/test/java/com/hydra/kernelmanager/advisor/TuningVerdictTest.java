// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.advisor.TuningVerdict.Status.*;

public class TuningVerdictTest {
    private SessionStatistics session(String app,int fps,double watts,double frameMs,String thermal,boolean frames)throws Exception{
        return session(app,fps,watts,frameMs,thermal,frames,180);
    }
    private SessionStatistics session(String app,int fps,double watts,double frameMs,String thermal,boolean frames,int seconds)throws Exception{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Test Phone\nMeta Build fingerprint,test-build\n"+
                "Meta Kernel,test-kernel\nPERFORMANCE READINGS\n"+
                "Time,Time (ms),App,FPS,FPS Source,Access Mode,Power (W),Power Valid,Thermal Status,Frame Intervals (ms)\n");
        StringBuilder intervals=new StringBuilder();
        if(frames)for(int j=0;j<fps;j++){if(j>0)intervals.append(';');intervals.append(frameMs);}
        for(int i=0;i<=seconds;i++)csv.append(i).append(',').append(i*1000).append(',').append(app)
                .append(',').append(fps).append(",SF Counter,ROOT,").append(watts).append(",1,")
                .append(thermal).append(',').append(intervals).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private SessionStatistics stable(int fps,double watts)throws Exception{
        return session("game",fps,watts,1000.0/fps,"0",true);
    }
    @Test public void lowerPowerWithRetainedPerformanceIsEfficiencyImprovement()throws Exception{
        SessionComparison c=SessionComparison.assess(stable(60,-5),stable(60,-4));
        assertEquals(EFFICIENCY_IMPROVED,c.verdict.status);
        assertEquals(-20,c.energyPerFrameChange,1e-8);
        assertEquals(0,c.worstLowChange,1e-8);
        assertEquals(REGRESSION,SessionComparison.assess(stable(60,-4),stable(60,-5)).verdict.status);
    }
    @Test public void unequalLengthsPreserveVerdictAndThermalVeto()throws Exception{
        SessionStatistics a=stable(60,-5);
        for(String thermal:new String[]{"0","3"}){
            SessionStatistics b=session("game",60,-4,1000.0/60,thermal,true,400);
            SessionComparison c=SessionComparison.assess(a,b);
            assertEquals(SessionComparison.DurationMatch.LOW,c.durationMatch);
            assertEquals(-20,c.powerChange,1e-6);
            assertEquals("0".equals(thermal)?EFFICIENCY_IMPROVED:INCONCLUSIVE,c.verdict.status);
        }
    }
    @Test public void betterFrameLowsAtSamePowerAndAverageFpsArePerformanceImprovement()throws Exception{
        SessionStatistics a=session("game",60,-5,20,"0",true);
        SessionStatistics b=session("game",60,-5,16,"0",true);
        assertEquals(PERFORMANCE_IMPROVED,SessionComparison.assess(a,b).verdict.status);
    }
    @Test public void savingsWithLowerFpsOrWorsePacingAreTradeOffs()throws Exception{
        SessionStatistics a=stable(60,-5);
        assertEquals(TRADE_OFF,SessionComparison.assess(a,stable(55,-3.5)).verdict.status);
        SessionStatistics worseLows=session("game",60,-4,20,"0",true);
        assertEquals(TRADE_OFF,SessionComparison.assess(a,worseLows).verdict.status);
        assertEquals(REGRESSION,SessionComparison.assess(a,session("game",60,-5,20,"0",true)).verdict.status);
    }
    @Test public void smallDifferencesDoNotEstablishImprovement()throws Exception{
        assertEquals(NO_CLEAR_CHANGE,SessionComparison.assess(stable(60,-5),stable(59,-4.95)).verdict.status);
    }
    @Test public void incompleteOrThermallyConfoundedRecordingsWithholdVerdict()throws Exception{
        SessionStatistics a=stable(60,-5);
        for(SessionStatistics b:new SessionStatistics[]{
                stable(60,4),session("other",60,-4,16.67,"0",true),
                session("game",60,-4,16.67,"0",false),
                session("game",60,-4,16.67,"",true),
                session("game",60,-4,16.67,"3",true)}){
            assertEquals(INCONCLUSIVE,SessionComparison.assess(a,b).verdict.status);
        }
    }
    @Test public void missingPacingStillShowsComparablePowerWithoutClaimingAWinner()throws Exception{
        SessionStatistics a=stable(120,-3.8);
        SessionStatistics b=session("game",120,-3.5,8.33,"0",false);
        SessionComparison c=SessionComparison.assess(a,b);
        assertEquals(INCONCLUSIVE,c.verdict.status);
        assertFalse(TuningVerdict.hasPacing(c,a,b));
        assertEquals("—",ComparisonDisplay.change(c.lowChange));
        assertEquals("Power fell with similar average FPS. Frame pacing data is incomplete.",
                ComparisonDisplay.summary(c,a,b));
        assertEquals("Power rose with similar average FPS. Frame pacing data is incomplete.",
                ComparisonDisplay.summary(SessionComparison.assess(b,a),b,a));
    }

    private SessionStatistics withStalls(boolean clustered)throws Exception{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Test Phone\nMeta Build fingerprint,test-build\n"+
                "Meta Kernel,test-kernel\nPERFORMANCE READINGS\n"+
                "Time,Time (ms),App,FPS,FPS Source,Access Mode,Power (W),Power Valid,Thermal Status,Frame Intervals (ms)\n");
        for(int i=0;i<=180;i++){
            csv.append(i).append(',').append(i*1000).append(",game,60,SF Counter,ROOT,-4,1,0,");
            for(int j=0;j<60;j++){
                if(j>0)csv.append(';');
                boolean slow=clustered ? i==0 && j<10 : i<180 && i%18==0 && j==0;
                csv.append(slow?32:16);
            }
            csv.append('\n');
        }
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void clusteredStallsCanRegressWithoutChangingTheOverallLow()throws Exception{
        SessionStatistics spread=withStalls(false),clustered=withStalls(true);
        SessionComparison c=SessionComparison.assess(spread,clustered);
        assertEquals(0,c.lowChange,1e-8);
        assertEquals(-45,c.worstLowChange,1e-8);
        assertEquals(REGRESSION,c.verdict.status);
        assertEquals(PERFORMANCE_IMPROVED,SessionComparison.assess(clustered,spread).verdict.status);
    }

    @Test public void differentFpsRangesKeepDeltasButDoNotDeclareAWinner()throws Exception{
        SessionStatistics a=stable(60,-4),b=stable(120,-4);
        for(SessionComparison c:new SessionComparison[]{SessionComparison.assess(a,b),SessionComparison.assess(b,a)}){
            assertTrue(c.performanceComparable);
            assertTrue(Double.isFinite(c.fpsChange));
            assertEquals(INCONCLUSIVE,c.verdict.status);
            assertTrue(c.verdict.detail.contains("FPS"));
        }
        assertTrue(SessionComparison.matchingFps(90,100));
        assertFalse(SessionComparison.matchingFps(89.99,100));
        assertFalse(SessionComparison.matchingFps(Double.NaN,100));
    }
}
