// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import org.junit.Test;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Limit.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;

public class CpuLimitTransactionTest {
    private static final String BASE = "/sys/devices/system/cpu/cpufreq/policy7/";
    private static class Fake implements CpuLimitTransaction.Io {
        final Map<String, String> nodes = new HashMap<>();
        int writes;
        boolean clamp, loseReply, failRollback, reject, otherChanges, rejectWithDrift;
        Fake() {
            nodes.put("cpuinfo_min_freq", "480000");
            nodes.put("cpuinfo_max_freq", "3206400");
            nodes.put("scaling_available_frequencies", "480000 633600 787200 1920000 2054400 2169600 2956800");
            nodes.put("scaling_min_freq", "633600");
            nodes.put("scaling_max_freq", "2054400");
        }
        private String key(String path) throws IOException {
            if (!path.startsWith(BASE)) throw new IOException("invalid policy");
            String key = path.substring(BASE.length());
            if (!nodes.containsKey(key)) throw new IOException("missing node");
            return key;
        }
        @Override public String read(String path) throws IOException { return nodes.get(key(path)); }
        @Override public boolean write(String path, long value) throws IOException {
            String k = key(path);
            writes++;
            if (rejectWithDrift) {
                nodes.put(k, "1920000");
                return false;
            }
            if (reject || (failRollback && writes == 2)) return false;
            nodes.put(k, Long.toString(clamp && writes == 1 ? 1920000 : value));
            if (otherChanges) nodes.put("scaling_min_freq", "787200");
            if (loseReply) throw new IOException("transport lost");
            return true;
        }
        CpuLimitTransaction.Result max(long expected, long requested, boolean dryRun) {
            return CpuLimitTransaction.run(this, 7, MAX, expected, requested, dryRun);
        }
    }

    private static class Manual extends Fake {
        int reviews;
        @Override public boolean reviewDrift(String path,long min,long max) {
            reviews++;
            return (path+"/").equals(BASE) && min==480000 && max==3206400;
        }
    }

    @Test public void manualRechecksOnceAndUsesActualBaseline(){
        Manual io=new Manual();
        io.nodes.put("scaling_available_frequencies","480000 633600 2611200 2707200 2803200");
        io.nodes.put("scaling_max_freq","2707200");
        CpuLimitTransaction.Result r=io.max(2611200,2803200,false);
        assertEquals(APPLIED,r.status);
        assertEquals(2707200,r.original);
        assertEquals(2803200,r.observed);
        assertEquals(1,io.writes);
        assertEquals(1,io.reviews);
    }

    @Test public void manualAlreadyReachedAndMinimumDrift(){
        Manual io=new Manual();
        assertEquals(UNCHANGED,io.max(1920000,2054400,false).status);
        assertEquals(0,io.writes);
        assertEquals(APPLIED,CpuLimitTransaction.run(io,7,MIN,787200,480000,false).status);
        assertEquals(1,io.writes);
        assertEquals(2,io.reviews);
    }

    @Test public void manualCanRecheckLateDriftButNeverChasesAnotherChange(){
        Manual late=new Manual(){
            int reads;
            @Override public String read(String path)throws IOException{
                if(++reads==6)nodes.put("scaling_max_freq","1920000");
                return super.read(path);
            }
        };
        CpuLimitTransaction.Result result=late.max(2054400,2169600,false);
        assertEquals(APPLIED,result.status);
        assertEquals(1920000,result.original);
        assertEquals(1,late.reviews);
        Manual moving=new Manual(){
            @Override public boolean reviewDrift(String path,long min,long max){
                nodes.put("scaling_min_freq","787200");
                return super.reviewDrift(path,min,max);
            }
        };
        assertEquals(REJECTED,moving.max(1920000,2169600,false).status);
        assertEquals(1,moving.reviews);
        assertEquals(0,moving.writes);
    }

    @Test public void noRecoveryForUnrelatedOrUnsafeRequests(){
        Manual io=new Manual();
        assertEquals(REJECTED,io.max(1920000,1234567,false).status);
        assertEquals(REJECTED,io.max(1920000,480000,false).status);
        assertEquals(REJECTED,io.max(1920000,2169600,true).status);
        assertEquals(APPLIED,CpuLimitTransaction.run(io,7,MAX,1920000,2169600,false,true).status);
        assertEquals(0,io.reviews);
        io.reject=true;
        assertEquals(REJECTED,io.max(2169600,2054400,false).status);
        assertEquals(0,io.reviews);
        assertEquals(2,io.writes);
    }

