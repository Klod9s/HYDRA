// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import static org.junit.Assert.*;

public class ForegroundQueryGateTest {
    @Test public void eventRejectsInFlightReadAndCancelsQueuedPackage(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        long start=g.revision();
        assertTrue(g.offer("game.one",start));
        g.event(100);
        assertNull(g.take());
        assertFalse(g.offer("game.two",start));
        assertTrue(g.offer("game.one",g.revision()));
        assertEquals("game.one",g.take());
        assertFalse(g.offer("game.one",g.revision()));
    }

    @Test public void latestWinsAndConfirmedLockSurvivesTaskEvents(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        assertTrue(g.offer("game.one",0));
        assertTrue(g.offer("game.two",0));
        assertEquals("game.two",g.take());
        assertTrue(g.offer("game.one",0));
        assertFalse(g.offer("game.two",0));
        assertNull(g.take());
        assertTrue(g.offer("",0));
        g.event(20);
        assertEquals("",g.take());
        assertTrue(g.offer("game.two",g.revision()));
    }

    @Test public void idleCallbackReadsImmediatelyThenSettlesOnce(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        assertEquals(-1,g.delay(0));
        g.event(100);assertEquals(0,g.delay(100));
        ForegroundQueryGate.Read first=g.begin(100);
        assertTrue(first.event);assertTrue(first.leading);assertEquals(0,first.eventWaitMs);
        assertNull(g.begin(101));g.finish(105);
        assertEquals(55,g.delay(105));
        ForegroundQueryGate.Read trailing=g.begin(160);
        assertFalse(trailing.leading);assertTrue(trailing.event);
        g.finish(165);assertEquals(-1,g.delay(165));
    }
    @Test public void callbackStormHasBoundedTrailingDeadline(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        g.event(0);g.begin(0);g.finish(4);
        for(int now=10;now<=110;now+=10){
            g.event(now);assertTrue(g.delay(now)<=120-now);
        }
        assertEquals(0,g.delay(120));assertNotNull(g.begin(120));g.finish(124);
        assertEquals(-1,g.delay(124));
    }
    @Test public void callbacksDuringSlowQueryAreNeverLost(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        g.safety();assertTrue(g.begin(0).safety);
        g.event(10);g.event(40);g.event(200);
        assertEquals(-1,g.delay(200));
        g.finish(500);assertEquals(50,g.delay(500));
        assertTrue(g.begin(550).event);
        g.event(560);g.finish(570);
        assertEquals(50,g.delay(570));assertTrue(g.begin(620).event);
        g.finish(625);assertEquals(-1,g.delay(625));
    }
    @Test public void safetyAndEventShareOneRead(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        g.safety();g.safety();g.event(30);
        ForegroundQueryGate.Read r=g.begin(30);
        assertTrue(r.event);assertTrue(r.safety);
        g.finish(35);r=g.begin(90);assertTrue(r.event);assertFalse(r.safety);
        g.finish(95);assertEquals(-1,g.delay(95));
    }
    @Test public void minimumGapAppliesEvenUnderContinuousEvents(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        g.event(0);g.begin(0);g.finish(119);g.event(120);
        assertEquals(49,g.delay(120));assertNull(g.begin(168));
        assertNotNull(g.begin(169));g.finish(170);
        assertEquals(-1,g.delay(170));
    }
    @Test public void safetyWithoutCallbacksStillRuns(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        g.safety();ForegroundQueryGate.Read r=g.begin(0);assertTrue(r.safety);assertFalse(r.event);
        g.finish(10);assertEquals(-1,g.delay(1000));
        g.safety();assertTrue(g.begin(5000).safety);g.finish(5003);
        assertEquals(-1,g.delay(5003));
    }
    @Test public void newIdleTransitionDoesNotWaitForOldBurst(){
        ForegroundQueryGate g=new ForegroundQueryGate();
        g.event(0);g.begin(0);g.finish(1);
        g.begin(60);g.finish(61);
        g.event(200);assertEquals(0,g.delay(200));assertTrue(g.begin(200).leading);
    }
}
