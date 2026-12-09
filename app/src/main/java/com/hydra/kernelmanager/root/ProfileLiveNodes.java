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
            HardwareSnapshot.Page page=TuningProfile.page(key);
            if(!snapshot.loaded(page))return null;
            String base=key.substring(0,key.lastIndexOf('/'));
            Set<String> scope;
            switch(page){
                case CPU: scope=forScope(snapshot,"CPU",base);break;
                case GPU: scope=forScope(snapshot,"GPU",null);break;
                case MEMORY:scope=forScope(snapshot,"VM",null);break;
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
                break;
            case "GPU":
                if(!add(out,snapshot.gpu,GPU,"min_freq","max_freq","available_frequencies") ||
                        !add(out,snapshot.gpu,KGSL,"max_gpuclk"))return null;
                optional(out,snapshot.gpu,GPU,"governor","available_governors");
                break;
            case "VM":
                if(!add(out,snapshot.memory,VM,"swappiness","dirty_ratio","dirty_background_ratio","dirty_bytes","dirty_background_bytes"))return null;
                break;
            default:return null;
        }
        return out;
    }
    private static boolean add(Set<String> out,List<HardwareSnapshot.Device> devices,String path,String... nodes){
        for(HardwareSnapshot.Device d:devices)if(path.equals(d.path)){
            for(String node:nodes)if(!d.fields.containsKey(node))return false;
            for(String node:nodes)out.add(path+"/"+node);
            return true;
        }
        return false;
    }
    private static void optional(Set<String> out,List<HardwareSnapshot.Device> devices,String path,String... nodes){
        for(HardwareSnapshot.Device d:devices)if(path.equals(d.path))
            for(String node:nodes)if(d.fields.containsKey(node))out.add(path+"/"+node);
    }
}
