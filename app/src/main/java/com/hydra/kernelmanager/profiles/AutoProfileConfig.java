// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.io.*;
import java.util.*;

/** Bounded typed configuration over the private parent/child pipe. No command strings. */
final class AutoProfileConfig {
    static final int MAX_LINE=TuningProfile.MAX_ENCODED*2;
    final List<TuningProfile> profiles;
    final Map<String,String> assignments;
    final String device;
    AutoProfileConfig(List<TuningProfile> profiles,Map<String,String> assignments,String device) {
        if(profiles.size()>TuningProfile.MAX_PROFILES || assignments.size()>AppAssignments.MAX_ASSIGNMENTS)
            throw new IllegalArgumentException("Too many profiles or assignments");
        this.profiles=new ArrayList<>(profiles);this.assignments=new LinkedHashMap<>(assignments);this.device=device;
        if(!assignments.isEmpty()) AutoProfilePlan.assignedKeys(this.profiles,this.assignments,device);
    }
    void write(BufferedWriter out) throws IOException {
        out.write("CONFIG "+profiles.size()+" "+assignments.size());out.write('\n');
        for(TuningProfile p:profiles){out.write(p.encodeStored());out.write('\n');}
        for(Map.Entry<String,String> e:assignments.entrySet()){out.write(e.getKey()+" "+e.getValue());out.write('\n');}
        out.flush();
    }
    static AutoProfileConfig read(BufferedReader in,String header,String device) throws IOException {
        if(header==null)throw new EOFException("Missing configuration header");
        String[] parts=header.split(" ",-1);
        if(parts.length!=3 || !"CONFIG".equals(parts[0]))throw new IOException("Invalid configuration");
        final int n,m;
        try { n=Integer.parseInt(parts[1]);m=Integer.parseInt(parts[2]); }
        catch(NumberFormatException e){throw new IOException("Invalid configuration counts",e);}
        if(n<0 || n>TuningProfile.MAX_PROFILES || m<0 || m>AppAssignments.MAX_ASSIGNMENTS)throw new IOException("Configuration too large");
        List<TuningProfile> profiles=new ArrayList<>();Set<String> ids=new HashSet<>();
        for(int i=0;i<n;i++){
            String record=line(in);if(record==null)throw new EOFException("Missing profile");
            TuningProfile p=TuningProfile.decodeStored(record);
            if(!ids.add(p.id))throw new IOException("Duplicate profile");
            profiles.add(p);
        }
        Map<String,String> assignments=new LinkedHashMap<>();
        for(int i=0;i<m;i++){
            String record=line(in);if(record==null)throw new EOFException("Missing assignment");
            String[] pair=record.split(" ",-1);
            if(pair.length!=2 || !AppAssignments.validPackage(pair[0]) || !AppAssignments.validId(pair[1]) || assignments.put(pair[0],pair[1])!=null)
                throw new IOException("Invalid assignment");
        }
        return new AutoProfileConfig(profiles,assignments,device);
    }
    static String line(BufferedReader in) throws IOException {
        StringBuilder b=new StringBuilder();
        for(int ch;(ch=in.read())!=-1;){
            if(ch=='\n'){
                if(b.length()>0 && b.charAt(b.length()-1)=='\r')b.setLength(b.length()-1);
                return b.toString();
            }
            if(b.length()>=MAX_LINE)throw new IOException("Oversized protocol line");
            b.append((char)ch);
        }
        if(b.length()!=0)throw new IOException("Truncated protocol line");
        return null;
    }
}