    @Test public void retryRequiresSamePolicyDriverAndHardwareRange(){
        String path=BASE.substring(0,BASE.length()-1);
        String prefix="CPU\t"+path+"\t";
        com.hydra.kernelmanager.hardware.HardwareSnapshot snapshot=
                com.hydra.kernelmanager.hardware.HardwareSnapshot.parse(
                        prefix+"related_cpus\t4 5 6\n"+prefix+"scaling_driver\tvendor\n"+
                        prefix+"cpuinfo_min_freq\t300000\n"+prefix+"cpuinfo_max_freq\t2000000\n");
        assertTrue(RootSession.sameCpuPolicy(snapshot,path,300000,2000000,"4 5 6","vendor"));
        assertFalse(RootSession.sameCpuPolicy(snapshot,path,300000,2000000,"4 5","vendor"));
        assertFalse(RootSession.sameCpuPolicy(snapshot,path,300000,2000000,"4 5 6","other"));
        assertFalse(RootSession.sameCpuPolicy(snapshot,path,300000,1900000,"4 5 6","vendor"));
        assertFalse(RootSession.sameCpuPolicy(null,path,300000,2000000,"4 5 6","vendor"));
    }

    @Test public void dryRunDoesNotWriteAndValidWriteIsVerified() {
        Fake io = new Fake();
        assertEquals(READY, io.max(2054400, 2169600, true).status);
        assertEquals(0, io.writes);
        assertEquals(APPLIED, io.max(2054400, 2169600, false).status);
        assertEquals("2169600", io.nodes.get("scaling_max_freq"));
        assertEquals(1, io.writes);
    }
    @Test public void rejectsUnsupportedHardwareMaximumAndStaleValues() {
        Fake io = new Fake();
        assertEquals(REJECTED, io.max(2054400, 3206400, false).status);
        assertEquals(REJECTED, io.max(1920000, 2169600, false).status);
        assertEquals(REJECTED, io.max(2054400, 480000, false).status);
        assertEquals(REJECTED, CpuLimitTransaction.run(io, 7, MIN, 633600, 2169600, false).status);
        assertEquals(REJECTED, CpuLimitTransaction.run(io, -1, MAX, 2054400, 2169600, false).status);
        assertEquals(UNCHANGED, io.max(2054400, 2054400, false).status);
        assertEquals(0, io.writes);
    }
    @Test public void missingTableDisablesWrite() {
        Fake io = new Fake();
        io.nodes.remove("scaling_available_frequencies");
        assertEquals(REJECTED, io.max(2054400, 2169600, false).status);
        assertEquals(0, io.writes);
    }
    @Test public void clampTriggersVerifiedRollback() {
        Fake io = new Fake(); io.clamp = true;
        assertEquals(ROLLED_BACK, io.max(2054400, 2169600, false).status);
        assertEquals("2054400", io.nodes.get("scaling_max_freq"));
        assertEquals(2, io.writes);
    }
    @Test public void rejectedWriteDoesNotTriggerUnnecessaryRollback() {
        Fake io = new Fake(); io.reject = true;
        assertEquals(REJECTED, io.max(2054400, 2169600, false).status);
        assertEquals(1, io.writes);
    }
    @Test public void rejectedWriteWithChangedValueDoesNotRollback() {
        Fake io = new Fake(); io.rejectWithDrift = true;
        assertEquals(UNCERTAIN, io.max(2054400, 2169600, false).status);
        assertEquals("1920000", io.nodes.get("scaling_max_freq"));
        assertEquals(1, io.writes);
    }

    @Test public void failedRollbackOrLostReplyIsUncertain() {
        Fake io = new Fake(); io.clamp = true; io.failRollback = true;
        assertEquals(UNCERTAIN, io.max(2054400, 2169600, false).status);
        Fake lost = new Fake(); lost.loseReply = true;
        assertEquals(UNCERTAIN, lost.max(2054400, 2169600, false).status);
        assertEquals(1, lost.writes);
    }
    @Test public void concurrentOtherLimitChangePreventsBlindRollback() {
        Fake io = new Fake(); io.clamp = true; io.otherChanges = true;
        assertEquals(UNCERTAIN, io.max(2054400, 2169600, false).status);
        assertEquals(1, io.writes);
    }

