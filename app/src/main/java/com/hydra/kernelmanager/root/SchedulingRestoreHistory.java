// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

/** Session-scoped restoration ownership keyed by exact scheduling group and field. */
public final class SchedulingRestoreHistory {
    public enum Field {
        CPUSET("cpus",null,null),
        UCLAMP_MIN("cpu.uclamp.min",UclampTransaction.Setting.MIN,null),
        UCLAMP_MAX("cpu.uclamp.max",UclampTransaction.Setting.MAX,null),
        HISPEED_FREQ("hispeed_freq",null,GovernorTunableTransaction.Setting.HISPEED_FREQ),
        HISPEED_LOAD("hispeed_load",null,GovernorTunableTransaction.Setting.HISPEED_LOAD),
        UP_RATE("up_rate_limit_us",null,GovernorTunableTransaction.Setting.UP_RATE),
        DOWN_RATE("down_rate_limit_us",null,GovernorTunableTransaction.Setting.DOWN_RATE),
        RTG_BOOST_FREQ("rtg_boost_freq",null,GovernorTunableTransaction.Setting.RTG_BOOST_FREQ),
        HISPEED_COND_FREQ("hispeed_cond_freq",null,GovernorTunableTransaction.Setting.HISPEED_COND_FREQ),
        ADAPTIVE_LEVEL_1("adaptive_level_1",null,GovernorTunableTransaction.Setting.ADAPTIVE_LEVEL_1),
        ADAPTIVE_LOW_FREQ("adaptive_low_freq",null,GovernorTunableTransaction.Setting.ADAPTIVE_LOW_FREQ),
        ADAPTIVE_HIGH_FREQ("adaptive_high_freq",null,GovernorTunableTransaction.Setting.ADAPTIVE_HIGH_FREQ),
        ADAPTIVE_LEVEL_2("adaptive_level_2",null,GovernorTunableTransaction.Setting.ADAPTIVE_LEVEL_2),
        PREDICTIVE_LOAD("pl",null,GovernorTunableTransaction.Setting.PREDICTIVE_LOAD),
        BOOST("boost",null,GovernorTunableTransaction.Setting.BOOST);
        public final String node;
        public final UclampTransaction.Setting clamp;
        public final GovernorTunableTransaction.Setting walt;
        Field(String node,UclampTransaction.Setting clamp,GovernorTunableTransaction.Setting walt) {
            this.node=node; this.clamp=clamp; this.walt=walt;
        }
        public static Field of(UclampTransaction.Setting s) {
            for (Field f:values()) if (s!=null && f.clamp==s) return f;
            return null;
        }
        public static Field of(GovernorTunableTransaction.Setting s) {
            for (Field f:values()) if (s!=null && f.walt==s) return f;
            return null;
        }
    }
    private final Map<String,Map<Field,CpuRestoreHistory.Entry>> entries=new HashMap<>();
    public synchronized void invalidateTopology(){
        for(Map.Entry<String,Map<Field,CpuRestoreHistory.Entry>> group:entries.entrySet())
            for(Field field:group.getValue().keySet())
                if(field==Field.CPUSET||field.walt!=null)invalidate(group.getKey(),field);
    }
    public static boolean supported(String path,Field f) {
        return f!=null && (f==Field.CPUSET ? CpusetTransaction.supported(path)
                : f.clamp!=null ? UclampTransaction.supported(path) : GovernorTunableTransaction.supported(path));
    }
    private static boolean valid(Field f,String value) {
        return f!=null && (f==Field.CPUSET ? CpusetTransaction.validMask(value)
                : f.clamp!=null ? UclampTransaction.valid(f.clamp,value) : GovernorTunableTransaction.valid(f.walt,value));
    }
    public synchronized CpuRestoreHistory.Entry get(String path,Field f) {
        Map<Field,CpuRestoreHistory.Entry> fields=entries.get(path);
        return fields==null?null:fields.get(f);
    }
    public synchronized void invalidate(String path,Field f) {
        CpuRestoreHistory.Entry old=get(path,f);
        if (old!=null && !old.uncertain)
            entries.get(path).put(f,new CpuRestoreHistory.Entry(old.original,old.lastApplied,true));
    }
    public synchronized void invalidateAffected(String path,Field f) {
        invalidate(path,f);
        if (f==null) return;
        if (f.clamp!=null) {
            invalidate(path,Field.UCLAMP_MIN);
            invalidate(path,Field.UCLAMP_MAX);
        }
        if (f.walt!=null) invalidateWaltField(f);
    }
    public synchronized void invalidateWaltField(Field f) {
        if (f==null || f.walt==null) return;
        for (String path:entries.keySet()) invalidate(path,f);
    }
    private void observeValue(String path,Field f,String value) {
        CpuRestoreHistory.Entry e=get(path,f);
        if (e!=null && (!valid(f,value) || !e.lastApplied.equals(value))) invalidate(path,f);
    }
    public synchronized void record(String path,Field f,SystemTuningTransaction.Result result) {
        if (!supported(path,f) || result==null) return;
        if (result.status==CpuLimitTransaction.Status.UNCERTAIN || result.companionChanged) {
            invalidateAffected(path,f);
            if (f.walt!=null && result.companionChanged)
                for (Field field:Field.values()) if (field.walt!=null) invalidate(path,field);
            return;
        }
        if (result.status!=CpuLimitTransaction.Status.APPLIED) {
            if (result.original==null || result.observed==null) invalidate(path,f);
            else {
                observeValue(path,f,result.original);
                observeValue(path,f,result.observed);
            }
            return;
        }
        if (!valid(f,result.original) || !valid(f,result.requested)
                || !result.requested.equals(result.observed)) {
            invalidateAffected(path,f);
            return;
        }
        if (result.original.equals(result.observed)) return;
        CpuRestoreHistory.Entry old=get(path,f);
        String original=old!=null && !old.uncertain && old.lastApplied.equals(result.original)
                ?old.original:result.original;
        if (original.equals(result.observed)) {
            Map<Field,CpuRestoreHistory.Entry> fields=entries.get(path);
            if (fields!=null) {
                fields.remove(f);
                if (fields.isEmpty()) entries.remove(path);
            }
        } else entries.computeIfAbsent(path,k->new HashMap<>()).put(f,
                new CpuRestoreHistory.Entry(original,result.observed,false));
    }
    public static String node(String path,Field f){return f==Field.CPUSET?CpusetTransaction.node(path):f.node;}
    public static String current(HardwareSnapshot.Device d,Field f) {
        if (d==null || !supported(d.path,f)) return null;
        if (f==Field.CPUSET) {
            String mask=CpusetTransaction.normalize(d.value(CpusetTransaction.node(d.path)));
            return mask.equals(CpusetTransaction.normalize(d.value(CpusetTransaction.effectiveNode(d.path)))) && !mask.isEmpty()?mask:null;
        }
        if (f.clamp!=null) return UclampTransaction.normalize(f.clamp,d.value(f.node));
        return d.value(f.node);
    }
    public static String companion(HardwareSnapshot.Device d,Field f) {
        if (d==null || f==null || f.clamp==null) return null;
        UclampTransaction.Setting other=f.clamp==UclampTransaction.Setting.MIN
                ?UclampTransaction.Setting.MAX:UclampTransaction.Setting.MIN;
        return UclampTransaction.normalize(other,d.value(other.node));
    }
    public synchronized void observe(HardwareSnapshot snapshot) {
        if (snapshot==null) return;
        for (Map.Entry<String,Map<Field,CpuRestoreHistory.Entry>> item:entries.entrySet()) {
            String path=item.getKey();
            HardwareSnapshot.Device d=CpusetTransaction.find(snapshot,path);
            for (Field f:item.getValue().keySet()) {
                if (f.walt!=null) {
                    HardwareSnapshot.Device policy=GovernorTunableTransaction.policy(snapshot,path);
                    if (policy==null || !"walt".equals(policy.value("scaling_governor"))) {
                        invalidate(path,f); continue;
                    }
                }
                if (f.clamp!=null && !UclampTransaction.compatible(
                        UclampTransaction.normalize(UclampTransaction.Setting.MIN,d==null?null:d.value("cpu.uclamp.min")),
                        UclampTransaction.normalize(UclampTransaction.Setting.MAX,d==null?null:d.value("cpu.uclamp.max")))) {
                    invalidate(path,f); continue;
                }
                observeValue(path,f,current(d,f));
            }
        }
    }
    public static boolean eligible(HardwareSnapshot snapshot,HardwareSnapshot.Device d,Field f,
            CpuRestoreHistory.Entry e) {
        return eligible(snapshot,d,f,e,null);
    }
    public static boolean eligible(HardwareSnapshot snapshot,HardwareSnapshot.Device d,Field f,
            CpuRestoreHistory.Entry e,String plannedCompanion) {
        if (d==null || !supported(d.path,f) || e==null || !valid(f,e.original)
                || !e.canRestore(current(d,f))) return false;
        if (f==Field.CPUSET)
            return CpusetTransaction.permits(d.path,CpusetTransaction.allowed(snapshot,d),e.original);
        if (f.clamp!=null) {
            UclampTransaction.Setting other=f.clamp==UclampTransaction.Setting.MIN
                    ?UclampTransaction.Setting.MAX:UclampTransaction.Setting.MIN;
            String bound=plannedCompanion!=null?UclampTransaction.normalize(other,plannedCompanion):companion(d,f);
            return !UclampTransaction.choices(d,f.clamp).isEmpty()
                    && UclampTransaction.permits(f.clamp,e.lastApplied,bound,e.original);
        }
        return GovernorTunableTransaction.canRestore(snapshot,d,f.walt,e.original);
    }
}
