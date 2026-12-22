// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import com.hydra.kernelmanager.hardware.*;
import com.hydra.kernelmanager.profiles.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class AdapterProfileTest {
    private static final String L="/sys/devices/system/cpu/cpu0/cpufreq",G="/sys/class/devfreq/13000000.mali";
    @Test public void adapterKeysRoundTripAndRejectUnknownPaths(){
        Map<String,String> values=new LinkedHashMap<>();values.put(L+"/scaling_max_freq","900000");values.put(G+"/max_freq","600000000");
        TuningProfile p=TuningProfile.create("Adapter","device",values);
        assertEquals(values,TuningProfile.decodeStored(p.encodeStored()).values);
        assertFalse(TuningProfile.valid(G+"/cur_freq","600000000"));
        assertFalse(TuningProfile.valid("/sys/class/devfreq/../max_freq","600000000"));
        assertFalse(TuningProfile.valid(L+"/scaling_max_freq","0"));
    }
    @Test public void genericGpuAliasesUseSameStrictProfileAndReadGrammar(){
        for(String alias:Arrays.asList("soc:gpu","gpu@13000000","soc,gpu","gpu+0")){
            String key="/sys/class/devfreq/"+alias+"/max_freq";
            assertTrue(TuningProfile.valid(key,"600000000"));
            assertFalse(TuningProfile.manualOnlyKey(key));
            assertTrue(RootSession.validTransactionPath(key));
            TuningProfile profile=TuningProfile.create("GPU","device",Collections.singletonMap(key,"600000000"));
            assertEquals(profile.values,TuningProfile.decodeStored(profile.encodeStored()).values);
        }
        for(String alias:Arrays.asList(".","..","gpu;id","gpu/other","gpu'","gpu$HOME")){
            String key="/sys/class/devfreq/"+alias+"/max_freq";
            assertFalse(TuningProfile.valid(key,"600000000"));
        }
        assertFalse(RootSession.validTransactionPath("/proc/sys/gpu:other"));
        assertFalse(TuningProfile.valid("/proc/gpufreqv2/gpufreq_status","600000000"));
    }
    @Test public void scopedAdaptersRequireLiveValidation(){
        for(String key:Arrays.asList(L+"/scaling_max_freq",G+"/governor","/sys/fs/cgroup/top-app/cpu.uclamp.min","/sys/fs/cgroup/top-app/cpuset.cpus")){
            String value=key.endsWith("/governor")?"performance":key.endsWith("/cpuset.cpus")?"0-3":key.endsWith("/cpu.uclamp.min")?"25.00":"900000";
            TuningProfile p=TuningProfile.create("Manual","device",Collections.singletonMap(key,value));
            assertTrue(TuningProfile.scopedKey(key));
            assertEquals(p.values.keySet(),AutoProfilePlan.assignedKeys(Collections.singletonList(p),Collections.singletonMap("com.test.app",p.id),"device"));
        }
    }
    @Test public void genericGpuPairsCannotBeInverted(){
        Map<String,String> values=new LinkedHashMap<>();values.put(G+"/min_freq","700000000");values.put(G+"/max_freq","600000000");
        try{ProfileDraft.validatePairs(values);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void legacyCaptureAndReviewRequireKnownIdentity(){
        HardwareSnapshot raw=HardwareSnapshot.parse("CPU\t"+L+"\tinterface\tlegacy_cpufreq\n"+
                "CPU\t"+L+"\tcanonical_path\t"+L+"\nCPU\t"+L+"\trelated_cpus\t0 1\n"+
                "CPU\t"+L+"\tscaling_driver\ttest\nCPU\t"+L+"\tscaling_governor\tschedutil\n"+
                "CPU\t"+L+"\tscaling_available_governors\tschedutil performance\n"+
                "CPU\t"+L+"\tcpuinfo_min_freq\t300000\nCPU\t"+L+"\tcpuinfo_max_freq\t1200000\n"+
                "CPU\t"+L+"\tscaling_min_freq\t300000\nCPU\t"+L+"\tscaling_max_freq\t1200000\n"+
                "CPU\t"+L+"\tscaling_available_frequencies\t300000 600000 900000 1200000\n");
        HardwareSnapshot s=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,raw);
        String key=L+"/scaling_max_freq";
        TuningProfile p=TuningProfile.create("Legacy","device",Collections.singletonMap(key,"900000"));
        assertEquals("1200000",ProfilePlanner.capture(s).get(key));
        assertEquals(1,ProfilePlanner.review(s,p).changes.size());
        assertEquals(Collections.singletonList(key),ProfilePlanner.reviewAutomatic(s,p).blocked);
        HardwareSnapshot writable=HardwareSnapshot.parse("CPU\t"+L+"\tscaling_max_freq_writable\tyes\n"+
                "CPU\t"+L+"\tinterface\tlegacy_cpufreq\nCPU\t"+L+"\tcanonical_path\t"+L+"\nCPU\t"+L+"\trelated_cpus\t0 1\n"+
                "CPU\t"+L+"\tscaling_driver\ttest\nCPU\t"+L+"\tscaling_available_frequencies\t300000 600000 900000 1200000\n"+
                "CPU\t"+L+"\tcpuinfo_min_freq\t300000\nCPU\t"+L+"\tcpuinfo_max_freq\t1200000\n"+
                "CPU\t"+L+"\tscaling_min_freq\t300000\nCPU\t"+L+"\tscaling_max_freq\t1200000\n");
        assertTrue(ProfilePlanner.sameAutomaticScope(writable,writable,p));
        assertFalse(ProfilePlanner.sameAutomaticScope(writable,s,p));
        assertEquals(1,ProfilePlanner.reviewAutomatic(writable,p).changes.size());
    }
}
