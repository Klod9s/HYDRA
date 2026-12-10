// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.hardware.SchedutilCatalog.*;

public class SchedutilCatalogTest {
    private static final String P0=ROOT+"policy0",P4=ROOT+"policy4";
    private static final String L0=P0+"/schedutil",L4=P4+"/schedutil";
    private String row(String group,String path,String key,String value){
        return group+"\t"+path+"\t"+key+"\t"+value+"\n";
    }
    private String cpu(String path,String cores,String governor){
        return row("CPU",path,"related_cpus",cores)+row("CPU",path,"scaling_governor",governor);
    }
    private String tunable(String path,String rate,String writable){
        return row("SCHED",path,"interface","schedutil")+row("SCHED",path,RATE,rate)
                +row("SCHED",path,RATE+"_writable",writable);
    }
    private String topology(){return cpu(P0,"0 1 2 3","schedutil")+cpu(P4,"4-7","schedutil");}
    @Test public void sharedRateIsOneCandidateWithAllActivePolicies(){
        HardwareSnapshot s=HardwareSnapshot.parse(topology()+tunable(GLOBAL,"1500","yes"));
        List<Candidate> candidates=inspect(s);
        assertEquals(1,candidates.size());
        Candidate c=candidates.get(0);
        assertTrue(c.eligible);
        assertEquals(Arrays.asList(P0,P4),c.policies);
        assertTrue(choices(c).contains("1500"));
    }
    @Test public void localRatesRemainIndependent(){
        HardwareSnapshot s=HardwareSnapshot.parse(topology()+tunable(L0,"500","yes")+tunable(L4,"1000","yes"));
        assertEquals(Arrays.asList(P0),find(s,L0).policies);
        assertEquals(Arrays.asList(P4),find(s,L4).policies);
        assertTrue(find(s,L0).eligible);
        assertTrue(find(s,L4).eligible);
    }
    @Test public void mixedOrMissingScopeCannotBeEligible(){
        HardwareSnapshot mixed=HardwareSnapshot.parse(topology()+tunable(GLOBAL,"1000","yes")+tunable(L0,"500","yes"));
        for(Candidate c:inspect(mixed))assertFalse(c.eligible);
        HardwareSnapshot incomplete=HardwareSnapshot.parse(topology()+tunable(L0,"500","yes"));
        assertFalse(find(incomplete,L0).eligible);
    }
    @Test public void inactivePoliciesAreNotWritableCandidates(){
        HardwareSnapshot s=HardwareSnapshot.parse(cpu(P0,"0-3","walt")+cpu(P4,"4-7","schedutil")
                +tunable(GLOBAL,"1000","yes"));
        assertEquals(Arrays.asList(P4),find(s,GLOBAL).policies);
        assertTrue(find(s,GLOBAL).eligible);
        assertFalse(find(HardwareSnapshot.parse(cpu(P0,"0-3","walt")+tunable(GLOBAL,"1000","yes")),GLOBAL).eligible);
    }
    @Test public void malformedTopologyAndVendorSplitRatesFailClosed(){
        HardwareSnapshot overlap=HardwareSnapshot.parse(cpu(P0,"0-4","schedutil")+cpu(P4,"4-7","schedutil")+tunable(GLOBAL,"1000","yes"));
        assertFalse(find(overlap,GLOBAL).eligible);
        HardwareSnapshot split=HardwareSnapshot.parse(topology()+tunable(GLOBAL,"1000","yes")
                +row("SCHED",GLOBAL,"up_rate_limit_us_writable","yes"));
        assertFalse(find(split,GLOBAL).eligible);
        assertTrue(choices(find(split,GLOBAL)).isEmpty());
        assertFalse(find(HardwareSnapshot.parse(topology()+tunable(GLOBAL,"1000","no")),GLOBAL).eligible);
    }
    @Test public void ratesAndPathsAreStrictlyBounded(){
        for(String rate:new String[]{"-1","1000001","01","1;echo","Unavailable",""})
            assertFalse(validRate(rate));
        assertTrue(validRate("0"));
        assertTrue(validRate("1000000"));
        assertFalse(supported(ROOT+"policy00/schedutil"));
        assertFalse(supported(ROOT+"policy0/schedutil/../walt"));
        assertFalse(supported("/tmp/schedutil"));
    }
    @Test public void governorPageMergeRemovesOldScopesAndPreservesOtherPages(){
        String other=row("SCHED","/dev/cpuset/background","cpus","0-1");
        HardwareSnapshot before=HardwareSnapshot.parse(topology()+tunable(GLOBAL,"1000","yes")+other);
        HardwareSnapshot fresh=HardwareSnapshot.parse(topology()+tunable(L0,"500","yes")+tunable(L4,"1000","yes"));
        HardwareSnapshot merged=before.loadedPage(HardwareSnapshot.Page.GOVERNOR,fresh);
        assertNull(find(merged,GLOBAL));
        assertTrue(find(merged,L0).eligible);
        assertTrue(merged.scheduling.stream().anyMatch(d->d.path.equals("/dev/cpuset/background")));
        HardwareSnapshot advanced=merged.loadedPage(HardwareSnapshot.Page.ADVANCED,HardwareSnapshot.parse(tunable(GLOBAL,"1000","yes")));
        assertNull(find(advanced,GLOBAL));
        assertTrue(find(advanced,L0).eligible);
    }
}
