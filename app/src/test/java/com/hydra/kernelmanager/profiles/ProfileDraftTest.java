// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class ProfileDraftTest {
    private static final String SWAP="/proc/sys/vm/swappiness",CPU="/sys/devices/system/cpu/cpufreq/policy0/";
    @Test public void detachedDraftKeepsOriginalAndCanAddCurrentValue(){
        Map<String,String> original=Collections.singletonMap(SWAP,"60");
        ProfileDraft draft=new ProfileDraft(original);draft.put(SWAP,"100");draft.put(CPU+"scaling_min_freq","441600");
        assertEquals("60",original.get(SWAP));assertEquals("100",draft.values().get(SWAP));assertEquals(2,draft.values().size());
    }
    @Test public void mergePreservesUnrelatedExistingSettings(){
        Map<String,String> original=new LinkedHashMap<>();original.put(SWAP,"60");original.put(CPU+"scaling_min_freq","441600");
        Map<String,String> merged=ProfileDraft.merge(original,Collections.singletonMap(SWAP,"100"));
        assertEquals("100",merged.get(SWAP));assertEquals("441600",merged.get(CPU+"scaling_min_freq"));assertEquals("60",original.get(SWAP));
    }
    @Test public void currentOptionsPreserveExplicitDraftAndOfferOmittedSettings(){
        String max=CPU+"scaling_max_freq",min=CPU+"scaling_min_freq";
        Map<String,String> draft=Collections.singletonMap(max,"1900800");
        Map<String,String> live=new LinkedHashMap<>();
        live.put(max,"2400000");live.put(min,"441600");live.put(SWAP,"60");
        live.put("/proc/sys/kernel/unknown","1");
        Map<String,String> offered=ProfileDraft.withCurrentOptions(draft,live);
        assertEquals(Arrays.asList(max,min,SWAP),new ArrayList<>(offered.keySet()));
        assertEquals("1900800",offered.get(max));
        assertEquals("441600",offered.get(min));
        assertEquals("60",offered.get(SWAP));
        assertEquals(1,draft.size());
        // The user can explicitly store the live value without modifying the draft.
        Map<String,String> chosen=new LinkedHashMap<>(draft);
        chosen.put(min,offered.get(min));
        ProfileDraft.validatePairs(chosen);
        assertEquals(2,new TuningProfile("00000000-0000-0000-0000-000000000001","Test","test | kernel",chosen).values.size());
    }
    @Test public void sparseAndOrderedPairsAllowed(){
        Map<String,String> v=new LinkedHashMap<>();v.put(CPU+"scaling_min_freq","441600");ProfileDraft.validatePairs(v);
        v.put(CPU+"scaling_max_freq","1900800");ProfileDraft.validatePairs(v);
    }
    @Test(expected=IllegalArgumentException.class) public void invertedPairRejected(){
        Map<String,String> v=new LinkedHashMap<>();v.put(CPU+"scaling_min_freq","1900800");v.put(CPU+"scaling_max_freq","441600");ProfileDraft.validatePairs(v);
    }
    @Test(expected=IllegalArgumentException.class) public void arbitraryNodesNotSaved(){
        new ProfileDraft(Collections.emptyMap()).put("/proc/sys/kernel/unknown","1");
    }

    @Test public void invalidClampAndDirtyPairsAreRejectedBeforeSaving(){
        String group="/dev/cpuctl/top-app/";
        assertThrows(IllegalArgumentException.class,()->ProfileDraft.validatePairs(Map.of(
                group+"cpu.uclamp.min","12.51",group+"cpu.uclamp.max","12.50")));
        ProfileDraft.validatePairs(Map.of(group+"cpu.uclamp.min","12.50",group+"cpu.uclamp.max","12.50"));
        ProfileDraft.validatePairs(Map.of(group+"cpu.uclamp.min","12.50",group+"cpu.uclamp.max","max"));
        String vm="/proc/sys/vm/";
        assertThrows(IllegalArgumentException.class,()->ProfileDraft.validatePairs(Map.of(
                vm+"dirty_ratio","20",vm+"dirty_background_ratio","20")));
        ProfileDraft.validatePairs(Map.of(vm+"dirty_ratio","20",vm+"dirty_background_ratio","19"));
    }
}
