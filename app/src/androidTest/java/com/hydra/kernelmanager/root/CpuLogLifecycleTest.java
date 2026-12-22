// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;
import androidx.lifecycle.MutableLiveData;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

public class CpuLogLifecycleTest {
    private static final class Owner implements LifecycleOwner {
        final LifecycleRegistry lifecycle=new LifecycleRegistry(this);
        @Override public Lifecycle getLifecycle(){return lifecycle;}
        Owner(){lifecycle.setCurrentState(Lifecycle.State.STARTED);}
    }

    @Test public void dismissOrRecreateWhileCheckingOnlyRefreshesTheLiveDialog(){
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            RootController.State busy=new RootController.State("Checking","",true,true);
            RootController.State done=new RootController.State("Connected","",false,true);
            MutableLiveData<RootController.State> states=new MutableLiveData<>(busy);
            int[] refresh={0};
            Owner first=new Owner();
            Runnable dismissed=RootController.observeCpuCheck(first,states,()->fail("Dismissed dialog refreshed"));
            dismissed.run();
            assertFalse(states.hasObservers());
            RootController.observeCpuCheck(first,states,()->fail("Destroyed activity refreshed"));
            first.lifecycle.setCurrentState(Lifecycle.State.DESTROYED);
            assertFalse(states.hasObservers());
            Owner recreated=new Owner();
            RootController.observeCpuCheck(recreated,states,()->refresh[0]++);
            states.setValue(busy);
            assertEquals(0,refresh[0]);
            states.setValue(done);
            assertFalse(states.hasObservers());
            states.setValue(done);
            assertEquals(1,refresh[0]);
        });
    }
}
