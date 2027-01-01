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
        for(Setting field:Setting.values())if(field.storage())
            append(files,rows,queue,field.node);
        append(files,rows,queue,"iosched/strict_guarantees");
        append(files,rows,queue,"iosched/async_depth");
        if(!start.equals(files.read(queue+"/scheduler")))return null;
        HardwareSnapshot fresh=HardwareSnapshot.parse(rows.toString());
        HardwareSnapshot.Device device=SystemRestoreHistory.find(fresh,queue);
        if(device==null || !start.equals(device.value("scheduler")) ||
                !SystemTuningTransaction.canEdit(device,setting) ||
                !target.equals(SystemTuningTransaction.currentValue(device,setting)))return null;
        return before.refreshed(fresh,"IO",queue);
    }
    private static void append(DirectGovernorDiscovery.Source files,StringBuilder rows,
            String queue,String node)throws IOException{
        String path=queue+"/"+node;
        DirectGovernorDiscovery.Kind kind=files.kind(path);
        if(kind==DirectGovernorDiscovery.Kind.MISSING)return;
        if(kind!=DirectGovernorDiscovery.Kind.REGULAR)throw new IOException("Unexpected queue node");
        String value=files.read(path);
        if(value.isEmpty() || value.indexOf('\t')>=0 || value.indexOf('\n')>=0 || value.indexOf('\r')>=0)
            throw new IOException("Invalid queue field");
        String prefix="IO\t"+queue+"\t"+node;
        rows.append(prefix).append('\t').append(value).append('\n');
        rows.append(prefix).append("_writable\t").append(files.writable(path)?"yes":"no").append('\n');
    }
}
