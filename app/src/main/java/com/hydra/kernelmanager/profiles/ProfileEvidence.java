// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

/** Observations only. No setting from this log is ever used to plan a write. */
public final class ProfileEvidence {
    private ProfileEvidence(){}
    static final int LIMIT=96;
    public enum Source { AUTO, EXIT, MANUAL, LAUNCH, BOOT, CHECK, FAILED }

    // Edits to settings start a fresh history. Renames and map ordering do not.
    static String revision(TuningProfile profile){
        StringBuilder data=new StringBuilder(profile.id).append('\n').append(profile.device);
        new TreeMap<>(profile.values).forEach((key,value)->data.append('\n').append(key).append('\t').append(value));
        return UUID.nameUUIDFromBytes(data.toString().getBytes(StandardCharsets.UTF_8)).toString();
    }

    public static String event(TuningProfile p,Source source,Function<String,String> read){
        int same=0,changed=0,unknown=0;
        String first="-",actual="-";
        for(Map.Entry<String,String> e:p.values.entrySet()){
            String key=e.getKey();
            String value=read==null?null:read.apply(key);
            if(value==null||!TuningProfile.valid(key,value)){unknown++;continue;}
            if(e.getValue().equals(value)){same++;continue;}
            if(changed++==0){
                first=key;
                if(value.matches("[-a-zA-Z0-9_.,+]{1,48}"))actual=value;
            }
        }
        return revision(p)+" "+source+" "+same+" "+changed+" "+unknown+" "+first+" "+actual;
    }

    static String append(String log,long now,String event){
        if(event==null||event.length()>400)return log;
        String[] f=event.split(" ",-1);
        if(f.length!=7||!f[6].matches("[-a-zA-Z0-9_.,+]{1,48}")||!f[0].matches("[a-f0-9-]{36}")||!f[5].matches("[-a-zA-Z0-9_./,:@+]{1,256}"))return log;
        try{
            Source.valueOf(f[1]);
            int total=0;
            for(int i=2;i<=4;i++){
                if(!f[i].matches("[0-9]{1,3}"))return log;
                total+=Integer.parseInt(f[i]);
            }
            if(total<1||total>TuningProfile.MAX_SETTINGS)return log;
        }catch(IllegalArgumentException invalid){return log;}
        StringBuilder out=new StringBuilder().append(now).append(' ').append(event);
        int n=1;
        for(String line:log.split("\n")){
            if(n>=LIMIT)break;
            if(!line.isEmpty()&&line.length()<430){out.append('\n').append(line);n++;}
        }
        return out.toString();
    }

    /** Group newest checks first, matching names only to current saved revisions. */
    static String report(String log, List<TuningProfile> profiles) {
        Map<String,StringBuilder> groups=new LinkedHashMap<>();
        for(String line:log.split("\n")){
            String[] fields=line.split(" ",3);
            if(fields.length==3)groups.computeIfAbsent(fields[1],k->new StringBuilder()).append(line).append('\n');
        }
        Map<String,TuningProfile> current=new HashMap<>();
        for(TuningProfile profile:profiles){
            String id=revision(profile);
            if(groups.containsKey(id))current.put(id,profile);
        }
        StringBuilder out=new StringBuilder();
        for(Map.Entry<String,StringBuilder> group:groups.entrySet()){
            TuningProfile profile=current.get(group.getKey());
            if(profile==null)continue;
            if(out.length()>0)out.append("\n\n");
            out.append(profile.name).append('\n').append(describe(group.getValue().toString(),profile));
        }
        return out.length()==0?"No checks for saved profiles yet.":out.toString();
    }

    static String describe(String log,TuningProfile profile){
        String revision=revision(profile);
        StringBuilder rows=new StringBuilder();
        int exits=0,held=0;
        java.text.DateFormat date=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.MEDIUM);
        for(String line:log.split("\n")){
            String[] f=line.split(" ");
            if(f.length!=8||!revision.equals(f[1]))continue;
            try{
                Source source=Source.valueOf(f[2]);
                int same=Integer.parseInt(f[3]),changed=Integer.parseInt(f[4]),unknown=Integer.parseInt(f[5]);
                String title;
                switch(source){
                    case AUTO:title="App profile";break;
                    case EXIT:title="Before switch";break;
                    case BOOT:title="Boot";break;
                    case LAUNCH:title="App launch";break;
                    case CHECK:title="Live check";break;
                    case FAILED:title="Verification failed";break;
                    default:title="Manual";
                }
                String stamp=date.format(new Date(Long.parseLong(f[0])));
                if(source==Source.EXIT&&unknown==0){exits++;if(changed==0)held++;}
                if(rows.length()>0)rows.append("\n\n");
                rows.append(title).append(" · ").append(stamp);
                if(source==Source.FAILED)continue;
                rows.append('\n').append(same).append('/').append(profile.values.size()).append(" match");
                if(unknown>0)rows.append(" · ").append(unknown).append(" unavailable");
                if(changed>0){
                    rows.append(" · ").append(changed).append(source==Source.EXIT?
                            (changed==1?" possible override":" possible overrides"):" different");
                    String expected=profile.values.get(f[6]);
                    if(expected!=null){
                        rows.append("\n").append(f[6]);
                        if(!"-".equals(f[7]))rows.append("\n").append(expected).append(" → ").append(f[7]);
                    }
                }
            }catch(IllegalArgumentException ignored){}
        }
        if(rows.length()==0)return "No checks yet for these settings.";
        if(exits>0)rows.insert(0,"All settings matched at "+held+" of "+exits+" fully observed switches.\n\n");
        return rows.toString();
    }
}
