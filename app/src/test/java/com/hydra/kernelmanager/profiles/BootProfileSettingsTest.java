package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Collections;
import java.util.Map;

public class BootProfileSettingsTest {
    @Test public void bootDeadlinesAreIndependentAndDoNotRestartAfterZram(){
        long start=123456L;
        assertEquals(20000L,BootProfileSettings.remainingDelay(start,start,true));
        assertEquals(60000L,BootProfileSettings.remainingDelay(start,start,false));
        assertEquals(0L,BootProfileSettings.remainingDelay(start,start+20000,true));
        assertEquals(35000L,BootProfileSettings.remainingDelay(start,start+25000,false));
        assertEquals(1L,BootProfileSettings.remainingDelay(start,start+59999,false));
        assertEquals(0L,BootProfileSettings.remainingDelay(start,start+60000,false));
        assertEquals(0L,BootProfileSettings.remainingDelay(start,start+90000,false));
    }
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
    @Test public void supportedAdaptersRequireLivePreflight(){
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",Map.of(
                "/dev/cpuset/top-app/cpus","0-3","/hydra/extras/ksm","1"))));
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/fs/cgroup/top-app/cpuset.cpus","0-3"))));
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/fs/cgroup/top-app/cpu.uclamp.max","max"))));
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq","1920000"))));
        assertTrue(BootProfileSettings.eligible(TuningProfile.create("Boot","device",
                Collections.singletonMap("/sys/class/devfreq/gpu/governor","simple_ondemand"))));
    }
    @Test public void unfinishedWritesDisarmOnlyOnALaterBoot(){
        assertFalse(BootProfileSettings.unfinished(-1,12)); // upgrade or verified
        assertFalse(BootProfileSettings.unfinished(11,11)); // still running
        assertFalse(BootProfileSettings.unfinished(11,-1));
        assertTrue(BootProfileSettings.unfinished(11,12));
        assertTrue(BootProfileSettings.unfinished(11,18));
    }
    @Test public void bootOnlyAndManualExtrasAreSeparated(){
        for(String id:new String[]{"charge_end","doze_light","doze_deep"}){
            TuningProfile p=TuningProfile.create("Boot","device",Map.of("/hydra/extras/"+id,id.equals("charge_end")?"80":"1"));
            assertTrue(BootProfileSettings.eligible(p));
            assertFalse(AutoProfilePlan.exclusions(p,false).isEmpty());
            assertTrue(AutoProfilePlan.exclusions(p,true).isEmpty());
        }
        for(String id:new String[]{"speaker_gain","mic_gain","tx_wlan0"}){
            TuningProfile p=TuningProfile.create("Manual","device",Map.of("/hydra/extras/"+id,id.equals("tx_wlan0")?"100":"1"));
            assertFalse(BootProfileSettings.eligible(p));
            assertFalse(AutoProfilePlan.exclusions(p,false).isEmpty());
        }
        assertFalse(BootProfileSettings.supportsMask(TuningProfile.create("Cpu","device",Map.of("/dev/cpuset/top-app/cpus","0-3"))));
        assertTrue(BootProfileSettings.supportsMask(TuningProfile.create("Ram","device",Map.of("/proc/sys/vm/swappiness","60"))));
    }
}
