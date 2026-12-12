// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.*;

/** Read-only schedutil compatibility model. Global and policy-local controls
 * are distinct; vendor split rate limits are not the upstream single-rate ABI. */
public final class SchedutilCatalog {
    private SchedutilCatalog(){}
    public static final String ROOT="/sys/devices/system/cpu/cpufreq/";
    public static final String GLOBAL=ROOT+"schedutil";
    public static final String RATE="rate_limit_us";
    public static boolean supported(String path){
        return GLOBAL.equals(path)||path!=null&&path.matches(ROOT+"policy(0|[1-9][0-9]{0,5})/schedutil");
    }
    /** Profile keys deliberately exclude shared scope until membership identity
     * is persisted. Vendor split-rate controls are never accepted. */
    public static boolean profilePath(String path){
        return supported(path) && !GLOBAL.equals(path);
    }
    public static boolean rateKey(String key){
        return key!=null && key.endsWith("/"+RATE) && supported(key.substring(0,key.length()-RATE.length()-1));
    }
    public static boolean profileKey(String key){
        return rateKey(key) && !key.equals(GLOBAL+"/"+RATE);
    }
    public static boolean profileEligible(HardwareSnapshot snapshot,String path){
        Candidate c=find(snapshot,path);
        if(!profilePath(path) || c==null || !c.eligible || c.policies.size()!=1)return false;
        for(HardwareSnapshot.Device d:snapshot.cpu)if(d.path.equals(c.policies.get(0))){
            String driver=d.value("scaling_driver");
            return driver.matches("[A-Za-z0-9_-]{1,63}") && !"Unavailable".equalsIgnoreCase(driver);
        }
        return false;
    }
    public static final class Candidate {
        public final String path,rate,reason;
        public final List<String> policies;
        public final boolean writable,eligible;
        Candidate(String path,String rate,List<String> policies,boolean writable,String reason){
            this.path=path;this.rate=rate;this.policies=Collections.unmodifiableList(new ArrayList<>(policies));
            this.writable=writable;this.reason=reason;this.eligible=reason.isEmpty();
        }
    }
    public static boolean validRate(String value){
        if(value==null||!value.matches("0|[1-9][0-9]{0,6}"))return false;
        return Long.parseLong(value)<=1_000_000;
    }
    public static List<Candidate> inspect(HardwareSnapshot snapshot){
        if(snapshot==null||!snapshot.loaded(HardwareSnapshot.Page.GOVERNOR))return Collections.emptyList();
        Map<String,HardwareSnapshot.Device> dirs=new LinkedHashMap<>();
        for(HardwareSnapshot.Device d:snapshot.scheduling)if(supported(d.path))dirs.put(d.path,d);
        List<String> active=new ArrayList<>();
        Set<Integer> cores=new HashSet<>();
        boolean topology=!snapshot.cpu.isEmpty()&&snapshot.cpu.size()<=64;
        for(HardwareSnapshot.Device d:snapshot.cpu){
            if(!d.path.matches(ROOT+"policy(0|[1-9][0-9]{0,5})")){topology=false;continue;}
            String raw=d.value("related_cpus").trim().replaceAll("\\s*,\\s*",",").replaceAll("\\s+",",");
            List<Integer> related=SchedulingPresentation.cpuList(raw);
            if(related.isEmpty())topology=false;
            for(int core:related)if(!cores.add(core))topology=false;
            String governor=d.value("scaling_governor");
            if(!governor.matches("[A-Za-z0-9_-]{1,63}")||"Unavailable".equals(governor))topology=false;
            if("schedutil".equals(governor))active.add(d.path);
        }
        boolean global=dirs.containsKey(GLOBAL),local=false,complete=true;
        for(String path:dirs.keySet())if(!GLOBAL.equals(path))local=true;
        if(!global)for(String path:active)if(!dirs.containsKey(path+"/schedutil"))complete=false;
        if(dirs.size()>65)topology=false;
        List<Candidate> result=new ArrayList<>();
        for(HardwareSnapshot.Device d:dirs.values()){
            List<String> affected=new ArrayList<>();
            if(GLOBAL.equals(d.path))affected.addAll(active);
            else {
                String parent=d.path.substring(0,d.path.length()-"/schedutil".length());
                if(active.contains(parent))affected.add(parent);
            }
            String rate=d.value(RATE);
            boolean writable="yes".equals(d.value(RATE+"_writable"));
            String reason="";
            if(!topology||!complete)reason="Incomplete CPU policy topology";
            else if(global&&local)reason="Mixed global and per-policy schedutil scopes";
            else if(affected.isEmpty())reason="No active schedutil policy";
            else if(!validRate(rate))reason="Standard rate limit missing or outside supported range";
            else if(d.fields.containsKey("up_rate_limit_us")||d.fields.containsKey("down_rate_limit_us")
                    ||d.fields.containsKey("up_rate_limit_us_writable")||d.fields.containsKey("down_rate_limit_us_writable"))
                reason="Vendor split-rate interface requires separate validation";
            else if(!writable)reason="Rate limit is read-only";
            result.add(new Candidate(d.path,rate,affected,writable,reason));
        }
        return Collections.unmodifiableList(result);
    }
    public static Candidate find(HardwareSnapshot snapshot,String path){
        for(Candidate c:inspect(snapshot))if(c.path.equals(path))return c;
        return null;
    }
    /** Conservative initial UI values in microseconds, not claimed kernel limits. */
    public static List<String> choices(Candidate c){
        if(c==null||!c.eligible)return Collections.emptyList();
        TreeSet<Long> values=new TreeSet<>();
        for(long n:new long[]{0,100,250,500,1000,2000,3000,5000,10000,20000,50000,100000})
            values.add(n);
        values.add(Long.parseLong(c.rate));
        List<String> result=new ArrayList<>();
        for(long n:values)result.add(Long.toString(n));
        return Collections.unmodifiableList(result);
    }
}
