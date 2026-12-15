// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Versioned, bounded full-app interchange. Contains no live kernel state or commands. */
public final class BackupArchive {
    private static final String MAGIC_V1="HYDRA-BACKUP-1", MAGIC="HYDRA-BACKUP-2";
    // Allow every permitted profile plus bounded assignments, ranks and metadata.
    public static final int MAX_BYTES=TuningProfile.MAX_PROFILES*TuningProfile.MAX_ENCODED+1024*1024;
    public final List<TuningProfile> profiles;
    public final Map<String,String> assignments;
    public final ProfilePriority priority;
    public final boolean delayEnabled,appliedToast;
    public final int delaySeconds,nightMode;
    public final String style;

    public BackupArchive(List<TuningProfile> profiles,Map<String,String> assignments,
            ProfilePriority priority,boolean delayEnabled,int delaySeconds,int nightMode,String style){
        this(profiles,assignments,priority,delayEnabled,delaySeconds,nightMode,style,false);
    }
    public BackupArchive(List<TuningProfile> profiles,Map<String,String> assignments,
            ProfilePriority priority,boolean delayEnabled,int delaySeconds,int nightMode,String style,boolean appliedToast){
        if(profiles==null || profiles.size()>TuningProfile.MAX_PROFILES ||
                assignments==null || assignments.size()>AppAssignments.MAX_ASSIGNMENTS ||
                priority==null || delaySeconds<1 || delaySeconds>60 ||
                (nightMode!=-1 && nightMode!=1 && nightMode!=2) ||
                !("classic".equals(style)||"material".equals(style)||"signature".equals(style)))
            throw new IllegalArgumentException("Invalid backup settings or limits");
        Set<String> ids=new HashSet<>(),names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        List<TuningProfile> copy=new ArrayList<>(profiles);
        for(TuningProfile profile:copy){
            if(profile==null || !ids.add(profile.id) || !names.add(profile.name))
                throw new IllegalArgumentException("Duplicate profile ID or name");
        }
        copy.sort(Comparator.comparing((TuningProfile v)->v.name,String.CASE_INSENSITIVE_ORDER).thenComparing(v->v.id));
        Map<String,String> links=new TreeMap<>();
        for(Map.Entry<String,String> e:assignments.entrySet()){
            if(!AppAssignments.validPackage(e.getKey()) || !ids.contains(e.getValue()))
                throw new IllegalArgumentException("Invalid or missing profile assignment");
            links.put(e.getKey(),e.getValue());
        }
        for(String id:priority.order)if(!ids.contains(id))throw new IllegalArgumentException("Unknown priority profile");
        this.profiles=Collections.unmodifiableList(copy);this.assignments=Collections.unmodifiableMap(links);
        this.priority=new ProfilePriority(priority.enabled,ProfilePriority.normalize(priority.order,copy));
        this.delayEnabled=delayEnabled;this.delaySeconds=delaySeconds;this.nightMode=nightMode;this.style=style;
        this.appliedToast=appliedToast;
    }
    private static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public byte[] encode()throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        MessageDigest checksum=digest();
        DigestOutputStream hashed=new DigestOutputStream(bytes,checksum);
        DataOutputStream out=new DataOutputStream(hashed);
        out.writeUTF(MAGIC);out.writeInt(profiles.size());
        for(TuningProfile profile:profiles){
            byte[] data=profile.encode().getBytes(StandardCharsets.UTF_8);
            if(data.length>TuningProfile.MAX_ENCODED)throw new IOException("Profile too large");
            out.writeInt(data.length);out.write(data);
        }
        out.writeInt(assignments.size());
        for(Map.Entry<String,String> e:assignments.entrySet()){out.writeUTF(e.getKey());out.writeUTF(e.getValue());}
        out.writeBoolean(priority.enabled);out.writeInt(priority.order.size());
        for(String id:priority.order)out.writeUTF(id);
        out.writeBoolean(delayEnabled);out.writeInt(delaySeconds);out.writeInt(nightMode);out.writeUTF(style);
        out.writeBoolean(appliedToast);
        out.flush();
        if(bytes.size()+32>MAX_BYTES)throw new IOException("Backup too large");
        hashed.on(false);out.write(checksum.digest());out.flush();
        return bytes.toByteArray();
    }
    private static int count(DataInputStream in,int max)throws IOException{
        int n=in.readInt();if(n<0 || n>max)throw new IOException("Invalid backup count");return n;
    }
    private static boolean flag(DataInputStream in)throws IOException{
        int n=in.readUnsignedByte();if(n>1)throw new IOException("Invalid backup flag");return n==1;
    }
    /** Bound the input without retaining the whole encoded archive in memory. */
    private static final class BoundedInput extends FilterInputStream {
        private int remaining=MAX_BYTES;
        BoundedInput(InputStream in){super(in);}
        @Override public int read()throws IOException{
            int value=in.read();
            if(value>=0){if(remaining==0)throw new IOException("Backup too large");remaining--;}
            return value;
        }
        @Override public int read(byte[] data,int offset,int count)throws IOException{
            if(count==0)return 0;
            if(remaining==0)return read()==-1?-1:0;
            int n=in.read(data,offset,Math.min(count,remaining));
            if(n==0)throw new IOException("Unreadable backup");
            if(n>0)remaining-=n;
            return n;
        }
    }
    public static BackupArchive read(InputStream input)throws IOException{
        if(input==null)throw new IOException("Cannot open backup");
        MessageDigest checksum=digest();
        DigestInputStream hashed=new DigestInputStream(new BoundedInput(new BufferedInputStream(input)),checksum);
        DataInputStream in=new DataInputStream(hashed);
        try{
            String version=in.readUTF();
            if(!MAGIC.equals(version)&&!MAGIC_V1.equals(version))throw new IOException("Unsupported backup version");
            List<TuningProfile> profiles=new ArrayList<>();
            int profileCount=count(in,TuningProfile.MAX_PROFILES);
            for(int i=0;i<profileCount;i++){
                byte[] raw=new byte[count(in,TuningProfile.MAX_ENCODED)];in.readFully(raw);
                String data=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
                profiles.add(TuningProfile.decode(data));
            }
            Map<String,String> links=new TreeMap<>();
            int linkCount=count(in,AppAssignments.MAX_ASSIGNMENTS);
            for(int i=0;i<linkCount;i++)if(links.put(in.readUTF(),in.readUTF())!=null)throw new IOException("Duplicate app assignment");
            boolean enabled=flag(in);List<String> order=new ArrayList<>();
            int rankCount=count(in,TuningProfile.MAX_PROFILES);
            for(int i=0;i<rankCount;i++)order.add(in.readUTF());
            BackupArchive result=new BackupArchive(profiles,links,new ProfilePriority(enabled,order),
                    flag(in),in.readInt(),in.readInt(),in.readUTF(),MAGIC.equals(version)&&flag(in));
            hashed.on(false);
            byte[] saved=new byte[32];in.readFully(saved);
            if(!MessageDigest.isEqual(checksum.digest(),saved))throw new IOException("Backup checksum mismatch");
            if(in.read()!=-1)throw new IOException("Unexpected backup data");
            return result;
        }catch(IllegalArgumentException e){throw new IOException("Invalid backup records",e);}
    }
    public static final class Review {
        public final BackupArchive result;
        public final int added,reused,renamed,skippedAssignments,incompatibleProfiles;
        Review(BackupArchive result,int added,int reused,int renamed,int skipped,int incompatible){
            this.result=result;this.added=added;this.reused=reused;this.renamed=renamed;
            skippedAssignments=skipped;incompatibleProfiles=incompatible;
        }
    }
    // Validate new or changed profiles without preventing recovery of the
    // original archive or rejecting untouched local records during a merge.
    void validateChangesFrom(BackupArchive local){
        Map<String,TuningProfile> prior=new HashMap<>();
        for(TuningProfile profile:local.profiles)prior.put(profile.id,profile);
        for(TuningProfile profile:profiles){
            TuningProfile old=prior.get(profile.id);
            if(old!=null && old.values.equals(profile.values) && old.device.equals(profile.device)
                    && old.name.equals(profile.name))continue;
            try{ProfileDraft.validatePairs(profile.values);}
            catch(IllegalArgumentException e){
                throw new IllegalArgumentException("Invalid settings in "+profile.name+". "+e.getMessage(),e);
            }
        }
    }

    /** Merge preserves local records and existing app assignments. Imported preferences
     * replace the delay/appearance choices; imported ranks follow local ranks. */
    public static Review plan(BackupArchive local,BackupArchive incoming,boolean replace,String device,String ownPackage){
        List<TuningProfile> profiles=new ArrayList<>(replace?Collections.emptyList():local.profiles);
        Map<String,TuningProfile> byId=new HashMap<>();
        Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for(TuningProfile p:profiles){byId.put(p.id,p);names.add(p.name);}
        Map<String,String> mapping=new HashMap<>();
        int added=0,reused=0,renamed=0,skipped=0,incompatible=0;
        for(TuningProfile source:incoming.profiles){
            if(!source.device.equals(device))incompatible++;
            TuningProfile same=null;
            for(TuningProfile p:profiles)
                if(p.name.equalsIgnoreCase(source.name) && p.device.equals(source.device) && p.values.equals(source.values)){same=p;break;}
            String id=source.id;
            // Stable identity makes repeated imports of a conflict idempotent even
            // when the first import had to rename it or allocate a different ID.
            if(same==null){
                for(int i=0;byId.containsKey(id);i++){
                    TuningProfile existing=byId.get(id);
                    if(existing.device.equals(source.device) && existing.values.equals(source.values)){same=existing;break;}
                    id=UUID.nameUUIDFromBytes((source.encode()+"#"+i).getBytes(StandardCharsets.UTF_8)).toString();
                }
            }
            if(same!=null){mapping.put(source.id,same.id);reused++;continue;}
            // If name-based reuse selected an existing profile, no new ID is needed.
            // Otherwise id now points to a free original or deterministic ID.
            String name=source.name;
            for(int i=2;names.contains(name);i++){
                String suffix=" ("+i+")";int length=Math.min(source.name.length(),48-suffix.length());
                name=source.name.substring(0,length).trim()+suffix;
            }
            if(!name.equals(source.name))renamed++;
            TuningProfile p=new TuningProfile(id,name,source.device,source.values);
            profiles.add(p);byId.put(id,p);names.add(name);mapping.put(source.id,id);added++;
        }
        Map<String,String> links=new TreeMap<>(replace?Collections.emptyMap():local.assignments);
        for(Map.Entry<String,String> e:incoming.assignments.entrySet()){
            String id=mapping.get(e.getValue());TuningProfile p=byId.get(id);
            if(p==null || !p.device.equals(device) || e.getKey().equals(ownPackage) ||
                    (links.containsKey(e.getKey()) && !id.equals(links.get(e.getKey())))){
                skipped++;continue;
            }
            links.put(e.getKey(),id);
        }
        List<String> order=new ArrayList<>(replace?Collections.emptyList():local.priority.order);
        for(String id:incoming.priority.order){String mapped=mapping.get(id);if(mapped!=null&&!order.contains(mapped))order.add(mapped);}
        BackupArchive result=new BackupArchive(profiles,links,new ProfilePriority(incoming.priority.enabled,order),
                incoming.delayEnabled,incoming.delaySeconds,incoming.nightMode,incoming.style,incoming.appliedToast);
        result.validateChangesFrom(local);
        return new Review(result,added,reused,renamed,skipped,incompatible);
    }
}
