// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class WaltRecoveryTest {
    private TuningProfile profile(String name,String value){
        return TuningProfile.create(name,"device",Collections.singletonMap("/proc/sys/vm/swappiness",value));
    }
    @Test public void boundedRecoveryCannotLoopOnRepeatedForegroundEvents(){
        assertEquals(150,WaltRecovery.retryDelay(0));
        assertEquals(500,WaltRecovery.retryDelay(1));
        assertEquals(-1,WaltRecovery.retryDelay(2));
        WaltRecovery recovery=new WaltRecovery();
        TuningProfile a=profile("Underclocked","60"),b=profile("Default","100"),normal=profile("Normal","151");
        assertTrue(recovery.fallback("canta",a,normal));
        assertSame(normal,recovery.resolve("canta",a,normal));
        assertFalse(recovery.fallback("canta",normal,normal));
        assertSame(normal,recovery.resolve("canta",a,normal));
        assertSame(b,recovery.resolve("brave",b,normal));
        assertSame(a,recovery.resolve("canta",a,normal));
        assertTrue(recovery.fallback("canta",a,normal));
        recovery.reset();
        assertSame(a,recovery.resolve("canta",a,normal));
    }
}
