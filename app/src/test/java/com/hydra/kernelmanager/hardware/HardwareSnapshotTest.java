// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import org.junit.Test;
import static org.junit.Assert.*;

public class HardwareSnapshotTest {
    @Test public void parsesGroupsAndKeepsRawValues() {
        HardwareSnapshot snapshot = HardwareSnapshot.parse(
            "CPU\t/sys/policy0\trelated_cpus\t0 1 2\nCPU\t/sys/policy0\tscaling_max_freq\t2800000\n",
            "GPU\t/sys/kgsl\tgpuclk\t600000000\n",
            "MEM\t/proc/meminfo\tMemTotal\t8192 kB\nIO\t/sys/block/sda/queue\tscheduler\t[none] mq-deadline\n");
        assertEquals(1, snapshot.cpu.size());
        assertEquals("0 1 2", snapshot.cpu.get(0).value("related_cpus"));
        assertEquals("2800000", snapshot.cpu.get(0).value("scaling_max_freq"));
        assertEquals("600000000", snapshot.gpu.get(0).value("gpuclk"));
        assertEquals("8192 kB", snapshot.memory.get(0).value("MemTotal"));
        assertEquals("[none] mq-deadline", snapshot.storage.get(0).value("scheduler"));
    }

    @Test public void missingAndMalformedRowsAreNotInvented() {
        HardwareSnapshot snapshot = HardwareSnapshot.parse(
            "noise\nCPU\tbad\tkey\tvalue\nGPU\t/sys/gpu\tcur_freq\t\nCPU\t/sys/policy0\tinterface\tcpufreq\n");
        assertEquals(1, snapshot.cpu.size());
        assertEquals("Unavailable", snapshot.cpu.get(0).value("scaling_cur_freq"));
        assertTrue(snapshot.gpu.isEmpty());
        assertTrue(snapshot.storage.isEmpty());
    }

    @Test public void firstValueWinsAndSnapshotIsImmutable() {
        HardwareSnapshot snapshot = HardwareSnapshot.parse(
            "CPU\t/sys/policy0\tinterface\tcpufreq\nCPU\t/sys/policy0\tinterface\tother\n");
        assertEquals("cpufreq", snapshot.cpu.get(0).value("interface"));
        try {
            snapshot.cpu.get(0).fields.clear();
            fail("Snapshot fields must be immutable");
        } catch (UnsupportedOperationException expected) {}
    }
}
