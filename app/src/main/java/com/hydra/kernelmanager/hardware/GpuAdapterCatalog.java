// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.*;

/**
 * K10.2a: read-only GPU interface classification. A candidate is not a
 * device-verified adapter and does not authorize any filesystem operation.
 * Existing KGSL transactions do not depend on this catalog.
 */
public final class GpuAdapterCatalog {
    public static final String KGSL="/sys/class/kgsl/kgsl-3d0/devfreq";
    private static final String CLASS="/sys/class/devfreq/";
    public static final String SCAN_STATUS_PATH="/sys/class/devfreq";
    private static final int MAX_ENTRIES=128, MAX_STEPS=256;
    private static final long MIN_GENERIC_HZ=10_000_000L, MAX_HZ=10_000_000_000L;
    public enum Adapter { KGSL, STANDARD_DEVFREQ, UNKNOWN }
    public enum State { UNAVAILABLE, CANDIDATE, AMBIGUOUS, INCOMPLETE }
    public enum Unit { HZ, UNKNOWN }

    public static final class Candidate {
        public final Adapter adapter;
        public final Unit unit;
        public final String path,canonicalPath,driver,reason;
        public final List<Long> steps;
        public final long min,max;
        // Observed access flags, not proof that a write is supported.
        public final boolean minWritable,maxWritable;
        public final boolean eligible;
        private Candidate(Adapter adapter,Unit unit,String path,String canonicalPath,String driver,
                          String reason,List<Long> steps,long min,long max,boolean minWritable,boolean maxWritable){
            this.adapter=adapter;this.unit=unit;this.path=path;this.canonicalPath=canonicalPath;
            this.driver=driver;this.reason=reason;this.steps=Collections.unmodifiableList(new ArrayList<>(steps));
            this.min=min;this.max=max;this.minWritable=minWritable;this.maxWritable=maxWritable;
            eligible=reason.isEmpty();
        }
        public String family(){
            if(adapter==Adapter.KGSL)return "Adreno";
            switch(driver){
                case "mali":case "mali_kbase":case "mali-kbase":case "kbase":
                case "panfrost":case "panthor":return "Mali";
                case "exynos-amdgpu":case "sgpu":return "Samsung GPU";
                case "amdgpu":return "AMD GPU";
                case "pvr":case "powervr":case "pvrsrvkm":return "PowerVR";
                default:return "GPU";
            }
        }
        public double toMhz(long nativeValue){
            return eligible&&unit==Unit.HZ&&nativeValue>0&&nativeValue<=MAX_HZ?nativeValue/1_000_000.0:Double.NaN;
        }
    }
    public final List<Candidate> candidates;
    public final State state;
    /** Preferred interface for subsequent investigation, not a writable target. */
    public final Candidate preferred;
    private GpuAdapterCatalog(List<Candidate> candidates,State state,Candidate preferred){
        this.candidates=Collections.unmodifiableList(new ArrayList<>(candidates));
        this.state=state;this.preferred=preferred;
    }

    public String restriction(String path){
        if(state==State.AMBIGUOUS)return "Multiple GPU devices detected. No single target can be verified.";
        for(Candidate candidate:candidates)
            if(candidate.path.equals(path)&&!candidate.reason.isEmpty())return candidate.reason;
        if(state==State.INCOMPLETE)return "Incomplete GPU scan. Refresh hardware to check the available controls.";
        return "No verified control for this GPU interface.";
    }

