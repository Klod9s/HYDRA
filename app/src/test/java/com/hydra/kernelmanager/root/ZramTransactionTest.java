// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.CpuLimitTransaction.Status.*;
import static com.hydra.kernelmanager.root.ZramTransaction.Setting.*;

public class ZramTransactionTest {
    private static final String PATH="/sys/block/zram0";
    private static final String HEADER="Filename Type Size Used Priority\n";
    private static class Fake implements ZramTransaction.Io {
        final Map<String,String> nodes=new HashMap<>();
        int writes;
        boolean activeBefore, denied, lost, reject;
        Fake() {
            nodes.put("/proc/swaps",HEADER);
            nodes.put("/proc/meminfo","MemTotal: 8192000 kB\n");
            nodes.put(PATH+"/disksize","0");
            nodes.put(PATH+"/initstate","0");
            nodes.put(PATH+"/comp_algorithm","[lzo] lz4 zstd");
        }
        public String read(String path) throws IOException {
            if (!nodes.containsKey(path)) throw new IOException("Missing node");
            return nodes.get(path);
        }
        public boolean writable(String path) {
            if (activeBefore) nodes.put("/proc/swaps",HEADER+"/dev/block/zram0 partition 100 0 -2\n");
            return !denied;
        }
        public boolean write(String path,String value) throws IOException {
            writes++;
            if (reject) return false;
            if (path.equals(PATH+"/disksize")) {
                nodes.put(path,value); nodes.put(PATH+"/initstate","1");
            } else if (path.equals(PATH+"/comp_algorithm")) {
                nodes.put(path,value.equals("lz4")?"lzo [lz4] zstd":"[lzo] lz4 zstd");
            } else throw new IOException("Unexpected target");
            if (lost) throw new IOException("Lost reply");
            return true;
        }
        SystemTuningTransaction.Result run(ZramTransaction.Setting s,String from,String to) {
            return ZramTransaction.run(this,PATH,s,from,to);
        }
    }
    @Test public void recognizesActiveInactiveAndUnknownSwapTables() {
        assertEquals(ZramTransaction.SwapState.INACTIVE,ZramTransaction.swapState(PATH,HEADER));
        assertEquals(ZramTransaction.SwapState.ACTIVE,ZramTransaction.swapState(PATH,HEADER+"/dev/block/zram0 partition 1024 0 -2\n"));
        assertEquals(ZramTransaction.SwapState.INACTIVE,ZramTransaction.swapState(PATH,HEADER+"/dev/zram1 partition 1024 0 -2\n"));
        assertEquals(ZramTransaction.SwapState.UNKNOWN,ZramTransaction.swapState(PATH,HEADER+"/dev/block/alias partition 1024 0 -2\n"));
        assertEquals(ZramTransaction.SwapState.UNKNOWN,ZramTransaction.swapState(PATH,"bad"));
    }
    @Test public void activeAndInitializedDevicesNeverWrite() {
        Fake f=new Fake();
        f.nodes.put("/proc/swaps",HEADER+"/dev/block/zram0 partition 100 0 -2\n");
        assertEquals(REJECTED,f.run(ALGORITHM,"lzo","lz4").status);
        assertEquals(REJECTED,f.run(SIZE,"0","268435456").status);
        f.nodes.put("/proc/swaps",HEADER);
        f.nodes.put(PATH+"/initstate","1");
        assertEquals(REJECTED,f.run(ALGORITHM,"lzo","lz4").status);
        assertEquals(0,f.writes);
    }
    @Test public void changesAlgorithmThenInitializesBlankDevice() {
        Fake f=new Fake();
        assertEquals(APPLIED,f.run(ALGORITHM,"lzo","lz4").status);
        assertEquals(APPLIED,f.run(SIZE,"0","268435456").status);
        assertEquals("1",f.nodes.get(PATH+"/initstate"));
        assertEquals(HEADER,f.nodes.get("/proc/swaps"));
        assertEquals(REJECTED,f.run(ALGORITHM,"lz4","lzo").status);
        assertEquals(2,f.writes);
    }
    @Test public void changingStateAndMissingEvidenceBlockWrites() {
        Fake f=new Fake(); f.activeBefore=true;
        assertEquals(REJECTED,f.run(ALGORITHM,"lzo","lz4").status);
        Fake g=new Fake(); g.nodes.remove(PATH+"/initstate");
        assertEquals(REJECTED,g.run(SIZE,"0","268435456").status);
        Fake h=new Fake(); h.nodes.put("/proc/swaps","bad");
        assertEquals(REJECTED,h.run(ALGORITHM,"lzo","lz4").status);
        assertEquals(0,f.writes+g.writes+h.writes);
    }
    @Test public void invalidSizePathAndAlgorithmAreRejected() {
        Fake f=new Fake();
        assertEquals(REJECTED,ZramTransaction.run(f,PATH+"/../zram0",ALGORITHM,"lzo","lz4").status);
        assertEquals(REJECTED,f.run(ALGORITHM,"lzo","bad';id").status);
        assertEquals(REJECTED,f.run(ALGORITHM,"lzo","unknown").status);
        assertEquals(REJECTED,f.run(SIZE,"0","0").status);
        f.nodes.put("/proc/meminfo","MemTotal: 524288 kB\n");
        assertEquals(REJECTED,f.run(SIZE,"0","1073741824").status);
        assertEquals(0,f.writes);
    }
    @Test public void deniedAndUncertainWritesNeverRetry() {
        Fake f=new Fake(); f.denied=true;
        assertEquals(REJECTED,f.run(ALGORITHM,"lzo","lz4").status);
        assertEquals(0,f.writes);
        Fake g=new Fake(); g.lost=true;
        assertEquals(UNCERTAIN,g.run(SIZE,"0","268435456").status);
        assertEquals(1,g.writes);
    }
    @Test public void incompleteRowsAndMalformedSwapEntriesFailClosed() {
        HardwareSnapshot missing = HardwareSnapshot.parse(
                "MEM\t/proc/swaps\trow_0\tFilename Type Size Used Priority\n"+
                "MEM\t/proc/swaps\trow_count\t2\n"+
                "MEM\t/proc/swaps\tcomplete\tyes\n");
        assertNull(ZramTransaction.swapTable(missing));
        HardwareSnapshot noCount = HardwareSnapshot.parse(
                "MEM\t/proc/swaps\trow_0\tFilename Type Size Used Priority\n"+
                "MEM\t/proc/swaps\tcomplete\tyes\n");
        assertNull(ZramTransaction.swapTable(noCount));
        assertEquals(ZramTransaction.SwapState.UNKNOWN,
                ZramTransaction.swapState(PATH,HEADER+"/dev/block/zram1 partition 100 200 -2\n"));
        assertEquals(ZramTransaction.SwapState.UNKNOWN,
                ZramTransaction.swapState(PATH,HEADER+"/dev/block/zram1 unknown 100 0 -2\n"));
    }

    @Test public void snapshotRequiresCompleteSwapEvidence() {
        HardwareSnapshot s=HardwareSnapshot.parse(
                "MEM\t/proc/swaps\trow_0\tFilename Type Size Used Priority\n"+
                "MEM\t/proc/swaps\trow_count\t1\n"+
                "MEM\t/proc/swaps\tcomplete\tyes\n"+
                "MEM\t/proc/meminfo\tMemTotal\t8192000 kB\n"+
                "MEM\t"+PATH+"\tdisksize\t0\n"+
                "MEM\t"+PATH+"\tinitstate\t0\n"+
                "MEM\t"+PATH+"\tcomp_algorithm\t[lzo] lz4\n"+
                "MEM\t"+PATH+"\tcomp_algorithm_writable\tyes\n"+
                "MEM\t"+PATH+"\tdisksize_writable\tyes\n");
        HardwareSnapshot.Device d=s.memory.get(2);
        assertEquals(2,ZramTransaction.choices(s,d,ALGORITHM).size());
        assertEquals(5,ZramTransaction.choices(s,d,SIZE).size());
        assertTrue(ZramTransaction.choices(null,d,SIZE).isEmpty());
    }
}
