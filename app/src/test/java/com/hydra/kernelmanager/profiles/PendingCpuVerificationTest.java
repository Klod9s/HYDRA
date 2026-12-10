// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class PendingCpuVerificationTest {
    @Test public void readOnlyChecksResolveWithoutRewrite(){
        PendingCpuVerification p=new PendingCpuVerification();
        p.accept(Collections.singletonMap("cpu","614400"));
        assertEquals(100L,p.nextDelay());
        p.observed("cpu","1286400");assertTrue(p.waiting());
        assertEquals(250L,p.nextDelay());
        p.observed("cpu","614400");assertFalse(p.waiting());
    }
    @Test public void onlyOneRewritePerTargetAndFiniteChecks(){
        PendingCpuVerification p=new PendingCpuVerification();
        p.accept(Collections.singletonMap("cpu","614400"));
        for(long delay:new long[]{100,250,750,-1})assertEquals(delay,p.nextDelay());
        assertTrue(p.allowRewrite());
        p.accept(Collections.singletonMap("cpu","614400"));
        for(long delay:new long[]{100,250,750,-1})assertEquals(delay,p.nextDelay());
        assertFalse(p.allowRewrite());
        p.reset();assertTrue(p.allowRewrite());
    }

    @Test public void evenRepeatedSuccessfulPendingPhasesHaveFiniteBudget(){
        PendingCpuVerification p=new PendingCpuVerification();
        for(int i=0;i<PendingCpuVerification.MAX_PENDING_BATCHES;i++){
            assertTrue(p.accept(Collections.singletonMap("cpu","614400")));
            p.observed("cpu","614400");
            assertFalse(p.waiting());
        }
        assertFalse(p.accept(Collections.singletonMap("cpu","614400")));
        p.reset();
        assertTrue(p.accept(Collections.singletonMap("cpu","614400")));
    }
}
