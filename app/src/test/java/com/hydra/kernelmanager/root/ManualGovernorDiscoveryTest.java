// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class ManualGovernorDiscoveryTest {
    private static final String ROOT="/sys/devices/system/cpu/cpufreq/", P=ROOT+"policy0";
    private static HardwareSnapshot fixture(){
        return HardwareSnapshot.parse("CPU\t"+P+"\tinterface\tcpufreq\n"+
                "CPU\t"+P+"\tscaling_governor\twalt\n"+
                "SCHED\t"+P+"/walt\thispeed_load\t85\n"+
                "SCHED\t"+P+"/walt\thispeed_load_writable\tyes\n"+
                "SCHED\t"+ROOT+"walt\tboost\t0\n");
    }
    @Test public void launchOnlyAcceptsInstalledApkAndFixedMode(){
        String apk="/data/app/~~aB==/com.hydra.kernelmanager-Ab_1==/base.apk";
        String command=ManualGovernorDiscovery.command(apk,ManualGovernorDiscovery.Mode.GOVERNOR);
        assertTrue(command.startsWith("CLASSPATH='"+apk+"' /system/bin/app_process "));
        assertTrue(command.endsWith(" GOVERNOR"));
        for(String invalid:new String[]{"", "relative.apk","/a';id.apk","/a/../base.apk","/a/base.apk;id"}){
            assertFalse(ManualGovernorDiscovery.validApk(invalid));
            try{ManualGovernorDiscovery.command(invalid,ManualGovernorDiscovery.Mode.CPU);fail();}
            catch(IllegalArgumentException expected){}
        }
    }
    @Test public void switchRoundTripPreservesDiscoveredValues()throws IOException{
        String encoded=ManualGovernorDiscovery.encode(ManualGovernorDiscovery.Mode.SWITCH,fixture());
        HardwareSnapshot result=ManualGovernorDiscovery.decode(ManualGovernorDiscovery.Mode.SWITCH,encoded+"\n");
        assertEquals("walt",result.cpu.get(0).value("scaling_governor"));
        assertEquals("85",result.scheduling.get(0).value("hispeed_load"));
        assertEquals("yes",result.scheduling.get(0).value("hispeed_load_writable"));
        assertEquals("0",result.scheduling.get(1).value("boost"));
    }
    @Test public void cpuModeDoesNotExposeGovernorDirectories()throws IOException{
        String encoded=ManualGovernorDiscovery.encode(ManualGovernorDiscovery.Mode.CPU,fixture());
        HardwareSnapshot result=ManualGovernorDiscovery.decode(ManualGovernorDiscovery.Mode.CPU,encoded);
        assertEquals(1,result.cpu.size());
        assertTrue(result.scheduling.isEmpty());
    }
    @Test public void sessionUsesFixedLaunch(){
        String command=ManualGovernorDiscovery.sessionCommand("/data/app/~~aB==/base.apk");
        assertTrue(command.startsWith("CLASSPATH='/data/app/~~aB==/base.apk' exec "));
        assertTrue(command.endsWith(" SESSION"));
    }
    @Test public void sessionServesMultipleRequestsAndStopsOnQuit()throws IOException{
        java.util.concurrent.ScheduledThreadPoolExecutor timer=new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        timer.setRemoveOnCancelPolicy(true);
        java.io.StringWriter output=new java.io.StringWriter();
        java.util.List<ManualGovernorDiscovery.Mode> seen=new java.util.ArrayList<>();
        try{
            ManualGovernorDiscovery.serve(new java.io.StringReader("CPU\nSWITCH\nQUIT\nCPU\n"),output,
                    mode->{seen.add(mode);return fixture();},timer);
            assertEquals(java.util.Arrays.asList(ManualGovernorDiscovery.Mode.CPU,ManualGovernorDiscovery.Mode.SWITCH),seen);
            assertEquals(ManualGovernorDiscovery.encode(ManualGovernorDiscovery.Mode.CPU,fixture())
                    +ManualGovernorDiscovery.encode(ManualGovernorDiscovery.Mode.SWITCH,fixture()),output.toString());
            assertTrue(timer.getQueue().isEmpty());
        }finally{timer.shutdownNow();}
    }
    @Test public void unsupportedModeDoesNotPoisonNextRequest()throws IOException{
        java.util.concurrent.ScheduledThreadPoolExecutor timer=new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        java.io.StringWriter output=new java.io.StringWriter();
        try{
            ManualGovernorDiscovery.serve(new java.io.StringReader("GOVERNOR\nCPU\n"),output,
                    mode->{if(mode==ManualGovernorDiscovery.Mode.GOVERNOR)throw new IOException("unsupported");return fixture();},timer);
            assertEquals(ManualGovernorDiscovery.UNSUPPORTED+"\n"+
                    ManualGovernorDiscovery.encode(ManualGovernorDiscovery.Mode.CPU,fixture()),output.toString());
        }finally{timer.shutdownNow();}
    }
    @Test public void requestParserRejectsArbitraryAndIncompleteCommands()throws IOException{
        assertNull(ManualGovernorDiscovery.readRequest(new java.io.StringReader("")));
        assertEquals("CPU",ManualGovernorDiscovery.readRequest(new java.io.StringReader("CPU\n")));
        for(String invalid:new String[]{"CPU;ID\n","CPU","/sys/path\n","ABCDEFGHIJKLMNOPQ\n"}){
            try{ManualGovernorDiscovery.readRequest(new java.io.StringReader(invalid));fail(invalid);}
            catch(IOException expected){}
        }
    }

    @Test public void rejectsMalformedIncompleteAndWrongModeReplies()throws IOException{
        String encoded=ManualGovernorDiscovery.encode(ManualGovernorDiscovery.Mode.SWITCH,fixture());
        for(String invalid:new String[]{encoded.replace("END 5","END 4"),
                encoded.replace("END 5",""),"unexpected\n"+encoded,
                encoded.replace(P+"/walt", "/proc/sys/kernel"),
                encoded.replace("CPU\t"+P+"\tinterface\tcpufreq","CPU\t"+P+"\tinterface\tother"),
                encoded.replace("boost\t0","boost\t0\tunexpected")}){
            try{ManualGovernorDiscovery.decode(ManualGovernorDiscovery.Mode.SWITCH,invalid);fail(invalid);}
            catch(IOException expected){}
        }
        try{ManualGovernorDiscovery.decode(ManualGovernorDiscovery.Mode.GOVERNOR,encoded);fail();}
        catch(IOException expected){}
    }

    @Test public void largerBoostMetadataFrameRoundTrips()throws IOException{
        StringBuilder rows=new StringBuilder();
        for(int i=0;i<16;i++){
            String p=ROOT+"policy"+i;
            rows.append("CPU\t").append(p).append("\tinterface\tcpufreq\n");
            rows.append("CPU\t").append(p).append("\tscaling_governor\twalt\n");
            rows.append("CPU\t").append(p).append("\tglobal_boost\t1\n");
            rows.append("CPU\t").append(p).append("\tglobal_boost_writable\tyes\n");
            rows.append("CPU\t").append(p).append("\tboost\tAbsent\n");
            rows.append("CPU\t").append(p).append("\tboost_writable\tno\n");
            rows.append("CPU\t").append(p).append("\tscaling_boost_frequencies\t");
            for(int j=0;j<80;j++)rows.append(1000000+j*10000).append(' ');
            rows.append('\n');
        }
        String frame=ManualGovernorDiscovery.encode(ManualGovernorDiscovery.Mode.GOVERNOR,HardwareSnapshot.parse(rows.toString()));
        assertTrue(frame.length()>12000);
        assertEquals(16,ManualGovernorDiscovery.decode(ManualGovernorDiscovery.Mode.GOVERNOR,frame).cpu.size());
        assertEquals("1",ManualGovernorDiscovery.decode(ManualGovernorDiscovery.Mode.GOVERNOR,frame).cpu.get(0).value("global_boost"));
    }
}
