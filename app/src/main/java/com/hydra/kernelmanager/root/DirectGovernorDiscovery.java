// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.CpuBoost;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

/** Read-only discovery for the root helper; shell discovery remains the fallback. */
final class DirectGovernorDiscovery {
    private static final String ROOT="/sys/devices/system/cpu/cpufreq";
    private static final String[] CPU_FIELDS={
            "related_cpus","affected_cpus","scaling_driver","scaling_governor",
            "scaling_available_governors","scaling_available_frequencies","cpuinfo_min_freq",
            "cpuinfo_max_freq","scaling_min_freq","scaling_max_freq","scaling_cur_freq"};
    private static final String[] WALT_FIELDS={
            "rate_limit_us","up_rate_limit_us","down_rate_limit_us","hispeed_freq",
            "hispeed_load","target_loads","pl","rtg_boost_freq","adaptive_low_freq",
            "adaptive_high_freq","adaptive_level_1","adaptive_level_2","hispeed_cond_freq",
            "boost","zone_max_util_pct"};
    enum Kind { MISSING, DIRECTORY, REGULAR, OTHER }
    interface Source {
        Kind kind(String path) throws IOException;
        String[] list(String path) throws IOException;
        String read(String path) throws IOException;
        default String readBoostTable(String path)throws IOException{return read(path);}
        boolean writable(String path) throws IOException;
    }
    static final Source FILES=new Source(){
        public Kind kind(String path)throws IOException{
            try{
                int mode=Os.stat(path).st_mode;
                return OsConstants.S_ISDIR(mode)?Kind.DIRECTORY:
                        OsConstants.S_ISREG(mode)?Kind.REGULAR:Kind.OTHER;
            }catch(ErrnoException e){
                if(e.errno==OsConstants.ENOENT || e.errno==OsConstants.ENOTDIR)return Kind.MISSING;
                throw new IOException("stat failed",e);
            }
        }
        public String[] list(String path)throws IOException{
            String[] entries=new File(path).list();
            if(entries==null)throw new IOException("directory listing failed");
            return entries;
        }
        public String read(String path)throws IOException{return DirectKernelIo.read(path);}
        public String readBoostTable(String path)throws IOException{return DirectKernelIo.readOptionalTable(path);}
        public boolean writable(String path){return new File(path).canWrite();}
    };
    private DirectGovernorDiscovery(){}
    private static List<String> policies(Source source)throws IOException{
        if(source.kind(ROOT)!=Kind.DIRECTORY)throw new IOException("CPU policy root unavailable");
        String[] names=source.list(ROOT);
        if(names.length>256)throw new IOException("CPU directory too large");
        Arrays.sort(names);
        List<String> out=new ArrayList<>();
        for(String name:names){
            if(!name.matches("policy[0-9].*"))continue;
            String path=ROOT+"/"+name;
            if(!name.matches("policy(0|[1-9][0-9]{0,5})"))throw new IOException("Unexpected policy name");
            Kind kind=source.kind(path);
            if(kind==Kind.DIRECTORY)out.add(path);
            else if(kind==Kind.MISSING)throw new IOException("Policy topology changed");
        }
        if(out.isEmpty() || out.size()>64)throw new IOException("Unsupported policy count");
        return out;
    }
    static HardwareSnapshot scan(Source source,boolean governor)throws IOException{
        return scan(source,governor,false);
    }

    /** Governor changes can create or remove shared and per-policy directories.
     * Rediscover all of them, including diagnostic-only global WALT, rather
     * than trusting a previously loaded governor page. */
    static HardwareSnapshot scanAfterSwitch(Source source)throws IOException{
        return scan(source,true,true);
    }

