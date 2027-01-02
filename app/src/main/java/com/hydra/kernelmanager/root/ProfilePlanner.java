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
        // Only on exit when a changed KGSL ceiling or frequency table blocks Normal.
        public TuningProfile partialRestore;
        public String kgslRestriction;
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
        return target(s,key,desired,null,false);
    }
    private static Target target(HardwareSnapshot s,String key,String desired,String plannedOpposite,boolean automatic) {
        if (s==null || !TuningProfile.valid(key,desired) || (automatic&&TuningProfile.manualOnlyKey(key))) return null;
        HardwareSnapshot.Page page=TuningProfile.page(key);
        if (!s.loaded(page)) return null;
        if(page==HardwareSnapshot.Page.EXTRAS){
            com.hydra.kernelmanager.hardware.ExtraControls.Spec spec=com.hydra.kernelmanager.hardware.ExtraControls.forKey(key);
            HardwareSnapshot.Device live=com.hydra.kernelmanager.hardware.ExtraControls.observed(s,spec);
            String current=com.hydra.kernelmanager.hardware.ExtraControls.current(live);
            if(!com.hydra.kernelmanager.hardware.ExtraControls.editable(spec,live)||!com.hydra.kernelmanager.hardware.ExtraControls.valid(spec,live,desired))return null;
            return new Target(key,current,desired,(c,f)->c.changeExtra(f,spec.id,current,desired));
        }
        int split=key.lastIndexOf('/');
        String path=key.substring(0,split),node=key.substring(split+1);
        HardwareSnapshot.Device d=find(s,page,path);
        String current=RootController.batchValue(s,key);
        if (d==null || !TuningProfile.valid(key,current)) return null;
        if(automatic && (TuningProfile.unifiedClampKey(key)||TuningProfile.unifiedCpusetKey(key))
                && !d.value("group_identity").matches("[0-9]+:[1-9][0-9]*"))return null;
        RootController.BatchAction action;
        switch(page) {
            case CPU: {
                if(TuningProfile.legacyCpuKey(key)){
                    HardwareSnapshot.Device identity=LegacyCpuDiscovery.writableRepresentative(s,path);
                    if(identity==null || (automatic && !"yes".equals(identity.value(node+"_writable"))))return null;
                    if("scaling_governor".equals(node)){
                        List<String> choices=CpuGovernorTransaction.available(d.value("scaling_available_governors"));
                        if(!choices.contains(current)||!choices.contains(desired))return null;
                    }else{
                        Long oppositeNum=plannedOpposite==null?null:number(plannedOpposite);
                        CpuFrequencyChoices choices=CpuFrequencyChoices.legacy(d,"scaling_min_freq".equals(node)
                                ?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX,oppositeNum);
                        if(!choices.values.contains(Long.parseLong(desired)))return null;
                    }
                    action=(c,f)->c.applyLegacyCpu(f,identity,node,current,desired);
                    break;
                }
                int policy=Integer.parseInt(path.substring(path.lastIndexOf("policy")+6));
                if ("scaling_governor".equals(node)) {
                    List<String> choices=CpuGovernorTransaction.available(d.value("scaling_available_governors"));
                    if (!choices.contains(current) || !choices.contains(desired)) return null;
                    action=(c,f)->c.applyCpuGovernor(f,policy,current,desired);
                } else {
                    CpuLimitTransaction.Limit limit="scaling_min_freq".equals(node)?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX;
                    Long oppositeNum=plannedOpposite==null?null:number(plannedOpposite);
                    CpuFrequencyChoices choices=CpuFrequencyChoices.from(d,limit,oppositeNum);
                    long before=Long.parseLong(current),after=Long.parseLong(desired);
                    if (choices.current!=before || !choices.values.contains(after)) return null;
                    // Validate again against the snapshot refreshed after earlier batch writes.
                    action=(c,f)->{
                        HardwareSnapshot.Device live=find(f.cpu,path);
                        // Automatic targets were reviewed already. Let the typed
                        // transaction classify a changed live bound before writing,
                        // rather than turning stale snapshot choices into a fatal dispatch.
                        if(automatic && c.automaticMode() && live!=null)
                            return c.applyCpuLimit(f,policy,limit,before,after);
                        CpuFrequencyChoices fresh=CpuFrequencyChoices.from(live,limit);
                        return (!automatic || fresh.current==before) && fresh.values.contains(after) && c.applyCpuLimit(f,policy,limit,before,after);
                    };
                }
                break;
            }
            case GPU: {
                if(TuningProfile.standardGpuKey(key)){
                    StandardGpuTransaction.Field field=StandardGpuTransaction.fromNode(node);
                    Long oppositeNum=plannedOpposite==null?null:number(plannedOpposite);
                    if((automatic && !StandardGpuTransaction.automaticLimit(s,path,field))
                            || !StandardGpuTransaction.sameProfileScope(s,s,path)
                            || !StandardGpuTransaction.choices(s,field,oppositeNum).contains(desired))return null;
                    action=(c,f)->c.applyProfileStandardGpu(f,s,path,field,current,desired);
                    break;
                }
                if ("governor".equals(node)) {
                    if (!GpuGovernorTransaction.canEdit(d) || !GpuGovernorTransaction.choices(d).contains(desired)) return null;
                    action=(c,f)->c.applyGpuGovernor(f,current,desired);
                } else {
                    GpuLimitTransaction.Limit limit="min_freq".equals(node)?GpuLimitTransaction.Limit.MIN:GpuLimitTransaction.Limit.MAX;
                    GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(d);
                    long before=Long.parseLong(current),after=Long.parseLong(desired);
                    Long oppositeNum=plannedOpposite==null?null:number(plannedOpposite);
                    long ceiling=RootController.batchGpuCeiling(s);
                    // A pinned limit needs no write. Verify the table and companion
                    // even when only one choice remains or the limit is read-only.
                    if(before==after && caps.choices(limit,oppositeNum).contains(after)
                            && (automatic || RootController.batchGpuFrequencyReviewed(s,after,ceiling)))
                        return new Target(key,current,desired,(controller,fresh)->false);
                    if (!caps.canEdit(limit,oppositeNum) || !caps.choices(limit,oppositeNum).contains(after) ||
                            !RootController.batchGpuFrequencyReviewed(s,after,ceiling)) return null;
                    action=(c,f)->(c.automaticMode()?RootController.automaticGpuTargetAllowed(f,key,desired):
                            RootController.batchGpuFrequencyReviewed(f,after,ceiling)) && c.applyGpuLimit(f,limit,before,after);
                }
                break;
            }
            case CPUSET:
                if (!CpusetTransaction.permits(path,CpusetTransaction.allowed(s,d),desired)) return null;
                action=(c,f)->(!automatic||!CpusetTransaction.unified(path)||sameGroup(s,f,path))
                        && c.applyCpuset(f,path,current,desired);
                break;
            case UCLAMP: {
                UclampTransaction.Setting setting=TuningProfile.clamp(node);
                UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN?UclampTransaction.Setting.MAX:UclampTransaction.Setting.MIN;
                String observed=UclampTransaction.normalize(other,d.value(other.node));
                String planned=plannedOpposite!=null?plannedOpposite:observed;
                if (!UclampTransaction.editable(d,setting) ||
                        !UclampTransaction.permits(setting,current,planned,desired)) return null;
                // In a manual subset the other change may be unchecked. Start from
                // the reviewed live value. applyUclamp accepts a new companion only
                // when a preceding selected step actually set it.
                String companion=automatic?planned:observed;
                action=(c,f)->(!automatic||!CgroupV2.clampGroup(path)||sameGroup(s,f,path))
                        && c.applyUclamp(f,path,setting,current,companion,desired);
                break;
            }
            case GOVERNOR: {
                if(SchedutilCatalog.profileKey(key)){
                    if(!SchedutilCatalog.profileEligible(s,path))return null;
                    action=(c,f)->c.applyProfileSchedutil(f,s,path,current,desired);
                    break;
                }
                GovernorTunableTransaction.Setting setting=GovernorTunableTransaction.fromNode(node);
                if (!GovernorTunableTransaction.canRestore(s,d,setting,desired)) return null;
                action=(c,f)->c.applyProfileTunable(f,path,setting,current,desired);
                break;
            }
            case MEMORY: case STORAGE: {
                SystemTuningTransaction.Setting setting=TuningProfile.system(node);
                if (page==HardwareSnapshot.Page.MEMORY) {
                    Integer oppositeInt=plannedOpposite==null?null:(int)number(plannedOpposite);
                    if (!SystemTuningTransaction.memoryChoices(d,setting,oppositeInt).contains(desired)) return null;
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
        // Capture offers editable controls only, unlike read-only verification.
        if(GpuLimitTransaction.PATH.equals(path) && ("min_freq".equals(node)||"max_freq".equals(node))){
            GpuLimitTransaction.Limit limit="min_freq".equals(node)?GpuLimitTransaction.Limit.MIN:GpuLimitTransaction.Limit.MAX;
            if(!GpuLimitTransaction.inspect(find(s.gpu,path)).canEdit(limit))return;
        }
        String key=path+"/"+node;
        String value=RootController.batchValue(s,key);
        if (target(s,key,value)!=null) out.put(key,value);
    }
    /** Only already discovered, compatible controls are offered for capture. */
    public static Map<String,String> capture(HardwareSnapshot s) {
        return capture(s,EnumSet.allOf(HardwareSnapshot.Page.class));
    }

    /** Skip unrelated cached controls before collecting values and validating capabilities. */
    public static Map<String,String> capture(HardwareSnapshot s,Set<HardwareSnapshot.Page> pages) {
        Map<String,String> out=new LinkedHashMap<>();
        if (s==null || pages==null || pages.isEmpty()) return out;
        if(pages.contains(HardwareSnapshot.Page.CPU))for (HardwareSnapshot.Device d:s.cpu)
            for (String node:new String[]{"scaling_min_freq","scaling_max_freq","scaling_governor"}) capture(s,out,d.path,node);
        if(pages.contains(HardwareSnapshot.Page.GPU))for (HardwareSnapshot.Device d:s.gpu)
            for (String node:new String[]{"min_freq","max_freq","governor"}) capture(s,out,d.path,node);
        for (HardwareSnapshot.Device d:s.scheduling) {
            if(pages.contains(HardwareSnapshot.Page.CPUSET) && CpusetTransaction.supported(d.path)) capture(s,out,d.path,CpusetTransaction.node(d.path));
            if(pages.contains(HardwareSnapshot.Page.UCLAMP) && UclampTransaction.supported(d.path))
                for (UclampTransaction.Setting setting:UclampTransaction.Setting.values()) capture(s,out,d.path,setting.node);
            if(pages.contains(HardwareSnapshot.Page.GOVERNOR) && GovernorTunableTransaction.supported(d.path))
                for (GovernorTunableTransaction.Setting setting:GovernorTunableTransaction.Setting.values()) capture(s,out,d.path,setting.node);
            if(pages.contains(HardwareSnapshot.Page.GOVERNOR) && SchedutilCatalog.profileEligible(s,d.path))capture(s,out,d.path,SchedutilCatalog.RATE);
        }
        if(pages.contains(HardwareSnapshot.Page.MEMORY))for (HardwareSnapshot.Device d:s.memory)
            for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values()) capture(s,out,d.path,setting.node);
        if(pages.contains(HardwareSnapshot.Page.STORAGE))for (HardwareSnapshot.Device d:s.storage)
            for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values()) capture(s,out,d.path,setting.node);
        if(pages.contains(HardwareSnapshot.Page.EXTRAS))for(ExtraControls.Spec spec:ExtraControls.specs()){
            String key=ExtraControls.BASE+"/"+spec.id,value=RootController.batchValue(s,key);
            if(target(s,key,value)!=null)out.put(key,value);
        }
        return out;
    }

    /** Full launch read-back includes unchanged entries and dependent fields. */
    public static Map<String,String> launchExpected(HardwareSnapshot snapshot,TuningProfile profile) {
        return launchExpected(snapshot,profile,false);
    }
    /** Automatic verification is read-only: a valid CPU drift in the snapshot
     * must reach the live verifier, not fail dispatch as an invalid request. */
    static Map<String,String> launchExpected(HardwareSnapshot snapshot,TuningProfile profile,boolean automatic) {
        if (snapshot==null || profile==null) return null;
        Map<String,String> expected=new LinkedHashMap<>(profile.values);
        for (Map.Entry<String,String> entry:profile.values.entrySet()) {
            String key=entry.getKey(),value=entry.getValue();
            String current=RootController.batchValue(snapshot,key);
            boolean cpu=automatic && cpuLimitKey(key);
            if (!value.equals(current) && !(cpu && RootSession.isCpuLimitDrift(key,value,current))) return null;
            String opposite=null;
            if(cpu && profile.values.containsKey(cpuOpposite(key)))
                opposite=profile.values.get(cpuOpposite(key));
            if(target(snapshot,key,value,opposite,automatic)==null)return null;
            int split=key.lastIndexOf('/');
            String base=key.substring(0,split),node=key.substring(split+1);
            if (CpusetTransaction.supported(base) && CpusetTransaction.node(base).equals(node))
                expected.put(base+"/"+CpusetTransaction.effectiveNode(base),value);
            if(SchedutilCatalog.profileKey(key)){
                String governor=base.substring(0,base.length()-"/schedutil".length())+"/scaling_governor";
                String explicit=expected.putIfAbsent(governor,"schedutil");
                if(explicit!=null && !"schedutil".equals(explicit))return null;
            }
            if (GovernorTunableTransaction.supported(base)) {
                String governor=GovernorTunableTransaction.policyPath(base)+"/scaling_governor";
                String explicit=expected.get(governor);
                if (explicit!=null && !"walt".equals(explicit)) return null;
                expected.put(governor,"walt");
            }
            if (UclampTransaction.supported(base) && TuningProfile.clamp(node)!=null) {
                for (UclampTransaction.Setting setting:UclampTransaction.Setting.values())
                    if (!companion(expected,snapshot,base+"/"+setting.node)) return null;
            }
            if (node.equals("scaling_min_freq") || node.equals("scaling_max_freq")) {
                if (!cpuCompanion(expected,snapshot,base+"/scaling_min_freq",automatic) ||
                        !cpuCompanion(expected,snapshot,base+"/scaling_max_freq",automatic)) return null;
            }
            if ((GpuLimitTransaction.PATH.equals(base)||TuningProfile.standardGpuKey(key)) && (node.equals("min_freq") || node.equals("max_freq"))) {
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
    private static boolean cpuCompanion(Map<String,String> expected,HardwareSnapshot snapshot,String key,boolean automatic){
        String requested=expected.get(key),actual=RootController.batchValue(snapshot,key);
        // Keep the requested target in the verification map; never substitute
        // the drifted snapshot value for an explicitly requested CPU limit.
        if(automatic && requested!=null && RootSession.isCpuLimitDrift(key,requested,actual))return true;
        return companion(expected,snapshot,key);
    }
    private static boolean companion(Map<String,String> expected,HardwareSnapshot snapshot,String key) {
        String value=RootController.batchValue(snapshot,key);
        if (!TuningProfile.valid(key,value)) return false;
        String existing=expected.putIfAbsent(key,value);
        return existing==null || existing.equals(value);
    }

    // Rebuild only standard CPU limit actions. Preserve every unrelated slot and target.
    static List<RootController.BatchItem> replanManualCpu(HardwareSnapshot before,HardwareSnapshot fresh,
            List<RootController.BatchItem> items){
        List<RootController.BatchItem> result=new ArrayList<>(items);
        Map<String,Integer> slots=new HashMap<>();
        for(int i=0;i<items.size();i++){
            String key=items.get(i).key;
            if(TuningProfile.legacyCpuKey(key))return null;
            if(cpuLimitKey(key))slots.put(key,i);
        }
        Map<String,String> planned=new HashMap<>();
        for(int i=0;i<result.size();i++){
            RootController.BatchItem item=result.get(i);
            if(!slots.containsKey(item.key))continue;
            String path=item.key.substring(0,item.key.lastIndexOf('/'));
            HardwareSnapshot.Device d=find(fresh.cpu,path);
            if(d==null || !RootSession.sameCpuPolicy(before,path,number(d.value("cpuinfo_min_freq")),
                    number(d.value("cpuinfo_max_freq")),d.value("related_cpus"),d.value("scaling_driver"))
                    || !Objects.equals(batchGovernor(before,path),batchGovernor(fresh,path)))return null;
            String opposite=cpuOpposite(item.key);
            boolean lower=item.key.endsWith("/scaling_min_freq");
            long bound=number(RootController.batchValue(fresh,opposite));
            Integer other=slots.get(opposite);
            if(other!=null && other>i && (lower?number(item.requested)>bound:number(item.requested)<bound)){
                Collections.swap(result,i,other);
                slots.put(item.key,other);
                slots.put(opposite,i);
                item=result.get(i);
            }
            Target step=target(fresh,item.key,item.requested,planned.get(cpuOpposite(item.key)),false);
            if(step==null)return null;
            result.set(i,step.item());
            planned.put(item.key,item.requested);
        }
        return !slots.isEmpty() && selectionProblem(fresh,result)==null?result:null;
    }

    private static String batchGovernor(HardwareSnapshot snapshot,String path){
        return RootController.batchValue(snapshot,path+"/scaling_governor");
    }

    // Only a confirmed, unchanged manual limit can release its opposite bound.
    // A null reason permits ordinary dispatch, which still validates live hardware.
    static String manualDependencyReason(HardwareSnapshot snapshot,RootController.BatchItem item,Set<String> constrained){
        if(!PendingCpuBatch.defer(item.key,constrained))return null;
        if(!cpuLimitKey(item.key) || !constrained.contains(cpuOpposite(item.key)))
            return "depends on a constrained CPU policy";
        String opposite=cpuOpposite(item.key);
        long effective=number(RootController.batchValue(snapshot,opposite));
        long requested=number(item.requested);
        if(effective<=0 || requested<=0)return "CPU limit unavailable";
        boolean min=item.key.endsWith("/scaling_min_freq");
        if(min?requested>effective:requested<effective)
            return (min?"above effective MAX ":"below effective MIN ")+effective+" kHz";
        if(target(snapshot,item.key,item.requested)==null)
            return "target unavailable in the refreshed CPU policy";
        return null;
    }

    private static boolean cpuLimitKey(String key) {
        return !TuningProfile.legacyCpuKey(key) && TuningProfile.page(key)==HardwareSnapshot.Page.CPU &&
                (key.endsWith("/scaling_min_freq") || key.endsWith("/scaling_max_freq"));
    }
    private static String cpuOpposite(String key) {
        return key.substring(0,key.lastIndexOf('/')+1)+(key.endsWith("/scaling_min_freq")?"scaling_max_freq":"scaling_min_freq");
    }
    private static long number(String s) {try{return Long.parseLong(s);}catch(RuntimeException e){return -1;}}
    private static boolean pairedLowerKey(String key) {
        if(key==null)return false;
        if(key.endsWith("/scaling_min_freq"))return true;
        if(key.equals(GpuLimitTransaction.PATH+"/min_freq") || (TuningProfile.standardGpuKey(key) && key.endsWith("/min_freq")))return true;
        if(key.endsWith("/"+UclampTransaction.Setting.MIN.node))return true;
        return (SystemTuningTransaction.VM+"/dirty_background_ratio").equals(key);
    }
    private static boolean pairedKey(String key) {
        if(pairedLowerKey(key))return true;
        if(key==null)return false;
        if(key.endsWith("/scaling_max_freq"))return true;
        if(key.equals(GpuLimitTransaction.PATH+"/max_freq") || (TuningProfile.standardGpuKey(key) && key.endsWith("/max_freq")))return true;
        if(key.endsWith("/"+UclampTransaction.Setting.MAX.node))return true;
        return (SystemTuningTransaction.VM+"/dirty_ratio").equals(key);
    }
    private static String pairedOpposite(String key) {
        int split=key.lastIndexOf('/');
        String prefix=key.substring(0,split+1),node=key.substring(split+1);
        if("scaling_min_freq".equals(node))return prefix+"scaling_max_freq";
        if("scaling_max_freq".equals(node))return prefix+"scaling_min_freq";
        if("min_freq".equals(node))return prefix+"max_freq";
        if("max_freq".equals(node))return prefix+"min_freq";
        if(UclampTransaction.Setting.MIN.node.equals(node))return prefix+UclampTransaction.Setting.MAX.node;
        if(UclampTransaction.Setting.MAX.node.equals(node))return prefix+UclampTransaction.Setting.MIN.node;
        if("dirty_background_ratio".equals(node))return prefix+"dirty_ratio";
        if("dirty_ratio".equals(node))return prefix+"dirty_background_ratio";
        return null;
    }
    private static boolean pairInverted(String lowerKey,String lowerValue,String upperValue) {
        if(lowerKey.endsWith("/"+UclampTransaction.Setting.MIN.node))
            return !UclampTransaction.compatible(lowerValue,upperValue);
        long lo=number(lowerValue),hi=number(upperValue);
        if(lo<0 || hi<0)return true;
        if((SystemTuningTransaction.VM+"/dirty_background_ratio").equals(lowerKey))return lo>=hi;
        return lo>hi;
    }
    /**
     * Validate selected Apply or Restore steps in their actual execution order.
     * A previously planned opposite bound only counts if that step is still
     * selected and precedes the dependent step. No kernel access or writes.
     */
    public static String selectionProblem(HardwareSnapshot snapshot,List<RootController.BatchItem> selected) {
        if(snapshot==null || selected==null)return "Refresh hardware and review the selection again.";
        Map<String,String> planned=new HashMap<>();
        for(RootController.BatchItem item:selected){
            if(item==null || item.key==null || item.requested==null || planned.put(item.key,item.requested)!=null)
                return "Invalid or duplicate setting. Review the selection again.";
            if(!pairedKey(item.key))continue;
            String opposite=pairedOpposite(item.key);
            String bound=planned.containsKey(opposite)?planned.get(opposite):RootController.batchValue(snapshot,opposite);
            boolean lower=pairedLowerKey(item.key);
            if(pairInverted(lower?item.key:opposite,lower?item.requested:bound,lower?bound:item.requested)){
                if(item.key.startsWith(SystemTuningTransaction.VM+"/"))
                    return "Keep the background dirty ratio below the dirty ratio.";
                return "The selected minimum exceeds the maximum. Adjust the limits or select the required paired setting.";
            }
        }
        if(!SchedutilTransaction.compatibleBatchKeys(planned.keySet()))
            return "Keep the governor unchanged on policies with schedutil rates.";
        for(String key:planned.keySet()){
            if(com.hydra.kernelmanager.profiles.ProfileDraft.conflictsWithWalt(key,planned))
                return "Keep the WALT governor selected or clear its settings for this policy.";
            SystemTuningTransaction.Setting io=SystemTuningTransaction.schedulerSetting(key);
            if(io==null)continue;
            String queue=key.substring(0,key.indexOf("/iosched/"));
            if(planned.containsKey(queue+"/scheduler"))
                return "Select the scheduler or its settings separately for this disk.";
            if(!SystemTuningTransaction.canEdit(SystemRestoreHistory.find(snapshot,queue),io)
                    || !SystemTuningTransaction.validValue(io,planned.get(key)))
                return "Scheduler setting unavailable or outside its limits. Refresh Storage.";
        }
        return null;
    }

    /** Order paired limits so neither intermediate step crosses the opposite live bound. */
    private static List<String> orderedKeys(HardwareSnapshot snapshot,TuningProfile profile) {
        List<String> keys=new ArrayList<>(profile.values.keySet());
        for(String min:profile.values.keySet()) {
            if(!pairedLowerKey(min))continue;
            String max=pairedOpposite(min);
            if(max==null || !profile.values.containsKey(max))continue;
            boolean maxFirst=pairInverted(min,profile.values.get(min),RootController.batchValue(snapshot,max));
            int a=keys.indexOf(min),b=keys.indexOf(max);
            if((maxFirst && a<b) || (!maxFirst && b<a))Collections.swap(keys,a,b);
        }
        return keys;
    }

    /** Refuse to take automatic ownership of a CPU bound that Normal cannot
     * explicitly write back. Check the saved pair, not a temporary live target. */
    public static String unrestorableCpuBaseline(HardwareSnapshot snapshot,TuningProfile normal){
        // Identify the actual unsupported saved endpoint before a paired
        // validation could attribute the error to its otherwise valid companion.
        for(Map.Entry<String,String> entry:normal.values.entrySet()){
            String key=entry.getKey();
            if(!cpuLimitKey(key))continue;
            HardwareSnapshot.Device d=find(snapshot.cpu,key.substring(0,key.lastIndexOf('/')));
            long value=number(entry.getValue());
            if(d==null || value<=0 || value<number(d.value("cpuinfo_min_freq"))
                    || value>number(d.value("cpuinfo_max_freq"))
                    || !HardwarePresentation.availableCpuSteps(d).contains(value))return key;
        }
        for(Map.Entry<String,String> entry:normal.values.entrySet()){
            String key=entry.getKey();
            if(!cpuLimitKey(key))continue;
            String path=key.substring(0,key.lastIndexOf('/'));
            HardwareSnapshot.Device d=find(snapshot.cpu,path);
            CpuLimitTransaction.Limit limit=key.endsWith("/scaling_min_freq")
                    ?CpuLimitTransaction.Limit.MIN:CpuLimitTransaction.Limit.MAX;
            String other=normal.values.get(cpuOpposite(key));
            Long planned=other==null?null:number(other);
            CpuFrequencyChoices choices=CpuFrequencyChoices.from(d,limit,planned);
            if(!choices.values.contains(number(entry.getValue())))return key;
        }
        return null;
    }

    /** Check that each automatic Extras baseline can still be explicitly restored. */
    public static String unrestorableExtraBaseline(HardwareSnapshot snapshot,TuningProfile normal){
        for(Map.Entry<String,String> entry:normal.values.entrySet()){
            String key=entry.getKey();
            if(com.hydra.kernelmanager.hardware.ExtraControls.forKey(key)!=null&&target(snapshot,key,entry.getValue(),null,true)==null)return key;
        }
        return null;
    }

    private static boolean sameGroup(HardwareSnapshot before,HardwareSnapshot now,String path){
        HardwareSnapshot.Device first=find(before.scheduling,path),fresh=find(now.scheduling,path);
        return first!=null && fresh!=null && first.value("group_identity").matches("[0-9]+:[1-9][0-9]*")
                && first.value("group_identity").equals(fresh.value("group_identity"));
    }
    /** Session-only identity. No cached topology is trusted across transitions. */
    public static boolean sameAutomaticScope(HardwareSnapshot baseline,HardwareSnapshot current,TuningProfile profile){
        if(profile==null)return false;
        Set<String> keys=profile.values.keySet();
        String gpu=null;
        for(String key:keys){
            if(TuningProfile.standardGpuKey(key)){
                String path=key.substring(0,key.lastIndexOf('/'));
                if(gpu!=null&&!gpu.equals(path))return false;
                gpu=path;
            }else if(TuningProfile.legacyCpuKey(key)||TuningProfile.unifiedClampKey(key)||TuningProfile.unifiedCpusetKey(key)){
                if(baseline==null||current==null)return false;
                String path=key.substring(0,key.lastIndexOf('/'));
                if(TuningProfile.legacyCpuKey(key)){
                    HardwareSnapshot.Device a=LegacyCpuDiscovery.writableRepresentative(baseline,path);
                    HardwareSnapshot.Device b=LegacyCpuDiscovery.writableRepresentative(current,path);
                    if(!LegacyCpuDiscovery.sameIdentity(a,b)
                            ||!a.value("scaling_available_frequencies").equals(b.value("scaling_available_frequencies"))
                            ||!a.value("scaling_available_governors").equals(b.value("scaling_available_governors")))return false;
                }else{
                    HardwareSnapshot.Device a=find(baseline.scheduling,path),b=find(current.scheduling,path);
                    if(!sameGroup(baseline,current,path))return false;
                    if(TuningProfile.unifiedCpusetKey(key)&&!CpusetTransaction.allowed(baseline,a).equals(CpusetTransaction.allowed(current,b)))return false;
                }
                if(target(baseline,key,RootController.batchValue(baseline,key),null,true)==null
                        ||target(current,key,RootController.batchValue(current,key),null,true)==null)return false;
            }else if(SchedutilCatalog.profileKey(key)){
                String path=key.substring(0,key.lastIndexOf('/'));
                if(!SchedutilTransaction.sameManagedScope(baseline,current,path,keys))return false;
            }
        }
        if(gpu!=null&&!StandardGpuTransaction.automaticScope(baseline,current,gpu,keys))return false;
        return true;
    }
    /** Preflight every requested entry; incompatible entries are explicitly reported. */
    public static Review review(HardwareSnapshot snapshot,TuningProfile profile) {
        return review(snapshot,profile,false);
    }
    /** Per-app only. Never take ownership of a bound we already know cannot
     * be written back. A matching max_gpuclk may simply mirror max_freq. */
    public static Review reviewAppTransition(HardwareSnapshot snapshot,TuningProfile target,TuningProfile normal){
        Review review=reviewAutomatic(snapshot,target);
        String path=GpuLimitTransaction.PATH;
        if(snapshot==null || (!normal.values.containsKey(path+"/max_freq")
                && !normal.values.containsKey(path+"/min_freq")))return review;
        GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(find(snapshot.gpu,path));
        boolean restoring=target==normal;
        for(String node:new String[]{"/max_freq","/min_freq"}){
            String key=path+node;
            String saved=normal.values.get(key);
            if(saved==null)continue;
            // A reduced table can make max_gpuclk look like the highest step
            // or a mirror. Check the saved bound itself before switching apps.
            long bound=number(saved);
            boolean missingStep=!caps.steps.isEmpty()&&!caps.steps.contains(bound);
            if(!missingStep && !RootController.batchGpuWarningRequired(snapshot,bound))continue;
            if(!restoring){
                if(saved.equals(target.values.get(key)))continue;
                review.kgslRestriction=key;
                if(!review.blocked.contains(key))review.blocked.add(key);
                return review;
            }
            if(!review.blocked.contains(key))continue;
            // A restriction appeared after entry. Keep the entire GPU group
            // untouched and independently replan only unrelated Normal values.
            for(String blocked:review.blocked)
                if(!blocked.equals(path+"/min_freq")&&!blocked.equals(path+"/max_freq"))return review;
            Map<String,String> other=new LinkedHashMap<>(normal.values);
            other.keySet().removeIf(k->TuningProfile.page(k)==HardwareSnapshot.Page.GPU
                    || k.equals(ExtraControls.BASE+"/kgsl_idle"));
            review.kgslRestriction=key;
            if(other.isEmpty())return review;
            TuningProfile subset=new TuningProfile(normal.id,normal.name,normal.device,other);
            Review safe=reviewAutomatic(snapshot,subset);
            if(!safe.blocked.isEmpty())return review;
            safe.partialRestore=subset;
            safe.kgslRestriction=key;
            return safe;
        }
        return review;
    }
    public static Review reviewAutomatic(HardwareSnapshot snapshot,TuningProfile profile) {
        return review(snapshot,profile,true);
    }
    private static Review review(HardwareSnapshot snapshot,TuningProfile profile,boolean automatic) {
        Review result=new Review();
        Map<String,String> accepted=new HashMap<>();
        Set<String> conflicts=new HashSet<>();
        for(String rate:profile.values.keySet())if(SchedutilCatalog.profileKey(rate)){
            String gov=rate.substring(0,rate.lastIndexOf("/schedutil/"))+"/scaling_governor";
            if(profile.values.containsKey(gov)&&!profile.values.get(gov).equals(RootController.batchValue(snapshot,gov))){
                conflicts.add(gov);conflicts.add(rate);
            }
        }
        boolean badPairs=false;
        try{com.hydra.kernelmanager.profiles.ProfileDraft.validatePairs(profile.values);}
        catch(IllegalArgumentException invalid){badPairs=true;}
        for (String key:orderedKeys(snapshot,profile)) {
            if(com.hydra.kernelmanager.profiles.ProfileDraft.conflictsWithWalt(key,profile.values)){
                result.blocked.add(key);continue;
            }
            if(badPairs && (automatic||TuningProfile.manualOnlyKey(key)||TuningProfile.scopedKey(key))){result.blocked.add(key);continue;}
            if(conflicts.contains(key)){
                result.blocked.add(key);continue;
            }
            // Both the boot service and the per-app engine use this preflight.
            if(automatic && (key.equals(GpuLimitTransaction.PATH+"/min_freq")
                    || key.equals(GpuLimitTransaction.PATH+"/max_freq"))
                    && !RootController.automaticGpuPlanAllowed(snapshot,key,profile.values)){
                result.blocked.add(key);continue;
            }
            String desired=profile.values.get(key);
            String plannedOpposite=null;
            if(pairedKey(key)) {
                String opposite=pairedOpposite(key),other=profile.values.get(opposite);
                boolean isLower=pairedLowerKey(key);
                if(other!=null && (isLower?pairInverted(key,desired,other):pairInverted(opposite,other,desired))
                        && (cpuLimitKey(key) || !desired.equals(RootController.batchValue(snapshot,key)))) {
                    result.blocked.add(key);continue;
                }
                if(accepted.containsKey(opposite))plannedOpposite=accepted.get(opposite);
            }
            Target target=target(snapshot,key,desired,plannedOpposite,automatic);
            if (target==null) { result.blocked.add(key); continue; }
            if (target.current.equals(desired)) { result.unchanged.add(key); accepted.put(key,desired); continue; }
            result.changes.add(target.item());
            accepted.put(key,desired);
        }
        // Stable sort: prioritize clocks without reordering paired min/max writes.
        // Keep CPU governor changes last, since they can remove tunable directories.
        result.changes.sort(Comparator.comparingInt(i->{
            HardwareSnapshot.Page page=TuningProfile.page(i.key);
            if(i.key.endsWith("/scaling_governor"))return 5;
            if(automatic){
                // Lowering a lone CPU floor is not needed to raise performance.
                // Do independent GPU and VM work first, but never split an actual
                // paired CPU range change or violate its planned ordering.
                if(i.key.endsWith("/scaling_min_freq")){
                    String opposite=cpuOpposite(i.key);
                    String plannedMax=profile.values.get(opposite);
                    boolean maxChanges=plannedMax!=null && !plannedMax.equals(RootController.batchValue(snapshot,opposite));
                    if(!maxChanges && number(i.requested)<number(RootController.batchValue(snapshot,i.key)))return 4;
                }
                if(page==HardwareSnapshot.Page.GPU)return 0;
                if(page==HardwareSnapshot.Page.CPU)return 1;
                if(page==HardwareSnapshot.Page.GOVERNOR || page==HardwareSnapshot.Page.CPUSET || page==HardwareSnapshot.Page.UCLAMP)return 2;
                return 3;
            }
            if(page==HardwareSnapshot.Page.CPU || page==HardwareSnapshot.Page.GPU)return 0;
            if(page==HardwareSnapshot.Page.GOVERNOR || page==HardwareSnapshot.Page.CPUSET || page==HardwareSnapshot.Page.UCLAMP)return 1;
            return 2;
        }));
        return result;
    }
}
