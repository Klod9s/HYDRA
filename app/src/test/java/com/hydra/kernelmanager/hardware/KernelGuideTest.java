// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import com.hydra.kernelmanager.root.GovernorTunableTransaction;
import com.hydra.kernelmanager.root.SystemTuningTransaction;
import org.junit.Test;
import static org.junit.Assert.*;

public class KernelGuideTest {
    private static KernelGuide.Entry check(String label,boolean gpu) {
        KernelGuide.Entry entry=KernelGuide.find(label,gpu);
        assertNotNull(label,entry);
        assertFalse(label,entry.description.isEmpty());
        assertFalse(label,entry.recommendation.isEmpty());
        assertFalse(label,entry.tradeoff.isEmpty());
        assertTrue(entry.text().contains("Recommended: "));
        assertFalse(entry.text().contains("\nDefault:"));
        return entry;
    }

    @Test public void allExtraCatalogLabelsHaveGuidance() {
        for(ExtraControls.Spec spec:ExtraControls.specs())check(spec.label,false);
    }

    @Test public void allGovernorTunablesHaveGuidance() {
        for(GovernorTunableTransaction.Setting setting:GovernorTunableTransaction.Setting.values())
            check(GovernorTunableTransaction.label(setting),false);
        assertSame(check("Predictive load",false),check("Predictive load • Pending",false));
        assertNotSame(check("Governor",false),check("Governor",true));
    }

    @Test public void allStorageAndMemoryControlsHaveGuidance() {
        for(SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values()){
            if(setting.schedulerTunable()||setting.advancedVm())check(setting.label,false);
        }
        for(String label:new String[]{"Swappiness","Dirty ratio","Dirty background ratio",
                "I/O scheduler","Read-ahead","Request queue depth","Request merging","Request affinity",
                "Rotational storage","I/O statistics","Add random","Compression algorithm","Initialize disk size",
                "Minimum utilization","Maximum utilization","Allowed CPUs","Minimum frequency","Maximum frequency",
                "Global boost","Policy boost","CPU core control","Rate limit","Thermal profiles"})check(label,false);
    }

    @Test public void vendorReportsExplainReadOnlyValues() {
        for(String name:new String[]{"GPU scaling (DVFS)","GPU scaling (DVFS v2)","Mali frequency hints"}) {
            KernelGuide.Entry guide=check(name,true);
            assertTrue(guide.recommendation.contains("read-only"));
            if(name.startsWith("GPU"))assertTrue(guide.description.contains("operating point"));
        }
        assertTrue(check("GPU scaling (DVFS v2)",true).description.contains("working table"));
    }

    @Test public void safeAndContextualRecommendations() {
        assertTrue(check("SELinux",false).recommendation.contains("Enforcing"));
        assertTrue(check("Rotational storage",false).recommendation.contains("0 for flash"));
        assertTrue(check("Swappiness",false).recommendation.contains("not a universal"));
        assertNull(KernelGuide.find("Restore",false));
        assertNull(KernelGuide.find(null,false));
    }
}
