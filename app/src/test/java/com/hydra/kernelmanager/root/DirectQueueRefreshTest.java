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
        String[] blocks;
        int lists;
        boolean remove;
        public DirectGovernorDiscovery.Kind kind(String p){
            if(p.endsWith("/queue") && values.containsKey(p+"/scheduler"))return DirectGovernorDiscovery.Kind.DIRECTORY;
            return values.containsKey(p)?DirectGovernorDiscovery.Kind.REGULAR:DirectGovernorDiscovery.Kind.MISSING;
        }
        public String[] list(String p){
            assertEquals("/sys/block",p);
            return remove && ++lists>1 ? new String[0] : blocks;
        }
        public String read(String p){
            if(p.endsWith("/scheduler") && ++reads==3 && drift)return "[bfq] none";
            return values.get(p);
        }
        public boolean writable(String p){return writable;}
    }
    @Test public void fullDiscoveryIncludesPermissionsAndExcludesVirtualQueues() throws Exception {
        Nodes n=new Nodes();
        n.blocks=new String[]{"sda","mmcblk0","nvme0n1","vda","loop0","dm-1","ram0","zram0"};
        for(String name:n.blocks){
            String q="/sys/block/"+name+"/queue";
            n.values.put(q+"/scheduler","none [bfq]");
            n.values.put(q+"/iosched/low_latency","1");
            n.values.put(q+"/read_ahead_kb","128");
        }
        HardwareSnapshot scan=DirectQueueRefresh.scan(n);
        assertEquals(8,scan.storage.size());
        for(int i=0;i<4;i++){
            String q="/sys/block/"+n.blocks[i]+"/queue";
            HardwareSnapshot.Device d=SystemRestoreHistory.find(scan,q);
            assertEquals("1",d.value("iosched/low_latency"));
            assertEquals("yes",d.value("read_ahead_kb_writable"));
            assertEquals("no",d.value("nr_requests_writable"));
            assertEquals("bfq",SystemTuningTransaction.currentValue(d,SCHEDULER));
        }
    }
    @Test public void unstableStorageRequiresFallback(){
        for(int i=0;i<5;i++){
            Nodes n=new Nodes();
            n.blocks=new String[]{i==0?"../sda":"sda"};
            if(i!=1)n.values.put("/sys/block/sda/queue/scheduler",i==2?"invalid":"none [bfq]");
            n.remove=i==3;n.drift=i==4;
            try{DirectQueueRefresh.scan(n);fail("Unsafe discovery accepted "+i);}
            catch(java.io.IOException expected){}
        }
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
