// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.root.SystemTuningTransaction.Setting.*;

public class DirectQueueRefreshTest {
    private static class Nodes implements DirectGovernorDiscovery.Source {
        Map<String,String> values=new HashMap<>();
        boolean writable=true,drift;
        int reads;
        public DirectGovernorDiscovery.Kind kind(String p){
            return values.containsKey(p)?DirectGovernorDiscovery.Kind.REGULAR:DirectGovernorDiscovery.Kind.MISSING;
        }
        public String[] list(String p){throw new AssertionError();}
        public String read(String p){
            if(p.endsWith("/scheduler") && ++reads==3 && drift)return "[bfq] none";
            return values.get(p);
        }
        public boolean writable(String p){return writable;}
    }
    @Test public void replacesOnlySelectedQueueAndDropsOldSchedulerFields() throws Exception {
        for(String block:new String[]{"sda","mmcblk0","nvme0n1","vda"}){
            String q="/sys/block/"+block+"/queue";
            HardwareSnapshot before=HardwareSnapshot.parse("IO\t"+q+"\tiosched/low_latency\t1\nIO\t/sys/block/sdb/queue\tread_ahead_kb\t256\n");
            Nodes n=new Nodes();
            n.values.put(q+"/scheduler","bfq [mq-deadline]");
            n.values.put(q+"/iosched/read_expire","50");
            n.values.put(q+"/read_ahead_kb","128");
            HardwareSnapshot after=DirectQueueRefresh.read(n,before,q,SCHEDULER,"mq-deadline");
            HardwareSnapshot.Device d=SystemRestoreHistory.find(after,q);
            assertFalse(d.fields.containsKey("iosched/low_latency"));
            assertEquals("50",d.value("iosched/read_expire"));
            assertEquals("256",SystemRestoreHistory.find(after,"/sys/block/sdb/queue").value("read_ahead_kb"));
            assertNotNull(DirectQueueRefresh.read(n,after,q,READ_AHEAD,"128"));
        }
    }
    @Test public void incompatibleOrChangingQueueRequiresShellRefresh() throws Exception {
        String q="/sys/block/sda/queue";
        Nodes n=new Nodes();
        HardwareSnapshot before=HardwareSnapshot.empty();
        n.values.put(q+"/scheduler","[none] bfq");
        assertNull(DirectQueueRefresh.read(n,before,"/other",SCHEDULER,"none"));
        assertNull(DirectQueueRefresh.read(n,before,q,SCHEDULER,"bfq"));
        n.writable=false;
        assertNull(DirectQueueRefresh.read(n,before,q,SCHEDULER,"none"));
        n.writable=true;n.reads=0;n.drift=true;
        assertNull(DirectQueueRefresh.read(n,before,q,SCHEDULER,"none"));
        n.values.put(q+"/scheduler","[none] [bfq]");
        assertNull(DirectQueueRefresh.read(n,before,q,SCHEDULER,"none"));
    }
}
