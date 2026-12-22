// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import org.junit.Test;
import static org.junit.Assert.*;

public class ExtraControlsTest {
    private HardwareSnapshot state(String id,String value,String choices){
        String prefix="EXTRA\t"+ExtraControls.BASE+"/"+id+"\t";
        return HardwareSnapshot.parse(prefix+"value\t"+value+"\n"+prefix+"writable\tyes\n"+
                (choices==null?"":prefix+"choices\t"+choices+"\n"));
    }
    @Test public void extrasReadIsIsolatedAndIncludedInFullDiagnostics(){
        HardwareSnapshot before=HardwareSnapshot.parse("CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_min_freq\t100\n");
        HardwareSnapshot after=before.loadedPage(HardwareSnapshot.Page.EXTRAS,state("window","1",null));
        assertSame(before.cpu,after.cpu);assertSame(before.scheduling,after.scheduling);
        assertEquals(1,after.extras.size());assertTrue(after.loaded(HardwareSnapshot.Page.EXTRAS));
        assertEquals("1",ExtraControls.current(ExtraControls.observed(after,ExtraControls.find("window"))));
        assertTrue(HardwarePresentation.diagnostic(after).contains("[EXTRAS]"));
        assertTrue(after.loadedPage(HardwareSnapshot.Page.EXTRAS,HardwareSnapshot.parse("")).extras.isEmpty());
    }
    @Test public void tcpOnlyUsesLiveAdvertisedNamesAndStaleGuard(){
        ExtraControls.Spec spec=ExtraControls.find("tcp");
        HardwareSnapshot.Device node=ExtraControls.observed(state("tcp","cubic","cubic reno bbr"),spec);
        assertNotNull(ExtraControls.guardedWrite(spec,node,"cubic","bbr"));
        assertNull(ExtraControls.guardedWrite(spec,node,"reno","bbr"));
        assertNull(ExtraControls.guardedWrite(spec,node,"cubic","unknown"));
        assertNull(ExtraControls.guardedWrite(spec,node,"cubic","bbr;reboot"));
    }
    @Test public void binaryPreservesKernelEncodingAndReadOnlyCannotWrite(){
        ExtraControls.Spec spec=ExtraControls.find("workqueue");
        HardwareSnapshot.Device node=ExtraControls.observed(state("workqueue","Y",null),spec);
        assertEquals("N",ExtraControls.toggled(spec,"Y",false));
        assertNotNull(ExtraControls.guardedWrite(spec,node,"Y","N"));
        assertNull(ExtraControls.guardedWrite(spec,node,"Y","0"));
        spec=ExtraControls.find("fsync");
        node=ExtraControls.observed(state("fsync","1",null),spec);
        assertNull(ExtraControls.guardedWrite(spec,node,"1","0"));
    }
    @Test public void selinuxAndDozeAreExactRuntimeOperations(){
        ExtraControls.Spec spec=ExtraControls.find("selinux");
        HardwareSnapshot.Device node=ExtraControls.observed(state("selinux","1",null),spec);
        assertTrue(ExtraControls.guardedWrite(spec,node,"1","0").endsWith("/system/bin/setenforce 0"));
        spec=ExtraControls.find("doze_light");
        node=ExtraControls.observed(state("doze_light","1",null),spec);
        assertTrue(ExtraControls.guardedWrite(spec,node,"1","0").endsWith("deviceidle disable light"));
    }
    @Test public void chargeLimitBoundedAndUnsupportedValuesReadOnly(){
        ExtraControls.Spec spec=ExtraControls.find("charge_end");
        HardwareSnapshot.Device node=ExtraControls.observed(state("charge_end","100",null),spec);
        assertNotNull(ExtraControls.guardedWrite(spec,node,"100","80"));
        assertNull(ExtraControls.guardedWrite(spec,node,"100","101"));
        assertNull(ExtraControls.guardedWrite(spec,node,"100","0"));
    }

