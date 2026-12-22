// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import java.util.*;

/** Narrow live read set; never trusts cached mutable limits or frequency tables. */
final class ProfileLiveNodes {
    private ProfileLiveNodes(){}
    private static final String CPU="/sys/devices/system/cpu/cpufreq/policy";
    private static final String GPU=GpuLimitTransaction.PATH;
    private static final String KGSL="/sys/class/kgsl/kgsl-3d0";
    private static final String VM=SystemTuningTransaction.VM;
    static Set<String> forProfile(HardwareSnapshot snapshot,TuningProfile profile){
        Set<String> out=new LinkedHashSet<>();
        for(String key:profile.values.keySet()){
            // A class alias cannot establish driver identity. Fall back to full page discovery.
            if(TuningProfile.standardGpuKey(key)||TuningProfile.legacyCpuKey(key)||TuningProfile.unifiedClampKey(key)
                    ||TuningProfile.unifiedCpusetKey(key)||TuningProfile.manualOnlyKey(key))return null;
            HardwareSnapshot.Page page=TuningProfile.page(key);
            if(!snapshot.loaded(page))return null;
            String base=key.substring(0,key.lastIndexOf('/'));
            Set<String> scope;
            switch(page){
                // Catalog IDs are never raw paths. RootSession refreshes them separately.
                case EXTRAS: continue;
                case CPU: scope=forScope(snapshot,"CPU",base);break;
                case GPU: scope=forScope(snapshot,"GPU",null);break;
                case MEMORY:scope=forScope(snapshot,"VM",null);break;
                case CPUSET:scope=forScope(snapshot,"PROFILE_CPUSET",base);break;
                case UCLAMP:scope=forScope(snapshot,"PROFILE_UCLAMP",base);break;
                case STORAGE:scope=storage(snapshot,base,key.substring(key.lastIndexOf('/')+1));break;
                case GOVERNOR:scope=governor(snapshot,base,key.substring(key.lastIndexOf('/')+1));break;
                default:return null;
            }
            if(scope==null || !scope.contains(key))return null;
            out.addAll(scope);
        }
        return out;
    }
    static Set<String> forScope(HardwareSnapshot snapshot,String scope,String path){
        Set<String> out=new LinkedHashSet<>();
        switch(scope){
            case "CPU":
                if(path==null || !path.matches(CPU+"(0|[1-9][0-9]{0,5})"))return null;
                if(!add(out,snapshot.cpu,path,"scaling_min_freq","scaling_max_freq","cpuinfo_min_freq","cpuinfo_max_freq","scaling_available_frequencies"))return null;
                optional(out,snapshot.cpu,path,"scaling_governor","scaling_available_governors");
                boost(out,snapshot,path);
                break;
            case "GPU":
                if(!add(out,snapshot.gpu,GPU,"min_freq","max_freq","available_frequencies") ||
                        !add(out,snapshot.gpu,KGSL,"max_gpuclk"))return null;
                optional(out,snapshot.gpu,GPU,"governor","available_governors");
                break;
            case "VM":
                if(!add(out,snapshot.memory,VM,"swappiness","dirty_ratio","dirty_background_ratio","dirty_bytes","dirty_background_bytes"))return null;
                break;
            case "PROFILE_CPUSET":
                if(!CpusetTransaction.supported(path) || CpusetTransaction.unified(path) ||
                        !add(out,snapshot.scheduling,CpusetTransaction.TOPOLOGY,"possible","online") ||
                        !add(out,snapshot.scheduling,CpusetTransaction.ROOT,"cpus","effective_cpus") ||
                        !add(out,snapshot.scheduling,path,"cpus","effective_cpus"))return null;
                break;
            case "PROFILE_UCLAMP":
                if(!UclampTransaction.supported(path) || com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(path) ||
                        !add(out,snapshot.scheduling,path,"cpu.uclamp.min","cpu.uclamp.max"))return null;
                break;
            default:return null;
        }
        return out;
    }
    // Read only the requested WALT attribute and its live governor/frequency
    // dependencies. Cached discovery flags are advisory; writes still validate
    // access and live bounds in their typed transaction.
    private static Set<String> governor(HardwareSnapshot snapshot,String path,String node){
        if(!GovernorTunableTransaction.supported(path) ||
                GovernorTunableTransaction.fromNode(node)==null)return null;
        Set<String> out=new LinkedHashSet<>();
        if(!add(out,snapshot.cpu,GovernorTunableTransaction.policyPath(path),
                "scaling_governor","cpuinfo_min_freq","cpuinfo_max_freq","scaling_available_frequencies") ||
                !add(out,snapshot.scheduling,path,node))return null;
        boost(out,snapshot,GovernorTunableTransaction.policyPath(path));
        return out;
    }
    // Match the transaction's read transport and dependencies for manual review.
    // Non-frequency attributes do not require a frequency table.
    private static Set<String> manualGovernor(HardwareSnapshot snapshot,String path,
            GovernorTunableTransaction.Setting setting){
        if(snapshot==null || !GovernorTunableTransaction.supported(path) || setting==null)return null;
        Set<String> out=new LinkedHashSet<>();
        String policy=GovernorTunableTransaction.policyPath(path);
        if(!add(out,snapshot.cpu,policy,"scaling_governor")
                || !add(out,snapshot.scheduling,path,setting.node))return null;
        if(GovernorTunableTransaction.frequency(setting)
                && !add(out,snapshot.cpu,policy,"cpuinfo_min_freq","cpuinfo_max_freq","scaling_available_frequencies"))return null;
        if(GovernorTunableTransaction.frequency(setting))boost(out,snapshot,policy);
        return out;
    }
    static Set<String> forManualWaltProfile(HardwareSnapshot snapshot,TuningProfile profile){
        Set<String> out=new LinkedHashSet<>();
        for(String key:profile.values.keySet()){
            int split=key.lastIndexOf('/');
            String path=key.substring(0,split);
            GovernorTunableTransaction.Setting setting=GovernorTunableTransaction.fromNode(key.substring(split+1));
            if(!GovernorTunableTransaction.supported(path)||setting==null)continue;
            HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
            // Missing/incompatible controls are handled by the normal profile review.
            if(d==null || !d.fields.containsKey(setting.node))continue;
            Set<String> nodes=manualGovernor(snapshot,path,setting);
            if(nodes==null)return null;
            out.addAll(nodes);
        }
        return out;
    }
    /** Previously verified selected targets can change as a side effect of
     * another tunable. Corroborate them too, rather than overwrite their
     * shell-confirmed values with a different discovery transport's values. */
    static Set<String> manualWaltVerificationNodes(HardwareSnapshot snapshot,String path,
            GovernorTunableTransaction.Setting setting,Set<String> priorKeys){
        Set<String> out=manualWaltPeers(snapshot,path,setting);
        if(out==null)return null;
        for(String key:priorKeys){
            int split=key.lastIndexOf('/');
            if(split<=0)return null;
            Set<String> nodes=manualGovernor(snapshot,key.substring(0,split),
                    GovernorTunableTransaction.fromNode(key.substring(split+1)));
            if(nodes==null)return null;
            out.addAll(nodes);
        }
        return out;
    }
    static Set<String> manualWaltPeers(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting){
        Set<String> out=manualGovernor(snapshot,path,setting);
        if(out==null)return null;
        for(HardwareSnapshot.Device peer:snapshot.scheduling){
            if(path.equals(peer.path)||!GovernorTunableTransaction.supported(peer.path)
                    ||!peer.fields.containsKey(setting.node))continue;
            Set<String> nodes=manualGovernor(snapshot,peer.path,setting);
            if(nodes==null)return null;
            out.addAll(nodes);
        }
        return out;
    }
    // A WALT attribute may be shared across policy directories.
    static Set<String> afterGovernorWrite(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting){
        if(snapshot==null || setting==null || !snapshot.loaded(HardwareSnapshot.Page.GOVERNOR))return null;
        Set<String> out=governor(snapshot,path,setting.node);
        if(out==null)return null;
        for(HardwareSnapshot.Device peer:snapshot.scheduling){
            if(path.equals(peer.path) || !GovernorTunableTransaction.supported(peer.path)
                    || !peer.fields.containsKey(setting.node))continue;
            Set<String> nodes=governor(snapshot,peer.path,setting.node);
            if(nodes==null)return null;
            out.addAll(nodes);
        }
        return out;
    }
    static boolean governorWriteStillValid(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,String requested){
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        return d!=null && requested.equals(d.value(setting.node))
                && GovernorTunableTransaction.canRestore(snapshot,d,setting,requested);
    }
    static boolean clampWriteStillValid(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,String requested,String companion){
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
        UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN
                ?UclampTransaction.Setting.MAX:UclampTransaction.Setting.MIN;
        return d!=null && requested.equals(UclampTransaction.normalize(setting,d.value(setting.node)))
                && companion.equals(UclampTransaction.normalize(other,d.value(other.node)))
                && UclampTransaction.compatible(d.value(UclampTransaction.Setting.MIN.node),d.value(UclampTransaction.Setting.MAX.node));
    }
    private static Set<String> storage(HardwareSnapshot snapshot,String path,String node){
        if(!SystemTuningTransaction.supportedQueue(path) ||
                !("scheduler".equals(node)||"read_ahead_kb".equals(node)))return null;
        Set<String> out=new LinkedHashSet<>();
        return add(out,snapshot.storage,path,node)?out:null;
    }
    private static void boost(Set<String> out,HardwareSnapshot snapshot,String path){
        // Discovery records even absent/unknown optional attributes. Refresh
        // them on demand so a disabled boost cannot remain cached as enabled.
        for(HardwareSnapshot.Device d:snapshot.cpu)if(path.equals(d.path))
            for(String field:new String[]{"scaling_boost_frequencies","boost","global_boost"})
                if(d.fields.containsKey(field))out.add(path+"/"+field);
    }
    private static boolean readable(HardwareSnapshot.Device d,String node){
        String value=d.fields.get(node);
        return value!=null && !value.isEmpty() && !"Unavailable".equals(value);
    }
    private static boolean add(Set<String> out,List<HardwareSnapshot.Device> devices,String path,String... nodes){
        for(HardwareSnapshot.Device d:devices)if(path.equals(d.path)){
            for(String node:nodes)if(!readable(d,node))return false;
            for(String node:nodes)out.add(path+"/"+node);
            return true;
        }
        return false;
    }
    private static void optional(Set<String> out,List<HardwareSnapshot.Device> devices,String path,String... nodes){
        for(HardwareSnapshot.Device d:devices)if(path.equals(d.path))
            for(String node:nodes)if(readable(d,node))out.add(path+"/"+node);
    }
}
