// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AutoProfileResumeTest {
    private static final String DEVICE="onyx | test";
    private static final String SWAP="/proc/sys/vm/swappiness";
    private static final String GPU="/sys/class/kgsl/kgsl-3d0/devfreq/max_freq";
    @Test public void onlyEnabledSameBootCanResume(){
        assertTrue(AutoProfileResume.authorized(true,12,12));
        assertFalse(AutoProfileResume.authorized(false,12,12));
        assertFalse(AutoProfileResume.authorized(true,12,13));
        assertFalse(AutoProfileResume.authorized(true,-1,-1));
    }
    @Test public void recoveredNormalDoesNotCaptureActiveProfileValues(){
        TuningProfile baseline=TuningProfile.create("Normal",DEVICE,Map.of(SWAP,"151",GPU,"873000000"));
        TuningProfile browser=TuningProfile.create("Browser",DEVICE,Map.of(SWAP,"60",GPU,"644000000"));
        AutoProfileConfig config=new AutoProfileConfig(Collections.singletonList(browser),Map.of("com.browser.app",browser.id),DEVICE);
        TuningProfile decoded=TuningProfile.decodeStored(baseline.encodeStored());
        assertTrue(AutoProfileResume.compatible(decoded,config));
        AutoProfileResume.requireRecoverable(decoded,config);
        AutoProfilePlan resumed=AutoProfilePlan.fromBaseline(config.profiles,config.assignments,DEVICE,"com.hydra.kernelmanager",decoded.values);
        assertEquals(baseline.values,resumed.fallback.values);
        assertEquals(browser.values,resumed.forPackage("com.browser.app").values);
        assertEquals("873000000",resumed.forPackage("com.other.app").values.get(GPU));
    }
    @Test public void changedSettingCoverageIsNotSafeToResume(){
        TuningProfile baseline=TuningProfile.create("Normal",DEVICE,Map.of(SWAP,"151"));
        TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of(SWAP,"60",GPU,"644000000"));
        AutoProfileConfig config=new AutoProfileConfig(Collections.singletonList(game),Map.of("com.game.app",game.id),DEVICE);
        assertFalse(AutoProfileResume.compatible(baseline,config));
        TuningProfile wrongDevice=TuningProfile.create("Normal","other",game.values);
        assertFalse(AutoProfileResume.compatible(wrongDevice,config));
        assertFalse(AutoProfileResume.compatible(game,config));
    }
    @Test public void recreatedServiceHandlesTaskRemovalOnlyWhenUnownedAndNotStopping(){
        assertTrue(AutoProfileResume.recoverOnTaskRemoved(false,false,false));
        assertFalse(AutoProfileResume.recoverOnTaskRemoved(true,false,false));
        assertFalse(AutoProfileResume.recoverOnTaskRemoved(false,true,false));
        assertFalse(AutoProfileResume.recoverOnTaskRemoved(false,false,true));
    }

    @Test public void helperRestartCannotReuseScopedIdentityEvenWithIdenticalPaths(){
        for(String key:List.of("/sys/class/devfreq/13000000.mali/max_freq",
                "/sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq")){
            String value=key.endsWith("scaling_max_freq")?"1800000":"600000000";
            TuningProfile game=TuningProfile.create("Game",DEVICE,Map.of(key,value,SWAP,"60"));
            AutoProfileConfig config=new AutoProfileConfig(List.of(game),Map.of("com.game.app",game.id),DEVICE);
            TuningProfile saved=TuningProfile.create("Normal",DEVICE,Map.of(key,value,SWAP,"100"));
            assertTrue(AutoProfileResume.compatible(saved,config));
            assertThrows(IllegalArgumentException.class,()->AutoProfileResume.requireRecoverable(saved,config));
        }
    }
}
