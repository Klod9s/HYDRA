// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import java.util.*;

/** Guarded hotplug plans. Only fixed CPU online nodes can be targeted. */
public final class CpuHotplugTransaction {
    public static final String ROOT="/sys/devices/system/cpu";
    public static final String INFO=ROOT+"/hydra_core_control";
    private CpuHotplugTransaction(){}

    public static final class Topology {
        public final List<Integer> present,online;
        private final Set<Integer> writable;
        Topology(List<Integer> present,List<Integer> online,Set<Integer> writable){
            this.present=present;this.online=online;
            this.writable=Collections.unmodifiableSet(new HashSet<>(writable));
        }
        public boolean canToggle(int cpu){return cpu>0 && present.contains(cpu) && writable.contains(cpu);}
        public boolean canOffline(int cpu){return canToggle(cpu)&&online.contains(cpu)&&online.size()>2&&online.contains(0);}
        public List<Integer> offlineWritable(){
            List<Integer> out=new ArrayList<>();
            for(int cpu:present)if(canToggle(cpu)&&!online.contains(cpu))out.add(cpu);
            return Collections.unmodifiableList(out);
        }
        public boolean sameTopology(Topology other){
            return other!=null&&present.equals(other.present)&&online.equals(other.online);
        }
    }
    public static Topology inspect(HardwareSnapshot snapshot){
        HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,INFO);
        if(d==null)return null;
        List<Integer> present=SchedulingPresentation.cpuList(d.value("present"));
        List<Integer> possible=SchedulingPresentation.cpuList(d.value("possible"));
        List<Integer> online=SchedulingPresentation.cpuList(d.value("online"));
        if(present.isEmpty()||present.size()>128||online.isEmpty()||!possible.containsAll(present)||!present.containsAll(online))return null;
        Set<Integer> writable=new HashSet<>();
        for(int cpu:present){
            String value=d.value("cpu"+cpu);
            if(!"Unavailable".equals(value)&&!(online.contains(cpu)?"1":"0").equals(value))return null;
            if(cpu>0&&("0".equals(value)||"1".equals(value))&&"yes".equals(d.value("cpu"+cpu+"_writable")))
                writable.add(cpu);
        }
        return new Topology(present,online,writable);
    }
    /** The independently read Cpuset topology must agree with the final core probe. */
    static boolean coherentRefresh(HardwareSnapshot snapshot,Topology before){
        Topology after=inspect(snapshot);
        if(before==null||!before.sameTopology(after))return false;
        HardwareSnapshot.Device global=CpusetTransaction.find(snapshot,ROOT);
        HardwareSnapshot.Device core=CpusetTransaction.find(snapshot,INFO);
        if(global==null||core==null)return false;
        for(String field:new String[]{"possible","present","online"}){
            List<Integer> actual=SchedulingPresentation.cpuList(global.value(field));
            if(actual.isEmpty()||!actual.equals(SchedulingPresentation.cpuList(core.value(field))))return false;
        }
        return true;
    }
    /** Only a single offline operation, or an ordered set of offline cores to enable. */
    public static boolean validRequest(Topology t,List<Integer> cpus,boolean enable){
        if(t==null||cpus==null||cpus.isEmpty()||cpus.size()>128||new HashSet<>(cpus).size()!=cpus.size())return false;
        if(!enable)return cpus.size()==1&&cpus.get(0)!=null&&t.canOffline(cpus.get(0));
        for(Integer cpu:cpus)if(cpu==null||!t.canToggle(cpu)||t.online.contains(cpu))return false;
        return true;
    }
    /** Plan a reviewed final mask, enabling before disabling to preserve capacity.
     * Every individual offline still requires live Cpuset validation at execution. */
    /** Only arm a tested reduced mask. Every missing core must be controllable. */
    public static String bootMask(Topology t){
        if(t==null||t.present.equals(t.online)||plan(t,t.online)==null)return "";
        for(int cpu:t.present)if(!t.online.contains(cpu)&&!t.canToggle(cpu))return "";
        return CpusetTransaction.canonical(t.present)+"|"+CpusetTransaction.canonical(t.online);
    }
    static List<Integer> bootTarget(Topology live,String mask){
        if(live==null||mask==null||mask.length()>1024)return null;
        String prefix=CpusetTransaction.canonical(live.present)+"|";
        if(!mask.startsWith(prefix))return null;
        String raw=mask.substring(prefix.length());
        List<Integer> target=SchedulingPresentation.cpuList(raw);
        if(target.isEmpty()||!raw.equals(CpusetTransaction.canonical(target))||target.equals(live.present)
                ||!live.online.containsAll(target)||plan(live,target)==null)return null;
        return target;
    }
    public static Map<Integer,Boolean> plan(Topology topology,Collection<Integer> desired){
        if(topology==null||desired==null||desired.size()>128)return null;
        Set<Integer> target=new HashSet<>(desired);
        if(target.size()!=desired.size()||!topology.present.containsAll(target)
                ||target.size()<2||!target.contains(0))return null;
        Map<Integer,Boolean> changes=new LinkedHashMap<>();
        for(int cpu:topology.present)if(target.contains(cpu)&&!topology.online.contains(cpu)){
            if(!topology.canToggle(cpu))return null;
            changes.put(cpu,true);
        }
        for(int cpu:topology.present)if(!target.contains(cpu)&&topology.online.contains(cpu)){
            if(!topology.canToggle(cpu))return null;
            changes.put(cpu,false);
        }
        return Collections.unmodifiableMap(changes);
    }
    static List<Integer> expectedAfter(Topology t,int cpu,boolean enable){
        TreeSet<Integer> after=new TreeSet<>(t.online);
        if(enable)after.add(cpu);else after.remove(cpu);
        return new ArrayList<>(after);
    }
    /** Reject unrecognized mounts, delegated v1 roots and ambiguous cgroup layouts. */
    static int cpusetMounts(String mountinfo){
        int flags=0;
        if(mountinfo==null||mountinfo.isEmpty())return -1;
        for(String line:mountinfo.split("\n")){
            if(line.trim().isEmpty())continue;
            String[] sides=line.split(" - ",2);
            if(sides.length!=2)return -1;
            String[] a=sides[0].split(" "),z=sides[1].split(" ");
            if(a.length<6||z.length<3)return -1;
            if("cgroup".equals(z[0])&&Arrays.asList(z[2].split(",")).contains("cpuset")){
                if(!"/".equals(a[3])||!"/dev/cpuset".equals(a[4])||(flags&1)!=0)return -1;
                flags|=1;
            }else if("cgroup2".equals(z[0])){
                if(!"/".equals(a[3])||!"/sys/fs/cgroup".equals(a[4])||(flags&2)!=0)return -1;
                flags|=2;
            }
        }
        return (flags&1)==0?-1:flags;
    }
    /** Every nonempty configured/effective cpuset must retain an online CPU.
     * Empty task-free groups are emitted separately by the read-only probe. */
    static boolean safeMasks(String output,List<Integer> remaining){
        if(output==null||remaining==null||remaining.isEmpty())return false;
        int masks=0,groups=0;
        for(String line:output.split("\n")){
            if(line.trim().isEmpty())continue;
            if(line.equals("G")){if(++groups>512)return false;continue;}
            if(!line.startsWith("M\t")||++masks>2048)return false;
            List<Integer> cpus=SchedulingPresentation.cpuList(line.substring(2));
            if(cpus.isEmpty()||Collections.disjoint(cpus,remaining))return false;
        }
        return groups>0&&masks>0;
    }
}
