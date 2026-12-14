// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

/** Two read-only snapshots of whole-device counters. No sampling service, no FPS
 * inference, no automatic writes or attribution to a particular application. */
final class StandaloneInspection {
    private StandaloneInspection(){}
    static final long MIN_DURATION_MS=30_000,MAX_DURATION_MS=3_600_000;
    static final class Sample {
        final long time;
        final String raw;
        Sample(long time,String raw){this.time=time;this.raw=raw==null?"":raw;}
        boolean available(){return time>=0&&!raw.trim().isEmpty();}
        String encoded(){return "@elapsed\t"+time+"\n"+raw;}
    }
    static final class Report {
        final List<String> readings,advice;
        final String problem;
        Report(List<String> readings,List<String> advice,String problem){
            this.readings=Collections.unmodifiableList(readings);
            this.advice=Collections.unmodifiableList(advice);this.problem=problem;
        }
    }
    private static Report unavailable(String reason){
        return new Report(Collections.emptyList(),Collections.emptyList(),reason);
    }
    /** First eight /proc/stat counters exclude guest fields (already counted). */
    static double busyPercent(String first,String last){
        if(first==null||last==null)return Double.NaN;
        String[] a=first.trim().split("\\s+"),b=last.trim().split("\\s+");
        if(a.length<8||b.length<8)return Double.NaN;
        long total=0,busy=0;
        try{
            for(int i=0;i<8;i++){
                long start=Long.parseLong(a[i]),end=Long.parseLong(b[i]);
                if(start<0||end<start)return Double.NaN;
                long d=end-start;total=Math.addExact(total,d);
                if(i!=3&&i!=4)busy=Math.addExact(busy,d);
            }
        }catch(ArithmeticException|NumberFormatException invalid){return Double.NaN;}
        return total>0?100.0*busy/total:Double.NaN;
    }
    static Report assess(Sample first,Sample last){
        if(first==null||last==null||!first.available()||!last.available())
            return unavailable("Both kernel readings are required. Keep HYDRA connected to root and retry.");
        long ms=last.time-first.time;
        if(ms<MIN_DURATION_MS||ms>MAX_DURATION_MS)
            return unavailable("Use a workload lasting 30 seconds to one hour.");
        KernelRecord r=new KernelRecord(first.encoded(),last.encoded(),last.encoded(),ms/1000.0);
        if(!r.paired)return unavailable("Counter timestamps are incomplete. Repeat the test.");
        List<String> readings=new ArrayList<>(),advice=new ArrayList<>();
        readings.add(String.format(Locale.US,"Duration · %.1f s",ms/1000.0));
        for(int i=0;i<128;i++){
            String key="@cpu_stat/cpu"+i;
            double busy=busyPercent(r.start.get(key),r.stop.get(key));
            if(Double.isFinite(busy))readings.add(String.format(Locale.US,"CPU %d busy time · %.1f%%",i,busy));
        }
        for(String kind:new String[]{"cpu","memory","io"}){
            double pressure=r.pressure(kind);
            readings.add(kind.toUpperCase(Locale.ROOT)+" pressure · "+
                    (Double.isFinite(pressure)?String.format(Locale.US,"%.2f%% stalled time",pressure):"Unavailable"));
        }
        long in=r.delta("@pswpin"),out=r.delta("@pswpout");
        if(in>=0&&out>=0)readings.add("Swap pages in / out · "+in+" / "+out);
        int differences=0;
        for(String key:r.keys())if(r.boundaryDiffers(key))differences++;
        readings.add("Settings different at endpoints · "+differences);
        if(!r.comparable()){
            advice.add("Kernel settings unavailable at one or both endpoints. The readable counters remain useful, but no setting trial is justified.");
            return new Report(readings,advice,"");
        }
        if(differences>0){
            advice.add("Repeat with a fixed configuration before considering setting changes. Endpoint equality cannot detect temporary changes.");
            return new Report(readings,advice,"");
        }
        if(r.pressure("cpu")>=1)
            advice.add("CPU pressure was observed. Inspect workload distribution and existing governors. A CPU busy-time average alone cannot justify a new frequency cap, cpuset or utilization clamp.");
        String swappiness="/proc/sys/vm/swappiness";
        long swap=-1;
        try{swap=Long.parseLong(r.start.get(swappiness));}catch(NumberFormatException ignored){}
        if(r.pressure("memory")>=1){
            if(r.activeZram()&&in>=ms/100.0&&out>=ms/100.0&&swap>=100&&swap<=200&&r.allows(swappiness))
                advice.add("Memory stalls and swap churn: consider a manual trial of swappiness "+swap+" to "+(swap-5)+" if supported. Compare app reloads and pressure after the change. This is not a measured performance or energy improvement.");
            else advice.add("Memory pressure was observed. Check app reloads, active swap and reclaim before changing swappiness or zRAM.");
        }
        if(r.pressure("io")>=1){
            boolean candidate=false;
            for(String key:r.start.keySet()){
                if(!key.startsWith("@/sys/block/")||!key.endsWith("/reads"))continue;
                String path=key.substring(1,key.length()-"/reads".length());
                long reads=r.delta(key),sectors=r.delta("@"+path+"/sectors");
                if(reads<1000||sectors<reads)continue;
                String ahead=path+"/queue/read_ahead_kb";
                long value=-1;
                try{value=Long.parseLong(r.start.get(ahead));}catch(NumberFormatException ignored){}
                if(value>=512&&value<=4096&&sectors/(2.0*reads)<=32&&r.allows(ahead)){
                    candidate=true;advice.add(path.substring(path.lastIndexOf('/')+1)+": small average reads and I/O stalls. Consider testing one lower supported read-ahead step; compare the same loading workload.");
                }
            }
            if(!candidate)advice.add("I/O pressure was observed. Repeat without unrelated downloads or writes; inspect the storage scheduler and queue statistics before tuning.");
        }
        if(advice.isEmpty())advice.add("No supported tuning trial is justified by these counters. Keep the current settings and repeat under a representative workload.");
        return new Report(readings,advice,"");
    }
}
