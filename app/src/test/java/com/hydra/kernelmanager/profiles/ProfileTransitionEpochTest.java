// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProfileTransitionEpochTest {
    @Test public void returningToSameProfileDoesNotReviveObsoleteWork(){
        ProfileTransitionEpoch epoch=new ProfileTransitionEpoch();
        long original=epoch.capture();
        epoch.invalidate();
        long second=epoch.capture();
        epoch.invalidate();
        assertFalse(epoch.current(original));
        assertFalse(epoch.current(second));
        assertTrue(epoch.current(epoch.capture()));
    }
    @Test public void duplicateEventsWithoutTargetChangeKeepCurrentWork(){
        ProfileTransitionEpoch epoch=new ProfileTransitionEpoch();
        long original=epoch.capture();
        assertEquals(original,epoch.capture());
        assertTrue(epoch.current(original));
    }
}
