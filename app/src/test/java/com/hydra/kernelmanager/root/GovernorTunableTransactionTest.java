// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.GovernorTunableTransaction.Setting.*;

public class GovernorTunableTransactionTest {
    private static final String POLICY=GovernorTunableTransaction.ROOT+"policy0";
    private static final String PATH=POLICY+"/walt";
    private static class Fake implements GovernorTunableTransaction.Io {
        final Map<String,String> nodes=new HashMap<>();
        boolean denied,stale,ineffective,lost,reject;
        int writes;
        Fake() {
            nodes.put(POLICY+"/scaling_governor","walt");
            nodes.put(POLICY+"/cpuinfo_min_freq","364800");
            nodes.put(POLICY+"/cpuinfo_max_freq","2016000");
            nodes.put(POLICY+"/scaling_available_frequencies","364800 614400 1075200 2016000");
            nodes.put(PATH+"/hispeed_freq","1075200");
            nodes.put(PATH+"/hispeed_load","90");
            nodes.put(PATH+"/up_rate_limit_us","0");
            nodes.put(PATH+"/down_rate_limit_us","0");
            nodes.put(GovernorTunableTransaction.ROOT+"policy2/walt/hispeed_load","90");
        }
        public String read(String node) throws IOException {
            if (!nodes.containsKey(node)) throw new IOException("Missing node");
            return nodes.get(node);
        }
        public boolean writable(String node) {
            if (stale) nodes.put(POLICY+"/scaling_governor","schedutil");
            return !denied;
        }
        public boolean write(String node,String value) throws IOException {
            writes++;
            if (reject) return false;
            if (!ineffective) nodes.put(node,value);
            if (lost) throw new IOException("Lost reply");
            return true;
        }
        SystemTuningTransaction.Result run(GovernorTunableTransaction.Setting s,String from,String to) {
            return GovernorTunableTransaction.run(this,PATH,s,from,to);
        }
    }
    @Test public void snapshotUsesRealFrequencyStepsAndKeepsOriginal() {
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "CPU\t"+POLICY+"\tscaling_governor\twalt\n"+
                "CPU\t"+POLICY+"\tcpuinfo_min_freq\t364800\n"+
                "CPU\t"+POLICY+"\tcpuinfo_max_freq\t2016000\n"+
                "CPU\t"+POLICY+"\tscaling_available_frequencies\t364800 614400 1075200 2016000\n"+
                "SCHED\t"+PATH+"\thispeed_freq\t1075200\n"+
                "SCHED\t"+PATH+"\thispeed_freq_writable\tyes\n"+
                "SCHED\t"+PATH+"\thispeed_load\t93\n"+
                "SCHED\t"+PATH+"\thispeed_load_writable\tyes\n");
        HardwareSnapshot.Device d=snapshot.scheduling.get(0);
        assertTrue(GovernorTunableTransaction.choices(snapshot,d,HISPEED_FREQ).contains("614400"));
        assertFalse(GovernorTunableTransaction.choices(snapshot,d,HISPEED_FREQ).contains("1000000"));
        assertTrue(GovernorTunableTransaction.choices(snapshot,d,HISPEED_LOAD).contains("93"));
    }
    @Test public void writesAndRestoresAllFourFields() {
        Fake f=new Fake();
        assertEquals(APPLIED,f.run(HISPEED_FREQ,"1075200","614400").status);
        assertEquals(APPLIED,f.run(HISPEED_FREQ,"614400","1075200").status);
        assertEquals(APPLIED,f.run(HISPEED_LOAD,"90","95").status);
        assertEquals(APPLIED,f.run(HISPEED_LOAD,"95","90").status);
        assertEquals(APPLIED,f.run(UP_RATE,"0","500").status);
        assertEquals(APPLIED,f.run(UP_RATE,"500","0").status);
        assertEquals(APPLIED,f.run(DOWN_RATE,"0","1000").status);
        assertEquals(APPLIED,f.run(DOWN_RATE,"1000","0").status);
        assertEquals("90",f.nodes.get(GovernorTunableTransaction.ROOT+"policy2/walt/hispeed_load"));
        assertEquals(8,f.writes);
    }
    @Test public void expandedTunablesWriteAndRestoreExactOriginals() {
        Fake f=new Fake();
        for (GovernorTunableTransaction.Setting setting:new GovernorTunableTransaction.Setting[]{
                RTG_BOOST_FREQ,HISPEED_COND_FREQ,ADAPTIVE_LEVEL_1,ADAPTIVE_LEVEL_2,
                ADAPTIVE_LOW_FREQ,ADAPTIVE_HIGH_FREQ}) {
            f.nodes.put(PATH+"/"+setting.node,"787000");
            assertEquals(APPLIED,f.run(setting,"787000","614400").status);
            assertEquals(APPLIED,f.run(setting,"614400","787000").status);
            assertEquals(APPLIED,f.run(setting,"787000","0").status);
            assertEquals(APPLIED,f.run(setting,"0","787000").status);
        }
        f.nodes.put(PATH+"/pl","0");
        f.nodes.put(PATH+"/boost","-10");
        assertEquals(APPLIED,f.run(PREDICTIVE_LOAD,"0","1").status);
        assertEquals(APPLIED,f.run(PREDICTIVE_LOAD,"1","0").status);
        assertEquals(APPLIED,f.run(BOOST,"-10","25").status);
        assertEquals(APPLIED,f.run(BOOST,"25","-10").status);
        assertEquals(28,f.writes);
    }
    @Test public void expandedTunablesRejectInvalidAndOutOfBoundsValues() {
        Fake f=new Fake();
        f.nodes.put(PATH+"/adaptive_low_freq","787000");
        f.nodes.put(PATH+"/pl","0");
        f.nodes.put(PATH+"/boost","0");
        assertEquals(REJECTED,f.run(ADAPTIVE_LOW_FREQ,"787000","3000000").status);
        assertEquals(REJECTED,f.run(ADAPTIVE_LOW_FREQ,"787000","1").status);
        assertEquals(REJECTED,f.run(PREDICTIVE_LOAD,"0","2").status);
        assertEquals(REJECTED,f.run(BOOST,"0","-101").status);
        assertEquals(REJECTED,f.run(BOOST,"0","1001").status);
        assertEquals(REJECTED,f.run(BOOST,"0","0;id").status);
        assertEquals(0,f.writes);
    }
    @Test public void offTableAdaptiveOriginalCanBeRestored() {
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "CPU\t"+POLICY+"\tscaling_governor\twalt\n"+
                "CPU\t"+POLICY+"\tcpuinfo_min_freq\t364800\n"+
                "CPU\t"+POLICY+"\tcpuinfo_max_freq\t2016000\n"+
                "CPU\t"+POLICY+"\tscaling_available_frequencies\t364800 614400 1075200 2016000\n"+
                "SCHED\t"+PATH+"\tadaptive_low_freq\t940000\n"+
                "SCHED\t"+PATH+"\tadaptive_low_freq_writable\tyes\n"+
                "SCHED\t"+PATH+"\tpl\t0\n"+
                "SCHED\t"+PATH+"\tpl_writable\tno\n"+
                "SCHED\t"+PATH+"\tboost\t-10\n"+
                "SCHED\t"+PATH+"\tboost_writable\tyes\n");
        HardwareSnapshot.Device d=snapshot.scheduling.get(0);
        assertTrue(GovernorTunableTransaction.choices(snapshot,d,ADAPTIVE_LOW_FREQ).contains("940000"));
        assertTrue(GovernorTunableTransaction.canRestore(snapshot,d,ADAPTIVE_LOW_FREQ,"787000"));
        assertFalse(GovernorTunableTransaction.canRestore(snapshot,d,ADAPTIVE_LOW_FREQ,"3000000"));
        assertTrue(GovernorTunableTransaction.choices(snapshot,d,PREDICTIVE_LOAD).isEmpty());
        assertTrue(GovernorTunableTransaction.choices(snapshot,d,BOOST).contains("-10"));
        assertEquals("On",GovernorTunableTransaction.display(PREDICTIVE_LOAD,"1"));
    }
    @Test public void invalidInputsAndGlobalPathsNeverWrite() {
        Fake f=new Fake();
        assertEquals(REJECTED,f.run(HISPEED_FREQ,"1075200","1000000").status);
        assertEquals(REJECTED,f.run(HISPEED_LOAD,"90","101").status);
        assertEquals(REJECTED,f.run(UP_RATE,"0","1000001").status);
        assertEquals(REJECTED,f.run(UP_RATE,"0","1;id").status);
        assertEquals(REJECTED,GovernorTunableTransaction.run(f,GovernorTunableTransaction.ROOT+"walt",HISPEED_LOAD,"90","95").status);
        assertFalse(GovernorTunableTransaction.supported(POLICY+"/schedutil"));
        assertEquals(0,f.writes);
    }
    @Test public void staleGovernorAndUnavailableNodesAreRejected() {
        Fake f=new Fake(); f.stale=true;
        SystemTuningTransaction.Result conflict=f.run(HISPEED_LOAD,"90","95");
        assertEquals(REJECTED,conflict.status);
        assertTrue(conflict.companionChanged);
        Fake g=new Fake(); g.nodes.remove(POLICY+"/scaling_available_frequencies");
        assertEquals(REJECTED,g.run(HISPEED_FREQ,"1075200","614400").status);
        Fake h=new Fake(); h.denied=true;
        assertEquals(REJECTED,h.run(UP_RATE,"0","500").status);
        assertEquals(0,f.writes+g.writes+h.writes);
    }
    @Test public void alreadyChangedGovernorRetainsConflictEvidence() {
        Fake f=new Fake();
        f.nodes.put(POLICY+"/scaling_governor","schedutil");
        SystemTuningTransaction.Result conflict=f.run(HISPEED_LOAD,"90","95");
        assertEquals(REJECTED,conflict.status);
        assertTrue(conflict.companionChanged);
        assertEquals(0,f.writes);
    }
    @Test public void threeDifferentAdaptiveValuesTriggerNoWriteReplan(){
        Fake f=new Fake();
        f.nodes.put(PATH+"/adaptive_high_freq","1785600");
        SystemTuningTransaction.Result result=f.run(ADAPTIVE_HIGH_FREQ,"1632000","0");
        assertEquals(REJECTED,result.status);
        assertTrue(result.retryableWaltConflict);
        assertEquals("1785600",result.observed);
        assertEquals(0,f.writes);
        assertEquals(APPLIED,f.run(ADAPTIVE_HIGH_FREQ,"1785600","0").status);
        assertEquals(1,f.writes);
    }
    @Test public void alreadyRequestedIsUnchangedAndOtherSecondReadDriftIsRetryable(){
        Fake f=new Fake();
        f.nodes.put(PATH+"/hispeed_load","95");
        SystemTuningTransaction.Result matched=f.run(HISPEED_LOAD,"90","95");
        assertEquals(UNCHANGED,matched.status);
        assertFalse(matched.retryableWaltConflict);
        Fake second=new Fake(){
            @Override public boolean writable(String node){
                nodes.put(PATH+"/hispeed_load","85");return true;
            }
        };
        SystemTuningTransaction.Result changed=second.run(HISPEED_LOAD,"90","95");
        assertTrue(changed.retryableWaltConflict);
        assertEquals("85",changed.observed);
        assertEquals(0,f.writes+second.writes);
    }
    @Test public void invalidAccessOrDependencyChangesAreNotRetryable(){
        Fake denied=new Fake();denied.denied=true;denied.nodes.put(PATH+"/hispeed_load","85");
        assertFalse(denied.run(HISPEED_LOAD,"90","95").retryableWaltConflict);
        Fake invalid=new Fake();invalid.nodes.put(PATH+"/hispeed_load","101");
        assertFalse(invalid.run(HISPEED_LOAD,"90","95").retryableWaltConflict);
        Fake governor=new Fake();governor.stale=true;governor.nodes.put(PATH+"/hispeed_load","85");
        assertFalse(governor.run(HISPEED_LOAD,"90","95").retryableWaltConflict);
        Fake bounds=new Fake(){
            @Override public boolean writable(String node){
                nodes.put(POLICY+"/cpuinfo_max_freq","3000000");return true;
            }
        };
        bounds.nodes.put(PATH+"/adaptive_high_freq","1785600");
        assertFalse(bounds.run(ADAPTIVE_HIGH_FREQ,"1632000","0").retryableWaltConflict);
        assertEquals(0,denied.writes+invalid.writes+governor.writes+bounds.writes);
    }
    private static HardwareSnapshot adaptiveSnapshot(String current,String governor,String writable){
        return HardwareSnapshot.parse("CPU\t"+POLICY+"\tscaling_governor\t"+governor+"\n"+
                "CPU\t"+POLICY+"\tcpuinfo_min_freq\t364800\n"+
                "CPU\t"+POLICY+"\tcpuinfo_max_freq\t2016000\n"+
                "CPU\t"+POLICY+"\tscaling_available_frequencies\t364800 614400 1075200 2016000\n"+
                "SCHED\t"+PATH+"\tadaptive_high_freq\t"+current+"\n"+
                "SCHED\t"+PATH+"\tadaptive_high_freq_writable\t"+writable+"\n");
    }
    @Test public void onlyCoherentPendingWaltTargetsCanContinueAfterPeerDrift(){
        String key=PATH+"/adaptive_high_freq";
        java.util.List<RootController.BatchItem> items=java.util.Arrays.asList(
                new RootController.BatchItem("other","other","0",null),
                new RootController.BatchItem(key,key,"0",null));
        HardwareSnapshot ok=adaptiveSnapshot("0","walt","yes");
        assertTrue(RootController.pendingWaltMatch(items,0,ok,PATH,ADAPTIVE_HIGH_FREQ));
        assertFalse(RootController.pendingWaltMatch(items,1,ok,PATH,ADAPTIVE_HIGH_FREQ));
        assertFalse(RootController.pendingWaltMatch(items,0,ok,PATH,ADAPTIVE_LOW_FREQ));
        assertFalse(RootController.pendingWaltMatch(items,0,null,PATH,ADAPTIVE_HIGH_FREQ));
        for(HardwareSnapshot bad:new HardwareSnapshot[]{adaptiveSnapshot("1632000","walt","yes"),
                adaptiveSnapshot("0","schedutil","yes"),adaptiveSnapshot("0","walt","no")})
            assertFalse(RootController.pendingWaltMatch(items,0,bad,PATH,ADAPTIVE_HIGH_FREQ));
    }
    @Test public void automaticWaltDispatchReplansRefreshedPeersWithoutWritingStaleValues(){
        assertEquals(RootController.WaltDispatch.READY,dispatch("1785600","walt","yes","1632000"));
        assertEquals(RootController.WaltDispatch.REPLAN,dispatch("1401600","walt","yes","1632000"));
        assertEquals(RootController.WaltDispatch.VERIFY_ONLY,dispatch("1632000","walt","yes","1632000"));
    }
    @Test public void automaticWaltVerificationNeverWritesEvenIfValueChangesAgain(){
        Fake f=new Fake();
        String key=PATH+"/adaptive_high_freq";
        f.nodes.put(key,"1632000");
        assertEquals(UNCHANGED,f.run(ADAPTIVE_HIGH_FREQ,"1632000","1632000").status);
        f.nodes.put(key,"1785600");
        SystemTuningTransaction.Result drift=f.run(ADAPTIVE_HIGH_FREQ,"1632000","1632000");
        assertTrue(RootController.recoverableWaltStale(adaptiveSnapshot("1785600","walt","yes"),
                PATH,ADAPTIVE_HIGH_FREQ,"1632000","1632000",drift));
        f.nodes.put(key,"1632000");
        f.denied=true;
        assertEquals(REJECTED,f.run(ADAPTIVE_HIGH_FREQ,"1632000","1632000").status);
        f.denied=false;
        assertEquals(REJECTED,GovernorTunableTransaction.run(f,PATH,ADAPTIVE_HIGH_FREQ,"1632000","1632000",()->false).status);
        assertEquals(0,f.writes);
    }
    private RootController.WaltDispatch dispatch(String current,String governor,String writable,String target){
        return RootController.automaticWaltDispatch(adaptiveSnapshot(current,governor,writable),
                PATH,ADAPTIVE_HIGH_FREQ,"1785600",target);
    }
    @Test public void automaticWaltDispatchDoesNotRetryUnsafeChanges(){
        assertEquals(RootController.WaltDispatch.BLOCKED,dispatch("1401600","schedutil","yes","1632000"));
        assertEquals(RootController.WaltDispatch.BLOCKED,dispatch("1632000","walt","no","1632000"));
        assertEquals(RootController.WaltDispatch.BLOCKED,dispatch("1401600","walt","yes","3000000"));
        assertEquals(RootController.WaltDispatch.BLOCKED,dispatch("bad","walt","yes","1632000"));
    }
    @Test public void controllerRequiresCoherentFreshEvidenceAndTypedConflict(){
        Fake f=new Fake();f.nodes.put(PATH+"/adaptive_high_freq","1785600");
        SystemTuningTransaction.Result result=f.run(ADAPTIVE_HIGH_FREQ,"1632000","0");
        assertTrue(RootController.recoverableWaltStale(adaptiveSnapshot("1785600","walt","yes"),
                PATH,ADAPTIVE_HIGH_FREQ,"1632000","0",result));
        assertFalse(RootController.recoverableWaltStale(adaptiveSnapshot("1401600","walt","yes"),
                PATH,ADAPTIVE_HIGH_FREQ,"1632000","0",result));
        assertFalse(RootController.recoverableWaltStale(adaptiveSnapshot("1785600","schedutil","yes"),
                PATH,ADAPTIVE_HIGH_FREQ,"1632000","0",result));
        assertFalse(RootController.recoverableWaltStale(adaptiveSnapshot("1785600","walt","no"),
                PATH,ADAPTIVE_HIGH_FREQ,"1632000","0",result));
        assertFalse(RootController.recoverableWaltStale(null,PATH,ADAPTIVE_HIGH_FREQ,"1632000","0",result));
        SystemTuningTransaction.Result unknown=new SystemTuningTransaction.Result(UNCERTAIN,"Lost reply","1632000","0","1785600");
        assertFalse(RootController.recoverableWaltStale(adaptiveSnapshot("1785600","walt","yes"),
                PATH,ADAPTIVE_HIGH_FREQ,"1632000","0",unknown));
    }
    @Test public void manualAdaptiveConflictCanVerifyAlreadySatisfiedWithoutWriting(){
        Fake f=new Fake();f.nodes.put(PATH+"/adaptive_level_1","0");
        SystemTuningTransaction.Result matched=f.run(ADAPTIVE_LEVEL_1,"748800","0");
        assertEquals(UNCHANGED,matched.status);
        assertFalse(matched.retryableWaltConflict);
        HardwareSnapshot fresh=HardwareSnapshot.parse("CPU\t"+POLICY+"\tscaling_governor\twalt\n"+
                "CPU\t"+POLICY+"\tcpuinfo_min_freq\t364800\nCPU\t"+POLICY+"\tcpuinfo_max_freq\t2016000\n"+
                "CPU\t"+POLICY+"\tscaling_available_frequencies\t364800 748800 2016000\n"+
                "SCHED\t"+PATH+"\tadaptive_level_1\t0\nSCHED\t"+PATH+"\tadaptive_level_1_writable\tyes\n");
        String key=PATH+"/adaptive_level_1";
        assertFalse(RootController.recoverableWaltStale(fresh,PATH,ADAPTIVE_LEVEL_1,"748800","0",matched));
        assertTrue(RootController.manualWaltTargetAllowed(fresh,key,"0"));
        assertFalse(RootController.manualWaltTargetAllowed(adaptiveSnapshot("0","schedutil","yes"),key,"0"));
        assertFalse(RootController.manualWaltTargetAllowed(fresh,key,"3000000"));
        assertNull(RootController.manualWaltSetting(POLICY+"/schedutil/rate_limit_us"));
        SystemTuningTransaction.Result verified=f.run(ADAPTIVE_LEVEL_1,"0","0");
        assertEquals(UNCHANGED,verified.status);
        assertEquals("0",verified.observed);
        assertEquals(0,f.writes);
    }
    @Test public void obsoleteAutomaticWaltNeverWritesEvenAfterValidation(){
        Fake f=new Fake();
        java.util.concurrent.atomic.AtomicInteger checks=new java.util.concurrent.atomic.AtomicInteger();
        SystemTuningTransaction.Result cancelled=GovernorTunableTransaction.run(f,PATH,HISPEED_LOAD,"90","95",
                ()->checks.incrementAndGet()==1);
        assertEquals(REJECTED,cancelled.status);
        assertTrue(cancelled.detail.contains("obsolete target cancelled"));
        assertEquals(0,f.writes);
        assertEquals("90",f.nodes.get(PATH+"/hispeed_load"));
    }
    @Test public void obsoleteWaltConflictDoesNotAttemptWrite(){
        Fake f=new Fake();f.nodes.put(PATH+"/hispeed_load","85");
        SystemTuningTransaction.Result cancelled=GovernorTunableTransaction.run(f,PATH,HISPEED_LOAD,"90","95",()->false);
        assertEquals(REJECTED,cancelled.status);
        assertFalse(cancelled.retryableWaltConflict);
        assertEquals(0,f.writes);
    }
    @Test public void obsoleteOutcomeClassificationPreservesUnknownWrites(){
        assertTrue(RootController.knownAutomaticOutcome("WALT / x: REJECTED — WALT value changed before write"));
        assertFalse(RootController.knownAutomaticOutcome("WALT / x: UNCERTAIN — lost reply"));
        assertFalse(RootController.knownAutomaticOutcome("Root error: Outcome unknown."));
        assertFalse(RootController.knownAutomaticOutcome("Refresh failed: read error"));
        assertFalse(RootController.knownAutomaticOutcome("Transport failure"));
    }
    @Test public void ineffectiveAndLostWritesNeverRetry() {
        Fake f=new Fake(); f.ineffective=true;
        SystemTuningTransaction.Result ineffective=f.run(HISPEED_LOAD,"90","95");
        assertEquals(UNCERTAIN,ineffective.status);assertFalse(ineffective.retryableWaltConflict);
        assertEquals(1,f.writes);
        Fake g=new Fake(); g.lost=true;
        SystemTuningTransaction.Result lost=g.run(HISPEED_LOAD,"90","95");
        assertEquals(UNCERTAIN,lost.status);assertFalse(lost.retryableWaltConflict);
        assertEquals(1,g.writes);
        Fake h=new Fake(); h.reject=true;
        assertEquals(REJECTED,h.run(HISPEED_LOAD,"90","95").status);
    }
    @Test public void boostAwareWaltHispeedUsesLiveEligibleSteps(){
        Fake f=new Fake();
        f.nodes.put(POLICY+"/cpuinfo_max_freq","3206400");
        f.nodes.put(POLICY+"/scaling_boost_frequencies","3014400 3168000 3206400");
        f.nodes.put(POLICY+"/boost","1");f.nodes.put(POLICY+"/global_boost","1");
        assertEquals(APPLIED,f.run(HISPEED_FREQ,"1075200","3168000").status);
        assertEquals(APPLIED,f.run(HISPEED_FREQ,"3168000","1075200").status);
        f.nodes.put(POLICY+"/global_boost","0");
        assertEquals(REJECTED,f.run(HISPEED_FREQ,"1075200","3168000").status);
        f.nodes.put(PATH+"/adaptive_high_freq","1075200");
        assertEquals(REJECTED,f.run(ADAPTIVE_HIGH_FREQ,"1075200","3168000").status);
        assertEquals(2,f.writes);
    }


    @Test public void restorePeerAtOriginalCanOnlyVerifyWithoutWriting(){
        SchedulingRestoreHistory.Field field=SchedulingRestoreHistory.Field.ADAPTIVE_HIGH_FREQ;
        CpuRestoreHistory.Entry reviewed=new CpuRestoreHistory.Entry("0","1785600",false);
        CpuRestoreHistory.Entry changed=new CpuRestoreHistory.Entry("0","1785600",true);
        HardwareSnapshot original=adaptiveSnapshot("0","walt","yes");
        assertTrue(RootController.alreadyRestoredWalt(original,PATH,field,reviewed,changed));
        assertFalse(RootController.alreadyRestoredWalt(original,PATH,field,changed,changed));
        assertFalse(RootController.alreadyRestoredWalt(original,PATH,field,reviewed,null));
        assertFalse(RootController.alreadyRestoredWalt(original,PATH,field,reviewed,new CpuRestoreHistory.Entry("0","1632000",true)));
        for(HardwareSnapshot unsafe:new HardwareSnapshot[]{adaptiveSnapshot("1632000","walt","yes"),
                adaptiveSnapshot("0","walt","no"),adaptiveSnapshot("0","schedutil","yes")})
            assertFalse(RootController.alreadyRestoredWalt(unsafe,PATH,field,reviewed,changed));
        Fake f=new Fake();
        f.nodes.put(PATH+"/adaptive_high_freq","0");
        assertEquals(UNCHANGED,f.run(ADAPTIVE_HIGH_FREQ,"0","0").status);
        f.nodes.put(PATH+"/adaptive_high_freq","1632000");
        assertEquals(REJECTED,f.run(ADAPTIVE_HIGH_FREQ,"0","0").status);
        f.denied=true;
        f.nodes.put(PATH+"/adaptive_high_freq","0");
        assertEquals(REJECTED,f.run(ADAPTIVE_HIGH_FREQ,"0","0").status);
        assertEquals(0,f.writes);
    }
}
