// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AutoProfilePlanTest {
    private static final String DEVICE="onyx | test";
    private static final String SWAP="/proc/sys/vm/swappiness";
    private static final String GOVERNOR="/sys/devices/system/cpu/cpufreq/policy0/scaling_governor";

    @Test public void sparseAppOverridesDoNotLeakIntoOtherApps() {
        TuningProfile fallback=TuningProfile.create("Default",DEVICE,Map.of(SWAP,"60",GOVERNOR,"walt"));
        TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of(GOVERNOR,"performance"));
        TuningProfile browser=TuningProfile.create("Browser",DEVICE,Map.of(SWAP,"100"));
        AutoProfilePlan plan=AutoProfilePlan.create(Arrays.asList(fallback,game,browser),
                Map.of("com.game.app",game.id,"com.browser.app",browser.id),fallback.id,DEVICE,"com.hydra.kernelmanager");
        assertEquals("performance",plan.forPackage("com.game.app").values.get(GOVERNOR));
        assertEquals("60",plan.forPackage("com.game.app").values.get(SWAP));
        assertEquals("walt",plan.forPackage("com.browser.app").values.get(GOVERNOR));
        assertEquals("100",plan.forPackage("com.browser.app").values.get(SWAP));
        assertEquals(fallback.values,plan.forPackage("com.other.app").values);
        assertEquals(fallback.values,plan.forPackage(null).values);
    }

    @Test(expected=IllegalArgumentException.class)
    public void defaultMustCoverAllAssignedSettings() {
        TuningProfile fallback=TuningProfile.create("Default",DEVICE,Map.of(SWAP,"60"));
        TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of(GOVERNOR,"performance"));
        AutoProfilePlan.create(Arrays.asList(fallback,game),Map.of("com.game.app",game.id),
                fallback.id,DEVICE,"com.hydra.kernelmanager");
    }

    @Test(expected=IllegalArgumentException.class)
    public void incompatibleAssignmentsAreRejected() {
        TuningProfile fallback=TuningProfile.create("Default",DEVICE,Map.of(SWAP,"60"));
        TuningProfile game=TuningProfile.create("Game","other",Map.of(SWAP,"100"));
        AutoProfilePlan.create(Arrays.asList(fallback,game),Map.of("com.game.app",game.id),
                fallback.id,DEVICE,"com.hydra.kernelmanager");
    }

    @Test public void equalEffectiveValuesNeedNoSecondWrite() {
        TuningProfile fallback=TuningProfile.create("Default",DEVICE,Map.of(SWAP,"60"));
        TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of(SWAP,"60"));
        AutoProfilePlan plan=AutoProfilePlan.create(Arrays.asList(fallback,game),Map.of("com.game.app",game.id),
                fallback.id,DEVICE,"com.hydra.kernelmanager");
        assertTrue(AutoProfilePlan.sameValues(plan.fallback,plan.forPackage("com.game.app")));
    }
    @Test public void extrasRestoreBaselineAcrossSparseAppProfiles(){
        String tcp="/hydra/extras/tcp",window="/hydra/extras/window";
        TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of(tcp,"bbr"));
        TuningProfile browser=TuningProfile.create("Browser",DEVICE,Map.of(window,"0"));
        AutoProfilePlan plan=AutoProfilePlan.fromBaseline(Arrays.asList(game,browser),
                Map.of("com.game.app",game.id,"com.browser.app",browser.id),DEVICE,"com.hydra.kernelmanager",
                Map.of(tcp,"cubic",window,"1"));
        assertEquals(Map.of(tcp,"bbr",window,"1"),plan.forPackage("com.game.app").values);
        assertEquals(Map.of(tcp,"cubic",window,"0"),plan.forPackage("com.browser.app").values);
        assertEquals(Map.of(tcp,"cubic",window,"1"),plan.forPackage(null).values);
    }
    @Test(expected=IllegalArgumentException.class)
    public void manualOnlyExtrasCannotEnterAutomaticPlan(){
        TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of("/hydra/extras/charge_end","80"));
        AutoProfilePlan.assignedKeys(Collections.singletonList(game),Map.of("com.game.app",game.id),DEVICE);
    }

    @Test public void effectiveProfilesCannotInvalidateAnotherAppsWaltBaseline(){
        String w=GOVERNOR.replace("scaling_governor","walt/hispeed_load");
        TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of(GOVERNOR,"performance"));
        TuningProfile browser=TuningProfile.create("Browser",DEVICE,Map.of(w,"75"));
        assertThrows(IllegalArgumentException.class,()->AutoProfilePlan.fromBaseline(List.of(game,browser),
                Map.of("com.game.app",game.id,"com.browser.app",browser.id),DEVICE,"com.hydra.kernelmanager",
                Map.of(GOVERNOR,"walt",w,"80")));
        String other=w.replace("policy0","policy2");
        TuningProfile independent=TuningProfile.create("Other",DEVICE,Map.of(other,"75"));
        AutoProfilePlan plan=AutoProfilePlan.fromBaseline(List.of(game,independent),
                Map.of("com.game.app",game.id,"com.browser.app",independent.id),DEVICE,"com.hydra.kernelmanager",
                Map.of(GOVERNOR,"walt",other,"80"));
        assertEquals("performance",plan.forPackage("com.game.app").values.get(GOVERNOR));
        assertEquals("80",plan.forPackage("com.game.app").values.get(other));
    }

    @Test public void compatibleCopiesExplainExclusionsAndPreserveOriginal(){
        String gpu="/sys/class/devfreq/13000000.mali/",extra="/hydra/extras/ksm";
        Map<String,String> original=Map.of(SWAP,"80",gpu+"max_freq","600000000",
                "/hydra/extras/charge_end","80",extra,"1","/hydra/extras/mic_gain","1");
        TuningProfile p=TuningProfile.create("Gaming",DEVICE,original);
        assertEquals(2,AutoProfilePlan.exclusions(p,false).size());
        assertEquals(1,AutoProfilePlan.exclusions(p,true).size());
        TuningProfile apps=AutoProfilePlan.compatibleCopy(p,false,"Apps");
        TuningProfile boot=AutoProfilePlan.compatibleCopy(p,true,"Boot");
        assertEquals(Map.of(SWAP,"80",gpu+"max_freq","600000000",extra,"1"),apps.values);
        assertEquals(Map.of(SWAP,"80",gpu+"max_freq","600000000",extra,"1","/hydra/extras/charge_end","80"),boot.values);
        assertEquals(original,p.values);assertNotEquals(p.id,apps.id);assertNotEquals(apps.id,boot.id);
        assertTrue(BootProfileSettings.eligible(boot));assertTrue(BootProfileSettings.eligible(apps));
        assertEquals(apps.values.keySet(),AutoProfilePlan.assignedKeys(List.of(apps),Map.of("com.game",apps.id),DEVICE));
    }
    @Test(expected=IllegalArgumentException.class) public void cannotCreateEmptyCompatibleCopy(){
        AutoProfilePlan.compatibleCopy(TuningProfile.create("Manual",DEVICE,
                Map.of("/hydra/extras/speaker_gain","1")),false,"Empty");
    }
    @Test public void conflictingGpuProfilesNeverMixWithKgsl(){
        String q="/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",g="/sys/class/devfreq/gpu/max_freq";
        TuningProfile kgsl=TuningProfile.create("Q",DEVICE,Map.of(q,"600000000"));
        TuningProfile generic=TuningProfile.create("G",DEVICE,Map.of(g,"400000000"));
        assertTrue(BootProfileSettings.eligible(kgsl));
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Mixed",DEVICE,Map.of(q,"600000000",g,"400000000"))));
        try{AutoProfilePlan.assignedKeys(List.of(kgsl,generic),Map.of("com.a",kgsl.id,"com.b",generic.id),DEVICE);fail();}
        catch(IllegalArgumentException expected){assertTrue(expected.getMessage().contains("GPU"));}
    }

    @Test public void appCopyExplainsConflictingSchedutilRateWithoutChangingGovernor(){
        String rate="/sys/devices/system/cpu/cpufreq/policy0/schedutil/rate_limit_us";
        TuningProfile profile=TuningProfile.create("Mixed",DEVICE,Map.of(rate,"1000",GOVERNOR,"performance"));
        assertEquals(Set.of(rate),AutoProfilePlan.exclusions(profile,false).keySet());
        assertEquals(Map.of(GOVERNOR,"performance"),AutoProfilePlan.compatibleCopy(profile,false,"Copy").values);
        assertEquals(2,profile.values.size());
    }

    @Test public void validateProposedMembershipAndAlwaysPermitRemoval(){
        TuningProfile manual=TuningProfile.create("Manual",DEVICE,Map.of("/hydra/extras/mic_gain","1"));
        TuningProfile good=TuningProfile.create("Good",DEVICE,Map.of(SWAP,"80"));
        List<TuningProfile> profiles=Arrays.asList(manual,good);
        Map<String,String> old=Map.of("com.test.app",manual.id);
        AutoProfilePlan.validateMembership(profiles,manual,old,Collections.emptySet());
        AutoProfilePlan.validateMembership(profiles,good,old,Set.of("com.test.app"));
        assertThrows(IllegalArgumentException.class,()->AutoProfilePlan.validateMembership(profiles,manual,old,Set.of("com.other.game")));
        assertThrows(IllegalArgumentException.class,()->AutoProfilePlan.validateMembership(profiles,good,old,Set.of("com.other.game")));
    }
    @Test public void rejectSparseBoundsThatInvertTheCapturedRange(){
        String gpu="/sys/class/devfreq/13000000.mali/";
        TuningProfile normal=TuningProfile.create("Normal",DEVICE,Map.of(gpu+"min_freq","400000000",gpu+"max_freq","800000000"));
        TuningProfile low=TuningProfile.create("Low",DEVICE,Map.of(gpu+"max_freq","200000000"));
        assertThrows(IllegalArgumentException.class,()->AutoProfilePlan.create(Arrays.asList(normal,low),
                Map.of("com.test.app",low.id),normal.id,DEVICE,"com.hydra.kernelmanager"));
    }
}
