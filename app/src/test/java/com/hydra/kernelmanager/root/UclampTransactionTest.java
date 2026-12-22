// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.UclampTransaction.Setting.*;

public class UclampTransactionTest {
    private static final String GROUP="/dev/cpuctl/top-app";
    private static class Fake implements UclampTransaction.Io {
        final Map<String,String> nodes=new HashMap<>();
        boolean nested,denied,stale,ineffective,lost,reject,companionChanges;
        int writes;
        Fake() {
            nodes.put(GROUP+"/"+MIN.node,"0.00");
            nodes.put(GROUP+"/"+MAX.node,"max");
            nodes.put("/dev/cpuctl/foreground/"+MIN.node,"0.00");
        }
        public String read(String node) throws IOException {
            if (!nodes.containsKey(node)) throw new IOException("Missing node");
            return nodes.get(node);
        }
        public boolean leaf(String path) { return !nested; }
        public boolean writable(String node) {
            if (stale) nodes.put(GROUP+"/"+MAX.node,"80.00");
            return !denied;
        }
        public boolean write(String node,String value) throws IOException {
            writes++;
            if (reject) return false;
            if (!ineffective) nodes.put(node,value);
            if (companionChanges) nodes.put(GROUP+"/"+MAX.node,"90.00");
            if (lost) throw new IOException("Lost reply");
            return true;
        }
        SystemTuningTransaction.Result run(UclampTransaction.Setting s,String from,String other,String to) {
            return UclampTransaction.run(this,GROUP,s,from,other,to);
        }
    }
    @Test public void decimalParsingAndMaxNormalization() {
        assertEquals("12.50",UclampTransaction.normalize(MIN,"12.5"));
        assertEquals("max",UclampTransaction.normalize(MAX,"100.00"));
        assertEquals("100%",UclampTransaction.display(MAX,"max"));
        assertEquals("100%",UclampTransaction.display(MAX,"100.00"));
        assertEquals("42.25%",UclampTransaction.display(MAX,"42.25"));
        assertEquals("100.00",UclampTransaction.normalize(MIN,"100"));
        for (String v:new String[]{"1024","100.01","-1","NaN","1.001","1;id","Unavailable"})
            assertNull(v,UclampTransaction.normalize(MAX,v));
        assertNull(UclampTransaction.normalize(MIN,"max"));
    }
    @Test public void snapshotChoicesRespectPairAndKeepCurrent() {
        HardwareSnapshot.Device d=HardwareSnapshot.parse(
                "SCHED\t"+GROUP+"\tcpu.uclamp.min\t12.50\n"+
                "SCHED\t"+GROUP+"\tcpu.uclamp.max\t42.25\n"+
                "SCHED\t"+GROUP+"\tcpu.uclamp.min_writable\tyes\n"+
                "SCHED\t"+GROUP+"\tcpu.uclamp.max_writable\tyes\n"+
                "SCHED\t"+GROUP+"\tleaf\tyes\n").scheduling.get(0);
        assertTrue(UclampTransaction.choices(d,MIN).contains("12.50"));
        assertTrue(UclampTransaction.choices(d,MIN).contains("42.25"));
        assertFalse(UclampTransaction.choices(d,MIN).contains("45.00"));
        assertTrue(UclampTransaction.choices(d,MIN,"80.00").contains("45.00"));
        assertFalse(UclampTransaction.choices(d,MIN,"80.00").contains("85.00"));
        assertTrue(UclampTransaction.choices(d,MIN,"invalid").isEmpty());
        assertFalse(UclampTransaction.choices(d,MAX,"60.00").contains("42.25"));
        assertTrue(UclampTransaction.choices(d,MAX,"60.00").contains("65.00"));
        assertTrue(UclampTransaction.choices(d,MAX).contains("max"));
        assertFalse(UclampTransaction.choices(d,MAX).contains("10.00"));
    }
    @Test public void unifiedClampRequiresVerifiedNamedLeafAndStableIdentity(){
        String path="/sys/fs/cgroup/top-app";
        String raw="SCHED\t"+path+"\tcpu.uclamp.min\t0.00\n"+
                "SCHED\t"+path+"\tcpu.uclamp.max\tmax\n"+
                "SCHED\t"+path+"\tcpu.uclamp.min_writable\tyes\n"+
                "SCHED\t"+path+"\tcpu.uclamp.max_writable\tyes\n"+
                "SCHED\t"+path+"\tleaf\tyes\n";
        assertTrue(UclampTransaction.choices(HardwareSnapshot.parse(raw).scheduling.get(0),MIN).isEmpty());
        raw+="SCHED\t"+path+"\tcgroup2_verified\tyes\nSCHED\t"+path+"\tcgroup.type\tdomain\n";
        HardwareSnapshot.Device group=HardwareSnapshot.parse(raw).scheduling.get(0);
        assertTrue(UclampTransaction.choices(group,MIN).contains("25.00"));
        assertFalse(UclampTransaction.supported("/sys/fs/cgroup"));
        assertFalse(UclampTransaction.supported("/sys/fs/cgroup/top-app/uid_1000"));
        String key=path+"/"+MIN.node;
        assertTrue(com.hydra.kernelmanager.profiles.TuningProfile.valid(key,"25.00"));
        assertTrue(com.hydra.kernelmanager.profiles.TuningProfile.scopedKey(key));
        com.hydra.kernelmanager.profiles.TuningProfile p=com.hydra.kernelmanager.profiles.TuningProfile.create(
                "Group","device",java.util.Collections.singletonMap(key,"25.00"));
        HardwareSnapshot a=HardwareSnapshot.parse(raw+"SCHED\t"+path+"\tgroup_identity\t2:1\n");
        HardwareSnapshot b=HardwareSnapshot.parse(raw+"SCHED\t"+path+"\tgroup_identity\t2:2\n");
        assertTrue(ProfilePlanner.sameAutomaticScope(a,a,p));
        assertFalse(ProfilePlanner.sameAutomaticScope(a,b,p));
        assertFalse(ProfilePlanner.sameAutomaticScope(a,HardwareSnapshot.parse(raw),p));
        Fake f=new Fake();
        f.nodes.put(path+"/"+MIN.node,"0.00");f.nodes.put(path+"/"+MAX.node,"max");
        assertEquals(APPLIED,UclampTransaction.run(f,path,MIN,"0.00","max","25.00").status);
        assertEquals(APPLIED,UclampTransaction.run(f,path,MIN,"25.00","max","0.00").status);
        assertEquals("0.00",f.nodes.get(GROUP+"/"+MIN.node));
        f.nested=true;
        assertEquals(REJECTED,UclampTransaction.run(f,path,MIN,"0.00","max","25.00").status);
        assertEquals(2,f.writes);
    }
    @Test public void unifiedDiscoveryAndRefreshStayScoped(){
        String path="/sys/fs/cgroup/top-app";
        String command=com.hydra.kernelmanager.hardware.DiscoveryCommands.refreshBatches("UCLAMP",path)[0];
        assertTrue(command.contains("cgroup2_verified"));
        assertTrue(command.contains("/proc/self/mountinfo"));
        assertFalse(command.contains("/dev/cpuctl"));
        HardwareSnapshot old=HardwareSnapshot.parse("SCHED\t"+GROUP+"\tcpu.uclamp.min\t0.00\n"+
                "SCHED\t/dev/cpuctl\tcpu.uclamp.min\t0.00\n");
        HardwareSnapshot fresh=HardwareSnapshot.parse("SCHED\t"+path+"\tcpu.uclamp.min\t25.00\n");
        HardwareSnapshot merged=old.refreshed(fresh,"UCLAMP",path);
        assertEquals(3,merged.scheduling.size());
        assertNotNull(CpusetTransaction.find(merged,"/dev/cpuctl"));
        assertEquals("25.00",CpusetTransaction.find(merged,path).value(MIN.node));
    }
    @Test public void changesAndRestoresEachClampIndependently() {
        Fake f=new Fake();
        assertEquals(APPLIED,f.run(MIN,"0.00","max","10.00").status);
        assertEquals(APPLIED,f.run(MAX,"max","10.00","80.00").status);
        assertEquals(APPLIED,f.run(MAX,"80.00","10.00","max").status);
        assertEquals(APPLIED,f.run(MIN,"10.00","max","0.00").status);
        assertEquals("0.00",f.nodes.get("/dev/cpuctl/foreground/"+MIN.node));
        assertEquals(4,f.writes);
    }
    @Test public void invalidPairsAndProtectedGroupsNeverWrite() {
        Fake f=new Fake();
        assertEquals(REJECTED,f.run(MIN,"0.00","50.00","55.00").status);
        assertEquals(REJECTED,UclampTransaction.run(f,"/dev/cpuctl",MIN,"0.00","max","5.00").status);
        assertEquals(REJECTED,UclampTransaction.run(f,"/dev/cpuctl/rt",MIN,"0.00","max","5.00").status);
        f.nested=true;
        assertEquals(REJECTED,f.run(MIN,"0.00","max","5.00").status);
        f.nested=false; f.denied=true;
        assertEquals(REJECTED,f.run(MIN,"0.00","max","5.00").status);
        assertEquals(0,f.writes);
    }
    @Test public void staleCompanionAndMissingEvidenceBlockWrite() {
        Fake f=new Fake(); f.stale=true;
        SystemTuningTransaction.Result result=f.run(MIN,"0.00","max","10.00");
        assertEquals(REJECTED,result.status);
        assertTrue(result.companionChanged);
        assertEquals(0,f.writes);
        Fake g=new Fake(); g.nodes.remove(GROUP+"/"+MAX.node);
        assertEquals(REJECTED,g.run(MIN,"0.00","max","10.00").status);
        assertEquals(0,g.writes);
    }
    @Test public void ineffectiveAndUncertainWritesNeverRetry() {
        Fake f=new Fake(); f.ineffective=true;
        assertEquals(UNCERTAIN,f.run(MIN,"0.00","max","10.00").status);
        assertEquals(1,f.writes);
        Fake g=new Fake(); g.companionChanges=true;
        SystemTuningTransaction.Result changed=g.run(MIN,"0.00","max","10.00");
        assertEquals(UNCERTAIN,changed.status);
        assertTrue(changed.companionChanged);
        Fake h=new Fake(); h.lost=true;
        assertEquals(UNCERTAIN,h.run(MIN,"0.00","max","10.00").status);
        assertEquals(1,h.writes);
        Fake j=new Fake(); j.reject=true;
        assertEquals(REJECTED,j.run(MIN,"0.00","max","10.00").status);
    }

