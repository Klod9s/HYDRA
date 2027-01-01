// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import static com.hydra.kernelmanager.root.SystemTuningTransaction.Setting;

/** Rebuild just the affected queue. A scheduler switch can replace all iosched nodes. */
final class DirectQueueRefresh {
    private DirectQueueRefresh(){}
    static HardwareSnapshot read(DirectGovernorDiscovery.Source files,HardwareSnapshot before,
            String queue,Setting setting,String target) throws IOException {
        if(!SystemTuningTransaction.supportedQueue(queue) ||
                (setting!=Setting.SCHEDULER && setting!=Setting.READ_AHEAD))return null;
        StringBuilder rows=new StringBuilder();
        String start=files.read(queue+"/scheduler");
        if(SystemTuningTransaction.scheduler(start).current==null)return null;
        fields(files,rows,queue);
        if(!start.equals(files.read(queue+"/scheduler")))return null;
        HardwareSnapshot fresh=HardwareSnapshot.parse(rows.toString());
        HardwareSnapshot.Device device=SystemRestoreHistory.find(fresh,queue);
        if(device==null || !start.equals(device.value("scheduler")) ||
                !SystemTuningTransaction.canEdit(device,setting) ||
                !target.equals(SystemTuningTransaction.currentValue(device,setting)))return null;
        return before.refreshed(fresh,"IO",queue);
    }
    // Read-only discovery mirrors DiscoveryCommands.STORAGE. Unknown block devices
    // do not become writable; transactions still require supportedQueue().
    static HardwareSnapshot scan(DirectGovernorDiscovery.Source files)throws IOException{
        java.util.Set<String> queues=queues(files);
        if(queues.isEmpty())throw new IOException("No visible queues");
        StringBuilder rows=new StringBuilder();
        java.util.Map<String,String> expected=new java.util.HashMap<>();
        for(String q:queues){
            rows.append("IO\t").append(q,0,q.lastIndexOf('/')).append("\tinterface\tblock\n");
            String scheduler=files.read(q+"/scheduler");
            if(SystemTuningTransaction.scheduler(scheduler).current==null)
                throw new IOException("Unrecognized scheduler");
            expected.put(q,scheduler);
            fields(files,rows,q);
            if(!scheduler.equals(files.read(q+"/scheduler")))
                throw new IOException("Scheduler changed");
        }
        HardwareSnapshot result=HardwareSnapshot.parse(rows.toString());
        if(!queues.equals(queues(files)))throw new IOException("Storage topology changed");
        for(String q:queues){
            HardwareSnapshot.Device d=SystemRestoreHistory.find(result,q);
            if(d==null || !expected.get(q).equals(d.value("scheduler")))
                throw new IOException("Incomplete queue");
        }
        return result;
    }
    private static java.util.Set<String> queues(DirectGovernorDiscovery.Source files)throws IOException{
        java.util.Set<String> out=new java.util.TreeSet<>();
        for(String name:files.list("/sys/block")){
            if(!name.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*"))throw new IOException("Unexpected device name");
            if(name.startsWith("loop") || name.startsWith("ram") || name.startsWith("dm-") || name.startsWith("zram"))continue;
            String path="/sys/block/"+name+"/queue";
            if(files.kind(path)==DirectGovernorDiscovery.Kind.DIRECTORY)out.add(path);
        }
        return out;
    }
    private static void fields(DirectGovernorDiscovery.Source files,StringBuilder rows,String queue)throws IOException{
        for(Setting field:Setting.values())if(field.storage())
            append(files,rows,queue,field.node);
        append(files,rows,queue,"iosched/strict_guarantees");
        append(files,rows,queue,"iosched/async_depth");
    }
    private static void append(DirectGovernorDiscovery.Source files,StringBuilder rows,
            String queue,String node)throws IOException{
        String path=queue+"/"+node;
        DirectGovernorDiscovery.Kind kind=files.kind(path);
        if(kind==DirectGovernorDiscovery.Kind.MISSING){
            if(!node.startsWith("iosched/"))rows.append("IO\t").append(queue).append('\t').append(node).append("_writable\tno\n");
            return;
        }
        if(kind!=DirectGovernorDiscovery.Kind.REGULAR)throw new IOException("Unexpected queue node");
        String value=files.read(path);
        if(value.isEmpty() || value.indexOf('\t')>=0 || value.indexOf('\n')>=0 || value.indexOf('\r')>=0)
            throw new IOException("Invalid queue field");
        String prefix="IO\t"+queue+"\t"+node;
        rows.append(prefix).append('\t').append(value).append('\n');
        rows.append(prefix).append("_writable\t").append(files.writable(path)?"yes":"no").append('\n');
    }
}
