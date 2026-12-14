// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class RestoreGateTest {
    @Test public void restoreIsExclusiveUntilCompletionIsDelivered(){
        ArrayDeque<Runnable> worker=new ArrayDeque<>(),main=new ArrayDeque<>();
        StringBuilder events=new StringBuilder();
        assertTrue(RestoreGate.start(worker::add,main::add,()->events.append("write"),error->{
            assertNull(error);
            assertFalse(RestoreGate.busy());
            events.append(" done");
        }));
        assertTrue(RestoreGate.busy());
        assertEquals("",events.toString());
        assertFalse(RestoreGate.start(worker::add,main::add,()->fail(),e->fail()));
        worker.remove().run();
        assertTrue(RestoreGate.busy());
        assertEquals("write",events.toString());
        main.remove().run();
        assertEquals("write done",events.toString());
        assertFalse(RestoreGate.busy());
    }

    @Test public void failuresAreDeliveredAndDoNotPermanentlyLockSettings(){
        AtomicReference<Exception> failure=new AtomicReference<>();
        IOException expected=new IOException("disk");
        assertTrue(RestoreGate.start(Runnable::run,Runnable::run,()->{throw expected;},failure::set));
        assertSame(expected,failure.get());
        assertFalse(RestoreGate.busy());
        assertThrows(RejectedExecutionException.class,()->RestoreGate.start(
                task->{throw new RejectedExecutionException();},Runnable::run,()->fail(),e->fail()));
        assertFalse(RestoreGate.busy());
    }
}