    @Test public void staleSnapshotIsRetryableOnlyBeforeWrite() {
        Fake io=new Fake();
        CpuLimitTransaction.Result stale=io.max(1920000,2169600,false);
        assertEquals(REJECTED,stale.status);
        assertTrue(stale.retryableBeforeWrite);
        assertEquals(0,io.writes);
        CpuLimitTransaction.Result fresh=io.max(stale.observed,2169600,false);
        assertEquals(APPLIED,fresh.status);
        assertFalse(fresh.retryableBeforeWrite);
        assertEquals(1,io.writes);
    }
    @Test public void invalidBoundsAndRejectedWritesAreNotRetryable() {
        Fake io=new Fake();
        assertFalse(io.max(1920000,3206400,false).retryableBeforeWrite);
        io.reject=true;
        assertFalse(io.max(2054400,2169600,false).retryableBeforeWrite);
        assertEquals(1,io.writes);
    }
    @Test public void changingOppositeBeforeWriteRequiresFreshPlan() {
        Fake io=new Fake(){
            int reads;
            @Override public String read(String path) throws IOException {
                if(++reads==6)nodes.put("scaling_min_freq","787200");
                return super.read(path);
            }
        };
        CpuLimitTransaction.Result result=io.max(2054400,2169600,false);
        assertEquals(REJECTED,result.status);
        assertTrue(result.retryableBeforeWrite);
        assertEquals(0,io.writes);
    }

    @Test public void tracePreservesRetryableBeforeWrite() {
        Fake io=new Fake();
        CpuLimitTransaction.Result result=io.max(1920000,2169600,false).withTrace(" trace");
        assertTrue(result.retryableBeforeWrite);
        assertEquals(REJECTED,result.status);
        assertEquals(0,io.writes);
        assertTrue(result.detail.endsWith(" trace"));
    }
    @Test public void automaticUsesFreshLiveOriginal() {
        Fake io=new Fake();
        CpuLimitTransaction.Result result=CpuLimitTransaction.run(io,7,MIN,1920000,787200,false,true);
        assertEquals(APPLIED,result.status);
        assertEquals(633600L,result.original);
        assertEquals(787200L,result.observed);
        assertEquals(1,io.writes);
    }
    @Test public void automaticAlreadyMatchingDoesNotWrite() {
        Fake io=new Fake();
        assertEquals(UNCHANGED,CpuLimitTransaction.run(io,7,MIN,1920000,633600,false,true).status);
        assertEquals(0,io.writes);
    }
    @Test public void automaticStillRejectsInvalidLiveBounds() {
        Fake io=new Fake();
        assertEquals(REJECTED,CpuLimitTransaction.run(io,7,MIN,1920000,2169600,false,true).status);
        assertEquals(0,io.writes);
    }

    @Test public void automaticMaximumBlockedByEffectiveMinimumIsRetryableWithoutWrite() {
        Fake io=new Fake();
        io.nodes.put("scaling_min_freq","787200");
        CpuLimitTransaction.Result result=CpuLimitTransaction.run(io,7,MAX,2054400,633600,false,true);
        assertEquals(REJECTED,result.status);
        assertTrue(result.retryableBeforeWrite);
        assertFalse(result.acceptedPending);
        assertEquals(0,io.writes);
        io.nodes.put("scaling_min_freq","480000");
        assertEquals(APPLIED,CpuLimitTransaction.run(io,7,MAX,2054400,633600,false,true).status);
        assertEquals(1,io.writes);
    }
    @Test public void automaticMinimumBlockedByEffectiveMaximumIsRetryableWithoutWrite() {
        Fake io=new Fake();
        CpuLimitTransaction.Result result=CpuLimitTransaction.run(io,7,MIN,633600,2169600,false,true);
        assertEquals(REJECTED,result.status);
        assertTrue(result.retryableBeforeWrite);
        assertEquals(0,io.writes);
    }
    @Test public void unsupportedTargetsCorruptBoundsAndManualConflictsRemainRejected() {
        Fake io=new Fake();
        assertFalse(CpuLimitTransaction.run(io,7,MAX,2054400,500000,false,true).retryableBeforeWrite);
        assertFalse(CpuLimitTransaction.run(io,7,MAX,2054400,480000,false,false).retryableBeforeWrite);
        assertFalse(CpuLimitTransaction.run(io,7,MAX,2054400,480000,true,true).retryableBeforeWrite);
        io.nodes.put("scaling_min_freq","2956800");
        assertFalse(CpuLimitTransaction.run(io,7,MAX,2054400,480000,false,true).retryableBeforeWrite);
        io.nodes.put("scaling_min_freq","700000");
        assertFalse(CpuLimitTransaction.run(io,7,MAX,2054400,480000,false,true).retryableBeforeWrite);
        assertEquals(0,io.writes);
    }

