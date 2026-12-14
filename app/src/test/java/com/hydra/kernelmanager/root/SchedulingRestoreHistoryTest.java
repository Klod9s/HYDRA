// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.SchedulingRestoreHistory.Field.*;

public class SchedulingRestoreHistoryTest {
    private static final String CPU=CpusetTransaction.TOPOLOGY;
    private static final String ROOT=CpusetTransaction.ROOT;
    private static final String TOP=ROOT+"/top-app";
    private static final String BACK=ROOT+"/background";
    private static final String CLAMP="/dev/cpuctl/top-app";
    private static final String POLICY=GovernorTunableTransaction.ROOT+"policy0";
    private static final String WALT=POLICY+"/walt";
    private static final String WALT2=GovernorTunableTransaction.ROOT+"policy2/walt";

    private SystemTuningTransaction.Result applied(String from,String to) {
        return new SystemTuningTransaction.Result(APPLIED,"",from,to,to);
    }
    private HardwareSnapshot snapshot(String online,String mask,String effective,String min,String max,
            String governor,String hispeed,String load,String up,String steps) {
        return HardwareSnapshot.parse(
                "SCHED\t"+CPU+"\tpossible\t0-7\n"+
                "SCHED\t"+CPU+"\tonline\t"+online+"\n"+
                "SCHED\t"+ROOT+"\tcpus\t0-7\n"+
                "SCHED\t"+ROOT+"\teffective_cpus\t"+online+"\n"+
                "SCHED\t"+TOP+"\tcpus\t"+mask+"\n"+
                "SCHED\t"+TOP+"\teffective_cpus\t"+effective+"\n"+
                "SCHED\t"+TOP+"\tleaf\tyes\n"+
                "SCHED\t"+TOP+"\tcpus_writable\tyes\n"+
                "SCHED\t"+CLAMP+"\tcpu.uclamp.min\t"+min+"\n"+
                "SCHED\t"+CLAMP+"\tcpu.uclamp.max\t"+max+"\n"+
                "SCHED\t"+CLAMP+"\tcpu.uclamp.min_writable\tyes\n"+
                "SCHED\t"+CLAMP+"\tcpu.uclamp.max_writable\tyes\n"+
                "SCHED\t"+CLAMP+"\tleaf\tyes\n"+
                "CPU\t"+POLICY+"\tscaling_governor\t"+governor+"\n"+
                "CPU\t"+POLICY+"\tcpuinfo_min_freq\t364800\n"+
                "CPU\t"+POLICY+"\tcpuinfo_max_freq\t2016000\n"+
                "CPU\t"+POLICY+"\tscaling_available_frequencies\t"+steps+"\n"+
                "SCHED\t"+WALT+"\thispeed_freq\t"+hispeed+"\n"+
                "SCHED\t"+WALT+"\thispeed_freq_writable\tyes\n"+
                "SCHED\t"+WALT+"\thispeed_load\t"+load+"\n"+
                "SCHED\t"+WALT+"\thispeed_load_writable\tyes\n"+
                "SCHED\t"+WALT+"\tup_rate_limit_us\t"+up+"\n"+
                "SCHED\t"+WALT+"\tup_rate_limit_us_writable\tyes\n");
    }
    private HardwareSnapshot standard() {
        return snapshot("0-7","0-6","0-6","10.00","max","walt","614400","95","500",
                "364800 614400 1075200 2016000");
    }
    private boolean eligible(SchedulingRestoreHistory h,HardwareSnapshot s,String path,SchedulingRestoreHistory.Field field) {
        return SchedulingRestoreHistory.eligible(s,CpusetTransaction.find(s,path),field,h.get(path,field));
    }
    @Test public void successiveWritesPreserveOriginalAndRestoreClearsEntry() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(TOP,CPUSET,applied("0-7","0-6"));
        h.record(TOP,CPUSET,applied("0-6","0-5"));
        assertEquals("0-7",h.get(TOP,CPUSET).original);
        assertEquals("0-5",h.get(TOP,CPUSET).lastApplied);
        h.record(TOP,CPUSET,applied("0-5","0-7"));
        assertNull(h.get(TOP,CPUSET));
    }
    @Test public void groupsAndFieldsAreIndependent() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(TOP,CPUSET,applied("0-7","0-6"));
        h.record(BACK,CPUSET,applied("0-1,5-6","0-1,5"));
        h.record(CLAMP,UCLAMP_MIN,applied("0.00","10.00"));
        h.record(CLAMP,UCLAMP_MAX,applied("max","80.00"));
        h.record(WALT,HISPEED_LOAD,applied("90","95"));
        h.record(WALT2,HISPEED_LOAD,applied("85","95"));
        h.record(CLAMP,UCLAMP_MIN,applied("10.00","0.00"));
        assertNull(h.get(CLAMP,UCLAMP_MIN));
        assertEquals("max",h.get(CLAMP,UCLAMP_MAX).original);
        assertEquals("0-1,5-6",h.get(BACK,CPUSET).original);
        assertEquals("0-7",h.get(TOP,CPUSET).original);
        assertEquals("90",h.get(WALT,HISPEED_LOAD).original);
        assertEquals("85",h.get(WALT2,HISPEED_LOAD).original);
    }
    @Test public void cpusetRestorationRespectsOnlineAndEffectiveMasks() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(TOP,CPUSET,applied("0-7","0-6"));
        assertTrue(eligible(h,standard(),TOP,CPUSET));
        HardwareSnapshot s=snapshot("0-6","0-6","0-6","10.00","max","walt","614400","95","500","364800 614400 1075200");
        h.observe(s);
        assertFalse(eligible(h,s,TOP,CPUSET));
        assertTrue(eligible(h,standard(),TOP,CPUSET));
        s=snapshot("0-7","0-6","0-5","10.00","max","walt","614400","95","500","364800 614400 1075200");
        h.observe(s);
        assertTrue(h.get(TOP,CPUSET).uncertain);
        assertFalse(eligible(h,standard(),TOP,CPUSET));
    }
    @Test public void nonPresetClampOriginalAndCompanionBoundary() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(CLAMP,UCLAMP_MIN,applied("12.50","10.00"));
        assertTrue(eligible(h,standard(),CLAMP,UCLAMP_MIN));
        HardwareSnapshot s=snapshot("0-7","0-6","0-6","10.00","11.00","walt","614400","95","500","364800 614400 1075200");
        assertFalse(eligible(h,s,CLAMP,UCLAMP_MIN));
        assertTrue(eligible(h,standard(),CLAMP,UCLAMP_MIN));
    }
    @Test public void waltNonPresetOriginalAndFrequencyTableValidation() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(WALT,HISPEED_FREQ,applied("1075200","614400"));
        h.record(WALT,HISPEED_LOAD,applied("93","95"));
        h.record(WALT,UP_RATE,applied("1234","500"));
        assertTrue(eligible(h,standard(),WALT,HISPEED_FREQ));
        assertTrue(eligible(h,standard(),WALT,HISPEED_LOAD));
        assertTrue(eligible(h,standard(),WALT,UP_RATE));
        HardwareSnapshot s=snapshot("0-7","0-6","0-6","10.00","max","walt","614400","95","500","364800 614400");
        assertFalse(eligible(h,s,WALT,HISPEED_FREQ));
        s=snapshot("0-7","0-6","0-6","10.00","max","schedutil","614400","95","500","364800 614400 1075200");
        h.observe(s);
        assertTrue(h.get(WALT,HISPEED_FREQ).uncertain);
        assertFalse(eligible(h,standard(),WALT,HISPEED_LOAD));
    }
    @Test public void driftAndRejectedWritesNeverRegainOwnershipByCoincidence() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(TOP,CPUSET,new SystemTuningTransaction.Result(REJECTED,"","0-7","0-6","0-7"));
        assertNull(h.get(TOP,CPUSET));
        h.record(TOP,CPUSET,applied("0-7","0-6"));
        h.record(TOP,CPUSET,new SystemTuningTransaction.Result(REJECTED,"","0-5","0-4","0-5"));
        h.observe(standard());
        assertTrue(h.get(TOP,CPUSET).uncertain);
        h.record(TOP,CPUSET,applied("0-6","0-5"));
        assertEquals("0-6",h.get(TOP,CPUSET).original);
        assertFalse(h.get(TOP,CPUSET).uncertain);
    }
    @Test public void companionChangesAndSharedWaltFieldsInvalidateOnlyAffectedHistory() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(CLAMP,UCLAMP_MIN,applied("0.00","10.00"));
        h.record(CLAMP,UCLAMP_MAX,applied("max","80.00"));
        h.record(TOP,CPUSET,applied("0-7","0-6"));
        h.record(WALT,HISPEED_LOAD,applied("90","95"));
        h.record(WALT2,HISPEED_LOAD,applied("90","95"));
        h.record(WALT,UP_RATE,applied("0","500"));
        h.record(CLAMP,UCLAMP_MIN,new SystemTuningTransaction.Result(REJECTED,"","10.00","15.00","10.00",true));
        assertTrue(h.get(CLAMP,UCLAMP_MIN).uncertain);
        assertTrue(h.get(CLAMP,UCLAMP_MAX).uncertain);
        h.invalidateWaltField(HISPEED_LOAD);
        assertTrue(h.get(WALT,HISPEED_LOAD).uncertain);
        assertTrue(h.get(WALT2,HISPEED_LOAD).uncertain);
        assertFalse(h.get(WALT,UP_RATE).uncertain);
        assertFalse(h.get(TOP,CPUSET).uncertain);
    }
    @Test public void transientSchedulingConflictsCannotRegainOwnershipOnMatchingScan() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(TOP,CPUSET,applied("0-7","0-6"));
        h.record(WALT,HISPEED_LOAD,applied("90","95"));
        h.record(WALT,UP_RATE,applied("0","500"));
        h.record(WALT2,UP_RATE,applied("0","500"));
        h.record(CLAMP,UCLAMP_MIN,applied("0.00","10.00"));
        h.record(TOP,CPUSET,new SystemTuningTransaction.Result(REJECTED,"","0-6","0-5","0-6",true));
        h.record(WALT,HISPEED_LOAD,new SystemTuningTransaction.Result(REJECTED,"","95","90","95",true));
        assertTrue(h.get(WALT,UP_RATE).uncertain);
        assertFalse(h.get(WALT2,UP_RATE).uncertain);
        h.observe(standard());
        assertTrue(h.get(TOP,CPUSET).uncertain);
        assertTrue(h.get(WALT,HISPEED_LOAD).uncertain);
        assertTrue(h.get(WALT,UP_RATE).uncertain);
        assertFalse(h.get(CLAMP,UCLAMP_MIN).uncertain);
    }
    @Test public void missingNodesAndUnsupportedPathsAreNotRestorable() {
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(ROOT,CPUSET,applied("0-7","0-6"));
        h.record("/dev/cpuctl/rt",UCLAMP_MIN,applied("0.00","10.00"));
        assertNull(h.get(ROOT,CPUSET));
        assertNull(h.get("/dev/cpuctl/rt",UCLAMP_MIN));
        h.record(TOP,CPUSET,applied("0-7","0-6"));
        h.observe(HardwareSnapshot.parse(""));
        assertTrue(h.get(TOP,CPUSET).uncertain);
    }

    @Test public void plannedClampCompanionAllowsOwnedDisjointRestore(){
        SchedulingRestoreHistory h=new SchedulingRestoreHistory();
        h.record(CLAMP,UCLAMP_MIN,applied("60.00","10.00"));
        HardwareSnapshot s=snapshot("0-7","0-6","0-6","10.00","20.00","walt","614400","95","500","364800 614400 1075200 2016000");
        HardwareSnapshot.Device d=CpusetTransaction.find(s,CLAMP);
        assertFalse(SchedulingRestoreHistory.eligible(s,d,UCLAMP_MIN,h.get(CLAMP,UCLAMP_MIN)));
        assertTrue(SchedulingRestoreHistory.eligible(s,d,UCLAMP_MIN,h.get(CLAMP,UCLAMP_MIN),"max"));
        assertFalse(SchedulingRestoreHistory.eligible(s,d,UCLAMP_MIN,h.get(CLAMP,UCLAMP_MIN),"50.00"));
    }
}
