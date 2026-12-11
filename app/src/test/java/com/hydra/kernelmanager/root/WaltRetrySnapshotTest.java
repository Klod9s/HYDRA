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
    @Test public void cpuAndCpusetStillDiscardDiscovery(){
        HardwareSnapshot previous=HardwareSnapshot.parse("CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_governor\twalt");
        RootSession.Result failure=new RootSession.Result(RootSession.Status.CONNECTED,"drift",null,true,false,false);
        assertTrue(RootController.retrySnapshot(previous,failure,true,false,false).pageReadMillis.isEmpty());
        assertTrue(RootController.retrySnapshot(previous,failure,false,true,false).pageReadMillis.isEmpty());
    }
    @Test public void fatalFailureDoesNotReuseTemplate(){
        HardwareSnapshot previous=HardwareSnapshot.empty();
        RootSession.Result failure=new RootSession.Result(RootSession.Status.DISCONNECTED,"lost root");
        assertNull(RootController.retrySnapshot(previous,failure,false,false,true));
        assertNull(RootController.retrySnapshot(previous,failure,false,false,false));
    }
}
