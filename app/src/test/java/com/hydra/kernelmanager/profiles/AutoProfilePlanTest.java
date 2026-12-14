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
}
