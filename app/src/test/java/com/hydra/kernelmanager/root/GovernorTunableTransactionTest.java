// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.GovernorTunableTransaction.Setting.*;

public class GovernorTunableTransactionTest {
    private static final String POLICY=GovernorTunableTransaction.ROOT+"policy0";
    private static final String PATH=POLICY+"/walt";
    private static class Fake implements GovernorTunableTransaction.Io {
        final Map<String,String> nodes=new HashMap<>();
        boolean denied,stale,ineffective,lost,reject;
        int writes;
        Fake() {
            nodes.put(POLICY+"/scaling_governor","walt");
            nodes.put(POLICY+"/cpuinfo_min_freq","364800");
            nodes.put(POLICY+"/cpuinfo_max_freq","2016000");
            nodes.put(POLICY+"/scaling_available_frequencies","364800 614400 1075200 2016000");
            nodes.put(PATH+"/hispeed_freq","1075200");
            nodes.put(PATH+"/hispeed_load","90");
            nodes.put(PATH+"/up_rate_limit_us","0");
            nodes.put(PATH+"/down_rate_limit_us","0");
            nodes.put(GovernorTunableTransaction.ROOT+"policy2/walt/hispeed_load","90");
        }
        public String read(String node) throws IOException {
            if (!nodes.containsKey(node)) throw new IOException("Missing node");
            return nodes.get(node);
        }
        public boolean writable(String node) {
            if (stale) nodes.put(POLICY+"/scaling_governor","schedutil");
            return !denied;
        }
        public boolean write(String node,String value) throws IOException {
            writes++;
            if (reject) return false;
            if (!ineffective) nodes.put(node,value);
            if (lost) throw new IOException("Lost reply");
            return true;
        }
        SystemTuningTransaction.Result run(GovernorTunableTransaction.Setting s,String from,String to) {
            return GovernorTunableTransaction.run(this,PATH,s,from,to);
        }
    }
    @Test public void snapshotUsesRealFrequencyStepsAndKeepsOriginal() {
        HardwareSnapshot snapshot=HardwareSnapshot.parse(
                "CPU\t"+POLICY+"\tscaling_governor\twalt\n"+
                "CPU\t"+POLICY+"\tcpuinfo_min_freq\t364800\n"+
                "CPU\t"+POLICY+"\tcpuinfo_max_freq\t2016000\n"+
                "CPU\t"+POLICY+"\tscaling_available_frequencies\t364800 614400 1075200 2016000\n"+
                "SCHED\t"+PATH+"\thispeed_freq\t1075200\n"+
                "SCHED\t"+PATH+"\thispeed_freq_writable\tyes\n"+
                "SCHED\t"+PATH+"\thispeed_load\t93\n"+
                "SCHED\t"+PATH+"\thispeed_load_writable\tyes\n");
        HardwareSnapshot.Device d=snapshot.scheduling.get(0);
        assertTrue(GovernorTunableTransaction.choices(snapshot,d,HISPEED_FREQ).contains("614400"));
        assertFalse(GovernorTunableTransaction.choices(snapshot,d,HISPEED_FREQ).contains("1000000"));
        assertTrue(GovernorTunableTransaction.choices(snapshot,d,HISPEED_LOAD).contains("93"));
    }
    @Test public void writesAndRestoresAllFourFields() {
        Fake f=new Fake();
        assertEquals(APPLIED,f.run(HISPEED_FREQ,"1075200","614400").status);
        assertEquals(APPLIED,f.run(HISPEED_FREQ,"614400","1075200").status);
        assertEquals(APPLIED,f.run(HISPEED_LOAD,"90","95").status);
        assertEquals(APPLIED,f.run(HISPEED_LOAD,"95","90").status);
        assertEquals(APPLIED,f.run(UP_RATE,"0","500").status);
        assertEquals(APPLIED,f.run(UP_RATE,"500","0").status);
        assertEquals(APPLIED,f.run(DOWN_RATE,"0","1000").status);
        assertEquals(APPLIED,f.run(DOWN_RATE,"1000","0").status);
        assertEquals("90",f.nodes.get(GovernorTunableTransaction.ROOT+"policy2/walt/hispeed_load"));
        assertEquals(8,f.writes);
    }
    @Test public void invalidInputsAndGlobalPathsNeverWrite() {
        Fake f=new Fake();
        assertEquals(REJECTED,f.run(HISPEED_FREQ,"1075200","1000000").status);
        assertEquals(REJECTED,f.run(HISPEED_LOAD,"90","101").status);
        assertEquals(REJECTED,f.run(UP_RATE,"0","1000001").status);
        assertEquals(REJECTED,f.run(UP_RATE,"0","1;id").status);
        assertEquals(REJECTED,GovernorTunableTransaction.run(f,GovernorTunableTransaction.ROOT+"walt",HISPEED_LOAD,"90","95").status);
        assertFalse(GovernorTunableTransaction.supported(POLICY+"/schedutil"));
        assertEquals(0,f.writes);
    }
    @Test public void staleGovernorAndUnavailableNodesAreRejected() {
        Fake f=new Fake(); f.stale=true;
        SystemTuningTransaction.Result conflict=f.run(HISPEED_LOAD,"90","95");
        assertEquals(REJECTED,conflict.status);
        assertTrue(conflict.companionChanged);
        Fake g=new Fake(); g.nodes.remove(POLICY+"/scaling_available_frequencies");
        assertEquals(REJECTED,g.run(HISPEED_FREQ,"1075200","614400").status);
        Fake h=new Fake(); h.denied=true;
        assertEquals(REJECTED,h.run(UP_RATE,"0","500").status);
        assertEquals(0,f.writes+g.writes+h.writes);
    }
    @Test public void alreadyChangedGovernorRetainsConflictEvidence() {
        Fake f=new Fake();
        f.nodes.put(POLICY+"/scaling_governor","schedutil");
        SystemTuningTransaction.Result conflict=f.run(HISPEED_LOAD,"90","95");
        assertEquals(REJECTED,conflict.status);
        assertTrue(conflict.companionChanged);
        assertEquals(0,f.writes);
    }
    @Test public void ineffectiveAndLostWritesNeverRetry() {
        Fake f=new Fake(); f.ineffective=true;
        assertEquals(UNCERTAIN,f.run(HISPEED_LOAD,"90","95").status);
        assertEquals(1,f.writes);
        Fake g=new Fake(); g.lost=true;
        assertEquals(UNCERTAIN,g.run(HISPEED_LOAD,"90","95").status);
        assertEquals(1,g.writes);
        Fake h=new Fake(); h.reject=true;
        assertEquals(REJECTED,h.run(HISPEED_LOAD,"90","95").status);
    }
}
