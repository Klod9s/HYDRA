// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import java.util.Set;

/** Pending writes are not effective bounds. Do not dispatch dependent work. */
final class PendingCpuBatch {
    private PendingCpuBatch(){}
    static boolean defer(String key,Set<String> pending){
        if(pending.isEmpty())return false;
        HardwareSnapshot.Page page=TuningProfile.page(key);
        if(page==HardwareSnapshot.Page.GOVERNOR || page==HardwareSnapshot.Page.CPUSET ||
                page==HardwareSnapshot.Page.UCLAMP)return true;
        for(String node:pending){
            String policy=node.substring(0,node.lastIndexOf('/')+1);
            if(key.startsWith(policy))return true;
        }
        return false;
    }
}
