// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class CpuHotplugTransactionTest {
    private static final String P=CpuHotplugTransaction.INFO;
    private static CpuHotplugTransaction.Topology topology(String online,String core){
        return CpuHotplugTransaction.inspect(HardwareSnapshot.parse(
                "SCHED\t"+P+"\tpossible\t0-3\nSCHED\t"+P+"\tpresent\t0-3\n"+
                "SCHED\t"+P+"\tonline\t"+online+"\nSCHED\t"+P+"\tcpu3\t"+core+"\n"+
                "SCHED\t"+P+"\tcpu3_writable\tyes\n"));
    }
    @Test public void coreZeroAndUnknownNodesProtected(){
        CpuHotplugTransaction.Topology t=topology("0-3","1");
        assertNotNull(t);
        assertFalse(t.canToggle(0));assertFalse(t.canToggle(1));
        assertTrue(CpuHotplugTransaction.validRequest(t,Collections.singletonList(3),false));
        assertFalse(CpuHotplugTransaction.validRequest(t,Arrays.asList(3,3),false));
        assertNull(topology("0-2","1"));
        assertFalse(CpuHotplugTransaction.validRequest(topology("0,3","1"),Collections.singletonList(3),false));
        assertEquals(Collections.singletonList(3),topology("0-2","0").offlineWritable());
    }
    @Test public void refreshRejectsChangedOrDisagreeingTopology(){
        String info="SCHED\t"+P+"\tpossible\t0-3\nSCHED\t"+P+"\tpresent\t0-3\n"+
                "SCHED\t"+P+"\tonline\t0-2\nSCHED\t"+P+"\tcpu3\t0\n"+
                "SCHED\t"+P+"\tcpu3_writable\tyes\n";
        String root="SCHED\t"+CpuHotplugTransaction.ROOT+"\t";
        String global=root+"possible\t0-3\n"+root+"present\t0-3\n"+root+"online\t0-2\n";
        CpuHotplugTransaction.Topology before=topology("0-2","0");
        assertTrue(CpuHotplugTransaction.coherentRefresh(HardwareSnapshot.parse(info+global),before));
        assertFalse(CpuHotplugTransaction.coherentRefresh(HardwareSnapshot.parse(info+global.replace("online\t0-2","online\t0-3")),before));
        assertFalse(CpuHotplugTransaction.coherentRefresh(HardwareSnapshot.parse(info),before));
        assertFalse(CpuHotplugTransaction.coherentRefresh(HardwareSnapshot.parse(info+global),topology("0-3","1")));
    }
    @Test public void cpusetMustRetainAnOnlineCore(){
        assertTrue(CpuHotplugTransaction.safeMasks("G\nM\t0-3\nG\nM\t1-3\n",Arrays.asList(0,1,2)));
        assertFalse(CpuHotplugTransaction.safeMasks("G\nM\t0-3\nG\nM\t3\n",Arrays.asList(0,1,2)));
        assertFalse(CpuHotplugTransaction.safeMasks("G\nM\tgarbage\n",Arrays.asList(0,1,2)));
        assertFalse(CpuHotplugTransaction.safeMasks("",Arrays.asList(0,1,2)));
    }
    @Test public void onlyKnownCpusetMountAccepted(){
        String v1="31 20 0:25 / /dev/cpuset rw - cgroup none rw,cpuset\n";
        assertEquals(1,CpuHotplugTransaction.cpusetMounts(v1));
        assertEquals(3,CpuHotplugTransaction.cpusetMounts(v1+"32 20 0:26 / /sys/fs/cgroup rw - cgroup2 none rw\n"));
        assertEquals(-1,CpuHotplugTransaction.cpusetMounts(v1.replace("/dev/cpuset","/unknown")));
    }
    @Test public void profileAndBootProfileCannotContainHotplug(){
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(CpuHotplugTransaction.ROOT+"/cpu3/online","0"));
    }
}
