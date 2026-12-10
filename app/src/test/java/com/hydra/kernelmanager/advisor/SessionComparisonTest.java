// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class SessionComparisonTest {
    private SessionStatistics session(String app,String source,String mode,String build,int seconds,double watts)throws Exception{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Test Phone\nMeta Build fingerprint,")
                .append(build).append("\nMeta Kernel,test-kernel\nPERFORMANCE READINGS\n")
                .append("Time,Time (ms),App,FPS,FPS Source,Access Mode,Power (W),Power Valid,Frame Intervals (ms)\n");
        String intervals="8.33;8.33;8.33;8.33;8.33;8.33;8.33;8.33;8.33;8.33";
        for(int i=0;i<=seconds;i++)csv.append(i).append(',').append(i*1000).append(',').append(app)
                .append(",120,").append(source).append(',').append(mode).append(',').append(watts)
                .append(",1,").append(intervals).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private SessionStatistics baseline()throws Exception{return session("game","SF Counter","ROOT","test-build",180,-5);}
    @Test public void comparableSessionsExposeObservedDeltas()throws Exception{
        SessionComparison c=SessionComparison.assess(baseline(),session("game","SF Counter","ROOT","test-build",180,-4));
        assertTrue(c.blockers.toString(),c.performanceComparable);
        assertTrue(c.powerBlockers.toString(),c.powerComparable);
        assertTrue(c.frameLowsComparable);
        assertEquals(0,c.fpsChange,1e-6);
        assertEquals(-20,c.powerChange,1e-6);
        assertEquals(25,c.efficiencyChange,1e-6);
        assertEquals(-20,c.energyPerFrameChange,1e-6);
    }
    @Test public void differentIdentityOrDurationSuppressesDeltas()throws Exception{
        SessionStatistics a=baseline();
        for(SessionStatistics b:new SessionStatistics[]{
                session("other","SF Counter","ROOT","test-build",180,-4),
                session("game","TimeStats","ROOT","test-build",180,-4),
                session("game","SF Counter","SHIZUKU","test-build",180,-4),
                session("game","SF Counter","ROOT","other-build",180,-4),
                session("game","SF Counter","ROOT","test-build",120,-4)}){
            SessionComparison c=SessionComparison.assess(a,b);
            assertFalse(c.performanceComparable);
            assertFalse(c.powerComparable);
            assertTrue(Double.isNaN(c.fpsChange));
            assertTrue(Double.isNaN(c.efficiencyChange));
        }
    }
    @Test public void chargingBlocksPowerButNotPerformanceComparison()throws Exception{
        SessionComparison c=SessionComparison.assess(baseline(),session("game","SF Counter","ROOT","test-build",180,4));
        assertTrue(c.performanceComparable);
        assertFalse(c.powerComparable);
        assertTrue(Double.isNaN(c.powerChange));
        assertEquals(0,c.fpsChange,1e-6);
    }
}
