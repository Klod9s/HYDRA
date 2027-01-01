// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class ProfilePriorityTest {
    private TuningProfile p(String n,String v){return TuningProfile.create(n,"device",Collections.singletonMap("/proc/sys/vm/swappiness",v));}
    @Test public void priorityOnlyDelaysDowngradesAndNormal(){
        TuningProfile high=p("Game","100"),low=p("Chat","60"),normal=p("Normal","151");
        ProfilePriority x=new ProfilePriority(true,Arrays.asList(high.id,low.id));
        assertTrue(x.delays(high,low,normal));assertFalse(x.delays(low,high,normal));
        assertTrue(x.delays(high,normal,normal));assertFalse(x.delays(normal,low,normal));
        assertFalse(x.delays(high,high,normal));assertFalse(x.delays(null,low,normal));
    }
    @Test public void disabledOnlyDelaysNormal(){
        TuningProfile a=p("A","100"),b=p("B","60"),n=p("Normal","151");
        ProfilePriority x=new ProfilePriority(false,Arrays.asList(a.id,b.id));
        assertFalse(x.delays(a,b,n));assertTrue(x.delays(a,n,n));
    }
    @Test public void normalizationPrunesDeletedAndAppendsNew(){
        TuningProfile a=p("A","100"),b=p("B","60"),c=p("C","151");
        assertEquals(Arrays.asList(b.id,a.id),ProfilePriority.normalize(Arrays.asList(c.id,b.id,b.id),Arrays.asList(a,b)));
    }
    @Test public void wireRoundTripAndRejectDuplicates()throws Exception{
        TuningProfile a=p("A","100");
        ProfilePriority x=new ProfilePriority(true,Collections.singletonList(a.id));
        ProfilePriority y=ProfilePriority.parse(x.command().trim());
        assertTrue(y.enabled);assertEquals(x.order,y.order);
        try{ProfilePriority.parse("PRIORITY 1 "+a.id+" "+a.id);fail();}catch(java.io.IOException expected){}
    }
    @Test public void equalValuesStillRespectLogicalProfilePriority(){
        TuningProfile high=p("Gaming","100"),low=p("Browser","100"),normal=p("Normal","100");
        ProfilePriority x=new ProfilePriority(true,Arrays.asList(high.id,low.id));
        assertTrue(AutoProfilePlan.sameValues(high,normal));
        assertTrue(x.delays(high,normal,normal));
        assertTrue(x.delays(high,low,normal));
        assertFalse(x.delays(low,high,normal));
        assertFalse(x.delays(normal,high,normal));
        assertFalse(x.delays(high,new TuningProfile(high.id,"Renamed",high.device,high.values),normal));
        ProfilePriority disabled=new ProfilePriority(false,Arrays.asList(high.id,low.id));
        assertTrue(disabled.delays(high,normal,normal));
        assertFalse(disabled.delays(high,low,normal));
    }

    @Test public void onlyVerifiedTargetsReceiveGrace(){
        TuningProfile high=p("Game","100"),low=p("Chat","60"),normal=p("Normal","100");
        ProfilePriority x=new ProfilePriority(true,Arrays.asList(high.id,low.id));
        assertFalse(x.retainsTarget(high,normal,normal,false));
        assertFalse(x.retainsTarget(high,low,normal,false));
        assertTrue(x.retainsTarget(high,low,normal,true));
        assertFalse(x.retainsTarget(low,high,normal,true));
        RestorationGrace grace=new RestorationGrace();
        assertEquals(0L,grace.remaining(1000L,5,x.retainsTarget(high,normal,normal,false)));
        assertFalse(grace.pending());
        assertEquals(5000L,grace.remaining(1000L,5,x.retainsTarget(high,normal,normal,true)));
        assertEquals(4000L,grace.remaining(2000L,5,x.retainsTarget(high,normal,normal,true)));
        assertEquals(0L,grace.remaining(2500L,5,x.retainsTarget(high,low,normal,false)));
    }

}
