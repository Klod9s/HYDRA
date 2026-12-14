// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class TuningProfileTest {
    private static final String CPU="/sys/devices/system/cpu/cpufreq/policy0/scaling_max_freq";
    private static final String MASK="/dev/cpuset/restricted/cpus";
    private static final String ADAPT="/sys/devices/system/cpu/cpufreq/policy0/walt/adaptive_low_freq";
    @Test public void deterministicRoundTripAndPages() {
        Map<String,String> values=new LinkedHashMap<>();
        values.put(CPU,"2016000"); values.put(MASK,"7"); values.put(ADAPT,"940000");
        TuningProfile p=TuningProfile.create("Gaming • test","onyx | 6.6",values);
        TuningProfile decoded=TuningProfile.decode(p.encode());
        assertEquals(p.id,decoded.id);
        assertEquals(p.name,decoded.name);
        assertEquals(p.device,decoded.device);
        assertEquals(values,decoded.values);
        assertEquals(p.encode(),decoded.encode());
        assertEquals(EnumSet.of(HardwareSnapshot.Page.CPU,HardwareSnapshot.Page.CPUSET,HardwareSnapshot.Page.GOVERNOR),decoded.pages());
        values.clear();
        assertEquals(3,p.values.size());
    }
    @Test public void storedEnvelopeAndLegacyPreferenceRoundTrip() {
        Map<String,String> values=new LinkedHashMap<>();
        values.put(CPU,"2016000"); values.put(MASK,"7");
        TuningProfile p=TuningProfile.create("Gaming & Battery","onyx | 6.6",values);
        String stored=p.encodeStored();
        assertFalse(stored.contains("\n"));
        assertFalse(stored.contains("\t"));
        assertEquals(p.encode(),TuningProfile.decodeStored(stored).encode());
        assertEquals(p.encode(),TuningProfile.decodeStored(p.encode()).encode());
        assertEquals(p.encode(),TuningProfile.decodeStored(p.encode().replace("\n","\r\n")).encode());
        assertEquals(p.encode(),TuningProfile.decodeStored(p.encode().replaceAll("\\s+"," ").trim()).encode());
    }
    @Test public void legacyWhitespaceRecoveryStillRejectsInvalidRecords() {
        TuningProfile p=TuningProfile.create("Gaming","onyx",Collections.singletonMap(CPU,"2016000"));
        String data=p.encode();
        String row=data.split("\n")[4];
        for (String bad:new String[]{
                data+row+"\n",
                data.replace(CPU,"/proc/sys/kernel/sched_boost"),
                data.replace("HYDRA-PROFILE-1","HYDRA-PROFILE-2"),
                "HYDRA-STORED-1:!",
                data+"garbage"}) {
            try { TuningProfile.decodeStored(bad); fail("Accepted invalid stored record"); }
            catch (IllegalArgumentException expected) {}
        }
    }
    @Test public void refusesUnknownTargetsAndShellInput() {
        assertFalse(TuningProfile.valid("/proc/sys/kernel/sched_boost","1"));
        assertFalse(TuningProfile.valid("/sys/block/zram0/disksize","4096"));
        assertFalse(TuningProfile.valid("/dev/cpuset/camera-daemon/cpus","0"));
        assertFalse(TuningProfile.valid(CPU,"1;id"));
        assertFalse(TuningProfile.valid(MASK,""));
        assertFalse(TuningProfile.valid(CPU,"-1"));
        assertTrue(TuningProfile.valid(ADAPT,"0"));
        assertTrue(TuningProfile.valid(MASK,"7"));
    }
    @Test public void refusesDuplicatesCorruptionAndUnknownVersion() {
        TuningProfile p=TuningProfile.create("Gaming","onyx",Collections.singletonMap(CPU,"2016000"));
        String data=p.encode();
        String last=data.split("\n")[4];
        for (String bad:new String[]{data+last+"\n",data.replace("HYDRA-PROFILE-1","HYDRA-PROFILE-2"),data.substring(0,data.length()-1),data+"garbage"}) {
            try { TuningProfile.decode(bad); fail("Accepted invalid data"); }
            catch(IllegalArgumentException expected) {}
        }
    }

    @Test public void expandedSettingsLimitPreservesStoredAndExchangeFormats(){
        java.util.Map<String,String> values=new java.util.LinkedHashMap<>();
        for(int i=0;i<TuningProfile.MAX_SETTINGS;i++)
            values.put("/sys/devices/system/cpu/cpufreq/policy"+i+"/scaling_max_freq","2000000");
        TuningProfile p=TuningProfile.create("Large","phone",values);
        assertEquals(256,p.values.size());
        assertEquals(values,TuningProfile.decode(p.encode()).values);
        assertEquals(values,TuningProfile.decodeStored(p.encodeStored()).values);
        values.put("/sys/devices/system/cpu/cpufreq/policy256/scaling_max_freq","2000000");
        try{TuningProfile.create("Overflow","phone",values);fail("Accepted too many settings");}
        catch(IllegalArgumentException expected){}
    }
}
