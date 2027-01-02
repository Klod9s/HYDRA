// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class VendorGpuReportTest {
    private static final String OLD = "/proc/gpufreq";
    private static final String NEW = "/proc/gpufreqv2";

    private static String row(String path, String node, String value) {
        return "GPU\t" + path + "\t" + node + "\t" + value + "\n";
    }

    private static String sample(String path, String node, String... lines) {
        StringBuilder out = new StringBuilder(row(path, "interface", "mediatek_proc"))
                .append(row(path, node + "_present", "yes"));
        for (int i = 0; i < lines.length; i++)
            out.append(row(path, node + "_line_" + (i + 1), lines[i]));
        return out.toString();
    }

    @Test public void legacyAndV2TablesNeverShareIndexOrUnitAssumptions() {
        HardwareSnapshot snapshot = HardwareSnapshot.parse(
                sample(OLD,"gpufreq_opp_dump","[0] freq = 900000, volt = 87500, idx = 0"),
                sample(NEW,"gpu_working_opp_table","[02] freq: 540000, volt: 70000, vsram: 75000"),
                sample(NEW,"gpu_signed_opp_table","[02*] freq: 620000, volt: 80000"),
                row("/sys/devices/platform/13000000.mali","interface","mali_hints")
                        + row("/sys/devices/platform/13000000.mali","hint_max_freq","7"));
        String report = VendorGpuReport.export(snapshot);
        assertTrue(report.contains("Operating points: raw sample (unit unknown)  #0=900000"));
        assertTrue(report.contains("Working points: raw sample (unit unknown)  #2=540000"));
        assertTrue(report.contains("Signed reference only: raw sample (unit unknown)  #2=620000"));
        assertTrue(report.contains("Maximum: 7"));
        assertNull(GpuAdapterCatalog.inspect(snapshot).preferred);
    }

    @Test public void ambiguousSamplesDoNotProducePartialMappings() {
        for (String invalid : new String[]{"[01] freq: 600 MHz","[02] freq: 800000",
                "[02] freq: 0 MHz","[02] freq: 99999999999 MHz","[02] freq: 50 GHz",
                "[02*] freq: 900 MHz","[02] freq: 800 MHz; extra","unknown"}) {
            String report = VendorGpuReport.export(HardwareSnapshot.parse(sample(NEW,
                    "gpu_working_opp_table","[01] freq: 500 MHz",invalid)));
            assertTrue(invalid,report.contains("unrecognized"));
            assertFalse(report.contains("#1="));
        }
        assertTrue(VendorGpuReport.export(HardwareSnapshot.parse(sample(OLD,"gpufreq_opp_dump")))
                .contains("present, no sample"));
        assertEquals("",VendorGpuReport.export(null));
    }

    @Test public void randomizedSamplesPreserveIndexAndExplicitUnits() {
        Random random = new Random(6895);
        for (int trial = 0; trial < 2000; trial++) {
            int index = 1 + random.nextInt(200);
            int mhz = 100 + random.nextInt(1400);
            String[] values = {mhz+" MHz", (mhz*1000)+"kHz", (mhz*1000000)+" Hz"};
            String a = "["+index+"] freq: "+values[random.nextInt(3)]+", volt: 70000";
            String b = "[0] freq: 700 MHz";
            boolean reverse = random.nextBoolean();
            boolean modern = random.nextBoolean();
            HardwareSnapshot snapshot = HardwareSnapshot.parse(sample(modern ? NEW : OLD,
                    modern ? "gpu_working_opp_table" : "gpufreq_opp_dump", reverse ? a : b, reverse ? b : a));
            String report = VendorGpuReport.export(snapshot);
            assertTrue(report,report.contains("#0=700000000  #"+index+"="+(mhz*1000000)));
            assertNull(GpuAdapterCatalog.inspect(snapshot).preferred);
        }
    }
}
