// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;
public class BackupArchiveTest {
    private TuningProfile profile(String name,String device,String value){
        return TuningProfile.create(name,device,Collections.singletonMap("/proc/sys/vm/swappiness",value));
    }
    private BackupArchive archive(List<TuningProfile> profiles,Map<String,String> links){
        List<String> order=new ArrayList<>();for(TuningProfile p:profiles)order.add(p.id);
        return new BackupArchive(profiles,links,new ProfilePriority(true,order),true,17,2,"classic");
    }
    @Test public void fullRoundTripRetainsIdsAssignmentsRanksAndPreferences()throws Exception{
        TuningProfile a=profile("Game","phone","100"),b=profile("Chat","phone","60");
        BackupArchive source=archive(Arrays.asList(a,b),Collections.singletonMap("com.example.game",a.id));
        BackupArchive copy=BackupArchive.read(new ByteArrayInputStream(source.encode()));
        assertArrayEquals(source.encode(),copy.encode());assertEquals(Arrays.asList(a.id,b.id),copy.priority.order);
        assertEquals(17,copy.delaySeconds);assertEquals(2,copy.nightMode);
    }
    @Test public void signatureAppearanceRoundTripsWithMinimalNightPreference()throws Exception{
        BackupArchive source=new BackupArchive(Collections.emptyList(),Collections.emptyMap(),
                new ProfilePriority(false,Collections.emptyList()),true,5,1,"signature");
        BackupArchive copy=BackupArchive.read(new ByteArrayInputStream(source.encode()));
        assertEquals("signature",copy.style);
        assertEquals(1,copy.nightMode);
        assertArrayEquals(source.encode(),copy.encode());
        assertEquals("signature",BackupArchive.plan(archive(Collections.emptyList(),Collections.emptyMap()),
                copy,false,"phone","com.hydra.app").result.style);
    }
    @Test public void emptyBackupRoundTrip()throws Exception{
        BackupArchive empty=archive(Collections.emptyList(),Collections.emptyMap());
        assertArrayEquals(empty.encode(),BackupArchive.read(new ByteArrayInputStream(empty.encode())).encode());
    }
    @Test public void corruptAndTruncatedBackupsRejected()throws Exception{
        byte[] bytes=archive(Collections.emptyList(),Collections.emptyMap()).encode();
        byte[] damaged=bytes.clone();damaged[3]^=1;
        for(byte[] invalid:new byte[][]{damaged,Arrays.copyOf(bytes,bytes.length-1),Arrays.copyOf(bytes,bytes.length+1)}){
            try{BackupArchive.read(new ByteArrayInputStream(invalid));fail("Accepted damaged backup");}catch(IOException expected){}
        }
    }
    @Test public void mergeKeepsExistingAndRemapsIdAndNameCollision(){
        TuningProfile local=profile("Game","phone","60");
        TuningProfile incoming=new TuningProfile(local.id,"Game","phone",Collections.singletonMap("/proc/sys/vm/swappiness","100"));
        BackupArchive.Review r=BackupArchive.plan(archive(Collections.singletonList(local),Collections.singletonMap("com.example.game",local.id)),
            archive(Collections.singletonList(incoming),Collections.singletonMap("com.example.other",incoming.id)),false,"phone","com.hydra.app");
        assertEquals(2,r.result.profiles.size());assertEquals(1,r.renamed);
        String newId=r.result.assignments.get("com.example.other");
        assertNotEquals(local.id,newId);assertEquals(local.id,r.result.assignments.get("com.example.game"));
        assertEquals(Arrays.asList(local.id,newId),r.result.priority.order);
    }
    @Test public void mergeIdenticalArchiveIsIdempotentAndPreservesConflictingAssignments()throws Exception{
        TuningProfile a=profile("Game","phone","60"),b=profile("Chat","phone","100");
        BackupArchive local=archive(Arrays.asList(a,b),Collections.singletonMap("com.example.game",a.id));
        BackupArchive same=BackupArchive.plan(local,local,false,"phone","com.hydra.app").result;
        assertArrayEquals(local.encode(),same.encode());
        BackupArchive.Review conflict=BackupArchive.plan(local,archive(Collections.singletonList(b),Collections.singletonMap("com.example.game",b.id)),false,"phone","com.hydra.app");
        assertEquals(1,conflict.skippedAssignments);assertEquals(a.id,conflict.result.assignments.get("com.example.game"));
    }
    @Test public void replaceKeepsForeignProfilesButSkipsUnsafeAssignments(){
        TuningProfile local=profile("Old","phone","60"),foreign=profile("Other","other","100");
        BackupArchive.Review r=BackupArchive.plan(archive(Collections.singletonList(local),Collections.emptyMap()),
                archive(Collections.singletonList(foreign),Collections.singletonMap("com.example.game",foreign.id)),true,"phone","com.hydra.app");
        assertEquals(1,r.result.profiles.size());assertEquals(foreign.id,r.result.profiles.get(0).id);
        assertTrue(r.result.assignments.isEmpty());assertEquals(1,r.skippedAssignments);assertEquals(1,r.incompatibleProfiles);
    }
    @Test(expected=IllegalArgumentException.class) public void danglingAssignmentRejected(){
        archive(Collections.emptyList(),Collections.singletonMap("com.example.game",UUID.randomUUID().toString()));
    }

