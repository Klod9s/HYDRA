// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class SessionStatisticsTest {
    private static final String META="SESSION INFO\nDevice,Test\nMode,ROOT\nPERFORMANCE READINGS\n";
    private static final String HEADER="Time,Time (ms),App,FPS,Power (W),Power Valid,FPS Source,Frame Capture Gaps,GPU Load (%),CPU 8 (%),CPU 8 Frequency (MHz),SoC Temperature (°C),SoC Temperature Source\n";
    private SessionStatistics read(String header,String rows)throws IOException{
        return SessionStatistics.read(new ByteArrayInputStream((META+header+rows).getBytes(StandardCharsets.UTF_8)));
    }
    @Test public void alignedDischargeUsesTrapezoidsAndReportsCoverage()throws Exception{
        SessionStatistics s=read(HEADER,
                "00:00,0,game,100,-2,1,SF Counter,,50,10,800,42,sensor\n"+
                "00:01,1000,game,120,-4,1,SF Counter,,70,20,1000,55,estimated\n"+
                "00:02,2000,game,80,-6,1,SF Counter,,90,30,1200,,\n");
        assertEquals(2,s.dischargeSeconds,0);
        assertEquals(4,s.averageDischargeWatts,1e-9);
        assertEquals(8.0/3600,s.measuredEnergyWh,1e-9);
        assertEquals(210.0/8,s.fpsPerWatt,1e-9);
        assertEquals(1,s.dominantAppCoverage,0);
        assertEquals(70,s.metrics.get("GPU Load (%)").average,1e-9);
        assertEquals(20,s.cpuUsage.get(8).average,1e-9);
        assertEquals(1000,s.cpuFrequency.get(8).average,1e-9);
        assertEquals(42,s.metrics.get("SoC sensor (°C)").average,0);
        assertEquals(55,s.metrics.get("SoC estimate (°C)").average,0);
    }
    @Test public void invalidPowerAndChargingNeverCountAsDischarge()throws Exception{
        SessionStatistics s=read(HEADER,
                "00:00,0,game,120,-2,0,SF Counter,,50,,,,\n"+
                "00:01,1000,game,120,3,1,SF Counter,,50,,,,\n"+
                "00:02,2000,game,120,-2,1,SF Counter,,50,,,,\n");
        assertEquals(1,s.chargingSamples);assertEquals(0,s.dischargeSeconds,0);
        assertTrue(Double.isNaN(s.averageDischargeWatts));assertTrue(Double.isNaN(s.fpsPerWatt));
        assertEquals(1,s.metrics.get("Discharge (W)").count);
    }
    @Test public void invalidRowsAndLongGapsCannotBridgeEnergy()throws Exception{
        SessionStatistics s=read(HEADER,
                "00:00,0,game,100,-4,1,SF Counter,,,,,,\n"+
                "invalid,,game,100,-4,1,SF Counter,,,,,,\n"+
                "00:01,1000,game,100,-4,1,SF Counter,,,,,,\n"+
                "00:06,6000,game,100,-4,1,SF Counter,,,,,,\n"+
                "00:07,7000,game,100,-4,1,SF Counter,,,,,,\n");
        assertEquals(1,s.session.invalidRows);assertEquals(2,s.unpairedSteps);
        assertEquals(1,s.dischargeSeconds,0);assertTrue(Double.isNaN(s.fpsPerWatt));
    }
    @Test public void mixedAppsAndSourcesWithholdEfficiency()throws Exception{
        SessionStatistics s=read(HEADER,
                "00:00,0,a,120,-4,1,SF Counter,,,,,,\n"+
                "00:01,1000,a,120,-4,1,SF Counter,,,,,,\n"+
                "00:02,2000,b,120,-4,1,TimeStats,,,,,,\n");
        assertTrue(s.mixedApps);assertTrue(s.mixedFpsSources);
        assertEquals(2.0/3,s.dominantAppCoverage,1e-9);
        assertTrue(Double.isNaN(s.fpsPerWatt));
    }
    @Test public void capturedLowsUseSlowestFrameIntervalsNotSampledFps()throws Exception{
        StringBuilder frames=new StringBuilder();
        for(int i=0;i<1000;i++){if(i>0)frames.append(';');frames.append(i<990?"10":i<999?"20":"40");}
        frames.append(";10001;bad");
        SessionStatistics s=read("Time,Time (ms),App,FPS,FPS Source,Frame Intervals (ms)\n",
                "00:00,0,game,120,SF Counter,\""+frames+"\"\n");
        assertEquals(1000,s.frameCount);assertEquals(1,s.invalidIntervals);assertEquals(1,s.longIntervals);
        assertEquals(10000.0/220,s.onePercentLow,1e-9);
        assertEquals(10000.0/220,s.worstOnePercentLow,1e-9);
    }
    @Test public void legacyMissingMetricsRemainUnavailable()throws Exception{
        SessionStatistics s=read("Time,App,FPS,Power (W)\n","00:00,game,60,-2\n00:01,game,60,-2\n");
        assertEquals(0,s.preciseSamples);assertEquals(0,s.dischargeSeconds,0);
        assertEquals(60,s.metrics.get("FPS").average,0);
        assertTrue(Double.isNaN(s.metrics.get("GPU Load (%)").average));
        assertTrue(Double.isNaN(s.onePercentLow));assertTrue(Double.isNaN(s.fpsPerWatt));
    }
    @Test public void missingFrameCellsAndEmptySeparatorsAreNotMalformedSamples()throws Exception{
        String header="Time,Time (ms),App,FPS,FPS Source,Frame Intervals (ms)\n";
        SessionStatistics s=read(header,"00:00,0,game,120,SF Counter,-\n"+
                "00:01,1000,game,120,SF Counter,n/a\n00:02,2000,game,120,SF Counter,Unavailable\n"+
                "00:03,3000,game,120,SF Counter,;8;; ;10;\n");
        assertEquals(2,s.frameCount);
        assertEquals(0,s.invalidIntervals);
        assertEquals(3,read(header,"00:00,0,game,120,SF Counter,0;bad;NaN\n").invalidIntervals);
    }

    private String intervals(int n, String ms) {
        return String.join(";", java.util.Collections.nCopies(n, ms));
    }
    private static final String FRAMES =
            "Time,Time (ms),App,FPS,FPS Source,Frame Capture Gaps,Frame Intervals (ms)\n";

    @Test public void sameMixedFrameVectorAsOnyx() throws Exception {
        String slow=intervals(5,"20")+";"+intervals(5,"40");
        SessionStatistics s=read(FRAMES,"00:00,0,game,60,SF Counter,0,"+intervals(1000,"10")+"\n"+
                "00:01,1000,game,60,SF Counter,0,"+intervals(990,"10")+";"+slow+"\n");
        assertEquals(50.0,s.onePercentLow,1e-9);
        assertEquals(10000.0/300,s.worstOnePercentLow,1e-9);
    }
    @Test public void gapsNeverJoinTwoShortSegments() throws Exception {
        String part=intervals(600,"10");
        for(String boundary:new String[]{";10001;", "\n00:01,1000,game,60,SF Counter,1,"}){
            SessionStatistics s=read(FRAMES,"00:00,0,game,60,SF Counter,0,"+part+boundary+part+"\n");
            assertEquals(100,s.onePercentLow,1e-9);
            assertTrue(Double.isNaN(s.worstOnePercentLow));
        }
    }
    @Test public void fewerThanThousandValidFramesWithholdBothLows() throws Exception {
        SessionStatistics s=read(FRAMES,"00:00,0,game,60,SF Counter,0,0.0001;"+intervals(999,"10")+"\n");
        assertEquals(999,s.frameCount);
        assertTrue(Double.isNaN(s.onePercentLow));
        assertTrue(Double.isNaN(s.worstOnePercentLow));
    }

    @Test public void frameSlicesKeepLegacyNumbersAndInvalidCounts() throws Exception {
        String frames="  .125 ; 1.25e1 ; ;+3.; 0x1.8p1 ;8.12345678901234567;0.001;10000;"+
                "10000.01;0.00099;N/A;Infinity;2.2.2;1e999;-0.0; ";
        SessionStatistics s=read(FRAMES,"00:00,0,game,60,SF Counter,0,"+frames+"\n");
        assertEquals(7,s.frameCount);
        assertEquals(1,s.longIntervals);
        assertEquals(6,s.invalidIntervals);
        double mean=0;
        int count=0;
        for(double ms:new double[]{.125,12.5,3,3,8.12345678901234567,.001,10000})
            mean+=(ms-mean)/++count;
        assertEquals(Double.doubleToLongBits(mean),Double.doubleToLongBits(s.averageFrameMs));
    }
}
