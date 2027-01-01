// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import static org.junit.Assert.*;

public class WaltRetrySnapshotTest {
    @Test public void waltOnlyRetainsDiscoveryTemplateWithoutPassingVerification(){
        HardwareSnapshot previous=HardwareSnapshot.parse("CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_governor\twalt");
        RootSession.Result failure=new RootSession.Result(RootSession.Status.CONNECTED,"WALT drift",null,false,false,true);
        assertNull(failure.snapshot);
        assertSame(previous,RootController.retrySnapshot(previous,failure,false,false,true));
    }
    @Test public void cpuOnlyRetainsTemplateButCpusetRequiresDiscovery(){
        HardwareSnapshot previous=HardwareSnapshot.parse("CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_governor\twalt");
        RootSession.Result failure=new RootSession.Result(RootSession.Status.CONNECTED,"drift",null,true,false,false);
        assertSame(previous,RootController.retrySnapshot(previous,failure,true,false,false));
        assertSame(previous,RootController.retrySnapshot(previous,RootSession.OBSOLETE_CHECK,false,false,false));
        assertNull(RootSession.OBSOLETE_CHECK.snapshot);
        assertTrue(RootController.retrySnapshot(previous,failure,false,true,false).pageReadMillis.isEmpty());
    }
    @Test public void temporaryBoostWaitsOnlyForChangedLimits(){
        String base="/sys/devices/system/cpu/cpufreq/policy0/scaling_";
        java.util.Map<String,String> expected=new java.util.HashMap<>();
        expected.put(base+"min_freq","441600");
        expected.put(base+"max_freq","1900800");
        java.util.Map<String,String> observed=new java.util.HashMap<>(expected);
        observed.put(base+"min_freq","1075200");
        RootSession.Result drift=RootSession.cpuDriftResult("boost",expected,observed);
        assertNull(drift.snapshot);
        assertTrue(drift.cpuLimitDrift);
        assertEquals(java.util.Collections.singletonMap(base+"min_freq","441600"),drift.driftTargets);
        observed.remove(base+"max_freq");
        assertFalse(RootSession.cpuDriftResult("lost",expected,observed).cpuLimitDrift);
    }
    @Test public void fatalFailureDoesNotReuseTemplate(){
        HardwareSnapshot previous=HardwareSnapshot.empty();
        RootSession.Result failure=new RootSession.Result(RootSession.Status.DISCONNECTED,"lost root");
        assertNull(RootController.retrySnapshot(previous,failure,false,false,true));
        assertNull(RootController.retrySnapshot(previous,failure,false,false,false));
    }
}
