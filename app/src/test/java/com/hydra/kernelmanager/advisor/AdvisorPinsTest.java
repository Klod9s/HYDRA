// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public final class AdvisorPinsTest {
    @Test public void selectionUsesStableOrderAndExactlyTwoSessions(){
        AdvisorPins p=new AdvisorPins();
        assertTrue(p.toggle("baseline"));assertFalse(p.canCompare());
        assertTrue(p.toggle("tuned"));assertTrue(p.canCompare());
        assertEquals("A",p.badge("baseline"));assertEquals("B",p.badge("tuned"));
        assertFalse(p.toggle("third"));assertEquals(Arrays.asList("baseline","tuned"),p.snapshot());
        assertTrue(p.toggle("baseline"));assertEquals("A",p.badge("tuned"));
        assertFalse(p.canCompare());assertTrue(p.toggle("third"));assertEquals("B",p.badge("third"));
    }
    @Test public void refreshRemovesUnavailableSessions(){
        AdvisorPins p=new AdvisorPins();p.toggle("a");p.toggle("b");p.retain(Collections.singleton("b"));
        assertEquals(Collections.singletonList("b"),p.snapshot());assertEquals("A",p.badge("b"));
        assertNull(p.badge("a"));p.clear();assertEquals(0,p.size());
    }
}