    private static HardwareSnapshot scan(Source source,boolean governor,boolean afterSwitch)throws IOException{
        List<String> policies=policies(source),walt=new ArrayList<>();
        StringBuilder rows=new StringBuilder();
        for(String path:policies){
            emit(rows,"CPU",path,"interface","cpufreq");
            for(String field:CPU_FIELDS)readField(source,rows,"CPU",path,field);
            for(String field:new String[]{CpuBoost.TABLE,CpuBoost.POLICY,CpuBoost.GLOBAL}){
                String node=CpuBoost.actualPath(path+"/"+field),value=CpuBoost.UNKNOWN;
                try{
                    Kind kind=source.kind(node);
                    if(kind==Kind.MISSING)value=CpuBoost.ABSENT;
                    else if(kind==Kind.REGULAR){
                        String read=CpuBoost.TABLE.equals(field)?source.readBoostTable(node):source.read(node);
                        if(CpuBoost.TABLE.equals(field)&&read!=null&&read.trim().isEmpty())value=CpuBoost.EMPTY;
                        else if(read!=null && !read.trim().isEmpty() && !read.matches("(?s).*[\\n\\r\\t].*"))value=read.trim();
                    }
                }catch(IOException | RuntimeException ignored){} // Optional capability; fail closed.
                emit(rows,"CPU",path,field,value);
                if(!CpuBoost.TABLE.equals(field)){
                    boolean writable=false;
                    try{writable=("0".equals(value)||"1".equals(value))&&source.writable(node);}
                    catch(IOException | RuntimeException ignored){}
                    emit(rows,"CPU",path,field+"_writable",writable?"yes":"no");
                }
            }
            if(governor){
                String dir=path+"/walt";
                Kind kind=source.kind(dir);
                if(kind==Kind.DIRECTORY){
                    walt.add(dir);
                    if(walt.size()>12)throw new IOException("Unsupported WALT policy count");
                    for(String field:WALT_FIELDS)
                        readField(source,rows,"SCHED",dir,field,
                                GovernorTunableTransaction.fromNode(field)!=null);
                }else if(kind!=Kind.MISSING)throw new IOException("Unexpected WALT interface");
            }
        }
        String globalWalt=ROOT+"/walt";
        boolean globalWaltPresent=false;
        if(afterSwitch){
            Kind kind=source.kind(globalWalt);
            globalWaltPresent=kind==Kind.DIRECTORY;
            if(globalWaltPresent){
                for(String field:WALT_FIELDS)readField(source,rows,"SCHED",globalWalt,field);
            }else if(kind!=Kind.MISSING)throw new IOException("Unexpected global WALT interface");
        }
        if(governor){
            List<String> candidates=new ArrayList<>();
            candidates.add(ROOT+"/schedutil");
            for(String path:policies)candidates.add(path+"/schedutil");
            List<String> present=new ArrayList<>();
            for(String dir:candidates){
                Kind kind=source.kind(dir);
                if(kind==Kind.MISSING)continue;
                if(kind!=Kind.DIRECTORY)throw new IOException("Unexpected schedutil interface");
                present.add(dir);
                emit(rows,"SCHED",dir,"interface","schedutil");
                for(String field:new String[]{"rate_limit_us","up_rate_limit_us","down_rate_limit_us"})
                    readField(source,rows,"SCHED",dir,field,true);
                // Match the older full post-switch diagnostic scope, without
                // reading the rate nodes twice or turning these into controls.
                if(afterSwitch)for(String field:WALT_FIELDS){
                    if(!"rate_limit_us".equals(field) && !"up_rate_limit_us".equals(field)
                            && !"down_rate_limit_us".equals(field))
                        readField(source,rows,"SCHED",dir,field);
                }
            }
            for(String dir:candidates)
                if((source.kind(dir)==Kind.DIRECTORY)!=present.contains(dir))
                    throw new IOException("Schedutil topology changed");
        }
        if(governor){
            List<String> conservative=new ArrayList<>();
            conservative.add(ROOT+"/conservative");
            for(String path:policies)conservative.add(path+"/conservative");
            for(String dir:conservative){
                try{
                    if(source.kind(dir)!=Kind.DIRECTORY)continue;
                    for(String field:new String[]{"sampling_rate","sampling_rate_min","sampling_down_factor",
                            "up_threshold","down_threshold","freq_step","ignore_nice_load"}){
                        try{readField(source,rows,"SCHED",dir,field);}
                        catch(IOException | RuntimeException ignored){} // optional diagnostic-only node
                    }
                }catch(IOException | RuntimeException ignored){}
            }
        }
        if(!policies.equals(policies(source)))throw new IOException("CPU topology changed");
        if(governor){
            for(String path:policies){
                Kind kind=source.kind(path+"/walt");
                if((kind==Kind.DIRECTORY)!=walt.contains(path+"/walt"))
                    throw new IOException("Governor topology changed");
            }
        }
        if(afterSwitch && (source.kind(globalWalt)==Kind.DIRECTORY)!=globalWaltPresent)
            throw new IOException("Global WALT topology changed");
        return HardwareSnapshot.parse(rows.toString());
    }
    private static void readField(Source source,StringBuilder rows,String group,String path,String field)throws IOException{
        readField(source,rows,group,path,field,false);
    }
    private static void readField(Source source,StringBuilder rows,String group,String path,String field,
            boolean checkWritable)throws IOException{
        String node=path+"/"+field;
        Kind kind=source.kind(node);
        if(kind==Kind.MISSING)return;
        if(kind!=Kind.REGULAR)throw new IOException("Unexpected kernel attribute");
        String value;
        try { value=source.read(node); }
        catch(IOException ex) {
            // Diagnostic-only list fields may be empty or multiline on vendor kernels.
            // Do not relax validation of any editable attribute.
            if("zone_max_util_pct".equals(field) && "Invalid kernel value".equals(ex.getMessage())) return;
            throw new IOException(node+": "+ex.getMessage(),ex);
        }
        if(value==null || value.trim().isEmpty() || value.indexOf('\n')>=0 ||
                value.indexOf('\r')>=0 || value.indexOf('\t')>=0)
            throw new IOException("Unsupported kernel attribute format");
        emit(rows,group,path,field,value);
        // The successful regular-file stat above is sufficient for this
        // advisory flag. Typed transactions still perform fresh validation.
        if(checkWritable)emit(rows,group,path,field+"_writable",source.writable(node)?"yes":"no");
    }
    private static void emit(StringBuilder rows,String group,String path,String field,String value)throws IOException{
        if(rows.length()+path.length()+field.length()+value.length()+16>65536)
            throw new IOException("Discovery response too large");
        rows.append(group).append('\t').append(path).append('\t').append(field).append('\t').append(value).append('\n');
    }
    /** Check every child including hidden entries. An ambiguous check must fall back. */
    static boolean leaf(Source source,String path)throws IOException{
        if(!CpusetTransaction.supported(path) && !UclampTransaction.supported(path))
            throw new IOException("Unsupported cgroup");
        if(source.kind(path)!=Kind.DIRECTORY)throw new IOException("Group unavailable");
        String[] children=source.list(path);
        if(children.length>256)throw new IOException("Group directory too large");
        for(String name:children){
            if(name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/')>=0)
                throw new IOException("Unexpected child name");
            Kind kind=source.kind(path+"/"+name);
            if(kind==Kind.DIRECTORY)return false;
            if(kind==Kind.MISSING)throw new IOException("Group topology changed");
        }
        if(source.kind(path)!=Kind.DIRECTORY)throw new IOException("Group topology changed");
        return true;
    }
}
