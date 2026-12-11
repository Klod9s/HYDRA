// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyCpuStagingTest {
    private static final String P="/sys/devices/system/cpu/cpu0/cpufreq";
    private HardwareSnapshot sample(String related){
        return HardwareSnapshot.parse("CPU\t"+P+"\tcanonical_path\t"+P+"\n"
            +"CPU\t"+P+"\trelated_cpus\t"+related+"\nCPU\t"+P+"\tscaling_driver\ttest\n"
            +"CPU\t"+P+"\tcpuinfo_min_freq\t300000\nCPU\t"+P+"\tcpuinfo_max_freq\t1500000\n"
            +"CPU\t"+P+"\tscaling_min_freq\t300000\nCPU\t"+P+"\tscaling_max_freq\t1500000\n"
            +"CPU\t"+P+"\tscaling_available_frequencies\t300000 600000 900000 1500000\n");
    }
    private RootController.BatchItem item(String node,String value){
        return new RootController.BatchItem(P+"/"+node,"legacy",value,(c,s)->false);
    }
    @Test public void choicesNeverMapToModernPolicy(){
        HardwareSnapshot snapshot=sample("0 1");
        CpuFrequencyChoices choices=CpuFrequencyChoices.legacy(snapshot.cpu.get(0),CpuLimitTransaction.Limit.MIN);
        assertEquals(-1,choices.policy);
        assertTrue(choices.values.contains(600000L));
        assertTrue(CpuFrequencyChoices.from(snapshot.cpu.get(0),CpuLimitTransaction.Limit.MIN).values.isEmpty());
    }
    @Test public void combinedInvalidBoundsRejected(){
        assertNull(RootController.legacyBatchIdentities(sample("0 1"),Arrays.asList(
                item("scaling_min_freq","900000"),item("scaling_max_freq","600000"))));
    }
    @Test public void finalIdentityMustStillMatch(){
        Map<String,HardwareSnapshot.Device> ids=RootController.legacyBatchIdentities(sample("0 1"),
                Collections.singletonList(item("scaling_max_freq","900000")));
        assertNotNull(ids);assertTrue(RootSession.legacyIdentitiesMatch(sample("0 1"),ids));
        assertFalse(RootSession.legacyIdentitiesMatch(sample("0 2"),ids));
    }
}
