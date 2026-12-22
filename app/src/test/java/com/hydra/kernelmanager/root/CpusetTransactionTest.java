// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;

public class CpusetTransactionTest {
    private static final String ROOT=CpusetTransaction.ROOT;
    private static final String CPU=CpusetTransaction.TOPOLOGY;
    private static final String GROUP=ROOT+"/top-app";
    private static final List<Integer> ALL=Arrays.asList(0,1,2,3,4,5,6,7);
    private static class Fake implements CpusetTransaction.Io {
        final Map<String,String> nodes=new HashMap<>();
        boolean nested, denied, stale, reject, ineffective, lost, acceptedUnchanged, changedTopologyAfterWrite;
        int writes;
        Fake() {
            nodes.put(CPU+"/possible","0-7"); nodes.put(CPU+"/online","0-7");
            nodes.put(ROOT+"/cpus","0-7"); nodes.put(ROOT+"/effective_cpus","0-7");
            nodes.put(GROUP+"/cpus","0-7"); nodes.put(GROUP+"/effective_cpus","0-7");
            nodes.put(ROOT+"/foreground/cpus","0-7");
        }
        public String read(String path) throws IOException {
            if (!nodes.containsKey(path)) throw new IOException("Missing node");
            return nodes.get(path);
        }
        public boolean leaf(String path) { return !nested; }
        public boolean writable(String path) {
            if (stale) nodes.put(CPU+"/online","0-6");
            return !denied;
        }
        public boolean write(String path,String mask) throws IOException {
            writes++;
            if (reject) return false;
            if(acceptedUnchanged)return true;
            if(changedTopologyAfterWrite)nodes.put(CPU+"/online","0-6");
            nodes.put(path,mask);
            if (!ineffective) {
                String group=path.substring(0,path.lastIndexOf('/'));
                nodes.put(group+"/"+CpusetTransaction.effectiveNode(group),mask);
            }
            if (lost) throw new IOException("Lost response");
            return true;
        }
        SystemTuningTransaction.Result run(String expected,String requested) {
            return CpusetTransaction.run(this,GROUP,expected,requested,ALL);
        }
    }
    private static final String V2="/sys/fs/cgroup", V2_GROUP=V2+"/top-app";
    private static String v2Rows(String mask,String effective){
        return "SCHED\t"+CPU+"\tpossible\t0-7\n"+
                "SCHED\t"+CPU+"\tonline\t0-7\n"+
                "SCHED\t"+V2+"\tcpuset.cpus.effective\t0-7\n"+
                "SCHED\t"+V2_GROUP+"\tcpuset.cpus\t"+mask+"\n"+
                "SCHED\t"+V2_GROUP+"\tcpuset.cpus.effective\t"+effective+"\n"+
                "SCHED\t"+V2_GROUP+"\tcpuset.cpus_writable\tyes\n"+
                "SCHED\t"+V2_GROUP+"\tleaf\tyes\n"+
                "SCHED\t"+V2_GROUP+"\tcpuset2_verified\tyes\n";
    }
    private static Fake v2Fake(){
        Fake f=new Fake();
        f.nodes.put(V2+"/cpuset.cpus.effective","0-7");
        f.nodes.put(V2_GROUP+"/cpuset.cpus","0-7");
        f.nodes.put(V2_GROUP+"/cpuset.cpus.effective","0-7");
        return f;
    }
    @Test public void unifiedCpusetUsesNativeNodesAndManualProfiles(){
        HardwareSnapshot snapshot=HardwareSnapshot.parse(v2Rows("0-7","0-7"));
        assertEquals(ALL,CpusetTransaction.allowed(snapshot,CpusetTransaction.find(snapshot,V2_GROUP)));
        String key=V2_GROUP+"/cpuset.cpus";
        assertTrue(com.hydra.kernelmanager.profiles.TuningProfile.valid(key,"0-6"));
        assertTrue(com.hydra.kernelmanager.profiles.TuningProfile.scopedKey(key));
        assertEquals("0-7",RootController.batchValue(snapshot,key));
        assertEquals("0-7",ProfilePlanner.capture(snapshot).get(key));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(V2_GROUP+"/cpus","0-6"));
        assertFalse(CpusetTransaction.supported(V2));
        assertFalse(CpusetTransaction.supported(V2_GROUP+"/uid_1000"));
        Fake f=v2Fake();
        assertEquals(APPLIED,CpusetTransaction.run(f,V2_GROUP,"0-7","0-6",ALL).status);
        assertEquals("0-6",f.nodes.get(V2_GROUP+"/cpuset.cpus.effective"));
        assertEquals(APPLIED,CpusetTransaction.run(f,V2_GROUP,"0-6","0-7",ALL).status);
        assertEquals(APPLIED,CpusetTransaction.run(f,V2_GROUP,"0-7","0-6",ALL,true,()->true).status);
        assertEquals("0-7",f.nodes.get(GROUP+"/cpus"));
        assertEquals(3,f.writes);
    }
    @Test public void unifiedCpusetRejectsInheritedUnverifiedAndMismatchedMasks(){
        for(String raw:new String[]{v2Rows("<empty>","0-7"),v2Rows("0-7","0-6"),
                v2Rows("0-7","0-7").replace("cpuset2_verified\tyes","cpuset2_verified\tno")}){
            HardwareSnapshot snapshot=HardwareSnapshot.parse(raw);
            assertTrue(CpusetTransaction.allowed(snapshot,CpusetTransaction.find(snapshot,V2_GROUP)).isEmpty());
        }
        Fake f=v2Fake();f.nodes.put(V2_GROUP+"/cpuset.cpus","");
        assertEquals(REJECTED,CpusetTransaction.run(f,V2_GROUP,"0-7","0-6",ALL).status);
        assertEquals(0,f.writes);
        Fake g=v2Fake();g.ineffective=true;
        assertEquals(UNCERTAIN,CpusetTransaction.run(g,V2_GROUP,"0-7","0-6",ALL).status);
        assertEquals(1,g.writes);
    }
    @Test public void unifiedRefreshPreservesV1AndOtherGroups(){
        String command=com.hydra.kernelmanager.hardware.DiscoveryCommands.refreshBatches("CPUSET",V2_GROUP)[0];
        assertTrue(command.contains("cpuset2_verified"));
        assertTrue(command.contains("cpuset.cpus.partition"));
        assertTrue(command.contains("/proc/self/mountinfo"));
        assertFalse(command.contains("/dev/cpuset"));
        HardwareSnapshot before=HardwareSnapshot.parse(v2Rows("0-7","0-7")+
                "SCHED\t"+GROUP+"\tcpus\t0-7\n");
        HardwareSnapshot after=before.refreshed(HardwareSnapshot.parse(v2Rows("0-6","0-6")),"CPUSET",V2_GROUP);
        assertEquals("0-7",CpusetTransaction.find(after,GROUP).value("cpus"));
        assertEquals("0-6",RootController.batchValue(after,V2_GROUP+"/cpuset.cpus"));
    }
    @Test public void canonicalMasksAndSafetyBounds() {
        assertEquals("0-2,5-6",CpusetTransaction.canonical(Arrays.asList(6,0,1,2,5,1)));
        assertEquals("0-7",CpusetTransaction.normalize("0,1-7"));
        assertFalse(CpusetTransaction.validMask("0;id"));
        assertFalse(CpusetTransaction.permits(GROUP,ALL,""));
        assertTrue(CpusetTransaction.permits(GROUP,ALL,"7"));
        assertTrue(CpusetTransaction.permits(ROOT+"/background",ALL,"0"));
        assertFalse(CpusetTransaction.permits(GROUP,ALL,"0,8"));
        assertFalse(CpusetTransaction.supported(ROOT));
        assertTrue(CpusetTransaction.supported(ROOT+"/restricted"));
        assertTrue(CpusetTransaction.permits(ROOT+"/restricted",ALL,"7"));
        assertTrue(CpusetTransaction.permits(ROOT+"/restricted",ALL,"0-1"));
        assertFalse(CpusetTransaction.supported(ROOT+"/camera-daemon"));
    }
    @Test public void allSupportedGroupsAllowOneCpuButNeverEmptyOrUnavailable() {
        for (String group:Arrays.asList("top-app","foreground","background","system-background","restricted")) {
            String path=ROOT+"/"+group;
            Fake f=new Fake();
            f.nodes.put(path+"/cpus","0-7");
            f.nodes.put(path+"/effective_cpus","0-7");
            assertTrue(CpusetTransaction.permits(path,ALL,"7"));
            assertFalse(CpusetTransaction.permits(path,ALL,""));
            assertFalse(CpusetTransaction.permits(path,ALL,"8"));
            assertEquals(APPLIED,CpusetTransaction.run(f,path,"0-7","7",ALL).status);
            assertEquals("7",f.nodes.get(path+"/effective_cpus"));
            assertEquals(APPLIED,CpusetTransaction.run(f,path,"7","0-7",ALL).status);
            assertEquals(2,f.writes);
        }
    }
    @Test public void singleCpuCurrentMaskRemainsEditable() {
        HardwareSnapshot s=HardwareSnapshot.parse(
                "SCHED\t"+CPU+"\tpossible\t0-7\n"+
                "SCHED\t"+CPU+"\tonline\t0-7\n"+
                "SCHED\t"+ROOT+"\tcpus\t0-7\n"+
                "SCHED\t"+ROOT+"\teffective_cpus\t0-7\n"+
                "SCHED\t"+GROUP+"\tcpus\t7\n"+
                "SCHED\t"+GROUP+"\teffective_cpus\t7\n"+
                "SCHED\t"+GROUP+"\tcpus_writable\tyes\n"+
                "SCHED\t"+GROUP+"\tleaf\tyes\n");
        assertEquals(ALL,CpusetTransaction.allowed(s,CpusetTransaction.find(s,GROUP)));
    }
    @Test public void changesAndRestoresOnlySelectedGroup() {
        Fake f=new Fake();
        assertEquals(APPLIED,f.run("0-7","0-6").status);
        assertEquals("0-6",f.nodes.get(GROUP+"/effective_cpus"));
        assertEquals("0-7",f.nodes.get(ROOT+"/foreground/cpus"));
        assertEquals(APPLIED,f.run("0-6","0-7").status);
        assertEquals(2,f.writes);
    }
    @Test public void restrictedUsesVerifiedLeafTransactionAndRestores() {
        Fake f=new Fake();
        String path=ROOT+"/restricted";
        f.nodes.put(path+"/cpus","0-7");
        f.nodes.put(path+"/effective_cpus","0-7");
        assertEquals(APPLIED,CpusetTransaction.run(f,path,"0-7","0-6",ALL).status);
        assertEquals("0-6",f.nodes.get(path+"/effective_cpus"));
        assertEquals("0-7",f.nodes.get(GROUP+"/cpus"));
        assertEquals(APPLIED,CpusetTransaction.run(f,path,"0-6","0-7",ALL).status);
        f.nested=true;
        assertEquals(REJECTED,CpusetTransaction.run(f,path,"0-7","0-6",ALL).status);
        assertEquals(2,f.writes);
    }
    @Test public void staleMasksAndTopologyChangesNeverWrite() {
        Fake f=new Fake();
        assertEquals(REJECTED,f.run("0-6","0-5").status);
        f.stale=true;
        SystemTuningTransaction.Result conflict=f.run("0-7","0-6");
        assertEquals(REJECTED,conflict.status);
        assertTrue(conflict.companionChanged);
        assertEquals(0,f.writes);
    }
    @Test public void effectiveMaskConflictIsRetainedEvenWithoutWrite() {
        Fake f=new Fake();
        f.nodes.put(GROUP+"/effective_cpus","0-6");
        SystemTuningTransaction.Result conflict=f.run("0-7","0-5");
        assertEquals(REJECTED,conflict.status);
        assertTrue(conflict.companionChanged);
        assertEquals(0,f.writes);
    }
    @Test public void protectedGroupsAndMissingEvidenceNeverWrite() {
        Fake f=new Fake(); f.nested=true;
        assertEquals(REJECTED,f.run("0-7","0-6").status);
        f.nested=false; f.denied=true;
        assertEquals(REJECTED,f.run("0-7","0-6").status);
        f.denied=false; f.nodes.remove(GROUP+"/effective_cpus");
        assertEquals(REJECTED,f.run("0-7","0-6").status);
        assertEquals(0,f.writes);
    }
    @Test public void mismatchAndLostReplyRemainUncertainWithoutRetry() {
        Fake f=new Fake(); f.ineffective=true;
        assertEquals(UNCERTAIN,f.run("0-7","0-6").status);
        assertEquals(1,f.writes);
        Fake g=new Fake(); g.lost=true;
        assertEquals(UNCERTAIN,g.run("0-7","0-6").status);
        assertEquals(1,g.writes);
        Fake h=new Fake(); h.reject=true;
        assertEquals(REJECTED,h.run("0-7","0-6").status);
    }
    @Test public void snapshotRequiresWritableLeafAndMatchingEffectiveMask() {
        String rows="SCHED\t"+CPU+"\tpossible\t0-7\n"+
                "SCHED\t"+CPU+"\tonline\t0-7\n"+
                "SCHED\t"+ROOT+"\tcpus\t0-7\n"+
                "SCHED\t"+ROOT+"\teffective_cpus\t0-7\n"+
                "SCHED\t"+GROUP+"\tcpus\t0-7\n"+
                "SCHED\t"+GROUP+"\teffective_cpus\t0-7\n"+
                "SCHED\t"+GROUP+"\tcpus_writable\tyes\n";
        HardwareSnapshot s=HardwareSnapshot.parse(rows+"SCHED\t"+GROUP+"\tleaf\tyes\n");
        assertEquals(ALL,CpusetTransaction.allowed(s,CpusetTransaction.find(s,GROUP)));
        s=HardwareSnapshot.parse(rows+"SCHED\t"+GROUP+"\tleaf\tno\n");
        assertTrue(CpusetTransaction.allowed(s,CpusetTransaction.find(s,GROUP)).isEmpty());
        s=HardwareSnapshot.parse(rows.replace(GROUP+"\teffective_cpus\t0-7",GROUP+"\teffective_cpus\t0-6")
                +"SCHED\t"+GROUP+"\tleaf\tyes\n");
        assertTrue(CpusetTransaction.allowed(s,CpusetTransaction.find(s,GROUP)).isEmpty());
    }

    private SystemTuningTransaction.Result automatic(Fake f){
        return CpusetTransaction.run(f,GROUP,"0-7","0-6",ALL,true,()->true);
    }
    @Test public void acknowledgedUnchangedMaskIsRetryableOnlyInAutomaticMode(){
        Fake manual=new Fake();manual.acceptedUnchanged=true;
        assertEquals(UNCERTAIN,manual.run("0-7","0-6").status);
        Fake f=new Fake();f.acceptedUnchanged=true;
        SystemTuningTransaction.Result result=automatic(f);
        assertEquals(REJECTED,result.status);assertTrue(result.retryableCpusetConflict);
        assertEquals("0-7",result.observed);assertEquals(1,f.writes);
    }
    @Test public void unknownOrIncoherentOutcomeDoesNotBecomeRetryable(){
        Fake lost=new Fake();lost.lost=true;
        assertFalse(automatic(lost).retryableCpusetConflict);
        Fake ineffective=new Fake();ineffective.ineffective=true;
        assertFalse(automatic(ineffective).retryableCpusetConflict);
        Fake topology=new Fake();topology.changedTopologyAfterWrite=true;
        assertFalse(automatic(topology).retryableCpusetConflict);
        Fake rejected=new Fake();rejected.reject=true;
        assertFalse(automatic(rejected).retryableCpusetConflict);
    }
    @Test public void coherentStaleMaskRequiresReplanWithoutWriting(){
        Fake f=new Fake();f.nodes.put(GROUP+"/cpus","0-5");f.nodes.put(GROUP+"/effective_cpus","0-5");
        SystemTuningTransaction.Result result=automatic(f);
        assertEquals(REJECTED,result.status);assertTrue(result.retryableCpusetConflict);assertEquals(0,f.writes);
    }
    @Test public void obsoleteForegroundCannotStartCpusetWrite(){
        Fake f=new Fake();
        SystemTuningTransaction.Result result=CpusetTransaction.run(f,GROUP,"0-7","0-6",ALL,true,()->false);
        assertEquals(REJECTED,result.status);assertTrue(result.retryableCpusetConflict);assertEquals(0,f.writes);
    }

    @Test public void automaticCpusetDoesNotRequireUclampOnUnifiedHierarchy(){
        HardwareSnapshot s=HardwareSnapshot.parse(v2Rows("0-7","0-7")+
                "SCHED\t"+V2_GROUP+"\tgroup_identity\t1:99\n");
        com.hydra.kernelmanager.profiles.TuningProfile p=com.hydra.kernelmanager.profiles.TuningProfile.create(
                "Group","device",java.util.Collections.singletonMap(V2_GROUP+"/cpuset.cpus","0-7"));
        assertTrue(ProfilePlanner.sameAutomaticScope(s,s,p));
        assertNotNull(ProfilePlanner.launchExpected(s,p,true));
    }
}
