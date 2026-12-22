// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hydra.kernelmanager.profiles.ZramBootSettings;
import org.junit.Test;
import static org.junit.Assert.*;

/** Isolated preferences only. No root access, swap commands or production boot targets. */
public class ZramSavedStateTest {
    private static final String PATH="/sys/block/zram0";
    private static final ZramSwap.Target ON=new ZramSwap.Target(PATH,1024,"lz4");
    private static final ZramSwap.Target OFF=new ZramSwap.Target(PATH,0,"");
    private static final ZramSwap.Result VERIFIED=new ZramSwap.Result(true,true,"Verified");

    private void withSettings(java.util.function.Consumer<Context> test){
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name="test_zram_"+java.util.UUID.randomUUID();
        Context isolated=new ContextWrapper(app){
            @Override public SharedPreferences getSharedPreferences(String key,int mode){
                return app.getSharedPreferences(name,mode);
            }
        };
        try { test.accept(isolated); }
        finally { app.deleteSharedPreferences(name); }
    }

    @Test public void lastVerifiedChoiceSurvivesReopening(){
        withSettings(context->{
            ZramBootSettings settings=new ZramBootSettings(context);
            assertNull(settings.selected());
            for(ZramSwap.Target target:new ZramSwap.Target[]{ON,OFF,ON}){
                assertTrue(settings.beginManual());
                assertTrue(settings.finishManual(target,VERIFIED));
                ZramSwap.Target saved=new ZramBootSettings(context).selected();
                assertEquals(target.path,saved.path);
                assertEquals(target.mib,saved.mib);
                assertEquals(target.algorithm,saved.algorithm);
            }
            assertTrue(settings.enabled());
            assertTrue(settings.setEnabled(false));
            ZramBootSettings reopened=new ZramBootSettings(context);
            assertFalse(reopened.enabled());
            assertEquals(ON.mib,reopened.selected().mib);
            assertTrue(reopened.setEnabled(true));
            assertTrue(settings.enabled());
        });
    }

    @Test public void preflightKeepsPreviousChoiceButUncertainWriteDisarmsIt(){
        withSettings(context->{
            ZramBootSettings settings=new ZramBootSettings(context);
            assertTrue(settings.beginManual());
            assertTrue(settings.finishManual(OFF,VERIFIED));
            assertTrue(settings.beginManual());
            assertTrue(settings.finishManual(ON,new ZramSwap.Result(false,false,"Rejected")));
            assertEquals(0,new ZramBootSettings(context).selected().mib);
            assertTrue(settings.beginManual());
            assertFalse(settings.finishManual(ON,new ZramSwap.Result(false,true,"Unverified")));
            assertNull(new ZramBootSettings(context).selected());
        });
    }

    @Test public void offSurvivesManualChangesAndDoesNotEraseSavedSwapOff(){
        withSettings(context->{
            ZramBootSettings settings=new ZramBootSettings(context);
            assertFalse(settings.setEnabled(true));
            assertTrue(settings.finishManual(ON,VERIFIED));
            assertTrue(settings.setEnabled(false));
            assertTrue(settings.beginManual());
            assertFalse(settings.setEnabled(true));
            assertTrue(settings.finishManual(OFF,VERIFIED));
            assertFalse(settings.enabled());
            assertEquals(0,settings.selected().mib);
            assertTrue(settings.setEnabled(true));
            assertTrue(settings.enabled());
            assertEquals(0,settings.selected().mib);
        });
    }

    @Test public void interruptedFirstWriteRequiresOptInAfterVerifiedRetry(){
        withSettings(context->{
            ZramBootSettings first=new ZramBootSettings(context);
            assertNull(first.selected());
            assertTrue(first.beginManual());
            ZramBootSettings concurrent=new ZramBootSettings(context);
            assertTrue(concurrent.changing());
            assertFalse(concurrent.beginManual());
            assertTrue(context.getSharedPreferences("zram_boot_v1",0).edit()
                    .putString("writer_process","previous-process").commit());
            ZramBootSettings reopened=new ZramBootSettings(context);
            assertFalse(reopened.changing());
            assertFalse(reopened.restoreOnSave());
            assertTrue(reopened.beginManual());
            assertTrue(reopened.finishManual(ON,VERIFIED));
            assertFalse(reopened.enabled());
            assertTrue(reopened.setEnabled(true));
            assertTrue(reopened.enabled());
        });
    }

    @Test public void rejectedFirstPreflightClearsMarkerAndKeepsFirstSaveDefault(){
        withSettings(context->{
            ZramBootSettings first=new ZramBootSettings(context);
            assertTrue(first.beginManual());
            assertTrue(first.changing());
            assertTrue(first.finishManual(ON,new ZramSwap.Result(false,false,"Rejected")));
            assertFalse(first.changing());
            assertTrue(first.restoreOnSave());
            assertNull(first.selected());
            assertTrue(first.beginManual());
            assertTrue(first.finishManual(ON,VERIFIED));
            assertTrue(first.enabled());
        });
    }

    @Test public void interruptedWriterIsDisarmedOnRestartButLiveWriterIsProtected(){
        withSettings(context->{
            ZramBootSettings writer=new ZramBootSettings(context);
            assertTrue(writer.finishManual(ON,VERIFIED));
            assertTrue(writer.beginManual());
            ZramBootSettings sameProcess=new ZramBootSettings(context);
            assertTrue(sameProcess.changing());
            assertFalse(sameProcess.beginManual());
            assertFalse(sameProcess.setEnabled(false));
            // Simulate an interrupted operation from a previous app process.
            assertTrue(context.getSharedPreferences("zram_boot_v1",0).edit()
                    .putString("writer_process","previous-process").commit());
            ZramBootSettings reopened=new ZramBootSettings(context);
            assertFalse(reopened.changing());
            assertFalse(reopened.enabled());
            assertNull(reopened.selected());
            assertTrue(reopened.beginManual());
            assertTrue(reopened.finishManual(ON,VERIFIED));
            assertFalse(reopened.enabled());
            assertTrue(reopened.setEnabled(true));
        });
    }

    @Test public void failedChangeDoesNotEraseOffConsentOnVerifiedRetry(){
        withSettings(context->{
            ZramBootSettings settings=new ZramBootSettings(context);
            assertTrue(settings.finishManual(ON,VERIFIED));
            assertTrue(settings.setEnabled(false));
            assertTrue(settings.beginManual());
            assertFalse(settings.finishManual(OFF,new ZramSwap.Result(false,true,"Unverified")));
            ZramBootSettings reopened=new ZramBootSettings(context);
            assertTrue(reopened.beginManual());
            assertTrue(reopened.finishManual(ON,VERIFIED));
            assertFalse(reopened.enabled());
            assertTrue(reopened.setEnabled(true));
        });
    }
}
