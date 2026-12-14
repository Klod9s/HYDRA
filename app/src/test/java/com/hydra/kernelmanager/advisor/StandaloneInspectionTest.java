// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import static org.junit.Assert.*;

public class StandaloneInspectionTest {
    private static final String SWAP="/proc/sys/vm/swappiness\t120\n";
    private static final String ZRAM="@/dev/block/zram0/used_kb\t1000\n";
    private static final String STORAGE="/sys/block/sda/queue/read_ahead_kb\t512\n";
    private static StandaloneInspection.Sample sample(long time,String settings,String counters){
        return new StandaloneInspection.Sample(time,settings+ZRAM+counters);
    }
    @Test public void correctCpuDeltasExcludeIdleIowaitAndGuest(){
        assertEquals(50,StandaloneInspection.busyPercent("100 0 100 100 20 0 0 0 10 0",
                "150 0 100 140 30 0 0 0 60 0"),.0001);
        assertTrue(Double.isNaN(StandaloneInspection.busyPercent("1 0 0 0 0 0 0 0","0 0 0 1 0 0 0 0")));
        assertTrue(Double.isNaN(StandaloneInspection.busyPercent("1 2 3","4 5 6")));
        assertTrue(Double.isNaN(StandaloneInspection.busyPercent("1 0 0 0 0 0 0 0","1 0 0 0 0 0 0 0")));
    }
    @Test public void recommendsOnlyWhenPressureAndChurnAreMeasured(){
        StandaloneInspection.Report r=StandaloneInspection.assess(
                sample(1000,SWAP+STORAGE,"@memory\t0\n@io\t0\n@pswpin\t0\n@pswpout\t0\n@/sys/block/sda/reads\t0\n@/sys/block/sda/sectors\t0\n"),
                sample(61000,SWAP+STORAGE,"@memory\t1800000\n@io\t1200000\n@pswpin\t600\n@pswpout\t600\n@/sys/block/sda/reads\t1000\n@/sys/block/sda/sectors\t8000\n"));
        assertEquals("",r.problem);
        assertTrue(r.advice.stream().anyMatch(x->x.contains("120 to 115")));
        assertTrue(r.advice.stream().anyMatch(x->x.contains("read-ahead")));
        assertTrue(r.readings.stream().anyMatch(x->x.contains("3.00%")));
    }
    @Test public void changedSettingsAndMissingCountersCannotAuthorizeTrials(){
        StandaloneInspection.Sample first=sample(1000,SWAP,"@memory\t0\n@pswpin\t0\n@pswpout\t0\n");
        StandaloneInspection.Report changed=StandaloneInspection.assess(first,
                sample(61000,SWAP.replace("120","100"),"@memory\t1800000\n@pswpin\t900\n@pswpout\t900\n"));
        assertTrue(changed.advice.get(0).contains("fixed configuration"));
        StandaloneInspection.Report missing=StandaloneInspection.assess(first,sample(61000,SWAP,""));
        assertFalse(missing.advice.stream().anyMatch(x->x.contains("120 to 115")));
        assertFalse(StandaloneInspection.assess(first,null).problem.isEmpty());
        assertFalse(StandaloneInspection.assess(first,sample(11000,SWAP,"")).problem.isEmpty());
        assertFalse(StandaloneInspection.assess(first,sample(3602000,SWAP,"")).problem.isEmpty());
    }
    @Test public void numberedAndPunctuatedGpuAliasesSurviveSnapshotParsing(){
        String key="/sys/class/devfreq/13000000.MALI+gpu,0/min_freq";
        String data=key+"\t300000000\n";
        KernelRecord r=new KernelRecord(data+"@elapsed\t1000",data+"@elapsed\t61000",data,60);
        assertTrue(r.comparable());
        assertTrue(r.matches(key,"300000000"));
        assertTrue(r.allows(key));
    }
    @Test public void pressureOnlyDeviceStillGetsReadOnlyReport(){
        StandaloneInspection.Report r=StandaloneInspection.assess(
                new StandaloneInspection.Sample(1000,"@memory\t0\n"),
                new StandaloneInspection.Sample(61000,"@memory\t1800000\n"));
        assertEquals("",r.problem);
        assertTrue(r.readings.stream().anyMatch(s->s.contains("3.00%")));
        assertTrue(r.advice.get(0).contains("no setting trial"));
    }
}
