// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.*;

/** Process-local manual core draft and verified restore ownership. Main-thread only.
 * Core edits never enter ordinary batches, profile files or the automatic helper. */
public final class CoreEditState {
    private CpuHotplugTransaction.Topology base,restoreExpected;
    private Set<Integer> draft,restoreMask,submitted,submittedBefore;

    /** A reduced snapshot alone may reflect vendor hotplug, not a manual choice. */
    public String verifiedBootMask(HardwareSnapshot snapshot){
        if(hasDraft()||submitted!=null||restoreTarget(snapshot).isEmpty())return "";
        return CpuHotplugTransaction.bootMask(CpuHotplugTransaction.inspect(snapshot));
    }
    public boolean hasDraft(){return draft!=null;}
    public Set<Integer> desired(HardwareSnapshot snapshot){
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(snapshot);
        if(live==null)return Collections.emptySet();
        return copy(draft!=null&&live.sameTopology(base)?draft:live.online);
    }
    public int pendingCount(HardwareSnapshot snapshot){
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(snapshot);
        if(draft==null||live==null||!live.sameTopology(base))return 0;
        Map<Integer,Boolean> plan=CpuHotplugTransaction.plan(live,draft);
        return plan==null?0:plan.size();
    }
    public Set<Integer> restoreTarget(HardwareSnapshot snapshot){
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(snapshot);
        if(restoreMask==null||live==null||!live.sameTopology(restoreExpected))return Collections.emptySet();
        Map<Integer,Boolean> plan=CpuHotplugTransaction.plan(live,restoreMask);
        return plan==null||plan.isEmpty()?Collections.emptySet():copy(restoreMask);
    }
    public int restoreCount(HardwareSnapshot snapshot){
        Set<Integer> target=restoreTarget(snapshot);
        return target.isEmpty()?0:CpuHotplugTransaction.plan(CpuHotplugTransaction.inspect(snapshot),target).size();
    }
    private static Set<Integer> copy(Collection<Integer> source){
        return Collections.unmodifiableSet(new TreeSet<>(source));
    }
    boolean stage(HardwareSnapshot snapshot,Collection<Integer> target){
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(snapshot);
        if(draft!=null&&(live==null||!live.sameTopology(base)))return false;
        Map<Integer,Boolean> plan=CpuHotplugTransaction.plan(live,target);
        if(plan==null)return false;
        if(plan.isEmpty())discard();
        else{base=live;draft=copy(target);}
        return true;
    }
    void discard(){draft=null;base=null;}
    boolean submit(HardwareSnapshot snapshot,Collection<Integer> target,boolean restore){
        Set<Integer> selected=restore?restoreTarget(snapshot):desired(snapshot);
        if(restore&&hasDraft()||!restore&&pendingCount(snapshot)==0
                ||selected.isEmpty()||!selected.equals(new HashSet<>(target)))return false;
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(snapshot);
        submitted=copy(target);submittedBefore=copy(live.online);
        return true;
    }
    void cancelSubmission(){submitted=null;submittedBefore=null;}
    void reconcile(HardwareSnapshot snapshot,boolean connected,boolean busy,boolean automatic,String detail){
        if(busy)return;
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(snapshot);
        if(submitted!=null){
            boolean applied=connected&&live!=null&&detail.startsWith("CPU hotplug / cores: APPLIED")
                    &&submitted.equals(new HashSet<>(live.online));
            boolean rejected=connected&&live!=null&&detail.startsWith("CPU hotplug / cores: REJECTED");
            if(applied){
                if(restoreMask==null)restoreMask=submittedBefore;
                restoreExpected=live;
                if(restoreMask.equals(new HashSet<>(live.online))){restoreMask=null;restoreExpected=null;}
            }else if(!rejected){restoreMask=null;restoreExpected=null;}
            cancelSubmission();discard();
        }
        if(!connected||live==null||!live.sameTopology(restoreExpected)||automatic){
            restoreMask=null;restoreExpected=null;
        }
        if(!connected||live==null||!live.sameTopology(base)||automatic)discard();
        else if(draft!=null){
            Map<Integer,Boolean> plan=CpuHotplugTransaction.plan(live,draft);
            if(plan==null||plan.isEmpty())discard();
        }
    }
}
