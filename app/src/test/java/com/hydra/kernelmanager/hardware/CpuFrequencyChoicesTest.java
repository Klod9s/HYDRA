// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import com.hydra.kernelmanager.root.CpuLimitTransaction.Limit;
import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class CpuFrequencyChoicesTest {
    private HardwareSnapshot.Device policy(String path, String table, String min, String max) {
        return HardwareSnapshot.parse(
                "CPU\t" + path + "\tcpuinfo_min_freq\t480000\n" +
                "CPU\t" + path + "\tcpuinfo_max_freq\t3206400\n" +
                "CPU\t" + path + "\tscaling_min_freq\t" + min + "\n" +
                "CPU\t" + path + "\tscaling_max_freq\t" + max + "\n" +
                "CPU\t" + path + "\tscaling_available_frequencies\t" + table + "\n"
        ).cpu.get(0);
    }

    @Test public void limitsUseActualStepsAndOppositeBound() {
        HardwareSnapshot.Device d = policy("/sys/devices/system/cpu/cpufreq/policy7",
                "2956800 2054400 633600 480000 633600 787200", "633600", "2054400");
        CpuFrequencyChoices min = CpuFrequencyChoices.from(d, Limit.MIN);
        CpuFrequencyChoices max = CpuFrequencyChoices.from(d, Limit.MAX);
        assertEquals(7, min.policy);
        assertEquals(633600L, min.current);
        assertEquals(2054400L, max.current);
        assertEquals(Arrays.asList(480000L, 633600L, 787200L, 2054400L), min.values);
        assertEquals(Arrays.asList(633600L, 787200L, 2054400L, 2956800L), max.values);
        assertFalse(max.values.contains(3206400L));
    }

    @Test public void rejectsUnsupportedPathsAndMissingTable() {
        assertTrue(CpuFrequencyChoices.from(policy("/sys/other/policy7",
                "480000 633600 2054400", "633600", "2054400"), Limit.MAX).values.isEmpty());
        assertTrue(CpuFrequencyChoices.from(policy("/sys/devices/system/cpu/cpufreq/policy7",
                "", "633600", "2054400"), Limit.MAX).values.isEmpty());
        assertTrue(CpuFrequencyChoices.from(policy("/sys/devices/system/cpu/cpufreq/policy7",
                "480000 633600 2956800", "633600", "3300000"), Limit.MAX).values.isEmpty());
    }

    @Test public void ignoresOutOfHardwareRangeAndMalformedSteps() {
        HardwareSnapshot.Device d = policy("/sys/devices/system/cpu/cpufreq/policy0",
                "bad -1 100 480000 633600 2054400 2956800 4000000",
                "633600", "2054400");
        assertEquals(Arrays.asList(633600L, 2054400L, 2956800L),
                CpuFrequencyChoices.from(d, Limit.MAX).values);
    }
    @Test public void unlistedEffectiveMaximumIsObservationNotChoice(){
        HardwareSnapshot.Device d=policy("/sys/devices/system/cpu/cpufreq/policy7",
                "480000 633600 2054400 2956800","633600","3168000");
        CpuFrequencyChoices max=CpuFrequencyChoices.from(d,Limit.MAX);
        assertEquals(3168000L,max.current);
        assertTrue(max.values.contains(2054400L));
        assertFalse(max.values.contains(3168000L));
        assertTrue(CpuFrequencyChoices.from(d,Limit.MIN).values.contains(2054400L));
        assertFalse(CpuFrequencyChoices.from(d,Limit.MIN,3168000L).values.contains(2054400L));
    }

    @Test public void boostFrequenciesFollowBothLiveStates(){
        String path="/sys/devices/system/cpu/cpufreq/policy7";
        String raw="CPU\t"+path+"\tcpuinfo_min_freq\t480000\n"+
                "CPU\t"+path+"\tcpuinfo_max_freq\t3206400\n"+
                "CPU\t"+path+"\tscaling_min_freq\t633600\n"+
                "CPU\t"+path+"\tscaling_max_freq\t3168000\n"+
                "CPU\t"+path+"\tscaling_available_frequencies\t480000 633600 2054400 2956800\n"+
                "CPU\t"+path+"\tscaling_boost_frequencies\t3014400 3168000 3206400 3168000\n";
        int index=0;
        for(String[] states:new String[][]{{"1","1"},{"1","Absent"},{"Absent","1"},{"1","0"},{"0","1"},{"Unavailable","1"},{"1","Unavailable"},{"Absent","Absent"}}){
            HardwareSnapshot.Device d=HardwareSnapshot.parse(raw+"CPU\t"+path+"\tboost\t"+states[0]+"\n"+
                    "CPU\t"+path+"\tglobal_boost\t"+states[1]+"\n").cpu.get(0);
            CpuFrequencyChoices c=CpuFrequencyChoices.from(d,Limit.MAX);
            boolean enabled=index++<3;
            assertEquals(enabled,CpuBoost.enabled(states[0],states[1]));
            assertEquals(3168000L,c.current);
            assertEquals(enabled,c.values.contains(3168000L));
            assertEquals(enabled,c.values.contains(3206400L));
            assertEquals(enabled?6:3,c.values.size());
            assertTrue(c.values.contains(2956800L));
            assertTrue(CpuBoost.boostOnlyStep(d,3168000L));
            assertFalse(CpuBoost.boostOnlyStep(d,2956800L));
        }
    }


    @Test public void boostSwitchesRequireVerifiedWritableStandardNodes(){
        String path=CpuBoost.ROOT+"/policy7";
        String raw="CPU\t"+path+"\tboost\t1\nCPU\t"+path+"\tboost_writable\tyes\n"+
                "CPU\t"+path+"\tglobal_boost\t0\nCPU\t"+path+"\tglobal_boost_writable\tno\n"+
                "CPU\t"+path+"\tscaling_available_frequencies\t480000 2054400\n"+
                "CPU\t"+path+"\tscaling_boost_frequencies\t3206400\n"+
                "CPU\t"+path+"\tscaling_min_freq\t480000\nCPU\t"+path+"\tscaling_max_freq\t2054400\n";
        HardwareSnapshot d=HardwareSnapshot.parse(raw);
        assertTrue(CpuBoost.writableSwitch(d,path+"/boost"));
        assertFalse(CpuBoost.writableSwitch(d,CpuBoost.ROOT+"/boost"));
        assertFalse(CpuBoost.switchPath(path+"/walt/boost"));
        assertTrue(CpuBoost.safeDisable(d,path+"/boost"));
        assertFalse(CpuBoost.safeDisable(HardwareSnapshot.parse(raw.replace("scaling_max_freq\t2054400","scaling_max_freq\t3206400")),path+"/boost"));
        assertFalse(CpuBoost.writableSwitch(HardwareSnapshot.parse(raw.replace("boost_writable\tyes","boost_writable\tno")),path+"/boost"));
    }

    private static String boostPolicy(int id,String policy,String global,String globalWritable,String maximum){
        String p="CPU\t"+CpuBoost.ROOT+"/policy"+id+"\t";
        return p+"interface\tcpufreq\n"+p+"boost\t"+policy+"\n"+
                p+"boost_writable\t"+("Absent".equals(policy)?"no":"yes")+"\n"+
                p+"global_boost\t"+global+"\n"+p+"global_boost_writable\t"+globalWritable+"\n"+
                p+"cpuinfo_min_freq\t480000\n"+p+"cpuinfo_max_freq\t3206400\n"+
                p+"scaling_available_frequencies\t480000 2054400\n"+
                p+"scaling_boost_frequencies\t3206400\n"+
                p+"scaling_min_freq\t480000\n"+p+"scaling_max_freq\t"+maximum+"\n";
    }
    @Test public void globalOnlyBoostWorksWithoutPerPolicySwitchesOrHotplugMetadata(){
        String global=CpuBoost.ROOT+"/boost";
        HardwareSnapshot s=HardwareSnapshot.parse(boostPolicy(0,"Absent","1","yes","2054400")+
                boostPolicy(7,"Absent","1","yes","2054400"));
        assertEquals("1",CpuBoost.switchValue(s,global));
        assertTrue(CpuBoost.writableSwitch(s,global));
        assertFalse(CpuBoost.writableSwitch(s,CpuBoost.ROOT+"/policy7/boost"));
        assertTrue(CpuBoost.safeDisable(s,global));
        for(HardwareSnapshot.Device policy:s.cpu)
            assertTrue(CpuFrequencyChoices.from(policy,Limit.MAX).values.contains(3206400L));
    }
    @Test public void globalDisableChecksEveryPolicyAndRejectsInconsistentMetadata(){
        String global=CpuBoost.ROOT+"/boost";
        String p0=boostPolicy(0,"Absent","1","yes","2054400");
        HardwareSnapshot s=HardwareSnapshot.parse(p0+boostPolicy(7,"1","1","yes","3206400"));
        assertTrue(CpuBoost.writableSwitch(s,global));
        assertFalse(CpuBoost.safeDisable(s,global));
        assertFalse(CpuBoost.safeDisable(s,CpuBoost.ROOT+"/policy7/boost"));
        assertFalse(CpuBoost.writableSwitch(HardwareSnapshot.parse(p0+boostPolicy(7,"1","0","yes","2054400")),global));
        assertFalse(CpuBoost.writableSwitch(HardwareSnapshot.parse(p0+boostPolicy(7,"1","1","no","2054400")),global));
        assertFalse(CpuBoost.writableSwitch(HardwareSnapshot.parse(p0+boostPolicy(7,"1","Unavailable","no","2054400")),global));
    }
    @Test public void globalRefreshReplacesBoostDataForAllPoliciesAndPreservesOtherPages(){
        HardwareSnapshot before=HardwareSnapshot.parse(boostPolicy(0,"Absent","1","yes","2054400")+
                boostPolicy(7,"1","1","yes","2054400")+"MEM\t/proc/sys/vm\tswappiness\t60\n");
        HardwareSnapshot fresh=HardwareSnapshot.parse(boostPolicy(0,"Absent","0","yes","2054400")+
                boostPolicy(7,"1","0","yes","2054400"));
        HardwareSnapshot after=before.loadedPage(HardwareSnapshot.Page.GOVERNOR,fresh);
        assertEquals("0",CpuBoost.switchValue(after,CpuBoost.ROOT+"/boost"));
        assertSame(before.memory,after.memory);
        for(HardwareSnapshot.Device policy:after.cpu)
            assertFalse(CpuFrequencyChoices.from(policy,Limit.MAX).values.contains(3206400L));
    }

    @Test public void globalDisablePlansOnlyNecessaryDownwardCaps(){
        HardwareSnapshot s=HardwareSnapshot.parse(boostPolicy(0,"Absent","1","yes","2054400")+
                boostPolicy(7,"1","1","yes","3206400"));
        java.util.Map<String,Long> caps=CpuBoost.globalDisableCaps(s);
        assertNotNull(caps);assertEquals(1,caps.size());
        assertEquals(Long.valueOf(2054400),caps.get(CpuBoost.ROOT+"/policy7"));
        assertNull(CpuBoost.globalDisableCaps(HardwareSnapshot.parse(boostPolicy(7,"1","1","yes","3206400")
                .replace("scaling_min_freq\t480000","scaling_min_freq\t3206400"))));
        assertNull(CpuBoost.globalDisableCaps(HardwareSnapshot.parse(boostPolicy(7,"1","1","yes","3206400")
                .replace("boost_writable\tyes","boost_writable\tno"))));
    }

    @Test public void emptyBoostTableAndUnlistedEffectiveMinDoNotBlockOrdinaryCap(){
        String raw=boostPolicy(0,"Absent","1","yes","2054400")
                .replace("scaling_boost_frequencies\t3206400","scaling_boost_frequencies\tNone")
                .replace("scaling_min_freq\t480000","scaling_min_freq\t633600");
        HardwareSnapshot s=HardwareSnapshot.parse(raw+boostPolicy(7,"1","1","yes","3206400"));
        CpuBoost.DisablePlan plan=CpuBoost.planGlobalDisable(s);
        assertNull(plan.error);assertEquals(Long.valueOf(2054400),plan.caps.get(CpuBoost.ROOT+"/policy7"));
        assertTrue(CpuBoost.safeDisable(s,CpuBoost.ROOT+"/policy0/boost"));
        CpuBoost.DisablePlan bad=CpuBoost.planGlobalDisable(HardwareSnapshot.parse(raw.replace("scaling_boost_frequencies\tNone","scaling_boost_frequencies\tUnavailable")));
        assertNotNull(bad.error);assertTrue(bad.error.contains("policy0"));
    }
}
