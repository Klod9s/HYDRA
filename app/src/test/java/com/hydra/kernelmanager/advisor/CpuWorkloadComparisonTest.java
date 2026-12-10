// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import static org.junit.Assert.*;

public class CpuWorkloadComparisonTest {
    interface Rows {String at(int i);}
    private SessionStatistics read(String app,String secondCore,Rows rows)throws Exception{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Test Phone\nMeta Build fingerprint,test-build\n"+
                "Meta Kernel,test-kernel\nPERFORMANCE READINGS\n"+
                "Time,Time (ms),App,FPS,FPS Source,Access Mode,CPU 0 (%),CPU 0 Frequency (MHz),"+
                "CPU "+secondCore+" (%),CPU "+secondCore+" Frequency (MHz),Power (W),Power Valid\n");
        for(int i=0;i<=180;i++)csv.append(i).append(',').append(i*1000).append(',').append(app)
                .append(",120,SF Counter,ROOT,").append(rows.at(i)).append('\n');
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private SessionStatistics session(String values)throws Exception{return read("game","1",i->values);}
    @Test public void opposingChangesIdentifyPossibleRedistributionAndSwapDirection()throws Exception{
        SessionStatistics a=session("70,1200,20,2600,-5,1"),b=session("30,900,60,2400,-4,1");
        CpuWorkloadComparison c=SessionComparison.assess(a,b).cpuWorkload;
        assertEquals(CpuWorkloadComparison.Status.ACTIVITY_REDISTRIBUTION,c.status);
        assertEquals(Collections.singletonList(0),c.lessActive);
        assertEquals(Collections.singletonList(1),c.moreActive);
        assertEquals(.9,c.baselineBusyCores,1e-9);
        assertEquals(.9,c.tunedBusyCores,1e-9);
        assertEquals(100*70.0/90,c.cores.get(0).baseline.share,1e-9);
        assertEquals(-40,c.cores.get(0).utilizationDelta,1e-9);
        assertEquals(2400,c.cores.get(1).tuned.busyClockMhz,1e-9);
        assertEquals(Collections.singletonList(0),SessionComparison.assess(b,a).cpuWorkload.moreActive);
    }
    @Test public void uniformGrowthAndDenominatorOnlyChangesDoNotImplyMigration()throws Exception{
        SessionStatistics a=session("40,1200,20,2600,-5,1");
        for(String values:new String[]{"60,1200,30,2600,-5,1","40,1200,60,2600,-5,1"}){
            CpuWorkloadComparison c=SessionComparison.assess(a,session(values)).cpuWorkload;
            assertEquals(CpuWorkloadComparison.Status.NO_CLEAR_SHIFT,c.status);
        }
    }
    @Test public void missingJointCoverageDifferentCoreSetsOrAppWithholdConclusion()throws Exception{
        SessionStatistics a=session("70,1200,20,2600,-5,1");
        SessionStatistics[] incomplete={
                read("game","1",i->i<40?"30,900,,2400,-4,1":"30,900,60,2400,-4,1"),
                read("game","2",i->"30,900,60,2400,-4,1"),
                read("other","1",i->"30,900,60,2400,-4,1"),
                session("0,1200,1,2600,-5,1")};
        for(SessionStatistics b:incomplete){
            CpuWorkloadComparison c=SessionComparison.assess(a,b).cpuWorkload;
            assertEquals(c.message,CpuWorkloadComparison.Status.INCONCLUSIVE,c.status);
            assertTrue(c.cores.isEmpty());
        }
    }
    @Test public void unavailableClocksOrChargingDoNotFabricateFrequencyOrPowerEvidence()throws Exception{
        SessionStatistics a=session("70,1200,20,2600,-5,1"),b=session("30,,60,2400,4,1");
        SessionComparison comparison=SessionComparison.assess(a,b);
        assertFalse(comparison.powerComparable);
        assertEquals(CpuWorkloadComparison.Status.ACTIVITY_REDISTRIBUTION,comparison.cpuWorkload.status);
        assertTrue(Double.isNaN(comparison.cpuWorkload.cores.get(0).tuned.busyClockMhz));
        assertEquals(2400,comparison.cpuWorkload.cores.get(1).tuned.busyClockMhz,1e-9);
    }
}
