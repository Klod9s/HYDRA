// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.Assert.*;

public class RootSessionTest {
    @Test public void verifiesUidAndReusesProcess() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        FakeShell shell = new FakeShell("0", false);
        try (RootSession session = new RootSession(() -> {
            starts.incrementAndGet();
            return shell;
        }, 1000, 1000)) {
            assertEquals(RootSession.Status.CONNECTED, session.connect().status);
            RootSession.Result first = session.test();
            assertEquals(RootSession.Status.CONNECTED, first.status);
            assertEquals("UID: 0\nKernel: 6.12-test", first.detail);
            assertEquals(RootSession.Status.CONNECTED, session.test().status);
            assertEquals(1, starts.get());
            assertEquals(5, shell.commands);
        }
        assertFalse(shell.isAlive());
    }

    @Test public void refusesNonRootShell() throws Exception {
        FakeShell shell = new FakeShell("2000", false);
        try (RootSession session = new RootSession(() -> shell, 1000, 1000)) {
            assertEquals(RootSession.Status.DENIED_OR_EXITED, session.connect().status);
            assertFalse(shell.isAlive());
            assertEquals(RootSession.Status.DISCONNECTED, session.test().status);
        }
    }

    @Test public void timeoutClosesAndAllowsFreshReconnect() throws Exception {
        FakeShell stalled = new FakeShell("0", true);
        FakeShell working = new FakeShell("0", false);
        AtomicInteger starts = new AtomicInteger();
        try (RootSession session = new RootSession(
                () -> starts.getAndIncrement() == 0 ? stalled : working, 250, 1000)) {
            assertEquals(RootSession.Status.TIMEOUT, session.connect().status);
            assertFalse(stalled.isAlive());
            assertEquals(RootSession.Status.DISCONNECTED, session.test().status);
            assertEquals(RootSession.Status.CONNECTED, session.connect().status);
            assertEquals(2, starts.get());
        }
    }

    @Test public void missingSuDoesNotCrash() {
        try (RootSession session = new RootSession(() -> {
            throw new IOException("su missing");
        }, 1000, 1000)) {
            assertEquals(RootSession.Status.UNAVAILABLE, session.connect().status);
        }
    }

    @Test public void disconnectAndDeadShellAreNotReused() throws Exception {
        FakeShell first = new FakeShell("0", false);
        FakeShell second = new FakeShell("0", false);
        AtomicInteger starts = new AtomicInteger();
        try (RootSession session = new RootSession(
                () -> starts.getAndIncrement() == 0 ? first : second, 1000, 1000)) {
            assertEquals(RootSession.Status.CONNECTED, session.connect().status);
            first.destroy();
            assertEquals(RootSession.Status.DISCONNECTED, session.test().status);
            assertEquals(RootSession.Status.CONNECTED, session.connect().status);
            session.close();
            assertFalse(second.isAlive());
            assertEquals(RootSession.Status.DISCONNECTED, session.test().status);
        }
    }

    @Test public void directWriteAcceptsTypedCpusetAndClampValues(){
        assertTrue(RootSession.validDirectWriteValue("/dev/cpuset/background/cpus","0-2,4"));
        assertTrue(RootSession.validDirectWriteValue("/dev/cpuctl/top-app/cpu.uclamp.min","25.00"));
        assertTrue(RootSession.validDirectWriteValue("/dev/cpuctl/top-app/cpu.uclamp.max","max"));
        assertTrue(RootSession.validDirectWriteValue("/sys/block/sda/queue/scheduler","mq-deadline"));
    }

    @Test public void directWriteRejectsUnsafeAndNoncanonicalValues(){
        assertFalse(RootSession.validDirectWriteValue("/dev/cpuset/background/cpus","4,0-2"));
        assertFalse(RootSession.validDirectWriteValue("/dev/cpuset/background/cpus","0-2;id"));
        assertFalse(RootSession.validDirectWriteValue("/dev/cpuctl/top-app/cpu.uclamp.min","101.00"));
        assertFalse(RootSession.validDirectWriteValue("/dev/cpuctl/top-app/cpu.uclamp.min","max"));
        assertFalse(RootSession.validDirectWriteValue("/sys/block/sda/queue/read_ahead_kb","25.00"));
        assertFalse(RootSession.validDirectWriteValue("/sys/block/sda/queue/scheduler","none\nother"));
        assertFalse(RootSession.validDirectWriteValue("/sys/../etc/other","1"));
    }

    @Test public void supportInventoryNeverStartsRootImplicitly(){
        AtomicInteger starts=new AtomicInteger();
        try(RootSession session=new RootSession(()->{starts.incrementAndGet();throw new IOException("unexpected start");},1000,1000)){
            assertEquals(RootSession.Status.DISCONNECTED,session.supportInventory().status);
            assertEquals(0,starts.get());
        }
    }

    @Test public void supportInventoryReusesRootAndReportsAllSections() throws Exception {
        FakeShell shell=new FakeShell("0",false);
        try(RootSession session=new RootSession(()->shell,1000,1000)){
            assertEquals(RootSession.Status.CONNECTED,session.connect().status);
            RootSession.Result report=session.supportInventory();
            assertEquals(RootSession.Status.CONNECTED,report.status);
            assertTrue(report.detail.contains("UID 0"));
            assertTrue(report.detail.contains("ro.soc.model: TestChip"));
            for(int i=0;i<SupportInventory.count();i++)
                assertTrue(report.detail.contains("["+SupportInventory.title(i)+"]"));
            assertTrue(report.detail.contains("read=yes write=no"));
            assertEquals(RootSession.Status.CONNECTED,session.test().status);
        }
    }

    @Test public void interruptedInventoryPreservesEarlierEvidence() throws Exception {
        FakeShell shell=new FakeShell("0",false);
        shell.failSupportAfter=1;
        try(RootSession session=new RootSession(()->shell,1000,1000)){
            assertEquals(RootSession.Status.CONNECTED,session.connect().status);
            RootSession.Result report=session.supportInventory();
            assertEquals(RootSession.Status.DENIED_OR_EXITED,report.status);
            assertTrue(report.detail.contains("ro.soc.model: TestChip"));
            assertTrue(report.detail.contains("read=yes write=no"));
            assertTrue(report.detail.contains("[Inventory interrupted]"));
            assertEquals(RootSession.Status.DISCONNECTED,session.test().status);
        }
    }

    @Test public void thermalInventoryReservesSpaceForLaterInterfaces() throws Exception {
        // Use a host shell only when available (Windows developers may lack /bin/sh).
        org.junit.Assume.assumeTrue(new java.io.File("/bin/sh").canExecute());
        java.nio.file.Path dir=java.nio.file.Files.createTempDirectory("hydra-thermal");
        try{
            for(int i=0;i<45;i++)java.nio.file.Files.createFile(dir.resolve("thermal_zone"+i));
            java.nio.file.Files.createFile(dir.resolve("cooling_device0"));
            java.nio.file.Files.createDirectory(dir.resolve("thermal_message"));
            java.nio.file.Files.createFile(dir.resolve("thermal_message/vendor node"));
            int group=0;
            while(group<SupportInventory.count() && !"Thermal".equals(SupportInventory.title(group)))group++;
            assertTrue(group<SupportInventory.count());
            String command=SupportInventory.command(group).replace("/sys/class/thermal/","./");
            Process process=new ProcessBuilder("/bin/sh","-c",command).directory(dir.toFile()).start();
            java.util.List<String> lines=new java.util.ArrayList<>();
            try(java.io.BufferedReader in=new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream()))){
                for(String line;(line=in.readLine())!=null;)lines.add(line);
            }
            assertEquals(0,process.waitFor());
            assertEquals(SupportInventory.LIMIT+1,lines.size());
            assertEquals(lines.size(),new java.util.HashSet<>(lines).size());
            assertTrue(lines.toString().contains("cooling_device0"));
            assertTrue(lines.toString().contains("thermal_message/vendor node"));
            assertEquals("[entry limit reached]",lines.get(lines.size()-1));
        }finally{
            try(java.util.stream.Stream<java.nio.file.Path> paths=java.nio.file.Files.walk(dir)){
                for(java.nio.file.Path path:paths.sorted(java.util.Comparator.reverseOrder()).toArray(java.nio.file.Path[]::new))
                    java.nio.file.Files.deleteIfExists(path);
            }
        }
    }

    @Test public void supportInventoryCommandsAreBoundedAndUseAccessProbesOnly(){
        assertEquals(40,SupportInventory.LIMIT);
        for(int i=0;i<SupportInventory.count();i++){
            String command=SupportInventory.command(i);
            assertTrue(command.contains("[entry limit reached]"));
            assertTrue(command.contains("[long path omitted]"));
            assertTrue(command.contains("[ -r "));
            assertTrue(command.contains("[ -w "));
            assertFalse(command.contains("cat "));
            assertFalse(command.contains(" > "));
            assertFalse(command.contains("setenforce"));
        }
    }

    @Test public void extendedGpuCollectionIsExplicitAndLimitedToDetectedInterfaces() throws Exception {
        FakeShell shell=new FakeShell("0",false);
        try(RootSession session=new RootSession(()->shell,1000,1000)){
            assertEquals(RootSession.Status.CONNECTED,session.connect().status);
            assertEquals(0,shell.gpuReads);
            assertTrue(session.supportInventory().detail.contains("/proc/gpufreqv2 [missing or inaccessible]"));
            assertEquals(0,shell.gpuReads);
            shell.gpuSources="V2\nGED\nUNRECOGNIZED";
            RootSession.Result report=session.supportInventory();
            assertEquals(RootSession.Status.CONNECTED,report.status);
            assertTrue(report.detail.contains("thermal ceiling=5"));
            assertEquals(ManualGpuDiagnostics.Source.V2.count()+ManualGpuDiagnostics.Source.GED.count(),shell.gpuReads);
            assertTrue(report.detail.contains("/proc/gpufreq [missing or inaccessible]"));
            assertFalse(com.hydra.kernelmanager.hardware.DiscoveryCommands.GPU.contains("limit_table"));
        }
    }

    private static final class FakeShell extends Process {
        private static final Pattern MARKER = Pattern.compile("__HYDRA_[a-f0-9]+__:");
        private final PipedInputStream input = new PipedInputStream(8192);
        private final PipedOutputStream output;
        private final ByteArrayOutputStream commandInput;
        private volatile boolean alive = true;
        int commands;
        int failSupportAfter=-1,supportSections,extraCommands;
        String extraReply;
        String gpuSources="";
        int gpuReads;

        FakeShell(String uid, boolean stall) throws IOException {
            output = new PipedOutputStream(input);
            commandInput = new ByteArrayOutputStream() {
                @Override public synchronized void flush() throws IOException {
                    String request = new String(toByteArray(), StandardCharsets.UTF_8);
                    reset();
                    if (request.isEmpty()) return;
                    commands++;
                    if (stall) return;
                    Matcher marker = MARKER.matcher(request);
                    if (!marker.find()) throw new IOException("missing marker");
                    String reply;
                    if (request.startsWith("id -u\n")) reply = uid;
                    else if (request.startsWith("uname -r\n")) reply = "6.12-test";
                    else if(request.startsWith(SupportInventory.PROPERTIES+"\n"))reply="ro.soc.model: TestChip";
                    else if(request.startsWith("n=0; extra=0; for pass in ")){
                        if(supportSections++==failSupportAfter)throw new IOException("support transport interrupted");
                        reply="/sys/example | file | read=yes write=no";
                    }
                    else if(request.startsWith(ManualGpuDiagnostics.probe()+"\n"))reply=gpuSources;
                    else if(request.startsWith("( export LC_ALL=C; for node in ")){
                        gpuReads++;
                        reply=request.contains("limit_table;")?"[limit_table]\nthermal ceiling=5":"driver data";
                    }
                    else if(extraReply!=null && request.contains("tcp_window_scaling") && !request.contains("tcp_sack")){
                        extraCommands++;reply=extraReply;
                    }
                    else throw new IOException("unexpected command");
                    output.write((reply + "\n\n" + marker.group() + "0\n").getBytes(StandardCharsets.UTF_8));
                    output.flush();
                }
            };
        }

        @Override public OutputStream getOutputStream() { return commandInput; }
        @Override public InputStream getInputStream() { return input; }
        @Override public InputStream getErrorStream() {
            return new java.io.ByteArrayInputStream(new byte[0]);
        }
        @Override public boolean isAlive() { return alive; }
        @Override public int waitFor() throws InterruptedException {
            while (alive) Thread.sleep(1);
            return 0;
        }
        @Override public int exitValue() {
            if (alive) throw new IllegalThreadStateException();
            return 0;
        }
        @Override public void destroy() {
            alive = false;
            try { output.close(); } catch (IOException ignored) {}
        }
        @Override public Process destroyForcibly() { destroy(); return this; }
    }

    @Test public void auditLivenessTracksConnectCloseAndReconnect()throws Exception{
        FakeShell first=new FakeShell("0",false),second=new FakeShell("0",false);
        AtomicInteger starts=new AtomicInteger();
        try(RootSession session=new RootSession(()->starts.getAndIncrement()==0?first:second,1000,1000)){
            assertFalse(session.isAlive());
            assertEquals(RootSession.Status.CONNECTED,session.connect().status);
            assertTrue(session.isAlive());
            session.close();
            assertFalse(session.isAlive());
            assertEquals(RootSession.Status.CONNECTED,session.connect().status);
            assertTrue(session.isAlive());
            second.destroy();
            assertFalse(session.isAlive());
        }
    }

    @Test public void finalExtrasReadChecksOnlySelectedValuesAndRejectsDisappearingNodes() throws Exception {
        FakeShell shell=new FakeShell("0",false);
        String key="/hydra/extras/window",other="/hydra/extras/sack";
        com.hydra.kernelmanager.hardware.HardwareSnapshot old=com.hydra.kernelmanager.hardware.HardwareSnapshot.parse(
                "EXTRA\t"+key+"\tvalue\t1\nEXTRA\t"+other+"\tvalue\t1\n");
        try(RootSession session=new RootSession(()->shell,1000,1000)){
            assertEquals(RootSession.Status.CONNECTED,session.connect().status);
            shell.extraReply="EXTRA\t"+key+"\tvalue\t0";
            RootSession.Result result=session.verifyBatchValues(old,java.util.Map.of(key,"0"),true);
            assertNotNull(result.detail,result.snapshot);
            assertEquals("0",RootController.batchValue(result.snapshot,key));
            assertEquals("1",RootController.batchValue(result.snapshot,other));
            assertEquals(old.pageReadMillis,result.snapshot.pageReadMillis);
            shell.extraReply="";
            assertNull(session.verifyBatchValues(old,java.util.Map.of(key,"1"),true).snapshot);
            assertEquals(2,shell.extraCommands);
        }
    }
}
