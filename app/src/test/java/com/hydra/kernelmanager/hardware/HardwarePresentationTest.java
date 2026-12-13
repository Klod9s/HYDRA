// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import org.junit.Test;
import static org.junit.Assert.*;

public class HardwarePresentationTest {
    @Test public void unitsAreExplicitAndMissingValuesStayMissing() {
        assertEquals("441.6 MHz", HardwarePresentation.frequency("441600", 1000));
        assertEquals("2016 MHz", HardwarePresentation.frequency("2016000", 1000));
        assertEquals("264 MHz", HardwarePresentation.frequency("264000000", 1000000));
        assertEquals("0 MHz", HardwarePresentation.frequency("0", 1000000));
        assertEquals("Unavailable", HardwarePresentation.frequency("Unavailable", 1000));
        assertEquals("Unavailable", HardwarePresentation.frequency("-1", 1000));
        assertEquals("1150, 644, 264 MHz", HardwarePresentation.frequencyList("1150000000 644000000 264000000", 1000000));
        assertEquals("1.00 GiB", HardwarePresentation.memoryKiB("1048576 kB"));
        assertEquals("0.00 GiB", HardwarePresentation.memoryKiB("0 kB"));
        assertEquals("Unavailable", HardwarePresentation.memoryKiB("123"));
        assertEquals("1.00 GiB", HardwarePresentation.bytes("1073741824"));
    }

    @Test public void distinguishesBusMonitorAndActualCpuSteps() {
        HardwareSnapshot snapshot = HardwareSnapshot.parse(
            "CPU\t/sys/policy7\tcpuinfo_max_freq\t3206400\n" +
            "CPU\t/sys/policy7\tscaling_available_frequencies\t2956800 480000 2956800 bad -1\n" +
            "GPU\t/sys/class/kgsl/kgsl-3d0\tinterface\tkgsl\n" +
            "GPU\t/sys/class/devfreq/kgsl-busmon\tgovernor\tgpubw_mon\n");
        assertEquals(java.util.Arrays.asList(480000L, 2956800L),
                HardwarePresentation.availableCpuSteps(snapshot.cpu.get(0)));
        assertFalse(HardwarePresentation.isGpuBandwidthMonitor(snapshot.gpu.get(0)));
        assertTrue(HardwarePresentation.isGpuBandwidthMonitor(snapshot.gpu.get(1)));
        assertTrue(HardwarePresentation.diagnostic(snapshot).contains("gpubw_mon"));
        assertTrue(HardwarePresentation.availableCpuSteps(
                HardwareSnapshot.parse("CPU\t/sys/policy0\tinterface\tcpufreq\n").cpu.get(0)).isEmpty());
    }

    @Test public void reportDistinguishesReadabilityFromAdvisoryWriteAccess(){
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "CPU\t/sys/policy0\tscaling_min_freq\tUnavailable\n"+
                "CPU\t/sys/policy0\tscaling_min_freq_writable\tno\n"+
                "CPU\t/sys/policy0\tscaling_max_freq\t2000000\n"+
                "CPU\t/sys/policy0\tscaling_max_freq_writable\tyes\n");
        String report=HardwarePresentation.diagnostic(snapshot);
        assertTrue(report.contains("[KNOWN CONTROL ACCESS SUMMARY]"));
        assertTrue(report.contains("scaling_min_freq: value missing or unreadable; write probe not passed"));
        assertTrue(report.contains("scaling_max_freq: write probe passed"));
    }

    @Test public void groupsRelatedPathsWithoutMergingUnrelatedDevices() {
        HardwareSnapshot data = HardwareSnapshot.parse(
            "GPU\t/sys/class/kgsl/kgsl-3d0\tinterface\tkgsl\n" +
            "GPU\t/sys/class/kgsl/kgsl-3d0/devfreq\tgovernor\tmsm-adreno-tz\n" +
            "GPU\t/sys/class/devfreq/mali\tinterface\tdevfreq\n");
        assertEquals(2, HardwarePresentation.group(data.gpu, "/devfreq").size());
        assertEquals(2, HardwarePresentation.group(data.gpu, "/devfreq").get("/sys/class/kgsl/kgsl-3d0").size());
        assertTrue(HardwarePresentation.diagnostic(data).contains("governor: msm-adreno-tz"));
        assertTrue(HardwarePresentation.diagnostic(data).contains("[STORAGE]"));
    }
}
