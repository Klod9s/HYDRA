// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.SystemTuningTransaction.Setting.*;

public class SystemTuningTransactionTest {
    private static final String VM = SystemTuningTransaction.VM;
    private static final String QUEUE = "/sys/block/sda/queue";
    private static class Fake implements SystemTuningTransaction.Io {
        final Map<String,String> nodes = new HashMap<>();
        int writes;
        boolean denied, reject, ineffective, lost, changeCompanion, changeBefore;
        Fake() {
            nodes.put(VM+"/swappiness","1");
            nodes.put(VM+"/dirty_ratio","20");
            nodes.put(VM+"/dirty_background_ratio","10");
            nodes.put(VM+"/dirty_bytes","0");
            nodes.put(VM+"/dirty_background_bytes","0");
            nodes.put(QUEUE+"/scheduler","none [mq-deadline] bfq");
            nodes.put(QUEUE+"/read_ahead_kb","512");
        }
        @Override public String read(String path) throws IOException {
            if (!nodes.containsKey(path)) throw new IOException("Missing node");
            return nodes.get(path);
        }
        @Override public boolean writable(String path) {
            if (changeBefore) nodes.put(VM+"/dirty_background_ratio","15");
            return !denied;
        }
        @Override public boolean write(String path,String value) throws IOException {
            writes++;
            if (reject) return false;
            if (!ineffective) nodes.put(path,path.endsWith("/scheduler") ?
                    (value.equals("bfq") ? "none mq-deadline [bfq]" : "none [mq-deadline] bfq") : value);
            if (changeCompanion) nodes.put(VM+"/dirty_background_ratio","5");
            if (lost) throw new IOException("Lost response");
            return true;
        }
        SystemTuningTransaction.Result run(String base,SystemTuningTransaction.Setting s,String from,String to,boolean dry) {
            return SystemTuningTransaction.run(this,base,s,from,to,dry);
        }
    }
    @Test public void swappinessDryRunAndVerifiedWrite() {
        Fake f = new Fake();
        assertEquals(READY,f.run(VM,SWAPPINESS,"1","60",true).status);
        assertEquals(0,f.writes);
        assertEquals(APPLIED,f.run(VM,SWAPPINESS,"1","60",false).status);
        assertEquals("60",f.nodes.get(VM+"/swappiness"));
        assertEquals(APPLIED,f.run(VM,SWAPPINESS,"60","1",false).status);
    }
    @Test public void fullWidthVmValuesAllowVerifiedEditsAndRestoration() {
        HardwareSnapshot.Device d = HardwareSnapshot.parse(
                "MEM\t"+VM+"\tswappiness\t150\n"+
                "MEM\t"+VM+"\tswappiness_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_ratio\t20\n"+
                "MEM\t"+VM+"\tdirty_background_ratio\t10\n"+
                "MEM\t"+VM+"\tdirty_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_background_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_ratio_writable\tyes\n").memory.get(0);
        assertEquals("150",d.value("swappiness"));
        assertEquals("20",d.value("dirty_ratio"));
        assertTrue(SystemTuningTransaction.memoryChoices(d,SWAPPINESS).contains("150"));
        assertTrue(SystemTuningTransaction.memoryChoices(d,SWAPPINESS).contains("200"));
        assertEquals("11",SystemTuningTransaction.memoryChoices(d,DIRTY_RATIO).get(0));
        Fake f = new Fake(); f.nodes.put(VM+"/swappiness","150");
        assertEquals(REJECTED,f.run(VM,SWAPPINESS,"1","140",false).status);
        assertEquals(0,f.writes);
        assertEquals(APPLIED,f.run(VM,SWAPPINESS,"150","140",false).status);
        assertEquals(APPLIED,f.run(VM,SWAPPINESS,"140","150",false).status);
    }

