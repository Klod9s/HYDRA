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
}
