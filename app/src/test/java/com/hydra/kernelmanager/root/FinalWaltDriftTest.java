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
}
