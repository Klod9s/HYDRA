// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.SystemTuningTransaction.Setting.*;

public class SystemRestoreHistoryTest {
    private static final String VM = SystemTuningTransaction.VM;
    private static final String A = "/sys/block/sda/queue";
    private static final String B = "/sys/block/sdb/queue";
    private SystemTuningTransaction.Result applied(String before, String after) {
        return new SystemTuningTransaction.Result(APPLIED, "", before, after, after);
    }
    private HardwareSnapshot snapshot(String swappiness, String ratio, String background, String bytes,
            String scheduler, String ahead) {
        return HardwareSnapshot.parse(
                "MEM\t"+VM+"\tswappiness\t"+swappiness+"\n"+
                "MEM\t"+VM+"\tdirty_ratio\t"+ratio+"\n"+
                "MEM\t"+VM+"\tdirty_background_ratio\t"+background+"\n"+
                "MEM\t"+VM+"\tdirty_bytes\t"+bytes+"\n"+
                "MEM\t"+VM+"\tdirty_background_bytes\t0\n"+
                "MEM\t"+VM+"\tswappiness_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_ratio_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_background_ratio_writable\tyes\n"+
                "IO\t"+A+"\tscheduler\t"+scheduler+"\n"+
                "IO\t"+A+"\tread_ahead_kb\t"+ahead+"\n"+
                "IO\t"+A+"\tscheduler_writable\tyes\n"+
                "IO\t"+A+"\tread_ahead_kb_writable\tyes\n"+
                "IO\t"+B+"\tscheduler\t[none] bfq\n"+
                "IO\t"+B+"\tread_ahead_kb\t512\n"+
                "IO\t"+B+"\tscheduler_writable\tyes\n"+
                "IO\t"+B+"\tread_ahead_kb_writable\tyes\n");
    }
    @Test public void repeatedEditsPreserveFirstOriginalAndRestoringClearsIt() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(VM,SWAPPINESS,applied("150","140"));
        h.record(VM,SWAPPINESS,applied("140","100"));
        assertEquals("150",h.get(VM,SWAPPINESS).original);
        assertEquals("100",h.get(VM,SWAPPINESS).lastApplied);
        h.record(VM,SWAPPINESS,applied("100","150"));
        assertNull(h.get(VM,SWAPPINESS));
    }
    @Test public void fieldsQueuesAndCpuHistoryAreIndependent() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        CpuRestoreHistory cpu = new CpuRestoreHistory();
        cpu.record(0,CpuRestoreHistory.Field.MAX,APPLIED,"100","200","200");
        h.record(VM,DIRTY_RATIO,applied("20","30"));
        h.record(A,SCHEDULER,applied("cpq","bfq"));
        h.record(A,READ_AHEAD,applied("384","1024"));
        h.record(B,READ_AHEAD,applied("256","512"));
        h.record(A,SCHEDULER,applied("bfq","cpq"));
        assertNull(h.get(A,SCHEDULER));
        assertEquals("384",h.get(A,READ_AHEAD).original);
        assertEquals("256",h.get(B,READ_AHEAD).original);
        assertEquals("20",h.get(VM,DIRTY_RATIO).original);
        assertEquals("100",cpu.get(0,CpuRestoreHistory.Field.MAX).original);
    }
    @Test public void nonPresetReadAheadCanBeRestored() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(A,READ_AHEAD,applied("384","1024"));
        HardwareSnapshot.Device d = SystemRestoreHistory.find(
                snapshot("150","20","10","0","[none] bfq","1024"),A);
        assertFalse(SystemTuningTransaction.storageChoices(d,READ_AHEAD).contains("384"));
        assertTrue(SystemRestoreHistory.eligible(d,READ_AHEAD,h.get(A,READ_AHEAD)));
    }
    @Test public void dirtyCompanionCanTemporarilyBlockRestoration() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(VM,DIRTY_RATIO,applied("20","30"));
        HardwareSnapshot s = snapshot("150","30","25","0","[none] bfq","512");
        h.observe(s);
        assertFalse(h.get(VM,DIRTY_RATIO).uncertain);
        assertFalse(SystemRestoreHistory.eligible(SystemRestoreHistory.find(s,VM),DIRTY_RATIO,h.get(VM,DIRTY_RATIO)));
        s = snapshot("150","30","10","0","[none] bfq","512");
        h.observe(s);
        assertTrue(SystemRestoreHistory.eligible(SystemRestoreHistory.find(s,VM),DIRTY_RATIO,h.get(VM,DIRTY_RATIO)));
    }
    @Test public void observedDriftAndMissingValuesNeverRegainOwnershipByCoincidence() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(A,READ_AHEAD,applied("512","1024"));
        h.observe(snapshot("150","20","10","0","[none] bfq","256"));
        h.observe(snapshot("150","20","10","0","[none] bfq","1024"));
        assertTrue(h.get(A,READ_AHEAD).uncertain);
        h.record(A,READ_AHEAD,applied("1024","512"));
        assertEquals("1024",h.get(A,READ_AHEAD).original);
        h.observe(HardwareSnapshot.parse("IO\t"+A+"\tscheduler\t[none] bfq\n"));
        assertTrue(h.get(A,READ_AHEAD).uncertain);
    }
    @Test public void byteModeAndUncertainDirtyWritesInvalidateAffectedHistory() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(VM,DIRTY_RATIO,applied("20","30"));
        h.record(VM,DIRTY_BACKGROUND_RATIO,applied("10","15"));
        h.record(VM,SWAPPINESS,applied("150","140"));
        h.record(VM,DIRTY_RATIO,new SystemTuningTransaction.Result(UNCERTAIN,"","30","40","30"));
        assertTrue(h.get(VM,DIRTY_RATIO).uncertain);
        assertTrue(h.get(VM,DIRTY_BACKGROUND_RATIO).uncertain);
        assertFalse(h.get(VM,SWAPPINESS).uncertain);
        h.record(VM,DIRTY_RATIO,applied("30","40"));
        h.observe(snapshot("140","40","15","8192","[none] bfq","512"));
        assertTrue(h.get(VM,DIRTY_RATIO).uncertain);
    }
    @Test public void rejectedCompanionChangeInvalidatesBothRatiosEvenIfScanMatchesLater() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(VM,DIRTY_RATIO,applied("20","30"));
        h.record(VM,DIRTY_BACKGROUND_RATIO,applied("10","15"));
        h.record(VM,SWAPPINESS,applied("150","140"));
        h.record(VM,DIRTY_RATIO,new SystemTuningTransaction.Result(REJECTED,"","30","40","30",true));
        h.observe(snapshot("140","30","15","0","[none] bfq","512"));
        assertTrue(h.get(VM,DIRTY_RATIO).uncertain);
        assertTrue(h.get(VM,DIRTY_BACKGROUND_RATIO).uncertain);
        assertFalse(h.get(VM,SWAPPINESS).uncertain);
    }

    @Test public void rejectedWritesDoNotCreateHistoryButDetectedDriftInvalidates() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(VM,SWAPPINESS,new SystemTuningTransaction.Result(REJECTED,"","150","140","150"));
        assertNull(h.get(VM,SWAPPINESS));
        h.record(VM,SWAPPINESS,applied("150","140"));
        h.record(VM,SWAPPINESS,new SystemTuningTransaction.Result(REJECTED,"","120","100","120"));
        h.observe(snapshot("140","20","10","0","[none] bfq","512"));
        assertTrue(h.get(VM,SWAPPINESS).uncertain);
    }
    @Test public void unavailableSchedulerAndUnsupportedDeviceAreNotRestorable() {
        SystemRestoreHistory h = new SystemRestoreHistory();
        h.record(A,SCHEDULER,applied("cpq","bfq"));
        HardwareSnapshot s = snapshot("150","20","10","0","none [bfq]","512");
        assertFalse(SystemRestoreHistory.eligible(SystemRestoreHistory.find(s,A),SCHEDULER,h.get(A,SCHEDULER)));
        h.record("/sys/block/mtdblock0/queue",READ_AHEAD,applied("128","256"));
        assertNull(h.get("/sys/block/mtdblock0/queue",READ_AHEAD));
    }
    @Test public void experimentalQueueHistoryRestoresNonPresetAndInvalidatesOnSchedulerChange(){
        SystemRestoreHistory h=new SystemRestoreHistory();
        h.record(A,NR_REQUESTS,applied("96","128"));
        h.record(A,NOMERGES,applied("0","1"));
        h.record(B,READ_AHEAD,applied("256","512"));
        HardwareSnapshot first=HardwareSnapshot.parse("IO\t"+A+"\tscheduler\t[none] bfq\n"+
                "IO\t"+A+"\tnr_requests\t128\nIO\t"+A+"\tnr_requests_writable\tyes\n"+
                "IO\t"+A+"\tnomerges\t1\nIO\t"+A+"\tnomerges_writable\tyes\n"+
                "IO\t"+B+"\tread_ahead_kb\t512\n");
        h.observe(first);
        assertTrue(SystemRestoreHistory.eligible(first.storage.get(0),NR_REQUESTS,h.get(A,NR_REQUESTS)));
        HardwareSnapshot second=first.withLiveFields(java.util.Collections.singletonMap(A+"/scheduler","none [bfq]"));
        h.observe(second);
        assertTrue(h.get(A,NR_REQUESTS).uncertain);
        assertTrue(h.get(A,NOMERGES).uncertain);
        assertFalse(h.get(B,READ_AHEAD).uncertain);
    }
    @Test public void schedulerSpecificHistoryCannotSurviveAnObservedSchedulerSwitch(){
        SystemRestoreHistory h=new SystemRestoreHistory();
        h.record(A,BFQ_LOW_LATENCY,applied("1","0"));
        h.record(A,IOSTATS,applied("1","0"));
        HardwareSnapshot before=HardwareSnapshot.parse("IO\t"+A+"\tscheduler\tnone [bfq]\n"+
                "IO\t"+A+"\tiosched/low_latency\t0\nIO\t"+A+"\tiosched/low_latency_writable\tyes\n"+
                "IO\t"+A+"\tiostats\t0\nIO\t"+A+"\tiostats_writable\tyes\n");
        h.observe(before);
        assertTrue(SystemRestoreHistory.eligible(before.storage.get(0),BFQ_LOW_LATENCY,h.get(A,BFQ_LOW_LATENCY)));
        h.record(A,SCHEDULER,applied("bfq","none"));
        assertTrue(h.get(A,BFQ_LOW_LATENCY).uncertain);
        assertTrue(h.get(A,IOSTATS).uncertain);
        h.observe(before);
        assertFalse(SystemRestoreHistory.eligible(before.storage.get(0),BFQ_LOW_LATENCY,h.get(A,BFQ_LOW_LATENCY)));
    }
    @Test public void advancedVmHistoryRestoresExactNonPresetOriginal(){
        SystemRestoreHistory h=new SystemRestoreHistory();
        h.record(VM,DIRTY_EXPIRE,applied("3001","3200"));
        HardwareSnapshot s=HardwareSnapshot.parse("MEM\t"+VM+"\tdirty_expire_centisecs\t3200\n"+
                "MEM\t"+VM+"\tdirty_expire_centisecs_writable\tyes\n");
        h.observe(s);
        assertTrue(SystemRestoreHistory.eligible(SystemRestoreHistory.find(s,VM),DIRTY_EXPIRE,h.get(VM,DIRTY_EXPIRE)));
        h.observe(s.withLiveFields(java.util.Collections.singletonMap(VM+"/dirty_expire_centisecs","3201")));
        assertTrue(h.get(VM,DIRTY_EXPIRE).uncertain);
    }


    @Test public void plannedDirtyCompanionAllowsOwnedRestoreOnly(){
        SystemRestoreHistory h=new SystemRestoreHistory();
        h.record(VM,DIRTY_RATIO,applied("20","40"));
        HardwareSnapshot.Device d=SystemRestoreHistory.find(snapshot("60","40","30","0","[none] bfq","512"),VM);
        assertFalse(SystemRestoreHistory.eligible(d,DIRTY_RATIO,h.get(VM,DIRTY_RATIO)));
        assertTrue(SystemRestoreHistory.eligible(d,DIRTY_RATIO,h.get(VM,DIRTY_RATIO),10));
        assertFalse(SystemRestoreHistory.eligible(d,DIRTY_RATIO,h.get(VM,DIRTY_RATIO),20));
        assertFalse(SystemRestoreHistory.eligible(d,DIRTY_RATIO,new CpuRestoreHistory.Entry("20","40",true),10));
    }
}
