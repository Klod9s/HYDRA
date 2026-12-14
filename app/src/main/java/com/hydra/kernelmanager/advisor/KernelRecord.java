// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

/** Local boundary observations. Identical endpoints cannot exclude changes in between. */
final class KernelRecord {
    static final KernelRecord EMPTY=new KernelRecord("","","",0);
    final Map<String,String> start,stop,live;
    final long elapsed;
    final boolean paired;
    final List<String> changes=new ArrayList<>();

    static boolean validId(String id){
        return id!=null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }
    KernelRecord(String first,String last,String current,double seconds){
        start=parse(first);stop=parse(last);live=parse(current);
        elapsed=delta("@elapsed");
        paired=elapsed>0 && Math.abs(elapsed-seconds*1000)<=Math.max(6000,seconds*30);
        for(String key:keys()){
            if(!Objects.equals(start.get(key),stop.get(key))
                    ||(!live.isEmpty()&&!Objects.equals(stop.get(key),live.get(key))))changes.add(key);
        }
    }
    private static Map<String,String> parse(String raw){
        Map<String,String> map=new TreeMap<>();
        for(String line:raw.split("\n")){
            String[] pair=line.split("\t",2);
            if(pair.length!=2||!pair[0].matches("[/@][a-zA-Z0-9_./:@-]{1,190}"))continue;
            String value=pair[1].trim();
            if(!value.isEmpty()&&value.length()<=256)map.put(pair[0],value);
        }
        return Collections.unmodifiableMap(map);
    }
    Set<String> keys(){
        Set<String> keys=new TreeSet<>(start.keySet());
        keys.addAll(stop.keySet());keys.addAll(live.keySet());
        keys.removeIf(k->k.startsWith("@"));
        return keys;
    }
    boolean present(){return !start.isEmpty()||!stop.isEmpty();}
    boolean comparable(){return paired&&!live.isEmpty()&&changes.isEmpty()&&!keys().isEmpty();}
    boolean matches(String key,String value){return value!=null&&value.equals(start.get(key))&&value.equals(stop.get(key))&&value.equals(live.get(key));}
    String row(String key){
        return key+"\n"+start.getOrDefault(key,"—")+" → "+stop.getOrDefault(key,"—")+" → "+live.getOrDefault(key,"—");
    }
    long delta(String key){
        try{
            long a=Long.parseLong(start.get(key)),b=Long.parseLong(stop.get(key));
            return a>=0&&b>=a?b-a:-1;
        }catch(NumberFormatException e){return -1;}
    }
    double pressure(String kind){
        long us=delta("@"+kind);
        return paired&&us>=0&&us<=elapsed*1000 ? us/(elapsed*10.0) : Double.NaN;
    }
    boolean activeZram(){
        for(String key:start.keySet())if(key.matches("@/dev/(block/)?zram[0-9]+/used_kb")&&stop.containsKey(key))return true;
        return false;
    }
    String summary(){
        if(!present())return "No local kernel snapshots. Live settings only. Connect HYDRA to root before starting and keep it connected until recording stops.";
        if(!paired)return "Incomplete or mismatched snapshots. Record again with HYDRA connected.";
        if(!changes.isEmpty())return changes.size()+" settings differ across available readings. Repeat with a consistent configuration.";
        if(live.isEmpty())return "Start and stop match. Connect to root and reopen the session to compare current settings.";
        return "Start, stop and current readings match. Changes during gameplay may go undetected.";
    }
    List<String> diagnostics(){
        List<String> lines=new ArrayList<>();
        if(!paired)return lines;
        for(String kind:new String[]{"cpu","memory","io"}){
            double value=pressure(kind);
            if(Double.isFinite(value))lines.add(String.format(Locale.US,"%s stalls %.2f%%",kind.toUpperCase(Locale.US),value));
        }
        if(!Double.isFinite(pressure("memory")))lines.add("Memory stall data unavailable · Swappiness trials skipped");
        if(!Double.isFinite(pressure("io")))lines.add("I/O stall data unavailable · Queue trials skipped");
        if(delta("@pswpin")>=0&&delta("@pswpout")>=0)
            lines.add("Swap pages in / out · "+delta("@pswpin")+" / "+delta("@pswpout"));
        if(activeZram()){
            for(String key:start.keySet())if(key.endsWith("/used_kb")&&stop.containsKey(key))
                lines.add(key.substring(1,key.lastIndexOf('/'))+" used · "+start.get(key)+" → "+stop.get(key)+" KiB");
        }
        return lines;
    }
}