    public static GpuAdapterCatalog inspect(HardwareSnapshot snapshot){
        List<Candidate> all=new ArrayList<>();
        if(snapshot==null||!snapshot.loaded(HardwareSnapshot.Page.GPU))
            return new GpuAdapterCatalog(all,State.UNAVAILABLE,null);
        boolean truncated=false;
        // Discovery records the KGSL parent separately; it is not a devfreq endpoint.
        for(HardwareSnapshot.Device device:snapshot.gpu){
            if("/sys/class/kgsl/kgsl-3d0".equals(device.path))continue;
            if(SCAN_STATUS_PATH.equals(device.path)){
                if("truncated".equals(device.value("scan_status")))truncated=true;
                continue;
            }
            if(all.size()>=MAX_ENTRIES)return new GpuAdapterCatalog(all,State.INCOMPLETE,null);
            all.add(classify(device));
        }
        if(truncated)return new GpuAdapterCatalog(all,State.INCOMPLETE,null);
        Map<String,Candidate> byIdentity=new LinkedHashMap<>();
        boolean unresolved=false;
        for(Candidate c:all){
            if(!c.eligible){
                // Unresolved GPU-looking endpoints must not silently disappear
                // from the selection when another real GPU is present.
                if(c.adapter!=Adapter.UNKNOWN)unresolved=true;
                continue;
            }
            String id=c.canonicalPath.isEmpty()?c.path:c.canonicalPath;
            Candidate old=byIdentity.get(id);
            if(old!=null){
                if(old.min!=c.min||old.max!=c.max||!old.steps.equals(c.steps)
                        ||old.minWritable!=c.minWritable||old.maxWritable!=c.maxWritable
                        ||(!old.driver.isEmpty()&&!c.driver.isEmpty()&&!old.driver.equals(c.driver)))
                    return new GpuAdapterCatalog(all,State.AMBIGUOUS,null);
                if(KGSL.equals(c.path))byIdentity.put(id,c);
            }else byIdentity.put(id,c);
        }
        if(byIdentity.size()>1)return new GpuAdapterCatalog(all,State.AMBIGUOUS,null);
        if(unresolved)return new GpuAdapterCatalog(all,State.INCOMPLETE,null);
        if(byIdentity.isEmpty())return new GpuAdapterCatalog(all,State.UNAVAILABLE,null);
        return new GpuAdapterCatalog(all,State.CANDIDATE,byIdentity.values().iterator().next());
    }
    private static Candidate classify(HardwareSnapshot.Device d){
        boolean kgsl=KGSL.equals(d.path);
        boolean classPath=d.path.startsWith(CLASS)&&safeSegment(d.path.substring(CLASS.length()));
        String rawCanonical=d.value("canonical_path");
        String canonical=safeCanonical(rawCanonical)?rawCanonical:"";
        String driver=d.value("driver");
        driver=safeSegment(driver)&&!"Unavailable".equals(driver)?driver.toLowerCase(Locale.ROOT):"";
        Adapter adapter=kgsl?Adapter.KGSL:classPath?Adapter.STANDARD_DEVFREQ:Adapter.UNKNOWN;
        Unit unit=Unit.UNKNOWN;
        String reason="";
        if(!kgsl){
            if("mali_hints".equals(d.value("interface")) && d.path.startsWith("/sys/devices/platform/")){
                adapter=Adapter.UNKNOWN;reason="Mali performance hints are diagnostic only";
            }else if(vendorReport(d.path)){
                adapter=Adapter.UNKNOWN;reason="MediaTek vendor report; diagnostic-only, units and write contract unverified";
            }else if(!classPath||!"devfreq".equals(d.value("interface"))) {
                adapter=Adapter.UNKNOWN;reason="Not a recognized devfreq endpoint";
            }else if(HardwarePresentation.isGpuBandwidthMonitor(d)||nonGpu(leaf(d.path))||nonGpu(leaf(canonical))||nonGpu(parentDevice(canonical))||nonGpu(d.value("name"))){
                adapter=Adapter.UNKNOWN;reason="Non-GPU frequency domain";
            }else if(!gpuName(leaf(d.path))&&!gpuName(leaf(canonical))&&!gpuName(d.value("name"))&&!gpuDriver(driver)){
                adapter=Adapter.UNKNOWN;reason="No GPU identity evidence";
            }else if(canonical.isEmpty()||!gpuEndpoint(canonical)||!gpuDriver(driver)){
                reason="GPU driver or canonical endpoint identity is unconfirmed";
            }else if(driver.equals("kgsl")||driver.equals("kgsl-3d")||driver.equals("kgsl-3d0")||driver.equals("adreno")){
                // Never classify KGSL as generic, even when class/devfreq exposes an alias.
                if(kgslEndpoint(canonical))adapter=Adapter.KGSL;
                else reason="Unrecognized KGSL alias";
            }else if(canonical.toLowerCase(Locale.ROOT).contains("/dfrgx/")){
                reason="Legacy PowerVR units require a separate adapter";
            }
        }
        if(reason.isEmpty())unit=Unit.HZ;
        long min=number(d.value("min_freq")),max=number(d.value("max_freq"));
        List<Long> steps=table(d.value("available_frequencies"),kgsl?1:MIN_GENERIC_HZ);
        if(reason.isEmpty()){
            if(min==0||max==0)reason="Zero/unlimited bounds need a separate contract";
            else if(steps.isEmpty())reason="Missing, malformed or unconfirmed Hz frequency table";
            else if(min<=0||max<min||!steps.contains(min)||!steps.contains(max))
                reason="Frequency bounds are missing, inverted or outside the table";
        }
        return new Candidate(adapter,unit,d.path,canonical,driver,reason,steps,min,max,
                "yes".equals(d.value("min_freq_writable")),"yes".equals(d.value("max_freq_writable")));
    }
    public static boolean standardProfileNode(String key){
        if(key==null||key.length()>256||!key.startsWith(CLASS))return false;
        int last=key.lastIndexOf('/');
        if(last<=CLASS.length())return false;
        String alias=key.substring(CLASS.length(),last),node=key.substring(last+1);
        return safeSegment(alias)&&Arrays.asList("min_freq","max_freq","governor").contains(node);
    }
    public static boolean vendorReport(String path){
        return "/proc/gpufreq".equals(path)||"/proc/gpufreqv2".equals(path);
    }
    private static boolean safeSegment(String s){
        return s!=null&&s.length()>0&&s.length()<=128&&!s.equals(".")&&!s.equals("..")
                &&s.matches("[A-Za-z0-9_.,:@+-]+");
    }
    private static boolean safeCanonical(String s){
        if(s==null||s.length()>1024||!s.startsWith("/sys/devices/"))return false;
        String[] parts=s.substring(1).split("/",-1);
        for(String part:parts)if(!safeSegment(part))return false;
        return parts.length>=5&&"devfreq".equals(parts[parts.length-2]);
    }
    private static String leaf(String s){return s.substring(s.lastIndexOf('/')+1);}
    private static boolean nonGpu(String s){
        return s.toLowerCase(Locale.ROOT).matches(".*(?:^|[._:@+-])(?:bus|busmon|gpubus|gpu-bus|gpubw|bw|bwmon|bandwidth|ddr|mem|memory|noc|icc|interconnect|llcc)(?:[._:@+-]|[0-9]|$).*");
    }
    private static boolean gpuName(String s){
        return s!=null&&!nonGpu(s)&&s.toLowerCase(Locale.ROOT)
                .matches("(?:[a-z0-9]+[.,:_-])*(?:gpu|mali|g3d|xclipse|powervr|pvr|adreno|kgsl-3d0|sgpu|amdgpu|panfrost|panthor)(?:[._:-]?[a-z0-9]+)*");
    }
    private static String parentDevice(String canonical){
        int i=canonical.lastIndexOf("/devfreq/");
        return i<0?"":leaf(canonical.substring(0,i));
    }
    /** Some drivers register a numbered devfreq class endpoint under the actual GPU device. */
    private static boolean gpuEndpoint(String canonical){
        String name=leaf(canonical),parent=parentDevice(canonical);
        return !nonGpu(parent)&&(gpuName(name)
                ||(name.matches("devfreq[0-9]{1,6}")&&gpuName(parent)));
    }
    private static boolean kgslEndpoint(String canonical){
        if(canonical.isEmpty())return false;
        String parent=canonical.substring(0,canonical.lastIndexOf("/devfreq/"));
        return leaf(parent).matches("(?:[A-Za-z0-9_.,:@+-]+[.,_-])?kgsl-3d0");
    }
    private static boolean gpuDriver(String s){
        return Arrays.asList("mali","mali_kbase","mali-kbase","kbase","panfrost","panthor",
                "amdgpu","exynos-amdgpu","sgpu","pvrsrvkm","pvr","powervr","kgsl","kgsl-3d","kgsl-3d0","adreno").contains(s);
    }
    private static long number(String s){
        try{return s!=null&&s.matches("0|[1-9][0-9]{0,10}")?Long.parseLong(s):-1;}
        catch(NumberFormatException e){return -1;}
    }
    private static List<Long> table(String raw,long minimum){
        if(raw==null||raw.length()>8192||raw.trim().isEmpty())return Collections.emptyList();
        String[] tokens=raw.trim().split("\\s+");
        if(tokens.length>MAX_STEPS)return Collections.emptyList();
        TreeSet<Long> out=new TreeSet<>();
        for(String token:tokens){
            long n=number(token);
            if(n<minimum||n>MAX_HZ)return Collections.emptyList();
            out.add(n);
        }
        return new ArrayList<>(out);
    }
}