    @Test public void invalidPathsAndValuesNeverWrite() {
        Fake f = new Fake();
        assertEquals(REJECTED,f.run(VM,SWAPPINESS,"1","201",false).status);
        assertEquals(REJECTED,f.run(VM,SWAPPINESS,"1","1;id",false).status);
        assertEquals(REJECTED,f.run("/sys/block/dm-0/queue",READ_AHEAD,"512","1024",false).status);
        assertEquals(REJECTED,f.run("/sys/block/sda1/queue",READ_AHEAD,"512","1024",false).status);
        assertEquals(REJECTED,f.run(QUEUE+"/../queue",READ_AHEAD,"512","1024",false).status);
        assertEquals(REJECTED,f.run(QUEUE,READ_AHEAD,"512","4097",false).status);
        assertEquals(REJECTED,f.run(QUEUE,SWAPPINESS,"1","60",false).status);
        assertEquals(0,f.writes);
    }
    @Test public void ratioChangesPreserveOrderAndByteMode() {
        Fake f = new Fake();
        assertEquals(APPLIED,f.run(VM,DIRTY_RATIO,"20","30",false).status);
        assertEquals(APPLIED,f.run(VM,DIRTY_BACKGROUND_RATIO,"10","15",false).status);
        assertEquals(REJECTED,f.run(VM,DIRTY_RATIO,"30","15",false).status);
        f.nodes.put(VM+"/dirty_bytes","8192");
        assertEquals(REJECTED,f.run(VM,DIRTY_RATIO,"30","40",false).status);
        assertEquals(2,f.writes);
    }
    @Test public void companionChangesDuringValidationPreventWrite() {
        Fake f = new Fake(); f.changeBefore=true;
        SystemTuningTransaction.Result result = f.run(VM,DIRTY_RATIO,"20","30",false);
        assertEquals(REJECTED,result.status);
        assertTrue(result.companionChanged);
        assertEquals(0,f.writes);
    }

    @Test public void byteModeEvidenceDiffersFromInvalidRequestedRatio() {
        Fake f = new Fake();
        SystemTuningTransaction.Result invalid = f.run(VM,DIRTY_RATIO,"20","10",false);
        assertEquals(REJECTED,invalid.status);
        assertFalse(invalid.companionChanged);
        f.nodes.put(VM+"/dirty_bytes","8192");
        SystemTuningTransaction.Result mode = f.run(VM,DIRTY_RATIO,"20","30",false);
        assertEquals(REJECTED,mode.status);
        assertTrue(mode.companionChanged);
        assertEquals(0,f.writes);
    }
    @Test public void schedulersUseBracketedCurrentAndListedChoices() {
        Fake f = new Fake();
        assertEquals("mq-deadline",SystemTuningTransaction.scheduler("none [mq-deadline] bfq").current);
        assertNull(SystemTuningTransaction.scheduler("[none] [bfq]").current);
        assertNull(SystemTuningTransaction.scheduler("none bfq").current);
        assertEquals(REJECTED,f.run(QUEUE,SCHEDULER,"mq-deadline","cfq",false).status);
        assertEquals(APPLIED,f.run(QUEUE,SCHEDULER,"mq-deadline","bfq",false).status);
        assertEquals(APPLIED,f.run(QUEUE,SCHEDULER,"bfq","mq-deadline",false).status);
    }
    @Test public void readAheadAndStaleValues() {
        Fake f = new Fake();
        assertEquals(REJECTED,f.run(QUEUE,READ_AHEAD,"256","1024",false).status);
        assertEquals(APPLIED,f.run(QUEUE,READ_AHEAD,"512","1024",false).status);
        assertEquals(UNCHANGED,f.run(QUEUE,READ_AHEAD,"1024","1024",false).status);
        assertEquals(1,f.writes);
    }
    @Test public void uncertainOutcomesDoNotRetryOrRollback() {
        Fake f = new Fake(); f.ineffective=true;
        assertEquals(UNCERTAIN,f.run(VM,SWAPPINESS,"1","60",false).status);
        assertEquals(1,f.writes);
        Fake g = new Fake(); g.changeCompanion=true;
        assertEquals(UNCERTAIN,g.run(VM,DIRTY_RATIO,"20","30",false).status);
        assertEquals(1,g.writes);
        Fake h = new Fake(); h.lost=true;
        assertEquals(UNCERTAIN,h.run(QUEUE,READ_AHEAD,"512","1024",false).status);
        assertEquals(1,h.writes);
    }
    @Test public void deniedAndRejectedWrites() {
        Fake f = new Fake(); f.denied=true;
        assertEquals(REJECTED,f.run(VM,SWAPPINESS,"1","60",false).status);
        assertEquals(0,f.writes);
        f.denied=false; f.reject=true;
        assertEquals(REJECTED,f.run(VM,SWAPPINESS,"1","60",false).status);
        assertEquals(1,f.writes);
    }
    @Test public void memoryChoicesRespectRatioBoundsAndWritableNodes() {
        HardwareSnapshot.Device d = HardwareSnapshot.parse(
                "MEM\t"+VM+"\tswappiness\t1\n"+
                "MEM\t"+VM+"\tdirty_ratio\t2\n"+
                "MEM\t"+VM+"\tdirty_background_ratio\t1\n"+
                "MEM\t"+VM+"\tdirty_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_background_bytes\t0\n"+
                "MEM\t"+VM+"\tswappiness_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_ratio_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_background_ratio_writable\tyes\n").memory.get(0);
        assertEquals(201,SystemTuningTransaction.memoryChoices(d,SWAPPINESS).size());
        assertEquals("0",SystemTuningTransaction.memoryChoices(d,SWAPPINESS).get(0));
        assertEquals("2",SystemTuningTransaction.memoryChoices(d,DIRTY_RATIO).get(0));
        assertEquals(java.util.Collections.singletonList("1"),
                SystemTuningTransaction.memoryChoices(d,DIRTY_BACKGROUND_RATIO));
        assertTrue(SystemTuningTransaction.memoryChoices(d,DIRTY_BACKGROUND_RATIO,50).contains("49"));
        assertFalse(SystemTuningTransaction.memoryChoices(d,DIRTY_BACKGROUND_RATIO,50).contains("50"));
        assertTrue(SystemTuningTransaction.memoryChoices(d,SCHEDULER).isEmpty());
        assertTrue(SystemTuningTransaction.memoryChoices(null,SWAPPINESS).isEmpty());
    }

