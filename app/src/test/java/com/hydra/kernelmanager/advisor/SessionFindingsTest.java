// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class SessionFindingsTest {
    private static final String HEADER="SESSION INFO\nDevice,Test\nMode,ROOT\nPERFORMANCE READINGS\n"+
            "Time,Time (ms),App,FPS,FPS Source,Access Mode,GPU Load (%),CPU 0 (%),CPU 1 (%),Thermal Status,SoC Temperature (°C),SoC Temperature Source,Frame Capture Gaps\n";
    interface Values {String row(int i);}
    private SessionFindings read(int seconds,Values values)throws IOException{
        StringBuilder csv=new StringBuilder(HEADER);
        for(int i=0;i<=seconds;i++)csv.append(i).append(',').append(i*1000).append(',').append(values.row(i)).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8))).findings;
    }
    private boolean has(SessionFindings result,SessionFindings.Kind kind){
        for(SessionFindings.Finding finding:result.findings)if(finding.kind==kind)return true;
        return false;
    }
    private String row(int fps,String gpu,String cpu0,String cpu1,int thermal,int temp,String sensor){
        return "game,"+fps+",SF Counter,ROOT,"+gpu+","+cpu0+","+cpu1+","+thermal+","+temp+","+sensor+",";
    }
    @Test public void stableLowGpuIsOnlyPotentialHeadroom()throws Exception{
        SessionFindings s=read(100,i->row(120,"45","40","30",0,45,"sensor"));
        assertEquals(120,s.referenceFps,1e-9);
        assertEquals(1,s.alignedCoverage,1e-9);
        assertEquals(10,s.usableWindows);
        assertTrue(has(s,SessionFindings.Kind.STABLE_RELATIVE_FPS));
        assertTrue(has(s,SessionFindings.Kind.GPU_HEADROOM));
        assertFalse(has(s,SessionFindings.Kind.GPU_PRESSURE));
    }
    @Test public void gpuPressureRequiresSlowPeriodsAndAlignedSaturation()throws Exception{
        SessionFindings s=read(120,i->row(i<60?120:75,i<60?"50":"98","40","30",0,45,"sensor"));
        assertTrue(has(s,SessionFindings.Kind.FPS_VARIATION));
        assertTrue(has(s,SessionFindings.Kind.GPU_PRESSURE));
        assertFalse(has(s,SessionFindings.Kind.CPU_PRESSURE));
        assertFalse(has(s,SessionFindings.Kind.GPU_HEADROOM));
        SessionFindings opposite=read(120,i->row(i<60?120:75,i<60?"98":"50","40","30",0,45,"sensor"));
        assertFalse(has(opposite,SessionFindings.Kind.GPU_PRESSURE));
        assertTrue(has(opposite,SessionFindings.Kind.LIMITATION_UNCLEAR));
    }
    @Test public void cpuPressureNeedsCoincidentGpuHeadroomAndSameBusyCore()throws Exception{
        SessionFindings s=read(120,i->row(i<60?120:75,"50",i<60?"40":"96","30",0,45,"sensor"));
        assertTrue(has(s,SessionFindings.Kind.CPU_PRESSURE));
        assertFalse(has(s,SessionFindings.Kind.GPU_PRESSURE));
        SessionFindings alternating=read(120,i->row(i<60?120:75,"50",i%2==0?"98":"20",i%2==1?"98":"20",0,45,"sensor"));
        assertFalse(has(alternating,SessionFindings.Kind.CPU_PRESSURE));
    }
    @Test public void thermalDeclineNeedsMeasuredTemperatureAndThermalStatus()throws Exception{
        SessionFindings s=read(120,i->row(i<60?120:75,"65","40","30",i<60?0:3,i<60?45:65,"sensor"));
        assertTrue(has(s,SessionFindings.Kind.THERMAL_PRESSURE));
        assertTrue(has(s,SessionFindings.Kind.THERMAL_DEGRADATION));
        SessionFindings estimated=read(120,i->row(i<60?120:75,"65","40","30",i<60?0:3,i<60?45:65,"estimated"));
        assertTrue(has(estimated,SessionFindings.Kind.THERMAL_PRESSURE));
        assertFalse(has(estimated,SessionFindings.Kind.THERMAL_DEGRADATION));
        SessionFindings noStatus=read(120,i->row(i<60?120:75,"65","40","30",0,i<60?45:65,"sensor"));
        assertFalse(has(noStatus,SessionFindings.Kind.THERMAL_DEGRADATION));
    }
    @Test public void missingGpuDoesNotBecomeHeadroom()throws Exception{
        SessionFindings s=read(100,i->row(120,"","40","30",0,45,"sensor"));
        assertTrue(has(s,SessionFindings.Kind.STABLE_RELATIVE_FPS));
        assertFalse(has(s,SessionFindings.Kind.GPU_HEADROOM));
    }
    @Test public void shortMixedAndCaptureGapRecordingsAbstain()throws Exception{
        SessionFindings shortRun=read(20,i->row(120,"45","40","30",0,45,"sensor"));
        assertTrue(has(shortRun,SessionFindings.Kind.INSUFFICIENT_DATA));
        SessionFindings mixed=read(100,i->row(120,"45","40","30",0,45,"sensor").replace("game,",i<50?"game,":"other,"));
        assertTrue(has(mixed,SessionFindings.Kind.INSUFFICIENT_DATA));
        SessionFindings mixedMode=read(100,i->row(120,"45","40","30",0,45,"sensor").replace("ROOT",i<50?"ROOT":"WADB"));
        assertTrue(has(mixedMode,SessionFindings.Kind.INSUFFICIENT_DATA));
        SessionFindings gaps=read(100,i->row(120,"45","40","30",0,45,"sensor")+(i%2==0?"1":""));
        assertTrue(has(gaps,SessionFindings.Kind.INSUFFICIENT_DATA));
        assertFalse(has(gaps,SessionFindings.Kind.GPU_HEADROOM));
    }
    @Test public void oneSourceSwitchExplainsWhyAnOtherwiseStableRunIsWithheld()throws Exception{
        SessionFindings s=read(180,i->row(120,"45","40","30",0,45,"sensor")
                .replace("SF Counter",i==0?"TimeStats":"SF Counter"));
        assertTrue(has(s,SessionFindings.Kind.INSUFFICIENT_DATA));
        assertTrue(s.findings.get(0).detail.contains("FPS source changed"));
    }
    @Test public void alreadyHotSessionDoesNotDenyThermalEvidence()throws Exception{
        SessionFindings s=read(120,i->row(i<60?120:75,"65","40","30",3,65,"sensor"));
        assertTrue(has(s,SessionFindings.Kind.THERMAL_PRESSURE));
        assertFalse(has(s,SessionFindings.Kind.LIMITATION_UNCLEAR));
    }
}
