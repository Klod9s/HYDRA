// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import static org.junit.Assert.*;

public class WorkloadDemandAuditTest {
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
        assertEquals(200/.65,d.requiredCpuCap(.99,.65),1e-8);
        assertEquals(3000,d.required(.99,.65),0); // GPU and governor guard
        assertEquals(2.0/300,d.shareAbove(2000),1e-9);
        assertTrue(d.requiredCpuCap(WorkloadDemand.corePercentile(.99,2),.65)>3000);
    }
    @Test public void cumulativeBusyTimeProtectsOnlyClocksWithEnoughEvidence(){
        WorkloadDemand d=new WorkloadDemand();
        for(int i=0;i<600;i++)d.add(20,1000,20,1000,1);
        d.add(90,3000,90,3000,2);
        d.add(95,2000,95,2000,1);
        assertEquals(2000,d.requiredCpuCap(.99,.65),0);
        for(int i=0;i<4;i++)d.add(90,3000,90,3000,.25);
        assertEquals(3000,d.requiredCpuCap(.99,.65),0);
        assertEquals(3000,d.requiredCpuCap(.95,.80),0);
    }
}
