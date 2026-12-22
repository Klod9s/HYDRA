// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.SchedutilCatalog;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import java.io.IOException;
import java.util.*;

/** Manual standard schedutil rate_limit_us only. Shared scope is one transaction. */
public final class SchedutilTransaction {
    private SchedutilTransaction(){}
    interface Io {
        HardwareSnapshot discover() throws IOException;
        boolean writable(String node) throws IOException;
        void write(String node,String value) throws IOException;
    }
    static final class Result {
        final CpuLimitTransaction.Status status;
        final String detail,original,observed;
        final HardwareSnapshot snapshot;
        Result(CpuLimitTransaction.Status status,String detail,String original,String observed,HardwareSnapshot snapshot){
            this.status=status;this.detail=detail;this.original=original;this.observed=observed;this.snapshot=snapshot;
        }
    }
    private static Map<String,List<String>> topology(HardwareSnapshot snapshot){
        Map<String,List<String>> result=new TreeMap<>();
        for(HardwareSnapshot.Device d:snapshot.cpu){
            String raw=d.value("related_cpus").trim().replaceAll("\\s*,\\s*",",").replaceAll("\\s+",",");
            result.put(d.path,Arrays.asList(d.value("scaling_governor"),d.value("scaling_driver"),
                    SchedulingPresentation.cpuList(raw).toString()));
        }
        return result;
    }
    private static Map<String,Map<String,String>> scopes(HardwareSnapshot s,String target){
        Map<String,Map<String,String>> out=new TreeMap<>();
        for(HardwareSnapshot.Device d:s.scheduling)if(SchedutilCatalog.supported(d.path)){
            Map<String,String> fields=new TreeMap<>(d.fields);
            if(d.path.equals(target))fields.remove(SchedutilCatalog.RATE);
            out.put(d.path,fields);
        }
        return out;
    }
    static boolean sameProfileScope(HardwareSnapshot before,HardwareSnapshot after,String path){
        if(!SchedutilCatalog.profileEligible(before,path)||!SchedutilCatalog.profileEligible(after,path))return false;
        SchedutilCatalog.Candidate a=SchedutilCatalog.find(before,path),b=SchedutilCatalog.find(after,path);
        return new TreeSet<>(a.policies).equals(new TreeSet<>(b.policies))&&topology(before).equals(topology(after));
    }
    /** Ignore only governor values deliberately managed on other policies. */
    static boolean sameManagedScope(HardwareSnapshot before,HardwareSnapshot after,String path,Set<String> keys){
        if(!SchedutilCatalog.profileEligible(before,path)||!SchedutilCatalog.profileEligible(after,path))return false;
        Map<String,List<String>> a=topology(before),b=topology(after);
        if(!a.keySet().equals(b.keySet()))return false;
        for(String policy:a.keySet()){
            int from=!path.equals(policy+"/schedutil")&&keys.contains(policy+"/scaling_governor")?1:0;
            if(!a.get(policy).subList(from,3).equals(b.get(policy).subList(from,3)))return false;
        }
        return SchedutilCatalog.find(before,path).policies.equals(SchedutilCatalog.find(after,path).policies);
    }
    /** Manual batches may include more than one rate, but never a governor switch on that policy.
     * Compare ownership independently of other intentionally changed rates. */
    static boolean sameManualScope(HardwareSnapshot before,HardwareSnapshot after,String path){
        SchedutilCatalog.Candidate a=SchedutilCatalog.find(before,path),b=SchedutilCatalog.find(after,path);
        return a!=null&&a.eligible&&b!=null&&b.eligible
                &&new TreeSet<>(a.policies).equals(new TreeSet<>(b.policies))
                &&topology(before).equals(topology(after));
    }
    static boolean compatibleBatchKeys(Collection<String> keys){
        boolean global=false,governor=false;
        for(String key:keys){
            if(com.hydra.kernelmanager.profiles.AutoProfilePlan.conflictingRate(key,keys))return false;
            global|=key.equals(SchedutilCatalog.GLOBAL+"/"+SchedutilCatalog.RATE);
            governor|=key.startsWith(SchedutilCatalog.ROOT)&&key.endsWith("/scaling_governor");
        }
        return !global||!governor;
    }
    static boolean confirms(HardwareSnapshot before,HardwareSnapshot after,String path,String value){
        SchedutilCatalog.Candidate a=SchedutilCatalog.find(before,path),b=SchedutilCatalog.find(after,path);
        return a!=null&&a.eligible&&b!=null&&b.eligible&&value!=null&&value.equals(b.rate)
                &&new TreeSet<>(a.policies).equals(new TreeSet<>(b.policies))
                &&topology(before).equals(topology(after))&&scopes(before,path).equals(scopes(after,path));
    }
    static String guardedWriteCommand(HardwareSnapshot fresh,String path,String expected,String value){
        SchedutilCatalog.Candidate c=SchedutilCatalog.find(fresh,path);
        if(c==null||!c.eligible||!SchedutilCatalog.validRate(expected)||!expected.equals(c.rate)
                ||!SchedutilCatalog.validRate(value))throw new IllegalArgumentException("Invalid schedutil write");
        String node=path+"/"+SchedutilCatalog.RATE;
        StringBuilder cmd=new StringBuilder("test \"$(readlink -f '").append(node)
                .append("' 2>/dev/null)\" = '").append(node).append("' && ");
        for(HardwareSnapshot.Device p:fresh.cpu){
            String governor=p.value("scaling_governor");
            if(!p.path.matches(SchedutilCatalog.ROOT+"policy(0|[1-9][0-9]{0,5})")
                    ||!CpuGovernorTransaction.validName(governor)||"Unavailable".equals(governor))
                throw new IllegalArgumentException("Invalid policy scope");
            cmd.append("test \"$(cat '").append(p.path).append("/scaling_governor' 2>/dev/null)\" = '")
                    .append(governor).append("' && ");
        }
        return cmd.append("test \"$(cat '").append(node).append("' 2>/dev/null)\" = '")
                .append(expected).append("' && test -w '").append(node)
                .append("' && printf '%s\\n' '").append(value).append("' > '").append(node).append("'").toString();
    }
    static Result run(Io io,HardwareSnapshot expected,String path,String requested,boolean restore){
        SchedutilCatalog.Candidate c=SchedutilCatalog.find(expected,path);
        if(io==null||c==null||!c.eligible||!SchedutilCatalog.validRate(requested)
                ||(!restore&&!SchedutilCatalog.choices(c).contains(requested)))
            return new Result(CpuLimitTransaction.Status.REJECTED,"Unsupported schedutil request.",null,null,null);
        String original=c.rate,node=path+"/"+SchedutilCatalog.RATE;
        boolean attempted=false;
        try{
            HardwareSnapshot first=io.discover();
            if(!confirms(expected,first,path,original))
                return new Result(CpuLimitTransaction.Status.REJECTED,"Governor scope, rate or topology changed.",original,null,first);
            if(original.equals(requested))
                return new Result(CpuLimitTransaction.Status.UNCHANGED,"Already selected.",original,original,first);
            if(!io.writable(node))
                return new Result(CpuLimitTransaction.Status.REJECTED,"Rate limit is not writable.",original,original,first);
            HardwareSnapshot checked=io.discover();
            if(!confirms(first,checked,path,original))
                return new Result(CpuLimitTransaction.Status.REJECTED,"Governor state changed before write.",original,null,checked);
            attempted=true;
            io.write(node,requested);
            HardwareSnapshot after=io.discover();
            SchedutilCatalog.Candidate observed=SchedutilCatalog.find(after,path);
            String value=observed==null?null:observed.rate;
            if(confirms(checked,after,path,requested))
                return new Result(CpuLimitTransaction.Status.APPLIED,"Schedutil rate and scope verified.",original,value,after);
            return new Result(CpuLimitTransaction.Status.UNCERTAIN,"Rate or scope not verified. No retry or rollback.",original,value,null);
        }catch(IOException|RuntimeException e){
            return new Result(attempted?CpuLimitTransaction.Status.UNCERTAIN:CpuLimitTransaction.Status.REJECTED,
                    attempted?"Write outcome unknown; scan hardware.":"Unable to validate schedutil.",original,null,null);
        }
    }
}
