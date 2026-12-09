// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.*;
import com.hydra.kernelmanager.profiles.TuningProfile;
import java.util.*;

/** Translate saved typed values into ordinary reviewed HYDRA transactions. */
public final class ProfilePlanner {
    private ProfilePlanner() {}

    public static final class Review {
        public final List<RootController.BatchItem> changes=new ArrayList<>();
        public final List<String> unchanged=new ArrayList<>(), blocked=new ArrayList<>();
    }
    private static HardwareSnapshot.Device find(List<HardwareSnapshot.Device> devices,String path) {
        for (HardwareSnapshot.Device d:devices) if (path.equals(d.path)) return d;
        return null;
    }
    private static HardwareSnapshot.Device find(HardwareSnapshot s,HardwareSnapshot.Page page,String path) {
        switch(page) {
            case CPU: return find(s.cpu,path);
            case GPU: return find(s.gpu,path);
            case MEMORY: return find(s.memory,path);
            case STORAGE: return find(s.storage,path);
            default: return find(s.scheduling,path);
        }
    }
    private static final class Target {
        final String key,current,desired;
        final RootController.BatchAction action;
        Target(String key,String current,String desired,RootController.BatchAction action) {
            this.key=key; this.current=current; this.desired=desired; this.action=action;
        }
        RootController.BatchItem item() {
            return new RootController.BatchItem(key,key+"\n"+current+" → "+desired,desired,action);
        }
    }
    private static Target target(HardwareSnapshot s,String key,String desired) {
        if (s==null || !TuningProfile.valid(key,desired)) return null;
        HardwareSnapshot.Page page=TuningProfile.page(key);
        if (!s.loaded(page)) return null;
        int split=key.lastIndexOf('/');
        String path=key.substring(0,split),node=key.substring(split+1);
        HardwareSnapshot.Device d=find(s,page,path);
        String current=RootController.batchValue(s,key);
        if (d==null || !TuningProfile.valid(key,current)) return null;
        RootController.BatchAction action;
        switch(page) {
            case CPU: {
                int policy=Integer.parseInt(path.substring(path.lastIndexOf("policy")+6));
                if ("scaling_governor".equals(node)) {
                    List<String> choices=CpuGovernorTransaction.available(d.value("scaling_available_governors"));
                    if (!choices.contains(current) || !choices.contains(desired)) return null;
                    action=(c,f)->c.applyCpuGovernor(f,policy,current,desired);
                } else {
                    CpuLimitTransaction.Limit limit="scaling_min_freq".equals(node)?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX;
                    CpuFrequencyChoices choices=CpuFrequencyChoices.from(d,limit);
                    long before=Long.parseLong(current),after=Long.parseLong(desired);
                    if (choices.current!=before || !choices.values.contains(after)) return null;
                    action=(c,f)->c.applyCpuLimit(f,policy,limit,before,after);
                }
                break;
            }
            case GPU: {
                if ("governor".equals(node)) {
                    if (!GpuGovernorTransaction.canEdit(d) || !GpuGovernorTransaction.choices(d).contains(desired)) return null;
                    action=(c,f)->c.applyGpuGovernor(f,current,desired);
                } else {
                    GpuLimitTransaction.Limit limit="min_freq".equals(node)?GpuLimitTransaction.Limit.MIN:GpuLimitTransaction.Limit.MAX;
                    GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(d);
                    long before=Long.parseLong(current),after=Long.parseLong(desired);
                    long ceiling=RootController.batchGpuCeiling(s);
                    if (!caps.canEdit(limit) || !caps.choices(limit).contains(after) ||
                            !RootController.batchGpuFrequencyReviewed(s,after,ceiling)) return null;
                    action=(c,f)->RootController.batchGpuFrequencyReviewed(f,after,ceiling) && c.applyGpuLimit(f,limit,before,after);
                }
                break;
            }
            case CPUSET:
                if (!CpusetTransaction.permits(path,CpusetTransaction.allowed(s,d),desired)) return null;
                action=(c,f)->c.applyCpuset(f,path,current,desired);
                break;
            case UCLAMP: {
                UclampTransaction.Setting setting=TuningProfile.clamp(node);
                UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN?UclampTransaction.Setting.MAX:UclampTransaction.Setting.MIN;
                String companion=UclampTransaction.normalize(other,d.value(other.node));
                if (UclampTransaction.choices(d,setting).isEmpty() ||
                        !UclampTransaction.permits(setting,current,companion,desired)) return null;
                action=(c,f)->c.applyProfileUclamp(f,path,setting,current,companion,desired);
                break;
            }
            case GOVERNOR: {
                GovernorTunableTransaction.Setting setting=GovernorTunableTransaction.fromNode(node);
                if (!GovernorTunableTransaction.canRestore(s,d,setting,desired)) return null;
                action=(c,f)->c.applyProfileTunable(f,path,setting,current,desired);
                break;
            }
            case MEMORY: case STORAGE: {
                SystemTuningTransaction.Setting setting=TuningProfile.system(node);
                if (page==HardwareSnapshot.Page.MEMORY) {
                    if (!SystemTuningTransaction.memoryChoices(d,setting).contains(desired)) return null;
                    action=(c,f)->c.applyMemorySetting(f,setting,current,desired);
                } else {
                    if (!SystemTuningTransaction.canEdit(d,setting) ||
                            !(setting==SystemTuningTransaction.Setting.READ_AHEAD ||
                              SystemTuningTransaction.storageChoices(d,setting).contains(desired))) return null;
                    action=(c,f)->c.applyProfileStorage(f,path,setting,current,desired);
                }
                break;
            }
            default: return null;
        }
        return new Target(key,current,desired,action);
    }
    private static void capture(HardwareSnapshot s,Map<String,String> out,String path,String node) {
        String key=path+"/"+node;
        String value=RootController.batchValue(s,key);
        if (target(s,key,value)!=null) out.put(key,value);
    }
    /** Only already discovered, compatible controls are offered for capture. */
    public static Map<String,String> capture(HardwareSnapshot s) {
        Map<String,String> out=new LinkedHashMap<>();
        if (s==null) return out;
        for (HardwareSnapshot.Device d:s.cpu)
            for (String node:new String[]{"scaling_min_freq","scaling_max_freq","scaling_governor"}) capture(s,out,d.path,node);
        for (HardwareSnapshot.Device d:s.gpu)
            for (String node:new String[]{"min_freq","max_freq","governor"}) capture(s,out,d.path,node);
        for (HardwareSnapshot.Device d:s.scheduling) {
            if (CpusetTransaction.supported(d.path)) capture(s,out,d.path,"cpus");
            if (UclampTransaction.supported(d.path))
                for (UclampTransaction.Setting setting:UclampTransaction.Setting.values()) capture(s,out,d.path,setting.node);
            if (GovernorTunableTransaction.supported(d.path))
                for (GovernorTunableTransaction.Setting setting:GovernorTunableTransaction.Setting.values()) capture(s,out,d.path,setting.node);
        }
        for (HardwareSnapshot.Device d:s.memory)
            for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values()) capture(s,out,d.path,setting.node);
        for (HardwareSnapshot.Device d:s.storage)
            for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values()) capture(s,out,d.path,setting.node);
        return out;
    }

    /** A category selection must not silently capture other cached settings. */
    public static Map<String,String> capture(HardwareSnapshot snapshot,Set<HardwareSnapshot.Page> pages) {
        Map<String,String> result=capture(snapshot);
        result.entrySet().removeIf(e->pages==null || !pages.contains(TuningProfile.page(e.getKey())));
        return result;
    }

    /** Recovery never adopts unverified or drifted entries. The normal transaction
     * path rechecks the live target and its companions before any write. */
    public static List<RootController.BatchItem> recoveryCandidates(HardwareSnapshot snapshot,
            List<RecoveryJournal.Entry> entries) {
        List<RootController.BatchItem> result=new ArrayList<>();
        if (snapshot==null || entries==null) return result;
        for (RecoveryJournal.Entry entry:entries) {
            if (entry.phase!=RecoveryJournal.Phase.VERIFIED ||
                    !entry.requested.equals(RootController.batchValue(snapshot,entry.key))) continue;
            Target t=target(snapshot,entry.key,entry.original);
            if (t==null || t.current.equals(t.desired)) continue;
            // Reverting a governor can remove tunable directories; restore those first.
            result.add(t.item());
        }
        result.sort(Comparator.comparingInt(i->i.key.endsWith("/scaling_governor")?1:0));
        return result.size()>64?new ArrayList<>(result.subList(0,64)):result;
    }

    /** Full launch read-back includes unchanged entries and dependent fields. */
    public static Map<String,String> launchExpected(HardwareSnapshot snapshot,TuningProfile profile) {
        if (snapshot==null || profile==null) return null;
        Map<String,String> expected=new LinkedHashMap<>(profile.values);
        for (Map.Entry<String,String> entry:profile.values.entrySet()) {
            String key=entry.getKey(),value=entry.getValue();
            if (!value.equals(RootController.batchValue(snapshot,key)) ||
                    target(snapshot,key,value)==null) return null;
            int split=key.lastIndexOf('/');
            String base=key.substring(0,split),node=key.substring(split+1);
            if (CpusetTransaction.supported(base) && "cpus".equals(node))
                expected.put(base+"/effective_cpus",value);
            if (GovernorTunableTransaction.supported(base)) {
                String governor=GovernorTunableTransaction.policyPath(base)+"/scaling_governor";
                String explicit=expected.get(governor);
                if (explicit!=null && !"walt".equals(explicit)) return null;
                expected.put(governor,"walt");
            }
            if (UclampTransaction.supported(base)) {
                for (UclampTransaction.Setting setting:UclampTransaction.Setting.values())
                    if (!companion(expected,snapshot,base+"/"+setting.node)) return null;
            }
            if (node.equals("scaling_min_freq") || node.equals("scaling_max_freq")) {
                if (!companion(expected,snapshot,base+"/scaling_min_freq") ||
                        !companion(expected,snapshot,base+"/scaling_max_freq")) return null;
            }
            if (GpuLimitTransaction.PATH.equals(base) && (node.equals("min_freq") || node.equals("max_freq"))) {
                if (!companion(expected,snapshot,base+"/min_freq") ||
                        !companion(expected,snapshot,base+"/max_freq")) return null;
            }
            if (SystemTuningTransaction.VM.equals(base) && (node.equals("dirty_ratio") || node.equals("dirty_background_ratio"))) {
                if (!companion(expected,snapshot,base+"/dirty_ratio") ||
                        !companion(expected,snapshot,base+"/dirty_background_ratio")) return null;
                expected.put(base+"/dirty_bytes","0");
                expected.put(base+"/dirty_background_bytes","0");
            }
        }
        return Collections.unmodifiableMap(expected);
    }
    private static boolean companion(Map<String,String> expected,HardwareSnapshot snapshot,String key) {
        String value=RootController.batchValue(snapshot,key);
        if (!TuningProfile.valid(key,value)) return false;
        String existing=expected.putIfAbsent(key,value);
        return existing==null || existing.equals(value);
    }

    /** Preflight every requested entry; incompatible entries are explicitly reported. */
    public static Review review(HardwareSnapshot snapshot,TuningProfile profile) {
        Review result=new Review();
        for (Map.Entry<String,String> e:profile.values.entrySet()) {
            String key=e.getKey(),desired=e.getValue();
            Target target=target(snapshot,key,desired);
            if (target==null) { result.blocked.add(key); continue; }
            if (target.current.equals(desired)) { result.unchanged.add(key); continue; }
            if (TuningProfile.page(key)==HardwareSnapshot.Page.GOVERNOR) {
                String path=key.substring(0,key.lastIndexOf('/'));
                String governor=profile.values.get(GovernorTunableTransaction.policyPath(path)+"/scaling_governor");
                if (governor!=null && !"walt".equals(governor)) {
                    result.blocked.add(key); continue;
                }
            }
            result.changes.add(target.item());
        }
        // Governor switches are last: they can remove the current tunable directory.
        result.changes.sort(Comparator.comparingInt(i->i.key.endsWith("/scaling_governor")?1:0));
        return result;
    }
}