    @Test public void exactPickerValuesAreEditableWithoutWeakeningLiveChecks(){
        String row="SCHED\t"+GROUP+"\t";
        String raw=row+"cpu.uclamp.min\t0.00\n"+row+"cpu.uclamp.max\tmax\n"+row+"leaf\tyes\n";
        HardwareSnapshot.Device d=HardwareSnapshot.parse(raw+row+"cpu.uclamp.min_writable\tyes\n").scheduling.get(0);
        assertFalse(UclampTransaction.choices(d,MIN).contains("12.50"));
        assertTrue(UclampTransaction.editable(d,MIN));
        assertFalse(UclampTransaction.editable(d,MAX));
        assertFalse(UclampTransaction.editable(HardwareSnapshot.parse(raw).scheduling.get(0),MIN));
        Fake io=new Fake();
        assertEquals(APPLIED,io.run(MIN,"0.00","max","12.50").status);
        assertEquals(REJECTED,io.run(MIN,"12.50","90.00","14.75").status);
        assertEquals(1,io.writes);
    }
    @Test public void unifiedWriteChecksTheReviewedInode(){
        String path="/sys/fs/cgroup/top-app";
        assertTrue(RootSession.groupGuard(path,"22:174").contains("stat -c"));
        assertTrue(RootSession.groupGuard(path,"22:174").contains("'22:174'"));
        assertEquals("false && ",RootSession.groupGuard(path,"Unavailable"));
        assertEquals("false && ",RootSession.groupGuard(path,"1:2'"));
        assertEquals("false && ",RootSession.groupGuard(path+"/child","22:174"));
    }
}
