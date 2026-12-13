// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import org.junit.Test;
import static org.junit.Assert.*;

public class ExclusiveManualControlTest {
    @Test public void reservationRequiresIdleConnectedManualOwner(){
        ExclusiveManualControl control=new ExclusiveManualControl();
        assertFalse(control.active());
        assertFalse(control.set(true,false,false,false,false));
        assertFalse(control.set(true,true,true,false,false));
        assertFalse(control.set(true,true,false,true,false));
        assertFalse(control.set(true,true,false,false,true));
        assertTrue(control.set(true,true,false,false,false));
        assertTrue(control.active());
    }
    @Test public void reservationCannotBeReleasedDuringWriteButCanReleaseDisconnected(){
        ExclusiveManualControl control=new ExclusiveManualControl();
        assertTrue(control.set(true,true,false,false,false));
        assertFalse(control.set(false,true,true,false,false));
        assertTrue(control.active());
        assertTrue(control.set(false,false,false,false,false));
        assertFalse(control.active());
        assertFalse(new ExclusiveManualControl().active());
    }
}
