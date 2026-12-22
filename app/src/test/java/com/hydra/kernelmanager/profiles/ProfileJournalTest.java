// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProfileJournalTest {
    @Test public void blockedSavePrecedesStopAndReplacementRead()throws Exception{
        Thread caller=Thread.currentThread();
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        AtomicInteger state=new AtomicInteger();
        Future<Boolean> save=ProfileJournal.submit(()->{
            entered.countDown();
            assertFalse(Thread.currentThread()==caller);
            assertTrue(release.await(5,TimeUnit.SECONDS));
            return state.compareAndSet(0,1);
        });
        try{
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            Future<Boolean> revoke=ProfileJournal.submit(()->state.compareAndSet(1,2));
            Future<Integer> replacement=ProfileJournal.submit(state::get);
            assertFalse(revoke.isDone());
            assertFalse(replacement.isDone());
            release.countDown();
            assertTrue(save.get(5,TimeUnit.SECONDS));
            assertTrue(revoke.get(5,TimeUnit.SECONDS));
            assertEquals(2,replacement.get(5,TimeUnit.SECONDS).intValue());
        }finally{release.countDown();}
    }

    @Test public void duplicateOfferReusesOnlySuccessfulCommit()throws Exception{
        ProfileJournal journal=new ProfileJournal();
        ProfileJournal.submit(()->{
            assertTrue(journal.commit("one",()->true));
            assertTrue(journal.commit("one",()->{throw new AssertionError("duplicate write");}));
            assertFalse(journal.commit("two",()->false));
            assertFalse(journal.commit("two",()->true));
            assertFalse(journal.commit("one",()->true));
            return null;
        }).get(5,TimeUnit.SECONDS);
    }

    @Test public void exceptionCannotTurnIntoAcknowledgmentOnRetry()throws Exception{
        ProfileJournal journal=new ProfileJournal();
        ProfileJournal.submit(()->{
            assertThrows(IllegalStateException.class,()->journal.commit("one",()->{throw new IllegalStateException();}));
            assertFalse(journal.commit("one",()->true));
            return null;
        }).get(5,TimeUnit.SECONDS);
    }
}