    @Test public void repeatedConflictingMergeDoesNotDuplicateRenamedCopies()throws Exception{
        TuningProfile old=profile("Game","phone","60");
        TuningProfile fresh=new TuningProfile(old.id,"Game","phone",Collections.singletonMap("/proc/sys/vm/swappiness","100"));
        BackupArchive local=archive(Collections.singletonList(old),Collections.emptyMap());
        BackupArchive incoming=archive(Collections.singletonList(fresh),Collections.singletonMap("com.example.game",fresh.id));
        BackupArchive first=BackupArchive.plan(local,incoming,false,"phone","com.hydra.app").result;
        BackupArchive second=BackupArchive.plan(first,incoming,false,"phone","com.hydra.app").result;
        assertEquals(2,second.profiles.size());assertArrayEquals(first.encode(),second.encode());
    }
    @Test public void toastPreferenceRoundTripsAndIsImported()throws Exception{
        BackupArchive source=new BackupArchive(Collections.emptyList(),Collections.emptyMap(),
                new ProfilePriority(false,Collections.emptyList()),true,5,2,"classic",true);
        BackupArchive copy=BackupArchive.read(new ByteArrayInputStream(source.encode()));
        assertTrue(copy.appliedToast);
        assertArrayEquals(source.encode(),copy.encode());
        assertTrue(BackupArchive.plan(archive(Collections.emptyList(),Collections.emptyMap()),copy,
                false,"phone","com.hydra.app").result.appliedToast);
    }
    @Test public void previousBackupVersionDefaultsToastOff()throws Exception{
        byte[] current=archive(Collections.emptyList(),Collections.emptyMap()).encode();
        byte[] oldPayload=Arrays.copyOf(current,current.length-33);
        // DataOutputStream.writeUTF prefix is two bytes; magic length is unchanged.
        oldPayload[2+"HYDRA-BACKUP-1".length()-1]='1';
        ByteArrayOutputStream old=new ByteArrayOutputStream();
        old.write(oldPayload);
        old.write(java.security.MessageDigest.getInstance("SHA-256").digest(oldPayload));
        BackupArchive decoded=BackupArchive.read(new ByteArrayInputStream(old.toByteArray()));
        assertFalse(decoded.appliedToast);
        assertEquals(17,decoded.delaySeconds);
        assertEquals(2,decoded.nightMode);
    }


    @Test public void expandedLibraryRoundTripAndOverflow()throws Exception{
        List<TuningProfile> profiles=new ArrayList<>();
        Map<String,String> settings=new LinkedHashMap<>();
        for(int i=0;i<TuningProfile.MAX_SETTINGS;i++)
            settings.put("/sys/devices/system/cpu/cpufreq/policy"+i+"/scaling_max_freq","2000000");
        for(int i=0;i<TuningProfile.MAX_PROFILES;i++)
            profiles.add(TuningProfile.create("Profile "+i,"phone",settings));
        BackupArchive source=archive(profiles,Collections.emptyMap());
        BackupArchive copy=BackupArchive.read(new ByteArrayInputStream(source.encode()));
        assertEquals(128,copy.profiles.size());
        assertEquals(256,copy.profiles.get(0).values.size());
        assertArrayEquals(source.encode(),copy.encode());
        profiles.add(profile("Overflow","phone","100"));
        try{archive(profiles,Collections.emptyMap());fail("Accepted too many profiles");}
        catch(IllegalArgumentException expected){}
    }

    @Test public void invalidNewProfileCannotEnterViaMergeOrReplace(){
        TuningProfile bad=TuningProfile.create("Bad ratios","phone",Map.of(
                "/proc/sys/vm/dirty_ratio","10","/proc/sys/vm/dirty_background_ratio","20"));
        BackupArchive empty=archive(List.of(),Map.of()),incoming=archive(List.of(bad),Map.of());
        for(boolean replace:new boolean[]{true,false}){
            IllegalArgumentException failure=assertThrows(IllegalArgumentException.class,
                    ()->BackupArchive.plan(empty,incoming,replace,"phone","com.hydra.app"));
            assertTrue(failure.getMessage().contains(bad.name));
        }
    }

    @Test public void legacyRecoveryRemainsReadableButChangedInvalidRecordIsRejected()throws Exception{
        String path="/dev/cpuctl/top-app/cpu.uclamp.";
        TuningProfile old=TuningProfile.create("Old","phone",Map.of(path+"min","80.00",path+"max","50.00"));
        BackupArchive local=archive(List.of(old),Map.of());
        BackupArchive recovered=BackupArchive.read(new ByteArrayInputStream(local.encode()));
        assertArrayEquals(local.encode(),recovered.encode());
        BackupArchive merged=BackupArchive.plan(local,archive(List.of(profile("Valid","phone","70")),Map.of()),
                false,"phone","com.hydra.app").result;
        assertEquals(2,merged.profiles.size());
        TuningProfile changed=new TuningProfile(old.id,old.name,old.device,Map.of(path+"min","90.00",path+"max","50.00"));
        assertThrows(IllegalArgumentException.class,()->archive(List.of(changed),Map.of()).validateChangesFrom(local));
    }
}