    @Test public void signedSoundValuesAreRestrictedToKnownScalarRange(){
        ExtraControls.Spec spec=ExtraControls.find("speaker_gain");
        HardwareSnapshot.Device node=ExtraControls.observed(state("speaker_gain","0",null),spec);
        assertNotNull(ExtraControls.guardedWrite(spec,node,"0","-5"));
        assertNull(ExtraControls.guardedWrite(spec,node,"0","21"));
        assertNull(ExtraControls.guardedWrite(spec,node,"0","0;reboot"));
    }
    @Test public void klapseChoiceUsesKnownDriverMode(){
        ExtraControls.Spec spec=ExtraControls.find("klapse_mode");
        HardwareSnapshot.Device node=ExtraControls.observed(state("klapse_mode","0",null),spec);
        assertNotNull(ExtraControls.guardedWrite(spec,node,"0","2"));
        assertNull(ExtraControls.guardedWrite(spec,node,"0","3"));
        assertEquals("Brightness-based",ExtraControls.display(spec,"2"));
    }
    @Test public void extraProfileKeysAreBoundedAndRuntimeSecurityIsExcluded(){
        String base=ExtraControls.BASE+"/";
        assertTrue(com.hydra.kernelmanager.profiles.TuningProfile.valid(base+"window","1"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.manualOnlyKey(base+"window"));
        assertTrue(com.hydra.kernelmanager.profiles.TuningProfile.bootOnlyKey(base+"charge_end"));
        assertTrue(ExtraControls.automaticKey(base+"tcp"));
        assertFalse(ExtraControls.automaticKey(base+"selinux"));
        assertFalse(ExtraControls.automaticKey(base+"doze_light"));
        assertFalse(ExtraControls.automaticKey(base+"tx_wlan0"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(base+"selinux","0"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(base+"fsync","0"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(base+"tcp","bbr;reboot"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(base+"charge_end","101"));
        assertFalse(com.hydra.kernelmanager.profiles.TuningProfile.valid(base+"unknown","1"));
    }
    @Test public void extrasProfileRoundTripAndPlannerUseCatalogValues(){
        String key=ExtraControls.BASE+"/window";
        HardwareSnapshot snapshot=HardwareSnapshot.parse("").loadedPage(HardwareSnapshot.Page.EXTRAS,state("window","1",null));
        assertEquals("1",com.hydra.kernelmanager.root.RootController.batchValue(snapshot,key));
        assertEquals("1",com.hydra.kernelmanager.root.ProfilePlanner.capture(snapshot).get(key));
    }
    @Test public void targetedExtrasRefreshPreservesOtherControlsAndDropsMissingTarget(){
        HardwareSnapshot before=state("window","1",null).loadedPage(HardwareSnapshot.Page.EXTRAS,
                HardwareSnapshot.parse("EXTRA\t/hydra/extras/window\tvalue\t1\nEXTRA\t/hydra/extras/sack\tvalue\t1\n"));
        HardwareSnapshot after=before.refreshed(state("window","0",null),"EXTRA",ExtraControls.BASE+"/window");
        assertEquals("0",ExtraControls.current(ExtraControls.observed(after,ExtraControls.find("window"))));
        assertEquals("1",ExtraControls.current(ExtraControls.observed(after,ExtraControls.find("sack"))));
        assertEquals(before.pageReadMillis,after.pageReadMillis);
        assertNull(ExtraControls.observed(after.refreshed(HardwareSnapshot.parse(""),"EXTRA",ExtraControls.BASE+"/window"),ExtraControls.find("window")));
        assertEquals(1,ExtraControls.discovery(ExtraControls.find("window")).length);
        assertFalse(ExtraControls.discovery(ExtraControls.find("window"))[0].contains("tcp_sack"));
    }

    @Test public void kgslIdleIsBoundedAndAutomatable(){
        ExtraControls.Spec spec=ExtraControls.find("kgsl_idle");
        HardwareSnapshot.Device d=ExtraControls.observed(state("kgsl_idle","80",null),spec);
        assertTrue(ExtraControls.editable(spec,d));
        assertTrue(ExtraControls.automaticKey(ExtraControls.BASE+"/kgsl_idle"));
        assertFalse(ExtraControls.valid(spec,d,"0"));
        assertFalse(ExtraControls.valid(spec,d,"1001"));
        assertNull(ExtraControls.guardedWrite(spec,d,"70","90"));
        assertTrue(ExtraControls.guardedWrite(spec,d,"80","90").contains("/sys/class/kgsl/kgsl-3d0/idle_timer"));
    }
    @Test public void verifiedDisplayVibrationAndGestureKeysCanEnterBothModes(){
        for(String id:new String[]{"kgsl_idle","kcal_red","klapse_target_r","vib_amp","s2s","dt2w","workqueue","ksm","tcp"}){
            String key=ExtraControls.BASE+"/"+id;
            assertTrue(ExtraControls.automaticKey(key));
            assertTrue(ExtraControls.bootKey(key));
        }
        assertFalse(ExtraControls.bootKey(ExtraControls.BASE+"/selinux"));
        assertFalse(ExtraControls.bootKey(ExtraControls.BASE+"/unknown"));
    }
}
