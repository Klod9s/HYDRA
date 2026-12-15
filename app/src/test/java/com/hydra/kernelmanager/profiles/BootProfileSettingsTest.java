package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Collections;

public class BootProfileSettingsTest {
    @Test public void onlyOneAttemptOnLaterBoot(){
        assertFalse(BootProfileSettings.mayClaim(10,-1,10));
        assertTrue(BootProfileSettings.mayClaim(10,-1,11));
        assertFalse(BootProfileSettings.mayClaim(10,11,11));
        assertTrue(BootProfileSettings.mayClaim(10,11,12));
        assertFalse(BootProfileSettings.mayClaim(10,-1,-1));
        assertFalse(BootProfileSettings.mayClaim(-1,-1,10));
    }
    @Test public void ordinaryProfilesEligibleButManualOnlyAndCpusetExcluded(){
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/devices/system/cpu/cpufreq/policy7/scaling_max_freq","1920000"))));
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/dev/cpuset/top-app/cpus","0-3"))));
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/class/devfreq/gpu/governor","simple_ondemand"))));
    }
    @Test public void unfinishedWritesDisarmOnlyOnALaterBoot(){
        assertFalse(BootProfileSettings.unfinished(-1,12)); // upgrade or verified
        assertFalse(BootProfileSettings.unfinished(11,11)); // still running
        assertFalse(BootProfileSettings.unfinished(11,-1));
        assertTrue(BootProfileSettings.unfinished(11,12));
        assertTrue(BootProfileSettings.unfinished(11,18));
    }
}