    @Test public void memoryChoicesRejectByteModeAndMissingAccess() {
        HardwareSnapshot.Device d = HardwareSnapshot.parse(
                "MEM\t"+VM+"\tswappiness\t1\n"+
                "MEM\t"+VM+"\tdirty_ratio\t20\n"+
                "MEM\t"+VM+"\tdirty_background_ratio\t10\n"+
                "MEM\t"+VM+"\tdirty_bytes\t8192\n"+
                "MEM\t"+VM+"\tdirty_background_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_ratio_writable\tyes\n").memory.get(0);
        assertTrue(SystemTuningTransaction.memoryChoices(d,DIRTY_RATIO).isEmpty());
        assertTrue(SystemTuningTransaction.memoryChoices(d,SWAPPINESS).isEmpty());
    }

    @Test public void storageChoicesPreserveCurrentAndRejectUnsupportedQueues() {
        HardwareSnapshot snapshot = HardwareSnapshot.parse(
                "IO\t"+QUEUE+"\tscheduler\tnone [mq-deadline] bfq\n"+
                "IO\t"+QUEUE+"\tscheduler_writable\tyes\n"+
                "IO\t"+QUEUE+"\tread_ahead_kb\t384\n"+
                "IO\t"+QUEUE+"\tread_ahead_kb_writable\tyes\n"+
                "IO\t/sys/block/mtdblock0/queue\tread_ahead_kb\t128\n"+
                "IO\t/sys/block/mtdblock0/queue\tread_ahead_kb_writable\tyes\n");
        HardwareSnapshot.Device d = snapshot.storage.get(0);
        assertEquals("mq-deadline",SystemTuningTransaction.currentValue(d,SCHEDULER));
        assertEquals(java.util.Arrays.asList("none","mq-deadline","bfq"),
                SystemTuningTransaction.storageChoices(d,SCHEDULER));
        assertTrue(SystemTuningTransaction.storageChoices(d,READ_AHEAD).contains("384"));
        assertTrue(SystemTuningTransaction.storageChoices(d,READ_AHEAD).contains("1024"));
        assertTrue(SystemTuningTransaction.storageChoices(d,SWAPPINESS).isEmpty());
        assertTrue(SystemTuningTransaction.storageChoices(snapshot.storage.get(1),READ_AHEAD).isEmpty());
    }

    @Test public void storageWritesTargetOnlySelectedQueue() {
        Fake f = new Fake();
        String other = "/sys/block/sdb/queue";
        f.nodes.put(other+"/read_ahead_kb","256");
        f.nodes.put(other+"/scheduler","[none] bfq");
        assertEquals(APPLIED,f.run(QUEUE,READ_AHEAD,"512","1024",false).status);
        assertEquals(APPLIED,f.run(QUEUE,SCHEDULER,"mq-deadline","bfq",false).status);
        assertEquals("256",f.nodes.get(other+"/read_ahead_kb"));
        assertEquals("[none] bfq",f.nodes.get(other+"/scheduler"));
        assertEquals(2,f.writes);
    }

