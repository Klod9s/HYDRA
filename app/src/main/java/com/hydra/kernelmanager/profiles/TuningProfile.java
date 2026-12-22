// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.*;
import java.util.*;

/** Sparse, typed profile. No executable commands or unrestricted paths. */
public final class TuningProfile {
    public static final int MAX_SETTINGS=256, MAX_PROFILES=128, MAX_ENCODED=256*1024;
    public final String id,name,device;
    public final Map<String,String> values;
    public TuningProfile(String id,String name,String device,Map<String,String> values) {
        if (id==null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || !validText(name,48) || !validText(device,512)
                || values==null || values.isEmpty() || values.size()>MAX_SETTINGS)
            throw new IllegalArgumentException("Invalid profile");
        LinkedHashMap<String,String> copy=new LinkedHashMap<>();
        for (Map.Entry<String,String> e:values.entrySet()) {
            if (!valid(e.getKey(),e.getValue())) throw new IllegalArgumentException("Unsupported setting");
            copy.put(e.getKey(),e.getValue());
        }
        this.id=id; this.name=name; this.device=device;
        this.values=Collections.unmodifiableMap(copy);
    }
    public static TuningProfile create(String name,String device,Map<String,String> values) {
        return new TuningProfile(UUID.randomUUID().toString(),name,device,values);
    }
    private static boolean validText(String value,int max) {
        if (value==null || value.trim().isEmpty() || value.length()>max || !value.equals(value.trim())) return false;
        for (int i=0;i<value.length();i++) if (Character.isISOControl(value.charAt(i))) return false;
        return true;
    }
    public static boolean legacyCpuKey(String key){
        if(key==null || key.lastIndexOf('/')<=0)return false;
        int i=key.lastIndexOf('/');
        return com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(key.substring(0,i))
                && Arrays.asList("scaling_min_freq","scaling_max_freq","scaling_governor").contains(key.substring(i+1));
    }
    public static boolean standardGpuKey(String key){
        // Match the same bounded alias grammar as GPU discovery and typed verification.
        return com.hydra.kernelmanager.hardware.GpuAdapterCatalog.standardProfileNode(key);
    }
    public static boolean unifiedClampKey(String key){
        if(key==null||key.lastIndexOf('/')<=0)return false;
        int i=key.lastIndexOf('/');
        return com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(key.substring(0,i))&&clamp(key.substring(i+1))!=null;
    }
    public static boolean unifiedCpusetKey(String key){
        if(key==null||key.lastIndexOf('/')<=0)return false;
        int i=key.lastIndexOf('/');
        return CpusetTransaction.unified(key.substring(0,i))&&"cpuset.cpus".equals(key.substring(i+1));
    }
    public static boolean manualOnlyKey(String key){
        return com.hydra.kernelmanager.hardware.ExtraControls.forKey(key)!=null
                && !com.hydra.kernelmanager.hardware.ExtraControls.bootKey(key);
    }
    public static boolean bootOnlyKey(String key){
        return com.hydra.kernelmanager.hardware.ExtraControls.bootKey(key)
                && !com.hydra.kernelmanager.hardware.ExtraControls.automaticKey(key);
    }
    public static boolean scopedKey(String key){
        return legacyCpuKey(key)||standardGpuKey(key)||unifiedClampKey(key)||unifiedCpusetKey(key)
                ||com.hydra.kernelmanager.hardware.SchedutilCatalog.profileKey(key);
    }
    public static HardwareSnapshot.Page page(String key) {
        if (key==null || key.length()>256) return null;
        int i=key.lastIndexOf('/');
        if (i<=0) return null;
        String path=key.substring(0,i),node=key.substring(i+1);
        if (path.matches("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})") &&
                Arrays.asList("scaling_min_freq","scaling_max_freq","scaling_governor").contains(node))
            return HardwareSnapshot.Page.CPU;
        com.hydra.kernelmanager.hardware.ExtraControls.Spec extra=com.hydra.kernelmanager.hardware.ExtraControls.forKey(key);
        if(extra!=null&&extra.kind!=com.hydra.kernelmanager.hardware.ExtraControls.Kind.READ_ONLY&&extra.kind!=com.hydra.kernelmanager.hardware.ExtraControls.Kind.SELINUX)return HardwareSnapshot.Page.EXTRAS;
        if(legacyCpuKey(key))return HardwareSnapshot.Page.CPU;
        if(standardGpuKey(key))return HardwareSnapshot.Page.GPU;
        if (GpuLimitTransaction.PATH.equals(path) && Arrays.asList("min_freq","max_freq","governor").contains(node))
            return HardwareSnapshot.Page.GPU;
        if (CpusetTransaction.supported(path) && CpusetTransaction.node(path).equals(node)) return HardwareSnapshot.Page.CPUSET;
        if (UclampTransaction.supported(path) && clamp(node)!=null) return HardwareSnapshot.Page.UCLAMP;
        if (com.hydra.kernelmanager.hardware.SchedutilCatalog.profileKey(key))
            return HardwareSnapshot.Page.GOVERNOR;
        if (GovernorTunableTransaction.supported(path) && GovernorTunableTransaction.fromNode(node)!=null)
            return HardwareSnapshot.Page.GOVERNOR;
        if (SystemTuningTransaction.VM.equals(path) && Arrays.asList("swappiness","dirty_ratio","dirty_background_ratio").contains(node))
            return HardwareSnapshot.Page.MEMORY;
        if (SystemTuningTransaction.supportedQueue(path) && Arrays.asList("scheduler","read_ahead_kb").contains(node))
            return HardwareSnapshot.Page.STORAGE;
        return null;
    }
    public static UclampTransaction.Setting clamp(String node) {
        for (UclampTransaction.Setting s:UclampTransaction.Setting.values()) if (s.node.equals(node)) return s;
        return null;
    }
    public static SystemTuningTransaction.Setting system(String node) {
        for (SystemTuningTransaction.Setting s:SystemTuningTransaction.Setting.values()) if (s.node.equals(node)) return s;
        return null;
    }
    public static boolean valid(String key,String value) {
        HardwareSnapshot.Page page=page(key);
        if (page==null || value==null || value.length()>8192) return false;
        String node=key.substring(key.lastIndexOf('/')+1);
        switch(page) {
            case CPU: case GPU:
                if (node.endsWith("governor")) return !"Unavailable".equals(value) && CpuGovernorTransaction.validName(value);
                try {
                    long n=Long.parseLong(value);
                    return n>0 && n<=(page==HardwareSnapshot.Page.CPU?10000000L:10000000000L)
                            && Long.toString(n).equals(value);
                } catch(NumberFormatException e) { return false; }
            case EXTRAS: return com.hydra.kernelmanager.hardware.ExtraControls.profileValue(key,value);
            case CPUSET: return CpusetTransaction.validMask(value);
            case UCLAMP: return UclampTransaction.valid(clamp(node),value);
            case GOVERNOR:
                return com.hydra.kernelmanager.hardware.SchedutilCatalog.profileKey(key)
                        ?com.hydra.kernelmanager.hardware.SchedutilCatalog.validRate(value)
                        :GovernorTunableTransaction.valid(GovernorTunableTransaction.fromNode(node),value);
            case MEMORY: case STORAGE: return SystemTuningTransaction.validValue(system(node),value);
            default: return false;
        }
    }
    public EnumSet<HardwareSnapshot.Page> pages() {
        EnumSet<HardwareSnapshot.Page> pages=EnumSet.noneOf(HardwareSnapshot.Page.class);
        for (String key:values.keySet()) pages.add(page(key));
        return pages;
    }

