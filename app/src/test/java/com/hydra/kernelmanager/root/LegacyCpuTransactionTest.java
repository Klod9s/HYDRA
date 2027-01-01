// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyCpuTransactionTest {
    private static final String P="/sys/devices/system/cpu/cpu0/cpufreq";
    private static class Fake implements LegacyCpuTransaction.Access {
        final Map<String,String> fields=new LinkedHashMap<>();
        int writes,scans;
        boolean changeIdentity,changeBounds,finalGovernorDrift,finalCompanionDrift;
        Fake(){
            fields.put("interface","legacy_cpufreq");fields.put("canonical_path",P);
            fields.put("related_cpus","0 1");fields.put("scaling_driver","test");
            fields.put("scaling_governor","schedutil");fields.put("scaling_available_governors","schedutil performance");
            fields.put("cpuinfo_min_freq","300000");fields.put("cpuinfo_max_freq","1500000");
            fields.put("scaling_available_frequencies","300000 600000 900000 1500000");
            fields.put("scaling_min_freq","300000");fields.put("scaling_max_freq","1500000");
        }
        HardwareSnapshot snapshot(){
            StringBuilder b=new StringBuilder();
            for(Map.Entry<String,String> e:fields.entrySet())b.append("CPU\t").append(P).append('\t').append(e.getKey()).append('\t').append(e.getValue()).append('\n');
            return HardwareSnapshot.parse(b.toString());
        }
        public HardwareSnapshot discover(){
            if(++scans==2){
                if(changeIdentity)fields.put("related_cpus","0 2");
                if(changeBounds)fields.put("scaling_max_freq","600000");
            }
            if(scans==3 && writes==1){
                if(finalGovernorDrift)fields.put("scaling_governor","schedutil");
                if(finalCompanionDrift)fields.put("scaling_max_freq","900000");
            }
            return snapshot();
        }
        public String read(String path)throws IOException{
            if(!path.startsWith(P+"/"))throw new IOException("Unexpected path");
            String value=fields.get(path.substring(P.length()+1));
            if(value==null)throw new IOException("Missing node");return value;
        }
        public boolean write(String path,String value){writes++;fields.put(path.substring(P.length()+1),value);return true;}
    }
    @Test public void manualLegacyDriftRequiresStableIdentity(){
        Fake f=new Fake();
        HardwareSnapshot before=f.snapshot();
        f.fields.put("scaling_min_freq","600000");
        CpuLimitTransaction.Result result=LegacyCpuTransaction.limit(f,before,P,CpuLimitTransaction.Limit.MIN,300000,900000);
        assertEquals(CpuLimitTransaction.Status.APPLIED,result.status);
        assertEquals(600000,result.original);
        assertEquals(1,f.writes);
        Fake changed=new Fake();
        changed.changeIdentity=true;
        assertEquals(CpuLimitTransaction.Status.REJECTED,LegacyCpuTransaction.limit(changed,changed.snapshot(),P,
                CpuLimitTransaction.Limit.MIN,600000,900000).status);
        assertEquals(0,changed.writes);
    }

    @Test public void verifiedLegacyFrequencyAndGovernor(){
        Fake f=new Fake();
        assertEquals(CpuLimitTransaction.Status.APPLIED,LegacyCpuTransaction.limit(f,f.snapshot(),P,CpuLimitTransaction.Limit.MIN,300000,900000).status);
        assertEquals("900000",f.fields.get("scaling_min_freq"));
        assertEquals(CpuLimitTransaction.Status.APPLIED,LegacyCpuTransaction.governor(f,f.snapshot(),P,"schedutil","performance").status);
        assertEquals(2,f.writes);
    }
    @Test public void identityChangeBlocksWrite(){
        Fake f=new Fake();f.changeIdentity=true;
        assertNotEquals(CpuLimitTransaction.Status.APPLIED,LegacyCpuTransaction.governor(f,f.snapshot(),P,"schedutil","performance").status);
        assertEquals(0,f.writes);
    }
    @Test public void changedCompanionBlocksWrite(){
        Fake f=new Fake();f.changeBounds=true;
        assertNotEquals(CpuLimitTransaction.Status.APPLIED,LegacyCpuTransaction.limit(f,f.snapshot(),P,CpuLimitTransaction.Limit.MIN,300000,900000).status);
        assertEquals(0,f.writes);
    }
    @Test public void finalGovernorDriftIsUncertainWithoutRetry(){
        Fake f=new Fake();f.finalGovernorDrift=true;
        assertEquals(CpuLimitTransaction.Status.UNCERTAIN,LegacyCpuTransaction.governor(
                f,f.snapshot(),P,"schedutil","performance").status);
        assertEquals(1,f.writes);
    }
    @Test public void finalCompanionDriftIsUncertainWithoutRollback(){
        Fake f=new Fake();f.finalCompanionDrift=true;
        assertEquals(CpuLimitTransaction.Status.UNCERTAIN,LegacyCpuTransaction.limit(
                f,f.snapshot(),P,CpuLimitTransaction.Limit.MIN,300000,600000).status);
        assertEquals(1,f.writes);
    }
    @Test public void missingIdentityOrArbitraryPathRejected(){
        Fake f=new Fake();f.fields.remove("canonical_path");
        assertEquals(CpuLimitTransaction.Status.REJECTED,LegacyCpuTransaction.limit(f,f.snapshot(),P,CpuLimitTransaction.Limit.MAX,1500000,900000).status);
        assertEquals(CpuLimitTransaction.Status.REJECTED,LegacyCpuTransaction.governor(f,f.snapshot(),"/sys/devices/system/cpu/cpufreq/policy0","schedutil","performance").status);
        assertEquals(0,f.writes);
    }
}