    @Test public void obsoleteAutomaticTargetCancelsBeforeWriting() {
        Fake io=new Fake();
        CpuLimitTransaction.Result result=CpuLimitTransaction.run(io,7,MIN,633600,787200,false,true,()->false);
        assertEquals(REJECTED,result.status);
        assertTrue(result.retryableBeforeWrite);
        assertEquals(0,io.writes);
    }
    @Test public void unchangedReadbackIsDistinctFromUncertainWrite() {
        Fake io=new Fake(){
            @Override public boolean write(String path,long value){writes++;return true;}
        };
        CpuLimitTransaction.Result result=io.max(2054400,2169600,false).withTrace(" trace");
        assertEquals(REJECTED,result.status);
        assertTrue(result.knownUnchangedAfterWrite);
        assertFalse(result.retryableBeforeWrite);
        Fake lost=new Fake();lost.loseReply=true;
        assertFalse(lost.max(2054400,2169600,false).knownUnchangedAfterWrite);
    }

    @Test public void manualConstraintRequiresAcceptedWriteAndUnchangedTargetAndCompanion(){
        Fake io=new Fake(){
            @Override public boolean write(String path,long value){writes++;return true;}
        };
        CpuLimitTransaction.Result result=io.max(2054400,2169600,false);
        assertEquals(REJECTED,result.status);
        assertFalse(result.acceptedPending);
        assertTrue(RootController.verifiedUnchangedCpuConstraint(result,"2054400","633600"));
        assertFalse(RootController.verifiedUnchangedCpuConstraint(result,"2169600","633600"));
        assertFalse(RootController.verifiedUnchangedCpuConstraint(result,"2054400","787200"));
        assertFalse(RootController.verifiedUnchangedCpuConstraint(result,"2054400",null));
        assertEquals(1,io.writes);
        Fake rejected=new Fake();rejected.reject=true;
        assertFalse(RootController.verifiedUnchangedCpuConstraint(rejected.max(2054400,2169600,false),"2054400","633600"));
        Fake lost=new Fake();lost.loseReply=true;
        assertFalse(RootController.verifiedUnchangedCpuConstraint(lost.max(2054400,2169600,false),"2054400","633600"));
    }
    @Test public void onlyAcceptedAutomaticUnchangedWriteIsPending(){
        Fake io=new Fake(){
            @Override public boolean write(String path,long value){writes++;return true;}
        };
        CpuLimitTransaction.Result automatic=CpuLimitTransaction.run(io,7,MIN,633600,787200,false,true).withTrace(" trace");
        assertEquals(REJECTED,automatic.status);
        assertTrue(automatic.acceptedPending);
        assertEquals(2054400L,automatic.pendingCompanion);
        assertFalse(io.max(2054400,2169600,false).acceptedPending);
        Fake rejected=new Fake();rejected.reject=true;
        assertFalse(CpuLimitTransaction.run(rejected,7,MIN,633600,787200,false,true).acceptedPending);
        Fake lost=new Fake();lost.loseReply=true;
        assertFalse(CpuLimitTransaction.run(lost,7,MIN,633600,787200,false,true).acceptedPending);
    }

    @Test public void automaticVerifiedCompanionDriftRequiresFreshPlan(){
        Fake io=new Fake();io.otherChanges=true;
        CpuLimitTransaction.Result result=CpuLimitTransaction.run(io,7,MAX,2054400,2169600,false,true).withTrace(" trace");
        assertEquals(REJECTED,result.status);assertTrue(result.verifiedCompanionDrift);
        assertFalse(result.retryableBeforeWrite);assertFalse(result.acceptedPending);
        assertEquals(2169600L,result.observed);assertEquals(1,io.writes);
    }
    @Test public void manualClampedAndLostReplyCompanionDriftRemainUncertain(){
        Fake m=new Fake();m.otherChanges=true;
        CpuLimitTransaction.Result manual=m.max(2054400,2169600,false);
        assertEquals(UNCERTAIN,manual.status);assertFalse(manual.verifiedCompanionDrift);
        Fake c=new Fake();c.otherChanges=true;c.clamp=true;
        CpuLimitTransaction.Result clamped=CpuLimitTransaction.run(c,7,MAX,2054400,2169600,false,true);
        assertEquals(UNCERTAIN,clamped.status);assertFalse(clamped.verifiedCompanionDrift);assertEquals(1,c.writes);
        Fake l=new Fake();l.otherChanges=true;l.loseReply=true;
        CpuLimitTransaction.Result lost=CpuLimitTransaction.run(l,7,MAX,2054400,2169600,false,true);
        assertEquals(UNCERTAIN,lost.status);assertFalse(lost.verifiedCompanionDrift);
    }
    @Test public void invalidCompanionReadbackCannotBeRecovered(){
        Fake io=new Fake(){
            @Override public boolean write(String path,long value)throws IOException{
                boolean ok=super.write(path,value);nodes.put("scaling_min_freq","700000");return ok;
            }
        };
        CpuLimitTransaction.Result result=CpuLimitTransaction.run(io,7,MAX,2054400,2169600,false,true);
        assertEquals(UNCERTAIN,result.status);assertFalse(result.verifiedCompanionDrift);assertEquals(1,io.writes);
        assertTrue(CpuLimitTransaction.coherentBounds("480000","3206400","633600 787200 2169600","787200","2169600"));
        assertFalse(CpuLimitTransaction.coherentBounds("480000","3206400","633600 787200 2169600","2169600","787200"));
        assertFalse(CpuLimitTransaction.coherentBounds("480000","3206400","633600 787200 2169600","700000","2169600"));
        assertFalse(CpuLimitTransaction.coherentBounds("480000","3206400",null,"787200","2169600"));
    }

