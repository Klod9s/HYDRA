// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import androidx.lifecycle.MutableLiveData;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Synthetic snapshot and callbacks only. No root connection or kernel writes. */
public class ManualProfileBatchTest {
    @Test public void omittedMaximumPreventsEarlierDispatch(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            RootController controller=new RootController();
            try{
                String cpu="/sys/devices/system/cpu/cpufreq/policy0";
                HardwareSnapshot snapshot=HardwareSnapshot.parse(
                        "CPU\t"+cpu+"\tscaling_min_freq\t480000\n"+
                        "CPU\t"+cpu+"\tscaling_max_freq\t633600\n");
                RootController.State initial=new RootController.State("Connected","",false,true,snapshot);
                ((MutableLiveData<RootController.State>)controller.state()).setValue(initial);
                AtomicInteger calls=new AtomicInteger();
                RootController.BatchAction action=(c,s)->{calls.incrementAndGet();return false;};
                RootController.BatchItem first=new RootController.BatchItem("/proc/sys/vm/swappiness","Swap","70",action);
                RootController.BatchItem min=new RootController.BatchItem(cpu+"/scaling_min_freq","Min","2054400",action);
                assertFalse(controller.runManualProfileBatch(snapshot,Arrays.asList(first,min)));
                assertEquals(0,calls.get());
                assertSame(initial,controller.state().getValue());
            }finally{controller.onCleared();}
        });
    }

    @Test public void disconnectedCpuPreflightStopsBeforeEarlierActions() throws Exception {
        android.app.Instrumentation instrumentation=InstrumentationRegistry.getInstrumentation();
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        AtomicInteger calls=new AtomicInteger();
        RootController[] holder=new RootController[1];
        try{
            instrumentation.runOnMainSync(()->{
                RootController controller=holder[0]=new RootController();
                String cpu="/sys/devices/system/cpu/cpufreq/policy5";
                HardwareSnapshot snapshot=HardwareSnapshot.parse(
                        "CPU\t"+cpu+"\tscaling_min_freq\t480000\n"+
                        "CPU\t"+cpu+"\tscaling_max_freq\t2611200\n");
                // Present a reviewed snapshot, but leave the actual session disconnected.
                ((MutableLiveData<RootController.State>)controller.state()).setValue(
                        new RootController.State("Connected","",false,true,snapshot));
                RootController.BatchAction action=(c,s)->{calls.incrementAndGet();return false;};
                RootController.BatchItem first=new RootController.BatchItem("/proc/sys/vm/swappiness","Swap","70",action);
                RootController.BatchItem max=new RootController.BatchItem(cpu+"/scaling_max_freq","Max","2803200",action);
                assertTrue(controller.runBatch(snapshot,Arrays.asList(first,max),success->done.countDown()));
            });
            assertTrue(done.await(5,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0,calls.get());
            RootController.State result=holder[0].state().getValue();
            assertFalse(result.busy);
            assertNull(result.snapshot);
            assertTrue(result.detail.contains("before any writes"));
        }finally{
            instrumentation.runOnMainSync(()->{if(holder[0]!=null)holder[0].onCleared();});
        }
    }
}
