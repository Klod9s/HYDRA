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
    @Test public void clearingProfileLogRemovesAllChecks(){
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
            java.util.List<TuningProfile> profiles=java.util.Arrays.asList(game,other);
            String report=ProfileHistory.report(isolated,profiles);
            assertTrue(report.contains("60 → 90"));
            assertTrue(report.contains("1 of 1"));
            ProfileHistory.clear(isolated);
            assertTrue(ProfileHistory.report(isolated,profiles).startsWith("No checks"));
        }finally{app.deleteSharedPreferences(name);}
    }
}
