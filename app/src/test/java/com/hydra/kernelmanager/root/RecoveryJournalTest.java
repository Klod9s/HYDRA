// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class RecoveryJournalTest {
    private static final String BOOT="00000000-0000-0000-0000-000000000001";
    private static final String NEXT="00000000-0000-0000-0000-000000000002";
    private static final String KEY="/proc/sys/vm/swappiness";
    private static final class Store implements RecoveryJournal.Store {
        String value;
        boolean fail;
        public String read() { return value; }
        public void write(String value) throws IOException {
            if (fail) throw new IOException("Injected storage error");
            this.value=value;
        }
    }
    private HardwareSnapshot snapshot(String value) {
        return HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.MEMORY,
                HardwareSnapshot.parse("MEM\t/proc/sys/vm\tswappiness\t"+value+"\n"+
                        "MEM\t/proc/sys/vm\tswappiness_writable\tyes\n"));
    }
    @Test public void firstOriginalSurvivesRepeatedWritesAndRestart() throws Exception {
        Store s=new Store(); RecoveryJournal j=new RecoveryJournal(s); j.open(BOOT);
        j.begin(KEY,"60","100");
        assertEquals(RecoveryJournal.Phase.PENDING,j.entries().get(0).phase);
        j.finish(KEY,true,false,snapshot("100"));
        j.begin(KEY,"100","120"); j.finish(KEY,true,false,snapshot("120"));
        RecoveryJournal reopened=new RecoveryJournal(s); reopened.open(BOOT);
        assertEquals("60",reopened.entries().get(0).original);
        assertEquals("120",reopened.entries().get(0).requested);
        assertEquals(1,ProfilePlanner.recoveryCandidates(snapshot("120"),reopened.entries()).size());
        reopened.begin(KEY,"120","60"); reopened.finish(KEY,true,false,snapshot("60"));
        assertTrue(reopened.entries().isEmpty());
    }
    @Test public void interruptedWriteNeverBecomesOwnedOnCoincidentalMatch() throws Exception {
        Store s=new Store(); RecoveryJournal j=new RecoveryJournal(s); j.open(BOOT);
        j.begin(KEY,"60","100");
        RecoveryJournal reopened=new RecoveryJournal(s); reopened.open(BOOT);
        assertTrue(reopened.hasBlocked());
        assertEquals(RecoveryJournal.Phase.BLOCKED,reopened.entries().get(0).phase);
        assertTrue(ProfilePlanner.recoveryCandidates(snapshot("100"),reopened.entries()).isEmpty());
        try { reopened.begin(KEY,"100","60"); fail("Blocked write accepted"); }
        catch(IOException expected) {}
        reopened.forget(); assertTrue(reopened.entries().isEmpty());
    }
    @Test public void oldBootCannotRestore() throws Exception {
        Store s=new Store(); RecoveryJournal j=new RecoveryJournal(s); j.open(BOOT);
        j.begin(KEY,"60","100"); j.finish(KEY,true,false,snapshot("100"));
        RecoveryJournal reopened=new RecoveryJournal(s); reopened.open(NEXT);
        assertTrue(reopened.entries().isEmpty());
        assertFalse(reopened.hasBlocked());
    }
    @Test public void driftIsStickyAndUnloadedPagesDoNotInvalidate() throws Exception {
        Store s=new Store(); RecoveryJournal j=new RecoveryJournal(s); j.open(BOOT);
        j.begin(KEY,"60","100"); j.finish(KEY,true,false,snapshot("100"));
        j.observe(HardwareSnapshot.empty()); assertFalse(j.hasBlocked());
        j.observe(snapshot("90")); assertTrue(j.hasBlocked());
        j.observe(snapshot("100")); assertTrue(j.hasBlocked());
        assertTrue(ProfilePlanner.recoveryCandidates(snapshot("100"),j.entries()).isEmpty());
    }
    @Test public void cleanRejectionKeepsPreviousVerifiedOriginal() throws Exception {
        Store s=new Store(); RecoveryJournal j=new RecoveryJournal(s); j.open(BOOT);
        j.begin(KEY,"60","100"); j.finish(KEY,true,false,snapshot("100"));
        j.begin(KEY,"100","150"); j.finish(KEY,false,true,snapshot("100"));
        assertEquals("60",j.entries().get(0).original);
        assertEquals("100",j.entries().get(0).requested);
        assertFalse(j.hasBlocked());
    }
    @Test public void failedPersistencePreventsWriteDispatch() throws Exception {
        Store s=new Store(); RecoveryJournal j=new RecoveryJournal(s); j.open(BOOT);
        s.fail=true;
        try { j.begin(KEY,"60","100"); fail("Write dispatched without durable record"); }
        catch(IOException expected) {}
        assertFalse(j.ready());
        assertNull(s.value);
    }
    @Test public void corruptedJournalIsNotSilentlyOverwritten() throws Exception {
        Store s=new Store(); s.value="bad";
        RecoveryJournal j=new RecoveryJournal(s);
        try { j.open(BOOT); fail("Corrupt journal accepted"); } catch(IOException expected) {}
        assertFalse(j.ready()); assertEquals("bad",s.value);
        j.forget(); assertTrue(j.ready()); assertTrue(j.entries().isEmpty());
    }
}
