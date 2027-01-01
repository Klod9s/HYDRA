package com.hydra.kernelmanager.profiles;

import android.app.*;
import android.content.*;
import android.os.*;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class CountdownEmulatorTest {
    private Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
    private Notification active(){
        for(android.service.notification.StatusBarNotification n:app.getSystemService(NotificationManager.class).getActiveNotifications())
            if(n.getId()==7403)return n.getNotification();
        return null;
    }
    private Notification await(boolean present)throws Exception{
        for(int i=0;i<100;i++){
            Notification n=active();
            if((n!=null)==present)return n;
            Thread.sleep(100);
        }
        throw new AssertionError("Expected active notification: "+present);
    }
    @Test public void cancelRealCountdown()throws Exception{
        assertEquals("emulator-only",InstrumentationRegistry.getArguments().getString("fixture"));
        BootProfileSettings b=new BootProfileSettings(app);
        SharedPreferences prefs=app.getSharedPreferences("boot_profile_v1",0);
        SharedPreferences z=app.getSharedPreferences("zram_boot_v1",0);
        assertFalse(b.enabled());
        assertFalse(z.contains("target"));
        assertTrue(b.bootCount()>0);
        InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(app.getPackageName(),"android.permission.POST_NOTIFICATIONS");
        Intent intent=new Intent(app,BootProfileService.class);
        try{
            TuningProfile profile=TuningProfile.create("Test",b.device(),Collections.singletonMap("/proc/sys/vm/swappiness","60"));
            for(int test=0;test<3;test++){
                assertTrue(b.enable(profile));
                assertTrue(prefs.edit().remove("attempt").putInt("configured_boot",b.bootCount()-1).commit());
                if(test==2)assertTrue(z.edit().putString("target","/sys/block/zram0:0:").putString("rom",Build.FINGERPRINT)
                    .putString("device",b.device()).putBoolean("enabled",true).putInt("configured",b.bootCount()-1).commit());
                app.startForegroundService(intent);
                Notification n=await(true);
                assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER));
                assertTrue(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN));
                assertTrue(n.when-System.currentTimeMillis()>49000&&n.when-System.currentTimeMillis()<=61000);
                assertEquals("Cancel",n.actions[0].title.toString());
                PendingIntent action=n.actions[0].actionIntent;
                if(test==1){
                    assertTrue(b.enable(profile));
                    await(false);
                    try{action.send();}catch(PendingIntent.CanceledException expected){}
                    assertTrue(b.enabled());
                    b.disable();
                }else{
                    action.send();
                    for(int i=0;b.enabled()&&i<50;i++)Thread.sleep(100);
                    assertFalse(b.enabled());
                    assertNotNull(b.preferred());
                    if(test==0)await(false);
                    else{
                        assertTrue(new ZramBootSettings(app).enabled());
                        assertEquals(b.bootCount(),z.getInt("attempt",-1));
                        assertNotNull(active());
                        assertTrue(active().actions==null||active().actions.length==0);
                    }
                }
                Thread.sleep(400);
            }
        }finally{
            app.stopService(intent);
            prefs.edit().clear().commit();
            z.edit().clear().commit();
        }
    }
}
