// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.profiles.TuningProfile;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.Objective.*;
import static com.hydra.kernelmanager.advisor.TuningVerdict.Status.*;

public class GuidedTrialTest {
    private static final String FIRST="00000000-0000-4000-8000-000000000001",SECOND="00000000-0000-4000-8000-000000000002";
    private static final String CPU="/sys/devices/system/cpu/cpufreq/policy5/scaling_max_freq";
    private static final String QUEUE="/sys/block/sda/queue/scheduler";
    private static final String BASE=CPU+"\t1056000\n"+QUEUE+"\t[none] mq-deadline\n";
    private static final String TEST=CPU+"\t940800\n"+QUEUE+"\tnone [mq-deadline]\n";
    private GuidedTrial trial(){
        Map<String,String> values=new LinkedHashMap<>();
        values.put(CPU,"940800");values.put(QUEUE,"mq-deadline");
        return new GuidedTrial("base.csv",100,200,FIRST,300,180,BATTERY,TuningProfile.create("Gaming","test",values));
    }
    private KernelRecord snapshots(String start,String stop){
        return new KernelRecord(start+"@elapsed\t100",stop+"@elapsed\t180100",CPU+"\t1200000",180);
    }
    @Test public void durableIntentAndFreshRetest(){
        GuidedTrial original=trial(),copy=GuidedTrial.decode(original.encode());
        assertEquals(original.encode(),copy.encode());
        assertFalse(copy.eligible("base.csv",400));
        assertFalse(copy.eligible("test.csv",300));
        assertTrue(copy.eligible("test.csv",400));
        assertTrue(AdvisorTrialProfile.stillCurrent(copy.profile,Collections.singletonList(original.profile)));
        assertFalse(AdvisorTrialProfile.stillCurrent(copy.profile,Collections.emptyList()));
        assertFalse(AdvisorTrialProfile.stillCurrent(copy.profile,Collections.singletonList(
                new TuningProfile(original.profile.id,"Gaming","test",Collections.singletonMap(CPU,"940800")))));
    }
    @Test(expected=IllegalArgumentException.class) public void invalidStateRejected(){GuidedTrial.decode("bad");}
    @Test public void bothEndpointsMustMatchEvenWhenLiveProfileHasChanged(){
        KernelRecord a=snapshots(BASE,BASE),b=snapshots(TEST,TEST);
        assertNull(trial().check(FIRST,SECOND,a,b));
        assertNotNull(trial().check(FIRST,FIRST,a,b));
        assertNotNull(trial().check(SECOND,FIRST,a,b));
        assertNotNull(trial().check(FIRST,SECOND,a,KernelRecord.EMPTY));
        assertNotNull(trial().check(FIRST,SECOND,a,snapshots(TEST,BASE)));
        assertNotNull(trial().check(FIRST,SECOND,a,snapshots(BASE,TEST)));
        assertNotNull(trial().check(FIRST,SECOND,snapshots(BASE,TEST),b));
        assertNotNull(trial().check(FIRST,SECOND,b,b));
        assertNotNull(trial().check(FIRST,SECOND,a,snapshots(TEST.replace("940800","1056000"),TEST)));
    }
    @Test public void unrelatedConfigurationChangesInvalidateComparisonButCountersDoNot(){
        String extra="/proc/sys/vm/swappiness\t60\n";
        KernelRecord a=snapshots(BASE+extra,BASE+extra);
        assertNotNull(trial().check(FIRST,SECOND,a,snapshots(TEST,TEST)));
        assertNotNull(trial().check(FIRST,SECOND,a,snapshots(TEST+extra,TEST+extra.replace("60","100"))));
        assertNull(trial().check(FIRST,SECOND,a,snapshots(TEST+extra+"@pswpin\t2\n",TEST+extra+"@pswpin\t42\n")));
    }
    @Test public void guidanceRespectsGoalAndRegression(){
        assertTrue(trial().guidance(PERFORMANCE_IMPROVED).contains("unconfirmed"));
        assertTrue(trial().guidance(EFFICIENCY_IMPROVED).contains("Repeat"));
        assertTrue(trial().guidance(REGRESSION).contains("Restore"));
        assertTrue(trial().guidance(INCONCLUSIVE).contains("Repeat"));
    }
}
