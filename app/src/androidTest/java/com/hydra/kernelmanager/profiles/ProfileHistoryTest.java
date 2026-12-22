// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProfileHistoryTest {
    @Test public void clearingOneRevisionKeepsOtherProfiles(){
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name="test_profile_history_"+java.util.UUID.randomUUID();
        Context isolated=new ContextWrapper(app){
            @Override public SharedPreferences getSharedPreferences(String key,int mode){
                return app.getSharedPreferences(name,mode);
            }
        };
        try{
            TuningProfile game=TuningProfile.create("Game","device",Collections.singletonMap("/proc/sys/vm/swappiness","60"));
            TuningProfile other=TuningProfile.create("Other","device",game.values);
            ProfileHistory.receive(isolated,ProfileEvidence.event(game,ProfileEvidence.Source.EXIT,k->"90"));
            ProfileHistory.receive(isolated,ProfileEvidence.event(other,ProfileEvidence.Source.EXIT,k->"60"));
            assertTrue(ProfileHistory.describe(isolated,game).contains("60 → 90"));
            ProfileHistory.clear(isolated,game);
            assertTrue(ProfileHistory.describe(isolated,game).startsWith("No checks"));
            assertTrue(ProfileHistory.describe(isolated,other).contains("1 of 1"));
        }finally{app.deleteSharedPreferences(name);}
    }
}
