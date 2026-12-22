// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import static org.junit.Assert.*;

public class WorkloadDemandAuditTest {
    @Test public void growthAndSnapshotsPreserveZeroAndHighestBins(){
        WorkloadDemand d=new WorkloadDemand();
        WorkloadDemand empty=d.snapshot();
        d.add(0,500,0,500,1);
        d.add(50,1000,50,1000,1);
        WorkloadDemand early=d.snapshot();
        d.add(100,10000,100,10000,1);
        assertTrue(Double.isNaN(empty.required(1,1)));
        assertEquals(500,early.required(1,1),0);
        assertEquals(.5,early.shareAbove(0),0);
        assertEquals(10000,d.required(1,1),0);
        assertEquals(1.0/3,d.shareAbove(9999),1e-9);
        assertEquals(0,d.shareAbove(10000),0);
    }
    @Test public void sparseBinsPreserveWeightedPercentileAndThresholds(){
        WorkloadDemand demand=new WorkloadDemand();
        assertTrue(Double.isNaN(demand.required(.5,1)));
        demand.add(20,1000,20,1000,1);
        demand.add(40,2000,50,2000,1);
        demand.add(0,1000,0,1000,1);
        assertEquals(1.0/3,demand.shareAbove(200),1e-9);
        assertEquals(2.0/3,demand.shareAbove(0),1e-9);
        assertEquals(0,demand.shareAbove(10000),0);
        assertEquals(200,demand.required(.5,1),0);
        assertEquals(1000,demand.required(1,1),0);
    }
    @Test public void invalidObservationsDoNotExpandBinsAndBusyClockIsRetained(){
        WorkloadDemand demand=new WorkloadDemand();
        demand.add(99,1200,90,1200,1);
        demand.add(100,20000,100,20000,1);
        demand.add(10,100,10,100,3);
        assertEquals(1200,demand.required(.5,1),0);
        assertEquals(0,demand.shareAbove(1200),0);
    }
    @Test public void isolatedPeakStillCountsForDemandButDoesNotLockCpuCap(){
        WorkloadDemand d=new WorkloadDemand();
        for(int i=0;i<298;i++)d.add(20,1000,20,1000,1);
        d.add(20,1000,95,3000,1);
        d.add(95,3000,20,1000,1);
        assertEquals(200/.65,d.requiredCpuCap(.99,.65,.01),1e-8);
        assertEquals(3000,d.required(.99,.65),0); // GPU and governor guard
        assertEquals(2.0/300,d.shareAbove(2000),1e-9);
        assertTrue(d.requiredCpuCap(WorkloadDemand.corePercentile(.99,2),.65,.01)>3000);
    }
    private WorkloadDemand bursts(int duration,int busy){
        WorkloadDemand d=new WorkloadDemand();
        for(int i=0;i<duration-2*busy;i++)d.add(20,1000,20,1000,1);
        for(int i=0;i<busy;i++){
            d.add(20,1000,90,3000,.5);
            d.add(90,3000,90,3000,.5);
            d.add(90,3000,20,1000,.5);
            d.add(20,1000,20,1000,.5);
        }
        return d;
    }
    @Test public void batteryScalesWithValidTime(){
        assertTrue(bursts(1800,53).requiredCpuCap(.95,.80,.03)<3000);
        assertEquals(3000,bursts(1800,54).requiredCpuCap(.95,.80,.03),0);
        assertTrue(bursts(120,3).requiredCpuCap(.95,.80,.03)<3000);
        assertEquals(3000,bursts(120,4).requiredCpuCap(.95,.80,.03),0);
    }
    @Test public void balancedThresholdAndFloorIndependentOfDemandPercentile(){
        // Use a wider percentile here to isolate the clock guard.
        assertTrue(bursts(1800,17).requiredCpuCap(.95,.65,.01)<3000);
        assertEquals(3000,bursts(1800,18).requiredCpuCap(.95,.65,.01),0);
        assertTrue(bursts(120,2).requiredCpuCap(.95,.65,.01)<3000);
        assertEquals(3000,bursts(120,3).requiredCpuCap(.95,.65,.01),0);
    }
    @Test public void gapsBreakStreakAndOnlySustainedClocksAreProtected(){
        WorkloadDemand d=bursts(1800,0);
        d.addCpu(90,3000,90,3000,0,2);
        d.addCpu(90,2000,90,3000,3,4);
        assertTrue(d.requiredCpuCap(.99,.65,.01)<2000);
        d.addCpu(90,3000,90,3000,4,6);
        assertEquals(2000,d.requiredCpuCap(.99,.65,.01),0);
        d.addCpu(90,3000,90,3000,6,7);
        assertEquals(3000,d.requiredCpuCap(.95,.80,.03),0);
    }
}