    @Test public void discoveryCapabilitiesRequireKnownPathsAndValidData() {
        HardwareSnapshot s = HardwareSnapshot.parse(
                "MEM\t"+VM+"\tswappiness\t1\n"+
                "MEM\t"+VM+"\tswappiness_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_ratio\t20\n"+
                "MEM\t"+VM+"\tdirty_background_ratio\t10\n"+
                "MEM\t"+VM+"\tdirty_ratio_writable\tyes\n"+
                "IO\t"+QUEUE+"\tscheduler\tnone [mq-deadline] bfq\n"+
                "IO\t"+QUEUE+"\tscheduler_writable\tyes\n"+
                "IO\t/sys/block/mtdblock0/queue\tread_ahead_kb\t128\n"+
                "IO\t/sys/block/mtdblock0/queue\tread_ahead_kb_writable\tyes\n");
        assertTrue(SystemTuningTransaction.canEdit(s.memory.get(0),SWAPPINESS));
        assertFalse(SystemTuningTransaction.canEdit(s.memory.get(0),DIRTY_RATIO));
        assertTrue(SystemTuningTransaction.canEdit(s.storage.get(0),SCHEDULER));
        assertFalse(SystemTuningTransaction.canEdit(s.storage.get(1),READ_AHEAD));
    }
    @Test public void experimentalQueueControlsValidateAndRestoreExactValues(){
        Fake f=new Fake();
        f.nodes.put(QUEUE+"/nr_requests","96");f.nodes.put(QUEUE+"/nomerges","0");
        assertEquals(REJECTED,f.run(QUEUE,NR_REQUESTS,"96","4097",false).status);
        assertEquals(REJECTED,f.run(QUEUE,NOMERGES,"0","3",false).status);
        assertEquals(APPLIED,f.run(QUEUE,NR_REQUESTS,"96","128",false).status);
        assertEquals(APPLIED,f.run(QUEUE,NR_REQUESTS,"128","96",false).status);
        assertEquals(APPLIED,f.run(QUEUE,NOMERGES,"0","1",false).status);
        assertEquals(APPLIED,f.run(QUEUE,NOMERGES,"1","0",false).status);
        assertEquals(4,f.writes);
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(QUEUE+"/nr_requests","128"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(QUEUE+"/nomerges","1"));
    }
    @Test public void experimentalQueueRejectsSchedulerDriftAndUnknownResults(){
        Fake f=new Fake(){
            @Override public boolean writable(String path){
                nodes.put(QUEUE+"/scheduler","[none] mq-deadline");
                return true;
            }
        };
        f.nodes.put(QUEUE+"/nr_requests","128");
        assertEquals(REJECTED,f.run(QUEUE,NR_REQUESTS,"128","64",false).status);
        assertEquals(0,f.writes);
        Fake g=new Fake();g.nodes.put(QUEUE+"/nomerges","0");g.ineffective=true;
        assertEquals(UNCERTAIN,g.run(QUEUE,NOMERGES,"0","2",false).status);
        assertEquals(1,g.writes);
    }
    @Test public void experimentalQueueRequiresAccessAndPreservesNonpresetOriginal(){
        HardwareSnapshot.Device d=HardwareSnapshot.parse(
                "IO\t"+QUEUE+"\tscheduler\t[none] mq-deadline\n"+
                "IO\t"+QUEUE+"\tnr_requests\t96\n"+
                "IO\t"+QUEUE+"\tnr_requests_writable\tyes\n"+
                "IO\t"+QUEUE+"\tnomerges\t0\n"+
                "IO\t"+QUEUE+"\tnomerges_writable\tno\n").storage.get(0);
        assertTrue(SystemTuningTransaction.storageChoices(d,NR_REQUESTS).contains("96"));
        assertTrue(SystemTuningTransaction.storageChoices(d,NOMERGES).isEmpty());
    }

    @Test public void newQueueAndSchedulerTunablesAreBoundedAndScopeChecked(){
        Fake f=new Fake();
        f.nodes.put(QUEUE+"/rq_affinity","0");
        assertEquals(APPLIED,f.run(QUEUE,RQ_AFFINITY,"0","2",false).status);
        assertEquals(REJECTED,f.run(QUEUE,RQ_AFFINITY,"2","3",false).status);
        f.nodes.put(QUEUE+"/scheduler","none [bfq]");f.nodes.put(QUEUE+"/iosched/low_latency","1");
        assertEquals(APPLIED,SystemTuningTransaction.run(f,QUEUE,BFQ_LOW_LATENCY,"1","0",false,"bfq").status);
        assertEquals(REJECTED,SystemTuningTransaction.run(f,QUEUE,BFQ_LOW_LATENCY,"0","1",false,"kyber").status);
        f.nodes.put(QUEUE+"/scheduler","[none] bfq");
        assertEquals(REJECTED,f.run(QUEUE,BFQ_LOW_LATENCY,"0","1",false).status);
        assertEquals(2,f.writes);
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(QUEUE+"/iosched/low_latency","1"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(QUEUE+"/rq_affinity","1"));
    }
    @Test public void bfqIdleAliasAndStrictModeAreNotIndependentlyWritable(){
        HardwareSnapshot.Device d=HardwareSnapshot.parse("IO\t"+QUEUE+"\tscheduler\t[bfq]\n"+
                "IO\t"+QUEUE+"\tiosched/slice_idle\t8\nIO\t"+QUEUE+"\tiosched/slice_idle_writable\tyes\n"+
                "IO\t"+QUEUE+"\tiosched/slice_idle_us\t8000\nIO\t"+QUEUE+"\tiosched/slice_idle_us_writable\tyes\n"+
                "IO\t"+QUEUE+"\tiosched/strict_guarantees\t0\n").storage.get(0);
        assertFalse(SystemTuningTransaction.canEdit(d,BFQ_SLICE_IDLE));
        assertTrue(SystemTuningTransaction.canEdit(d,BFQ_SLICE_IDLE_US));
        Fake f=new Fake();f.nodes.put(QUEUE+"/scheduler","[bfq]");
        f.nodes.put(QUEUE+"/iosched/slice_idle_us","8000");f.nodes.put(QUEUE+"/iosched/strict_guarantees","1");
        assertEquals(REJECTED,f.run(QUEUE,BFQ_SLICE_IDLE_US,"8000","4000",false).status);
        assertEquals(0,f.writes);
    }

