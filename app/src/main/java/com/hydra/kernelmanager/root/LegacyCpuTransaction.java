// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.LegacyCpuDiscovery;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Manual legacy transactions. Identity and last observations are rechecked
 * before every write (including rollback). No numeric policy ID translation.
 */
final class LegacyCpuTransaction {
    interface Access extends KernelReadIo {
        HardwareSnapshot discover() throws IOException;
        boolean write(String path,String value) throws IOException;
    }
    private LegacyCpuTransaction(){}
    private static final class Guard implements CpuLimitTransaction.Io,CpuGovernorTransaction.Io {
        final Access access;
        final HardwareSnapshot.Device identity;
        final Map<String,String> seen=new LinkedHashMap<>();
        Guard(Access access,HardwareSnapshot.Device identity){this.access=access;this.identity=identity;}
        HardwareSnapshot.Device check() throws IOException {
            HardwareSnapshot.Device fresh=LegacyCpuDiscovery.writableRepresentative(access.discover(),identity.path);
            if(!LegacyCpuDiscovery.sameIdentity(identity,fresh))throw new IOException("Legacy CPUFreq identity changed.");
            return fresh;
        }
        void verifyFinal(String target,String expected,String companion) throws IOException {
            HardwareSnapshot.Device fresh=check();
            if(!expected.equals(fresh.value(target).trim()))
                throw new IOException("Legacy CPUFreq value changed after read-back.");
            if(companion!=null){
                String previous=seen.get(identity.path+"/"+companion);
                if(previous==null || !previous.equals(fresh.value(companion).trim()))
                    throw new IOException("Legacy CPUFreq companion changed after read-back.");
            }
        }
        @Override public boolean reviewDrift(String path,long min,long max)throws IOException{
            HardwareSnapshot.Device fresh=check();
            return path.equals(identity.path) && Long.toString(min).equals(identity.value("cpuinfo_min_freq"))
                    && Long.toString(max).equals(identity.value("cpuinfo_max_freq"))
                    && identity.value("cpuinfo_min_freq").equals(fresh.value("cpuinfo_min_freq"))
                    && identity.value("cpuinfo_max_freq").equals(fresh.value("cpuinfo_max_freq"));
        }
        @Override public String read(String path)throws IOException{return readMany(path)[0];}
        @Override public String[] readMany(String... paths)throws IOException{
            String[] values=access.readMany(paths);
            for(int i=0;i<paths.length;i++)seen.put(paths[i],values[i].trim());
            return values;
        }
        @Override public boolean write(String path,long value)throws IOException{return write(path,Long.toString(value));}
        @Override public boolean write(String path,String value)throws IOException{
            if(!path.equals(identity.path+"/scaling_min_freq") && !path.equals(identity.path+"/scaling_max_freq")
                    && !path.equals(identity.path+"/scaling_governor"))throw new IOException("Invalid legacy write node.");
            check();
            // Discovery may take time. Re-read every observed dependency just
            // before writing; never proceed on a stale companion or table.
            String[] paths=seen.keySet().toArray(new String[0]);
            String[] values=access.readMany(paths);
            for(int i=0;i<paths.length;i++)if(!seen.get(paths[i]).equals(values[i].trim()))
                throw new IOException("Legacy CPUFreq values changed before write.");
            return access.write(path,value);
        }
    }
    static CpuLimitTransaction.Result limit(Access access,HardwareSnapshot snapshot,String path,
            CpuLimitTransaction.Limit limit,long expected,long requested){
        HardwareSnapshot.Device identity=LegacyCpuDiscovery.writableRepresentative(snapshot,path);
        if(identity==null)return new CpuLimitTransaction.Result(CpuLimitTransaction.Status.REJECTED,"Legacy policy identity unavailable.",-1,requested,-1);
        Guard guard=new Guard(access,identity);
        try{guard.check();}catch(IOException e){return new CpuLimitTransaction.Result(CpuLimitTransaction.Status.REJECTED,e.getMessage(),-1,requested,-1);}
        CpuLimitTransaction.Result result=CpuLimitTransaction.legacy(guard,path,limit,expected,requested);
        try{
            if(result.status==CpuLimitTransaction.Status.APPLIED || result.status==CpuLimitTransaction.Status.UNCHANGED
                    || result.status==CpuLimitTransaction.Status.ROLLED_BACK){
                boolean min=limit==CpuLimitTransaction.Limit.MIN;
                guard.verifyFinal(min?"scaling_min_freq":"scaling_max_freq",Long.toString(result.observed),
                        min?"scaling_max_freq":"scaling_min_freq");
            }else guard.check();
        }catch(IOException e){return new CpuLimitTransaction.Result(
                result.status==CpuLimitTransaction.Status.REJECTED?result.status:CpuLimitTransaction.Status.UNCERTAIN,
                e.getMessage(),result.original,requested,result.observed);}
        return result;
    }
    static CpuGovernorTransaction.Result governor(Access access,HardwareSnapshot snapshot,String path,String expected,String requested){
        HardwareSnapshot.Device identity=LegacyCpuDiscovery.writableRepresentative(snapshot,path);
        if(identity==null)return new CpuGovernorTransaction.Result(CpuLimitTransaction.Status.REJECTED,"Legacy policy identity unavailable.",null,requested,null);
        Guard guard=new Guard(access,identity);
        try{guard.check();}catch(IOException e){return new CpuGovernorTransaction.Result(CpuLimitTransaction.Status.REJECTED,e.getMessage(),null,requested,null);}
        CpuGovernorTransaction.Result result=CpuGovernorTransaction.legacy(guard,path,expected,requested);
        try{
            if(result.status==CpuLimitTransaction.Status.APPLIED || result.status==CpuLimitTransaction.Status.UNCHANGED)
                guard.verifyFinal("scaling_governor",result.observed,null);
            else guard.check();
        }catch(IOException e){return new CpuGovernorTransaction.Result(
                result.status==CpuLimitTransaction.Status.REJECTED?result.status:CpuLimitTransaction.Status.UNCERTAIN,
                e.getMessage(),result.original,requested,result.observed);}
        return result;
    }
}
