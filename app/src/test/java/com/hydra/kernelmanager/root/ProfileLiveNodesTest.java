// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import org.junit.Test;
import java.util.*;
import java.io.*;
import static org.junit.Assert.*;

public class ProfileLiveNodesTest {
    private static final String P="/sys/devices/system/cpu/cpufreq/policy0";
    private HardwareSnapshot cpu(){
        return HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,HardwareSnapshot.parse(
                "CPU\t"+P+"\tscaling_min_freq\t441600\n"+
                "CPU\t"+P+"\tscaling_max_freq\t1286400\n"+
                "CPU\t"+P+"\tcpuinfo_min_freq\t441600\n"+
                "CPU\t"+P+"\tcpuinfo_max_freq\t1286400\n"+
                "CPU\t"+P+"\tscaling_available_frequencies\t441600 614400 1286400\n"));
    }
    @Test public void readsOnlyRelevantCpuPolicyAndLiveDependencies(){
        HardwareSnapshot h=cpu();
        TuningProfile p=TuningProfile.create("Gaming","onyx",Collections.singletonMap(P+"/scaling_min_freq","614400"));
        Set<String> paths=ProfileLiveNodes.forProfile(h,p);
        assertEquals(5,paths.size());
        assertTrue(paths.contains(P+"/scaling_max_freq"));
        assertTrue(paths.contains(P+"/scaling_available_frequencies"));
        assertNull(ProfileLiveNodes.forProfile(HardwareSnapshot.empty(),p));
    }
    @Test public void liveMergePreservesCapabilitiesAndDiscoveryAge(){
        HardwareSnapshot h=cpu(),next=h.withLiveFields(Collections.singletonMap(P+"/scaling_min_freq","614400"));
        assertEquals("614400",next.cpu.get(0).value("scaling_min_freq"));
        assertEquals("441600",h.cpu.get(0).value("scaling_min_freq"));
        assertEquals(h.pageReadMillis,next.pageReadMillis);
        assertEquals(h.cpu.get(0).value("scaling_available_frequencies"),next.cpu.get(0).value("scaling_available_frequencies"));
    }
    @Test(expected=IllegalArgumentException.class) public void unknownNodeCannotEnterSnapshot(){
        cpu().withLiveFields(Collections.singletonMap(P+"/unknown","1"));
    }
    @Test public void directReadHandlesShortReadsAndRejectsMultiline()throws IOException{
        assertEquals("441600",DirectKernelIo.readValue(new ByteArrayInputStream("441600\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        try{
            DirectKernelIo.readValue(new ByteArrayInputStream("1\n2\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            fail("multiline");
        }catch(IOException expected){}
    }
}
