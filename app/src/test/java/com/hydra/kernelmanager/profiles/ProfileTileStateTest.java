// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import static org.junit.Assert.*;
public class ProfileTileStateTest {
    @Test public void pendingStartIsNotActive(){
        assertEquals(ProfileTileState.OFF,ProfileTileState.resolve(false,false,false,"Off"));
        assertEquals(ProfileTileState.STARTING,ProfileTileState.resolve(false,true,false,"Off"));
        assertEquals(ProfileTileState.ON,ProfileTileState.resolve(true,false,false,"Starting root profile engine"));
        assertEquals(ProfileTileState.ON,ProfileTileState.resolve(true,false,false,"Active · Gaming"));
    }
    @Test public void stopWaitsUntilServiceReleasesOwnership(){
        assertEquals(ProfileTileState.STOPPING,ProfileTileState.resolve(true,false,true,"Active · Gaming"));
        assertEquals(ProfileTileState.STOPPING,ProfileTileState.resolve(true,false,false,"Stopping…"));
        assertEquals(ProfileTileState.OFF,ProfileTileState.resolve(false,false,false,"Off · Normal"));
    }
    @Test public void errorsAreInactiveAndRetryable(){
        assertEquals(ProfileTileState.ERROR,ProfileTileState.resolve(false,false,false,"Error · Root disconnected"));
        assertEquals(ProfileTileState.STARTING,ProfileTileState.resolve(false,true,false,"Error · Root disconnected"));
        assertEquals(ProfileTileState.ON,ProfileTileState.resolve(true,false,false,"Recovering root profile session"));
    }
}
