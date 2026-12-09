// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ProfilePlannerTest {
    private static final String VM="/proc/sys/vm";
    private static final String SWAP=VM+"/swappiness";
    private static HardwareSnapshot memory() {
        return HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.MEMORY,HardwareSnapshot.parse(
                "MEM\t"+VM+"\tswappiness\t60\n"+
                "MEM\t"+VM+"\tswappiness_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_ratio\t20\n"+
                "MEM\t"+VM+"\tdirty_background_ratio\t10\n"+
                "MEM\t"+VM+"\tdirty_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_background_bytes\t0\n"+
                "MEM\t"+VM+"\tdirty_ratio_writable\tyes\n"+
                "MEM\t"+VM+"\tdirty_background_ratio_writable\tyes\n"));
    }
    @Test public void capturesOnlyLoadedEligibleValues() {
        assertTrue(ProfilePlanner.capture(HardwareSnapshot.empty()).isEmpty());
        Map<String,String> values=ProfilePlanner.capture(memory());
        assertEquals("60",values.get(SWAP));
        assertEquals(3,values.size());
    }
    @Test public void launchRequiresAllSettingsAndTheirCompanions() {
        Map<String,String> values=new LinkedHashMap<>();
        values.put(SWAP,"60");
        values.put(VM+"/dirty_ratio","20");
        TuningProfile p=TuningProfile.create("Game","onyx",values);
        Map<String,String> expected=ProfilePlanner.launchExpected(memory(),p);
        assertNotNull(expected);
        assertEquals("60",expected.get(SWAP));
        assertEquals("20",expected.get(VM+"/dirty_ratio"));
        assertEquals("10",expected.get(VM+"/dirty_background_ratio"));
        assertEquals("0",expected.get(VM+"/dirty_bytes"));
        assertEquals("0",expected.get(VM+"/dirty_background_bytes"));
        values.put(SWAP,"100");
        assertNull(ProfilePlanner.launchExpected(memory(),TuningProfile.create("Game","onyx",values)));
        assertNull(ProfilePlanner.launchExpected(HardwareSnapshot.empty(),p));
    }
    @Test public void captureRespectsExplicitCategorySelection() {
        HardwareSnapshot snapshot=memory();
        assertEquals(3,ProfilePlanner.capture(snapshot,EnumSet.of(HardwareSnapshot.Page.MEMORY)).size());
        assertTrue(ProfilePlanner.capture(snapshot,EnumSet.of(HardwareSnapshot.Page.CPU)).isEmpty());
        assertTrue(ProfilePlanner.capture(snapshot,EnumSet.noneOf(HardwareSnapshot.Page.class)).isEmpty());
    }
    @Test public void distinguishesChangesAlreadySetAndBlocked() {
        Map<String,String> values=new LinkedHashMap<>();
        values.put(SWAP,"100");
        values.put(VM+"/dirty_ratio","20");
        values.put(VM+"/dirty_background_ratio","30");
        values.put("/dev/cpuset/restricted/cpus","7");
        ProfilePlanner.Review r=ProfilePlanner.review(memory(),TuningProfile.create("Gaming","onyx",values));
        assertEquals(1,r.changes.size());
        assertEquals(SWAP,r.changes.get(0).key);
        assertEquals("100",r.changes.get(0).requested);
        assertEquals(Collections.singletonList(VM+"/dirty_ratio"),r.unchanged);
        assertEquals(2,r.blocked.size());
    }
}