    @Test public void vendorMaximumMayBeReplacedButNotRequested(){
        Fake manual=new Fake();manual.nodes.put("scaling_max_freq","3168000");
        assertEquals(APPLIED,manual.max(3168000,2054400,false).status);
        assertEquals(REJECTED,manual.max(2054400,3168000,false).status);
        assertEquals(1,manual.writes);
        Fake auto=new Fake();auto.nodes.put("scaling_max_freq","3168000");
        assertEquals(APPLIED,CpuLimitTransaction.run(auto,7,MAX,2054400,2169600,false,true).status);
        assertEquals(1,auto.writes);
    }
    @Test public void unlistedOriginalCannotBeUsedForRollback(){
        Fake io=new Fake();io.nodes.put("scaling_max_freq","3168000");io.clamp=true;
        assertEquals(UNCERTAIN,io.max(3168000,2169600,false).status);
        assertEquals(1,io.writes);
        assertEquals("1920000",io.nodes.get("scaling_max_freq"));
    }
    @Test public void observedBoundsMustStillFitHardware(){
        Fake io=new Fake();io.nodes.put("scaling_max_freq","3300000");
        assertEquals(REJECTED,io.max(3300000,2054400,false).status);
        assertEquals(0,io.writes);
    }

    private Fake boostDevice(){
        Fake io=new Fake();
        io.nodes.put("scaling_boost_frequencies","3014400 3168000 3206400");
        io.nodes.put("boost","1");io.nodes.put("global_boost","1");
        return io;
    }
    @Test public void enabledBoostCanApplyAndRestoreExactStockLimit(){
        Fake io=boostDevice();io.nodes.put("scaling_max_freq","3168000");
        assertEquals(APPLIED,io.max(3168000,2054400,false).status);
        assertEquals(APPLIED,CpuLimitTransaction.run(io,7,MAX,2054400,3168000,false,true).status);
        assertEquals("3168000",io.nodes.get("scaling_max_freq"));
        assertEquals(APPLIED,io.max(3168000,3206400,false).status);
        assertEquals(3,io.writes);
    }
    @Test public void boostDisabledOrUnknownRejectsBoostButRegularStillWorks(){
        for(String state:new String[]{"0","Unavailable"}){
            Fake io=boostDevice();io.nodes.put("global_boost",state);
            assertEquals(REJECTED,io.max(2054400,3168000,false).status);
            assertEquals(0,io.writes);
            assertEquals(APPLIED,io.max(2054400,2169600,false).status);
        }
    }
    @Test public void boostStateIsRevalidatedBeforeWriting(){
        Fake io=new Fake(){
            int states;
            @Override public String read(String path)throws IOException{
                if(path.endsWith("/global_boost") && ++states==2)nodes.put("global_boost","0");
                return super.read(path);
            }
        };
        io.nodes.put("scaling_boost_frequencies","3014400 3168000 3206400");
        io.nodes.put("boost","1");io.nodes.put("global_boost","1");
        assertEquals(REJECTED,io.max(2054400,3168000,false).status);
        assertEquals(0,io.writes);
    }
    @Test public void rollbackCannotRestoreBoostThatBecameDisabled(){
        Fake io=new Fake(){
            @Override public boolean write(String path,long value)throws IOException{
                boolean result=super.write(path,value);nodes.put("boost","0");return result;
            }
        };
        io.nodes.put("scaling_boost_frequencies","3014400 3168000 3206400");
        io.nodes.put("boost","1");io.nodes.put("global_boost","1");
        io.nodes.put("scaling_max_freq","3168000");io.clamp=true;
        assertEquals(UNCERTAIN,io.max(3168000,2169600,false).status);
        assertEquals(1,io.writes);
    }

}
