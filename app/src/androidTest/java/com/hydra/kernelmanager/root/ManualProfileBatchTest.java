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
}
