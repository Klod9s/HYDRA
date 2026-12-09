// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProfileRetryPolicyTest {
    @Test public void unchangedCpuConflictHasFiniteBackoff(){
        assertEquals(150L,ProfileRetryPolicy.unchangedDelay(0));
        assertEquals(500L,ProfileRetryPolicy.unchangedDelay(1));
        assertEquals(1200L,ProfileRetryPolicy.unchangedDelay(2));
        assertEquals(-1L,ProfileRetryPolicy.unchangedDelay(3));
        assertEquals(-1L,ProfileRetryPolicy.unchangedDelay(100));
        assertEquals(-1L,ProfileRetryPolicy.unchangedDelay(-1));
    }
}
