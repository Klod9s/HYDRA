package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import static org.junit.Assert.*;

public class ForegroundObservationTest {
    @Test public void roundTrip(){
        ForegroundObservation o=ForegroundObservation.parse("100 0 1 1 0 com.mobile.legends");
        assertTrue(o.valid);assertEquals("com.mobile.legends",o.pkg);
        assertEquals("100 0 1 1 0 com.mobile.legends",o.encode());
        assertFalse(ForegroundObservation.parse("101 -1 0 0 1 ").valid);
    }
    @Test public void refusesAmbiguousOrMalformed(){
        for(String value:new String[]{"100 1 1 1 0 com.game.app","100 0 1 1 1 com.game.app",
                "100 0 1 0 0 com.game.app","100 0 1 1 0 com.android.systemui","100 -1 0 0 0 com.game.app",
                "100 0 2 1 0 com.game.app"}){
            try{ForegroundObservation.parse(value);fail(value);}catch(IllegalArgumentException expected){}
        }
    }
}
