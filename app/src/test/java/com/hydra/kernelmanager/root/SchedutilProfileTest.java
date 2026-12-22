// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import com.hydra.kernelmanager.hardware.*;
import com.hydra.kernelmanager.profiles.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class SchedutilProfileTest {
    private static final String P=SchedutilCatalog.ROOT+"policy0",D=P+"/schedutil",K=D+"/rate_limit_us";
    private static HardwareSnapshot snapshot(String rate,String driver,String governor,boolean split){
        HardwareSnapshot raw=HardwareSnapshot.parse("CPU\t"+P+"\tinterface\tcpufreq\n"+
                "CPU\t"+P+"\trelated_cpus\t0 1\nCPU\t"+P+"\tscaling_driver\t"+driver+"\n"+
                "CPU\t"+P+"\tscaling_governor\t"+governor+"\nCPU\t"+P+"\tscaling_available_governors\tschedutil walt\n"+
                "SCHED\t"+D+"\trate_limit_us\t"+rate+"\nSCHED\t"+D+"\trate_limit_us_writable\tyes\n"+
                (split?"SCHED\t"+D+"\tup_rate_limit_us\t100\n":""));
        return HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.GOVERNOR,raw);
    }
    private static TuningProfile profile(String rate){
        return TuningProfile.create("Test","device",Collections.singletonMap(K,rate));
    }
    @Test public void boundedTypedKeysRoundTrip(){
        assertEquals(HardwareSnapshot.Page.GOVERNOR,TuningProfile.page(K));
        assertEquals(profile("0").values,TuningProfile.decode(profile("0").encode()).values);
        assertTrue(TuningProfile.valid(K,"1000000"));
        for(String bad:new String[]{"-1","1000001","01","1;id"})assertFalse(TuningProfile.valid(K,bad));
        assertFalse(TuningProfile.valid(SchedutilCatalog.GLOBAL+"/rate_limit_us","100"));
        assertFalse(TuningProfile.valid(D+"/up_rate_limit_us","100"));
    }
    @Test public void captureAndReviewEligibleLocalScope(){
        HardwareSnapshot s=snapshot("1000","test","schedutil",false);
        assertEquals("1000",ProfilePlanner.capture(s).get(K));
        assertEquals(1,ProfilePlanner.review(s,profile("500")).changes.size());
        assertEquals(Collections.singletonList(K),ProfilePlanner.review(s,profile("1000")).unchanged);
        assertEquals("schedutil",ProfilePlanner.launchExpected(s,profile("1000")).get(P+"/scaling_governor"));
    }
    @Test public void incompatibleAndChangedScopeBlocked(){
        HardwareSnapshot s=snapshot("1000","test","schedutil",false);
        assertFalse(SchedutilTransaction.sameProfileScope(s,snapshot("1000","other","schedutil",false),D));
        for(HardwareSnapshot bad:Arrays.asList(snapshot("1000","Unavailable","schedutil",false),
                snapshot("1000","test","walt",false),snapshot("1000","test","schedutil",true))){
            assertFalse(ProfilePlanner.capture(bad).containsKey(K));
            assertEquals(Collections.singletonList(K),ProfilePlanner.review(bad,profile("500")).blocked);
        }
    }
    @Test public void governorSwitchCannotBeCombinedWithRate(){
        Map<String,String> values=new LinkedHashMap<>();values.put(K,"500");values.put(P+"/scaling_governor","walt");
        ProfilePlanner.Review review=ProfilePlanner.review(snapshot("1000","test","schedutil",false),
                TuningProfile.create("Mixed","device",values));
        assertEquals(2,review.blocked.size());assertTrue(review.changes.isEmpty());
    }
    @Test public void automaticBaselineRetainsLocalScope(){
        TuningProfile p=profile("500");
        AutoProfilePlan plan=AutoProfilePlan.fromBaseline(Collections.singletonList(p),
                Collections.singletonMap("com.test.app",p.id),"device","com.hydra.kernelmanager",
                Collections.singletonMap(K,"1000"));
        assertEquals("1000",plan.fallback.values.get(K));
        assertEquals("500",plan.forPackage("com.test.app").values.get(K));
        HardwareSnapshot s=snapshot("1000","test","schedutil",false);
        assertTrue(ProfilePlanner.sameAutomaticScope(s,snapshot("500","test","schedutil",false),p));
        assertFalse(ProfilePlanner.sameAutomaticScope(s,snapshot("500","other","schedutil",false),p));
    }
    @Test public void automaticScopeDisallowsGovernorSwitches(){
        Map<String,String> values=new LinkedHashMap<>();values.put(K,"500");values.put(P+"/scaling_governor","walt");
        TuningProfile p=TuningProfile.create("Mixed","device",values);
        try{AutoProfilePlan.assignedKeys(Collections.singletonList(p),Collections.singletonMap("com.test.app",p.id),"device");fail();}
        catch(IllegalArgumentException expected){}
    }
    @Test public void ratesAllowAnUnchangedGovernorAndIndependentPolicySwitches(){
        String gov=P+"/scaling_governor",other=gov.replace("policy0","policy4");
        TuningProfile p=TuningProfile.create("Same","device",Map.of(K,"500",gov,"schedutil"));
        assertTrue(BootProfileSettings.eligible(p));
        assertTrue(ProfilePlanner.reviewAutomatic(snapshot("1000","test","schedutil",false),p).blocked.isEmpty());
        assertFalse(ProfilePlanner.reviewAutomatic(snapshot("1000","test","walt",false),p).blocked.isEmpty());
        TuningProfile independent=TuningProfile.create("Other","device",Map.of(other,"performance"));
        assertEquals(3,AutoProfilePlan.assignedKeys(List.of(p,independent),
                Map.of("com.test.app",p.id,"com.other.app",independent.id),"device").size());
        TuningProfile conflict=TuningProfile.create("Bad","device",Map.of(gov,"performance"));
        assertThrows(IllegalArgumentException.class,()->AutoProfilePlan.assignedKeys(List.of(p,conflict),
                Map.of("com.test.app",p.id,"com.other.app",conflict.id),"device"));
    }
}
