// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hydra.kernelmanager.profiles.ProfileStore;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class AdvisorProfilePersistenceTest {
    @Test public void invalidPairsNeverOverwriteSavedValues(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String isolated="profile_validation_"+UUID.randomUUID();
        Context context=new ContextWrapper(target){
            @Override public Context getApplicationContext(){return this;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                return target.getSharedPreferences(isolated,mode);
            }
        };
        try{
            ProfileStore store=new ProfileStore(context);
            TuningProfile original=TuningProfile.create("Game","test",
                    java.util.Collections.singletonMap("/proc/sys/vm/swappiness","70"));
            assertTrue(store.save(original));
            for(String[] keys:new String[][]{
                    {"/proc/sys/vm/dirty_background_ratio","/proc/sys/vm/dirty_ratio","20","10"},
                    {"/dev/cpuctl/top-app/cpu.uclamp.min","/dev/cpuctl/top-app/cpu.uclamp.max","80.00","50.00"}}){
                Map<String,String> invalid=new LinkedHashMap<>();
                invalid.put(keys[0],keys[2]);invalid.put(keys[1],keys[3]);
                TuningProfile update=new TuningProfile(original.id,original.name,original.device,invalid);
                try{store.save(update);fail("Accepted incompatible profile");}
                catch(IllegalArgumentException expected){}
                assertEquals(original.encode(),new ProfileStore(context).list().get(0).encode());
            }
        }finally{target.deleteSharedPreferences(isolated);}
    }

    @Test public void combinedCpuAndGpuProfilePersistsAcrossStoreInstances(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String isolated="advisor_test_"+UUID.randomUUID();
        Context context=new ContextWrapper(target){
            @Override public Context getApplicationContext(){return this;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                return target.getSharedPreferences(isolated,mode);
            }
        };
        try{
            Map<String,String> values=new LinkedHashMap<>();
            values.put("/sys/devices/system/cpu/cpufreq/policy0/scaling_max_freq","1200000");
            values.put("/sys/devices/system/cpu/cpufreq/policy6/scaling_max_freq","2200000");
            values.put(GpuLimitTransaction.PATH+"/max_freq","550000000");
            TuningProfile profile=TuningProfile.create("Advisor Battery Combined","test | kernel",values);
            assertTrue(new ProfileStore(context).save(profile));
            ProfileStore.ReadResult read=new ProfileStore(context).read();
            assertEquals(0,read.unreadable);
            assertEquals(1,read.profiles.size());
            assertEquals(profile.id,read.profiles.get(0).id);
            assertEquals(values,read.profiles.get(0).values);
            try{
                new ProfileStore(context).save(TuningProfile.create(profile.name,profile.device,values));
                fail("Duplicate name must not overwrite saved profile");
            }catch(IllegalArgumentException expected){}
            assertEquals(profile.id,new ProfileStore(context).list().get(0).id);
        }finally{
            target.deleteSharedPreferences(isolated);
        }
    }
}