    // Versioned, bounded, deterministic UTF-8 record; never deserialize code.
    private static String enc(String v) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(v.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private static String dec(String v) {
        byte[] bytes=Base64.getUrlDecoder().decode(v);
        String decoded=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);
        if (!enc(decoded).equals(v)) throw new IllegalArgumentException("Invalid encoding");
        return decoded;
    }
    public String encode() {
        StringBuilder out=new StringBuilder("HYDRA-PROFILE-1\n").append(id).append('\n')
                .append(enc(name)).append('\n').append(enc(device)).append('\n');
        for (Map.Entry<String,String> e:values.entrySet())
            out.append(e.getKey()).append('\t').append(enc(e.getValue())).append('\n');
        if (out.length()>MAX_ENCODED) throw new IllegalArgumentException("Profile too large");
        return out.toString();
    }
    /**
     * Keep preference values on one ASCII line. The payload remains the same
     * validated versioned profile record; old v1 preference values are readable.
     */
    public String encodeStored() {
        return "HYDRA-STORED-1:"+enc(encode());
    }

    public static TuningProfile decodeStored(String stored) {
        if (stored==null || stored.length()>MAX_ENCODED*2)
            throw new IllegalArgumentException("Invalid stored profile length");
        if (stored.startsWith("HYDRA-STORED-1:"))
            return decode(dec(stored.substring("HYDRA-STORED-1:".length())));
        try { return decode(stored); }
        catch (IllegalArgumentException original) {
            // Some serializers may normalize line endings or whitespace.
            // V1 fields contain no whitespace (paths and Base64 tokens), so
            // rebuilding the delimiters is unambiguous. Still validate every
            // entry, the UUID, duplicate keys and all bounds via decode().
            if (stored.length()>MAX_ENCODED) throw original;
            String[] tokens=stored.trim().split("\\s+");
            if (tokens.length<6 || tokens.length>4+MAX_SETTINGS*2 ||
                    (tokens.length-4)%2!=0 || !"HYDRA-PROFILE-1".equals(tokens[0]))
                throw original;
            StringBuilder normalized=new StringBuilder();
            for (int i=0;i<4;i++) normalized.append(tokens[i]).append('\n');
            for (int i=4;i<tokens.length;i+=2)
                normalized.append(tokens[i]).append('\t').append(tokens[i+1]).append('\n');
            return decode(normalized.toString());
        }
    }

    public static TuningProfile decode(String data) {
        if (data==null || data.length()>MAX_ENCODED) throw new IllegalArgumentException("Invalid profile data");
        String[] lines=data.split("\n",-1);
        if (lines.length<6 || lines.length>MAX_SETTINGS+5 || !"HYDRA-PROFILE-1".equals(lines[0])
                || !lines[lines.length-1].isEmpty()) throw new IllegalArgumentException("Invalid profile format");
        Map<String,String> values=new LinkedHashMap<>();
        for (int i=4;i<lines.length-1;i++) {
            String[] pair=lines[i].split("\t",-1);
            if (pair.length!=2 || values.putIfAbsent(pair[0],dec(pair[1]))!=null)
                throw new IllegalArgumentException("Duplicate or invalid setting");
        }
        return new TuningProfile(lines[1],dec(lines[2]),dec(lines[3]),values);
    }
}
