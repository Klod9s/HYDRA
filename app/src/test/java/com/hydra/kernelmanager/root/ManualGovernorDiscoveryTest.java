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
}
