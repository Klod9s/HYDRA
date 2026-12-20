package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Collections;
import java.util.Map;

public class BootProfileSettingsTest {
    @Test public void onlyOneAttemptOnLaterBoot(){
        assertFalse(BootProfileSettings.mayClaim(10,-1,10));
        assertTrue(BootProfileSettings.mayClaim(10,-1,11));
        assertFalse(BootProfileSettings.mayClaim(10,11,11));
        assertTrue(BootProfileSettings.mayClaim(10,11,12));
        assertFalse(BootProfileSettings.mayClaim(10,-1,-1));
        assertFalse(BootProfileSettings.mayClaim(-1,-1,10));
    }
    @Test public void ordinaryAndSchedulingProfilesAreEligible(){
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/devices/system/cpu/cpufreq/policy7/scaling_max_freq","1920000"))));
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",Map.of(
                "/dev/cpuset/top-app/cpus","0-3",
                "/dev/cpuctl/top-app/cpu.uclamp.min","20.00",
                "/dev/cpuctl/top-app/cpu.uclamp.max","max",
                "/sys/devices/system/cpu/cpufreq/policy7/walt/hispeed_load","80"))));
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/devices/system/cpu/cpufreq/policy7/schedutil/rate_limit_us","1000"))));
    }
    @Test public void schedulingConflictsStillBlockBoot(){
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",Map.of(
                "/dev/cpuctl/top-app/cpu.uclamp.min","80.00",
                "/dev/cpuctl/top-app/cpu.uclamp.max","20.00"))));
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",Map.of(
                "/sys/devices/system/cpu/cpufreq/policy7/scaling_governor","performance",
                "/sys/devices/system/cpu/cpufreq/policy7/walt/hispeed_load","80"))));
    }
    @Test public void manualOnlyAndExtrasExcludeTheEntireProfile(){
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",Map.of(
                "/dev/cpuset/top-app/cpus","0-3","/hydra/extras/ksm","1"))));
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/fs/cgroup/top-app/cpuset.cpus","0-3"))));
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/fs/cgroup/top-app/cpu.uclamp.max","max"))));
        assertFalse(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq","1920000"))));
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
