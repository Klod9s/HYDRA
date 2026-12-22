// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.SchedutilCatalog;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;

public class SchedutilTransactionTest {
    private static final String ROOT=SchedutilCatalog.ROOT,P0=ROOT+"policy0",P4=ROOT+"policy4",
            GLOBAL=SchedutilCatalog.GLOBAL,L0=P0+"/schedutil",L4=P4+"/schedutil";
    private static String row(String group,String path,String key,String value){
        return group+"\t"+path+"\t"+key+"\t"+value+"\n";
    }
    private static String cpu(String path,String cores,String governor){
        return row("CPU",path,"related_cpus",cores)+row("CPU",path,"scaling_governor",governor)
                +row("CPU",path,"scaling_driver","test_driver");
    }
    private static String rate(String path,String value){
        return row("SCHED",path,"interface","schedutil")+row("SCHED",path,"rate_limit_us",value)
                +row("SCHED",path,"rate_limit_us_writable","yes");
    }
    private static HardwareSnapshot shared(String value){
        return HardwareSnapshot.parse(cpu(P0,"0 1 2 3","schedutil")+cpu(P4,"4-7","schedutil")+rate(GLOBAL,value));
    }
    private static HardwareSnapshot local(String a,String b){
        return HardwareSnapshot.parse(cpu(P0,"0-3","schedutil")+cpu(P4,"4-7","schedutil")+rate(L0,a)+rate(L4,b));
    }
    private static class Fake implements SchedutilTransaction.Io {
        final HardwareSnapshot[] reads;
        int index,writes;
        boolean writable=true,fail=false;
        String node,value;
        Fake(HardwareSnapshot... reads){this.reads=reads;}
        public HardwareSnapshot discover()throws IOException{
            if(index>=reads.length)throw new IOException("no snapshot");
            return reads[index++];
        }
        public boolean writable(String node){return writable;}
        public void write(String node,String value)throws IOException{
            writes++;this.node=node;this.value=value;if(fail)throw new IOException("unknown write");
        }
    }
    @Test public void sharedRateWritesOnlyOnceAndVerifiesAllPolicies(){
        HardwareSnapshot a=shared("1500"),b=shared("2000");
        Fake io=new Fake(a,a,b);
        SchedutilTransaction.Result r=SchedutilTransaction.run(io,a,GLOBAL,"2000",false);
        assertEquals(APPLIED,r.status);assertEquals(1,io.writes);
        assertEquals(GLOBAL+"/rate_limit_us",io.node);
        assertEquals("1500",r.original);assertSame(b,r.snapshot);
    }
    @Test public void localScopeAndIndependentRateAreVerified(){
        HardwareSnapshot a=local("500","1000"),b=local("2000","1000");
        Fake io=new Fake(a,a,b);
        assertEquals(APPLIED,SchedutilTransaction.run(io,a,L0,"2000",false).status);
        assertEquals(L0+"/rate_limit_us",io.node);
        Fake drift=new Fake(a,a,local("2000","500"));
        assertEquals(UNCERTAIN,SchedutilTransaction.run(drift,a,L0,"2000",false).status);
        assertEquals(1,drift.writes);
    }
    @Test public void staleRateScopeOrGovernorRejectsBeforeWrite(){
        HardwareSnapshot a=shared("1000");
        HardwareSnapshot changed=HardwareSnapshot.parse(cpu(P0,"0-3","schedutil")+cpu(P4,"4-7","walt")+rate(GLOBAL,"1000"));
        for(HardwareSnapshot b:new HardwareSnapshot[]{shared("500"),local("1000","1000"),changed}){
            Fake io=new Fake(a,b);
            assertEquals(REJECTED,SchedutilTransaction.run(io,a,GLOBAL,"2000",false).status);
            assertEquals(0,io.writes);
        }
    }
    @Test public void restoreAllowsExactOriginalOutsidePresetList(){
        HardwareSnapshot a=shared("2000"),b=shared("1375");
        assertEquals(REJECTED,SchedutilTransaction.run(new Fake(),a,GLOBAL,"1375",false).status);
        Fake io=new Fake(a,a,b);
        assertEquals(APPLIED,SchedutilTransaction.run(io,a,GLOBAL,"1375",true).status);
        assertEquals("1375",io.value);
    }
    @Test public void uncertainReadbackNeverRetries(){
        HardwareSnapshot a=shared("1000");
        Fake io=new Fake(a,a,a);
        assertEquals(UNCERTAIN,SchedutilTransaction.run(io,a,GLOBAL,"2000",false).status);
        assertEquals(1,io.writes);
        Fake failure=new Fake(a,a);failure.fail=true;
        assertEquals(UNCERTAIN,SchedutilTransaction.run(failure,a,GLOBAL,"2000",false).status);
        assertEquals(1,failure.writes);
        Fake denied=new Fake(a);denied.writable=false;
        assertEquals(REJECTED,SchedutilTransaction.run(denied,a,GLOBAL,"2000",false).status);
        assertEquals(0,denied.writes);
    }
    @Test public void guardedCommandChecksCurrentRateAndEveryPolicyGovernor(){
        HardwareSnapshot a=shared("1000");
        String cmd=SchedutilTransaction.guardedWriteCommand(a,GLOBAL,"1000","2000");
        assertTrue(cmd.contains(P0+"/scaling_governor"));
        assertTrue(cmd.contains(P4+"/scaling_governor"));
        assertTrue(cmd.contains("readlink -f '"+GLOBAL+"/rate_limit_us'"));
        assertTrue(cmd.contains("= '1000'"));
        assertTrue(cmd.endsWith(" > '"+GLOBAL+"/rate_limit_us'"));
        for(String bad:new String[]{"-1","2000;echo","1000001",null}){
            try{SchedutilTransaction.guardedWriteCommand(a,GLOBAL,"1000",bad);fail("Invalid rate accepted");}
            catch(IllegalArgumentException expected){}
        }
        try{SchedutilTransaction.guardedWriteCommand(a,GLOBAL+"/../walt","1000","2000");fail("Invalid path accepted");}
        catch(IllegalArgumentException expected){}
    }
    @Test public void manualBatchAllowsSharedRatesAndIndependentLocalChangesButNotGovernorSwitches(){
        assertTrue(SchedutilCatalog.rateKey(GLOBAL+"/rate_limit_us"));
        assertFalse(SchedutilCatalog.profileKey(GLOBAL+"/rate_limit_us"));
        assertFalse(SchedutilCatalog.rateKey(GLOBAL+"/up_rate_limit_us"));
        assertTrue(SchedutilTransaction.compatibleBatchKeys(java.util.Arrays.asList(GLOBAL+"/rate_limit_us",P0+"/scaling_max_freq")));
        assertFalse(SchedutilTransaction.compatibleBatchKeys(java.util.Arrays.asList(GLOBAL+"/rate_limit_us",P4+"/scaling_governor")));
        assertFalse(SchedutilTransaction.compatibleBatchKeys(java.util.Arrays.asList(L0+"/rate_limit_us",P0+"/scaling_governor")));
        assertTrue(SchedutilTransaction.compatibleBatchKeys(java.util.Arrays.asList(L0+"/rate_limit_us",P4+"/scaling_governor")));
        assertTrue(SchedutilTransaction.sameManualScope(shared("1000"),shared("1500"),GLOBAL));
        assertTrue(SchedutilTransaction.sameManualScope(local("500","1000"),local("500","2000"),L0));
        assertFalse(SchedutilTransaction.sameManualScope(shared("1000"),local("1000","1000"),GLOBAL));
        HardwareSnapshot changed=HardwareSnapshot.parse(cpu(P0,"0-3","schedutil")+cpu(P4,"4-7","walt")+rate(GLOBAL,"1000"));
        assertFalse(SchedutilTransaction.sameManualScope(shared("1000"),changed,GLOBAL));
    }
}
