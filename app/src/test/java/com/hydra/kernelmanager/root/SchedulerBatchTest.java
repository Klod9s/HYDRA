// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.SystemTuningTransaction.Setting;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class SchedulerBatchTest {
    private static final String QUEUE="/sys/block/sda/queue";
    private static final String FIFO=QUEUE+"/iosched/fifo_batch";
    private static final String FRONT=QUEUE+"/iosched/front_merges";

    private static HardwareSnapshot snapshot(String scheduler,String fifo) {
        String row="IO\t"+QUEUE+"\t";
        return HardwareSnapshot.parse(row+"scheduler\t"+scheduler+"\n"
                +row+"iosched/fifo_batch\t"+fifo+"\n"+row+"iosched/fifo_batch_writable\tyes\n"
                +row+"iosched/front_merges\t1\n"+row+"iosched/front_merges_writable\tyes");
    }

    private static RootController.BatchItem item(String key,String value) {
        return new RootController.BatchItem(key,key,value,(c,s)->{throw new AssertionError("Preflight wrote a value");});
    }

    @Test public void readsNestedFieldsAndKeepsSchedulerChangesSeparate() {
        HardwareSnapshot data=snapshot("none [mq-deadline]","16");
        assertEquals("16",RootController.batchValue(data,FIFO));
        assertEquals("1",RootController.batchValue(data,FRONT));
        RootController.BatchItem fifo=item(FIFO,"8"), scheduler=item(QUEUE+"/scheduler","none");
        assertNull(ProfilePlanner.selectionProblem(data,Arrays.asList(fifo,item(FRONT,"0"))));
        assertNotNull(ProfilePlanner.selectionProblem(data,Arrays.asList(fifo,scheduler)));
        assertNotNull(ProfilePlanner.selectionProblem(data,Arrays.asList(scheduler,fifo)));
        assertNotNull(ProfilePlanner.selectionProblem(data,Arrays.asList(item(FIFO,"0"))));
        assertNotNull(ProfilePlanner.selectionProblem(snapshot("[none] mq-deadline","16"),Arrays.asList(fifo)));
    }

    @Test public void onlyKnownQueueNodesResolve() {
        for(Setting setting:Setting.values())if(setting.schedulerTunable())
            assertEquals(setting,SystemTuningTransaction.schedulerSetting(QUEUE+"/"+setting.node));
        assertNull(SystemTuningTransaction.schedulerSetting(QUEUE+"/iosched/async_depth"));
        assertNull(SystemTuningTransaction.schedulerSetting("/tmp/iosched/fifo_batch"));
    }

    @Test public void applyAndRestoreRequireVerifiedValuesAndSameScheduler() {
        Map<String,String> nodes=new HashMap<>();
        nodes.put(QUEUE+"/scheduler","none [mq-deadline]");
        nodes.put(FIFO,"16");
        SystemTuningTransaction.Io io=new SystemTuningTransaction.Io(){
            public String read(String path){return nodes.get(path);}
            public boolean writable(String path){return FIFO.equals(path);}
            public boolean write(String path,String value){nodes.put(path,value);return true;}
        };
        SystemRestoreHistory history=new SystemRestoreHistory();
        Setting setting=Setting.DEADLINE_FIFO;
        SystemTuningTransaction.Result result=SystemTuningTransaction.run(io,QUEUE,setting,"16","8",false,"mq-deadline");
        assertEquals(CpuLimitTransaction.Status.APPLIED,result.status);
        history.record(QUEUE,setting,result);
        HardwareSnapshot after=snapshot("none [mq-deadline]",nodes.get(FIFO));
        history.observe(after);
        CpuRestoreHistory.Entry entry=history.get(QUEUE,setting);
        assertTrue(SystemRestoreHistory.eligible(after.storage.get(0),setting,entry));
        assertFalse(SystemRestoreHistory.eligible(snapshot("none [mq-deadline]","12").storage.get(0),setting,entry));
        nodes.put(QUEUE+"/scheduler","[none] mq-deadline");
        assertEquals(CpuLimitTransaction.Status.REJECTED,SystemTuningTransaction.run(io,QUEUE,setting,
                entry.lastApplied,entry.original,false,"mq-deadline").status);
        assertEquals("8",nodes.get(FIFO));
        nodes.put(QUEUE+"/scheduler","none [mq-deadline]");
        result=SystemTuningTransaction.run(io,QUEUE,setting,entry.lastApplied,entry.original,false,"mq-deadline");
        assertEquals(CpuLimitTransaction.Status.APPLIED,result.status);
        history.record(QUEUE,setting,result);
        assertEquals("16",nodes.get(FIFO));
        assertNull(history.get(QUEUE,setting));
    }
}
