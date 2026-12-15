// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;
import org.junit.Test;
import static org.junit.Assert.*;

public class ThermalProfilesTest {
    @Test public void numericVendorIdNeverBecomesWritable(){
        ThermalProfiles p=ThermalProfiles.from(HardwareSnapshot.parse("SCHED\t"+ThermalProfiles.XIAOMI+"\tsconfig\t0\n"));
        assertEquals("0",p.scenario);assertFalse(p.writable);assertFalse(p.canSelect("0"));
    }
    @Test public void onlyKnownAdvertisedNamedChoicesAllowed(){
        String prefix="SCHED\t"+ThermalProfiles.PLATFORM+"\t";
        ThermalProfiles p=ThermalProfiles.from(HardwareSnapshot.parse(prefix+"platform_profile\tbalanced\n"+
                prefix+"platform_profile_choices\tbalanced performance custom disabled\n"+
                prefix+"profile_writable\tyes\n"));
        assertTrue(p.canSelect("performance"));assertFalse(p.canSelect("balanced"));
        assertFalse(p.canSelect("custom"));assertFalse(p.canSelect("disabled"));assertFalse(p.canSelect("quiet"));
    }
    @Test public void missingOrUnknownCurrentProfileFailsClosed(){
        String prefix="SCHED\t"+ThermalProfiles.PLATFORM+"\t";
        ThermalProfiles p=ThermalProfiles.from(HardwareSnapshot.parse(prefix+"platform_profile\tcustom\n"+
                prefix+"platform_profile_choices\tbalanced performance custom\n"+
                prefix+"profile_writable\tyes\n"));
        assertFalse(p.writable);
    }
    @Test public void negativeVendorScenarioIsObservationOnly(){
        ThermalProfiles p=ThermalProfiles.from(HardwareSnapshot.parse("SCHED\t"+ThermalProfiles.XIAOMI+"\tsconfig\t-1\n"));
        assertEquals("-1",p.scenario);
        assertFalse(p.canSelect("-1"));
    }
}
