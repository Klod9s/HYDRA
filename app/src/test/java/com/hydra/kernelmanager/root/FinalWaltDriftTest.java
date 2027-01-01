// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class FinalWaltDriftTest {
    private static final String P="/sys/devices/system/cpu/cpufreq/policy0", W=P+"/walt", K=W+"/adaptive_low_freq", G=P+"/scaling_governor";
    private HardwareSnapshot snapshot(){
        return HardwareSnapshot.parse("CPU\t"+P+"\tscaling_governor\twalt\n"
                +"CPU\t"+P+"\tcpuinfo_min_freq\t300000\n"
                +"CPU\t"+P+"\tcpuinfo_max_freq\t2000000\n"
                +"CPU\t"+P+"\tscaling_available_frequencies\t300000 1500000 2000000\n"
                +"SCHED\t"+W+"\tadaptive_low_freq\t0\n"
                +"SCHED\t"+W+"\tadaptive_low_freq_writable\tyes");
    }
    private Map<String,String> values(String freq,String governor){
        Map<String,String> m=new LinkedHashMap<>();m.put(K,freq);m.put(G,governor);return m;
    }
    @Test public void validWaltDriftIsRecoverable(){
        assertTrue(RootSession.coherentFinalWaltDrift(snapshot(),values("0","walt"),values("1500000","walt")));
    }
    @Test public void invalidOrMixedMismatchIsNotRecoverable(){
        assertFalse(RootSession.coherentFinalWaltDrift(snapshot(),values("0","walt"),values("1500000","schedutil")));
        assertFalse(RootSession.coherentFinalWaltDrift(snapshot(),values("0","walt"),values("9999999","walt")));
        assertFalse(RootSession.coherentFinalWaltDrift(snapshot(),values("0","walt"),values(null,"walt")));
        assertFalse(RootSession.coherentFinalWaltDrift(snapshot(),values("0","walt"),values("0","walt")));
    }

    @Test public void launchBoostAndEightAdaptiveOverridesWaitForCpuAndReplanWalt(){
        Map<String,String> expected=new LinkedHashMap<>(),actual=new LinkedHashMap<>();
        String min=P+"/scaling_min_freq";
        expected.put(min,"441600");actual.put(min,"1075200");
        StringBuilder rows=new StringBuilder();
        String[] fields={"adaptive_level_1","adaptive_low_freq","adaptive_high_freq"};
        String[][] policies={{"0",null,"1401600","1632000"},{"2","1056000","1286400","1632000"},{"5","1190400","1516800","1728000"}};
        for(String[] values:policies){
            String path=GovernorTunableTransaction.ROOT+"policy"+values[0];
            String cpu="CPU\t"+path+"\t",walt="SCHED\t"+path+"/walt\t";
            rows.append(cpu+"scaling_governor\twalt\n"+cpu+"cpuinfo_min_freq\t300000\n"
                    +cpu+"cpuinfo_max_freq\t3000000\n"+cpu+"scaling_available_frequencies\t300000 441600 1075200 3000000\n");
            expected.put(path+"/scaling_governor","walt");actual.put(path+"/scaling_governor","walt");
            for(int i=0;i<fields.length;i++){
                if(values[i+1]==null)continue;
                String key=path+"/walt/"+fields[i];
                String target=path.equals(P)?(i==1?"1516800":"1785600"):"0";
                expected.put(key,target);actual.put(key,values[i+1]);
                rows.append(walt+fields[i]+"\t"+target+"\n"+walt+fields[i]+"_writable\tyes\n");
            }
        }
        HardwareSnapshot before=HardwareSnapshot.parse(rows.toString());
        assertNull(RootSession.finalWaltConflict(before,expected,actual,"boot",false));
        RootSession.Result result=RootSession.finalWaltConflict(before,expected,actual,"mixed",true);
        assertNotNull(result);
        assertTrue(result.cpuLimitDrift && result.waltDrift);
        assertNull(result.snapshot);
        assertEquals(java.util.Collections.singletonMap(min,"441600"),result.driftTargets);
        assertSame(before,RootController.retrySnapshot(before,result,true,false,true));
    }
    @Test public void mixedRecoveryRejectsUnknownValuesAndUnrelatedDrift(){
        Map<String,String> expected=values("0","walt"),actual=values("1500000","walt");
        String min=P+"/scaling_min_freq";
        expected.put(min,"441600");actual.put(min,"1075200");
        assertNotNull(RootSession.finalWaltConflict(snapshot(),expected,actual,"mixed",true));
        for(String invalid:new String[]{"Unavailable","0","4000000",null}){
            actual.put(min,invalid);
            assertNull(RootSession.finalWaltConflict(snapshot(),expected,actual,"unsafe",true));
        }
        actual.put(min,"1075200");
        actual.put(G,"schedutil");
        assertNull(RootSession.finalWaltConflict(snapshot(),expected,actual,"governor",true));
        actual.put(G,"walt");
        expected.put("/proc/sys/vm/swappiness","90");actual.put("/proc/sys/vm/swappiness","80");
        assertNull(RootSession.finalWaltConflict(snapshot(),expected,actual,"other",true));
        actual.remove(K);
        assertNull(RootSession.finalWaltConflict(snapshot(),expected,actual,"missing",true));
    }
}
