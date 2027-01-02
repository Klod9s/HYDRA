// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static com.hydra.kernelmanager.root.ManualGpuDiagnostics.Source.*;
import static org.junit.Assert.*;

public class ManualGpuDiagnosticsTest {
    @Rule public TemporaryFolder fixture=new TemporaryFolder();

    private String collect(ManualGpuDiagnostics.Source source, int index) throws Exception {
        org.junit.Assume.assumeTrue(new java.io.File("/bin/sh").canExecute());
        String command=source.command(index).replace(source.directory,".").replace("/system/bin/head","head");
        Process child=new ProcessBuilder("/bin/sh","-c",command).directory(fixture.getRoot())
                .redirectErrorStream(true).start();
        String report=new String(child.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        assertEquals(report,0,child.waitFor());
        assertTrue(report.length()<16384);
        return report;
    }

    private Path put(String name,String value) throws Exception {
        return Files.writeString(fixture.getRoot().toPath().resolve(name),value);
    }

    @Test public void tablesLargerThanNormalDiscoveryKeepLastRowAndStaySeparate() throws Exception {
        StringBuilder rows=new StringBuilder();
        for(int i=0;i<160;i++)rows.append("[").append(i).append("] freq: ").append(900000-i*1000).append(", volt: 80000\n");
        put("gpu_working_opp_table",rows.toString());
        put("gpu_signed_opp_table","[01*] freq: 812000");
        put("limit_table","[id] [name] [priority] [ceiling] [floor]\n0 thermal 5 3 2");
        String working=collect(V2,0);
        assertTrue(working.contains(rows));
        assertFalse(working.contains("[01*]"));
        assertTrue(collect(V2,1).contains("[01*]"));
        assertTrue(collect(V2,3).contains("thermal 5 3 2"));
        assertTrue(collect(V2,4).contains("[missing or inaccessible]"));
    }

    @Test public void byteCapsDoNotDropOtherFieldsOrExecuteData() throws Exception {
        String full="a".repeat(ManualGpuDiagnostics.TABLE_BYTES);
        put("gpufreq_opp_dump",full);
        assertFalse(collect(LEGACY,0).contains("truncated"));
        put("gpufreq_opp_dump",full+"Z");
        String over=collect(LEGACY,0);
        assertTrue(over.contains(full+"\n[truncated"));
        assertFalse(over.contains("Z"));
        put("custom_boost_gpu_freq","9".repeat(600));
        put("custom_upbound_gpu_freq","$(touch unexpected) %s");
        put("gpu_utilization","");
        put("fastdvfs_mode","enabled");
        String report=collect(GED,0);
        assertTrue(report.contains("[truncated at 512 bytes]"));
        assertTrue(report.contains("$(touch unexpected) %s"));
        assertFalse(Files.exists(fixture.getRoot().toPath().resolve("unexpected")));
        assertTrue(report.contains("[empty]"));
        assertTrue(report.contains("enabled"));
    }

    @Test public void allBatchesStayBelowTheRootTransportLimit() throws Exception {
        for(ManualGpuDiagnostics.Source source:values()){
            for(int i=0;i<source.count();i++){
                String command=source.command(i);
                String names=command.substring(command.indexOf("node in ")+8,command.indexOf("; do"));
                for(String node:names.split(" "))put(node,"x".repeat(16000));
                assertTrue(collect(source,i).contains("truncated"));
                assertFalse(command.contains(" > "));
                assertFalse(command.contains("chmod"));
            }
        }
    }
}