    @Test public void advancedVmUsesBoundedNumericTargetsWithoutProfileLists(){
        Fake f=new Fake();
        f.nodes.put(VM+"/vfs_cache_pressure","100");
        assertEquals(REJECTED,f.run(VM,VFS_CACHE_PRESSURE,"100","0",false).status);
        assertEquals(APPLIED,f.run(VM,VFS_CACHE_PRESSURE,"100","120",false).status);
        assertEquals(APPLIED,f.run(VM,VFS_CACHE_PRESSURE,"120","100",false).status);
        f.nodes.put(VM+"/dirty_writeback_centisecs","500");
        assertEquals(REJECTED,f.run(VM,DIRTY_WRITEBACK,"500","0",false).status);
        assertEquals(APPLIED,f.run(VM,DIRTY_WRITEBACK,"500","600",false).status);
        assertEquals(3,f.writes);
        HardwareSnapshot.Device d=HardwareSnapshot.parse("MEM\t"+VM+"\tdirty_expire_centisecs\t3000\n"+
                "MEM\t"+VM+"\tdirty_expire_centisecs_writable\tyes\n").memory.get(0);
        assertArrayEquals(new int[]{100,6000},SystemTuningTransaction.memoryBounds(d,DIRTY_EXPIRE));
        assertTrue(SystemTuningTransaction.canSetMemory(d,DIRTY_EXPIRE,"3001"));
        assertFalse(SystemTuningTransaction.canSetMemory(d,DIRTY_EXPIRE,"6001"));
        assertTrue(SystemTuningTransaction.memoryChoices(d,DIRTY_EXPIRE).isEmpty());
        for(SystemTuningTransaction.Setting s:SystemTuningTransaction.Setting.values())
            if(s.advancedVm())assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(VM+"/"+s.node,Integer.toString(s.min)));
    }
    @Test public void advancedVmOutOfRangeOriginalAndStaleSnapshotNeverWrite(){
        Fake f=new Fake();
        f.nodes.put(VM+"/page-cluster","6");
        assertEquals(REJECTED,f.run(VM,PAGE_CLUSTER,"6","3",false).status);
        f.nodes.put(VM+"/compaction_proactiveness","20");
        assertEquals(REJECTED,f.run(VM,COMPACTION_PROACTIVENESS,"10","30",false).status);
        assertEquals(0,f.writes);
        HardwareSnapshot.Device d=HardwareSnapshot.parse("MEM\t"+VM+"\tpage-cluster\t6\n"+
                "MEM\t"+VM+"\tpage-cluster_writable\tyes\n").memory.get(0);
        assertNull(SystemTuningTransaction.memoryBounds(d,PAGE_CLUSTER));
    }

    @Test public void nonstandardVfsPressureDenominatorBlocksEditing(){
        HardwareSnapshot.Device d=HardwareSnapshot.parse("MEM\t"+VM+"\tvfs_cache_pressure\t100\n"+
                "MEM\t"+VM+"\tvfs_cache_pressure_writable\tyes\n"+
                "MEM\t"+VM+"\tvfs_cache_pressure_denom\t1000\n").memory.get(0);
        assertFalse(SystemTuningTransaction.canEdit(d,VFS_CACHE_PRESSURE));
        assertFalse(SystemTuningTransaction.canSetMemory(d,VFS_CACHE_PRESSURE,"120"));
    }
}
