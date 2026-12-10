// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class RestorationGraceTest {
    @Test public void repeatedUnassignedEventsDoNotExtendDeadline(){
        RestorationGrace g=new RestorationGrace();
        assertEquals(5000L,g.remaining(100,5,true));
        assertEquals(3000L,g.remaining(2100,5,true));
        assertEquals(1L,g.remaining(5099,5,true));
        assertEquals(0L,g.remaining(5100,5,true));
        assertFalse(g.pending());
    }
    @Test public void returningToAssignedAppResetsNextDeparture(){
        RestorationGrace g=new RestorationGrace();
        g.remaining(100,5,true);g.cancel();
        assertEquals(5000L,g.remaining(4000,5,true));
    }
    @Test public void changingDelayUsesOriginalDeparture(){
        RestorationGrace g=new RestorationGrace();
        g.remaining(100,5,true);
        assertEquals(8000L,g.remaining(2100,10,true));
        assertEquals(0L,g.remaining(2100,1,true));
        assertFalse(g.pending());
    }
    @Test public void disablingAndNormalWithoutActiveProfileAreImmediate(){
        RestorationGrace g=new RestorationGrace();
        g.remaining(100,60,true);
        assertEquals(0L,g.remaining(150,0,true));
        assertFalse(g.pending());
        assertEquals(0L,g.remaining(160,5,false));
        assertFalse(g.pending());
    }
    @Test public void protocolRoundTripAndBounds()throws IOException{
        for(int n:new int[]{0,1,5,60})assertEquals(n,RestorationGrace.parseCommand(RestorationGrace.command(n).trim()));
        for(String bad:new String[]{"DELAY -1","DELAY 61","DELAY 01","DELAY 999","DELAY 5 extra"}){
            try{RestorationGrace.parseCommand(bad);fail(bad);}catch(IOException expected){}
        }
    }
}
