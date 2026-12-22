// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class CoreEditStateTest {
    private static HardwareSnapshot snapshot(boolean threeOnline){
        String p="SCHED\t"+CpuHotplugTransaction.INFO+"\t";
        return HardwareSnapshot.parse(p+"possible\t0-3\n"+p+"present\t0-3\n"
                +p+"online\t"+(threeOnline?"0-3":"0-2")+"\n"
                +p+"cpu3\t"+(threeOnline?"1":"0")+"\n"+p+"cpu3_writable\tyes\n");
    }
    private static final List<Integer> ALL=Arrays.asList(0,1,2,3),REDUCED=Arrays.asList(0,1,2);
    @Test public void draftIsStagedOnlyAndCanBeCancelledOrToggledBack(){
        CoreEditState draft=new CoreEditState();
        HardwareSnapshot original=snapshot(true);
        assertTrue(draft.stage(original,REDUCED));
        assertTrue(draft.hasDraft());assertEquals(1,draft.pendingCount(original));
        assertEquals(new TreeSet<>(REDUCED),draft.desired(original));
        assertEquals(ALL,CpuHotplugTransaction.inspect(original).online);
        assertFalse(draft.submit(original,ALL,false));
        draft.discard();assertFalse(draft.hasDraft());assertEquals(new TreeSet<>(ALL),draft.desired(original));
        assertTrue(draft.stage(original,REDUCED));assertTrue(draft.stage(original,ALL));assertFalse(draft.hasDraft());
        assertFalse(draft.stage(original,Arrays.asList(1,2,3)));
    }
    @Test public void restoreRequiresVerifiedApplyAndOriginalMask(){
        CoreEditState draft=new CoreEditState();
        HardwareSnapshot original=snapshot(true),changed=snapshot(false);
        assertTrue(draft.stage(original,REDUCED));
        assertFalse(draft.submit(original,ALL,true));
        assertTrue(draft.submit(original,REDUCED,false));
        draft.reconcile(original,true,true,false,"Working");
        assertTrue(draft.hasDraft());
        draft.reconcile(changed,true,false,false,"CPU hotplug / cores: APPLIED — 1/1 verified");
        assertFalse(draft.hasDraft());assertEquals(1,draft.restoreCount(changed));
        assertEquals(new TreeSet<>(ALL),draft.restoreTarget(changed));
        assertTrue(draft.submit(changed,ALL,true));
        draft.reconcile(original,true,false,false,"CPU hotplug / cores: APPLIED — 1/1 verified");
        assertEquals(0,draft.restoreCount(original));
    }
    @Test public void staleOrUncertainDraftFailsClosed(){
        CoreEditState draft=new CoreEditState();
        HardwareSnapshot original=snapshot(true),changed=snapshot(false);
        assertTrue(draft.stage(original,REDUCED));
        draft.reconcile(changed,true,false,false,"Externally changed");
        assertFalse(draft.hasDraft());
        assertFalse(draft.submit(changed,REDUCED,false));
        assertTrue(draft.stage(original,REDUCED));
        assertTrue(draft.submit(original,REDUCED,false));
        draft.reconcile(changed,true,false,false,"CPU hotplug / cores: UNCERTAIN");
        assertFalse(draft.hasDraft());assertEquals(0,draft.restoreCount(changed));
        assertTrue(draft.stage(original,REDUCED));
        draft.reconcile(original,true,false,true,"Automatic mode");
        assertFalse(draft.hasDraft());
    }
    @Test public void lostWriteSupportCannotLeaveAnInvisiblePendingDraft(){
        CoreEditState draft=new CoreEditState();
        HardwareSnapshot original=snapshot(true);
        assertTrue(draft.stage(original,REDUCED));
        HardwareSnapshot readOnly=original.withCoreProbe(HardwareSnapshot.parse(
                "SCHED\t"+CpuHotplugTransaction.INFO+"\tpossible\t0-3\n"
                +"SCHED\t"+CpuHotplugTransaction.INFO+"\tpresent\t0-3\n"
                +"SCHED\t"+CpuHotplugTransaction.INFO+"\tonline\t0-3\n"));
        draft.reconcile(readOnly,true,false,false,"Access changed");
        assertFalse(draft.hasDraft());assertEquals(0,draft.pendingCount(readOnly));
    }
    @Test public void optionalProbePreservesLoadedPagesAndOtherHardware(){
        HardwareSnapshot original=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,
                HardwareSnapshot.parse("CPU\t/sys/devices/system/cpu/cpufreq/policy0\tscaling_governor\tschedutil\n"));
        HardwareSnapshot merged=original.withCoreProbe(snapshot(true));
        assertSame(original.cpu,merged.cpu);
        assertEquals(original.pageReadMillis,merged.pageReadMillis);
        assertEquals(ALL,CpuHotplugTransaction.inspect(merged).online);
        HardwareSnapshot unsupported=merged.withCoreProbe(HardwareSnapshot.empty());
        assertNull(CpuHotplugTransaction.inspect(unsupported));
        assertNotNull(CpusetTransaction.find(unsupported,CpuHotplugTransaction.INFO));
        assertEquals(original.pageReadMillis,unsupported.pageReadMillis);
    }

    @Test public void rejectedRestoreRetainsVerifiedOriginalMask(){
        CoreEditState state=new CoreEditState();
        HardwareSnapshot original=snapshot(true),changed=snapshot(false);
        assertTrue(state.stage(original,REDUCED));
        assertTrue(state.submit(original,REDUCED,false));
        state.reconcile(changed,true,false,false,"CPU hotplug / cores: APPLIED — 1/1 verified");
        assertTrue(state.submit(changed,ALL,true));
        state.reconcile(changed,true,false,false,"CPU hotplug / cores: REJECTED — no write");
        assertEquals(new TreeSet<>(ALL),state.restoreTarget(changed));
        assertEquals(1,state.restoreCount(changed));
        assertTrue(state.submit(changed,ALL,true));
        state.reconcile(changed,true,false,false,"CPU hotplug / cores: UNCERTAIN");
        assertEquals(0,state.restoreCount(changed));
    }

    @Test public void bootRequiresAnAppliedManualMaskWithCurrentOwnership(){
        CoreEditState edits=new CoreEditState();
        HardwareSnapshot original=snapshot(true),reduced=snapshot(false);
        assertEquals("",edits.verifiedBootMask(reduced));
        assertTrue(edits.stage(original,REDUCED));
        assertTrue(edits.submit(original,REDUCED,false));
        assertEquals("",edits.verifiedBootMask(reduced));
        edits.reconcile(reduced,true,false,false,"CPU hotplug / cores: APPLIED");
        assertEquals("0-3|0-2",edits.verifiedBootMask(reduced));
        assertEquals("",edits.verifiedBootMask(original));
        edits.reconcile(original,true,false,false,"Vendor override");
        assertEquals("",edits.verifiedBootMask(reduced));
    }

    @Test public void finalBootCheckRejectsVendorReactivationOrMissingProbe(){
        String mask="0-3|0-2";
        RootSession.Result verified=new RootSession.Result(RootSession.Status.CONNECTED,"ok",snapshot(false));
        assertSame(verified,RootSession.checkedBootMask(verified,mask));
        for(HardwareSnapshot s:Arrays.asList(snapshot(true),HardwareSnapshot.empty())){
            RootSession.Result changed=new RootSession.Result(RootSession.Status.CONNECTED,"ok",s);
            assertNull(RootSession.checkedBootMask(changed,mask).snapshot);
        }
        assertNull(RootSession.checkedBootMask(verified,"0-7|0-2").snapshot);
    }
}
