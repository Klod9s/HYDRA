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
    @Test public void arm(){
        assertEquals("emulator-only",InstrumentationRegistry.getArguments().getString("fixture"));
        BootProfileSettings b=new BootProfileSettings(app);
        assertTrue(b.enable(TuningProfile.create("Test",b.device(),Collections.singletonMap("/proc/sys/vm/swappiness","60"))));
    }
    @Test public void verifyCountdown()throws Exception{
        assertEquals("emulator-only",InstrumentationRegistry.getArguments().getString("fixture"));
        Notification n=await(true);
        assertTrue(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN));
        long remains=n.when-System.currentTimeMillis();
        assertTrue("remaining "+remains,remains>20000&&remains<=60000);
        System.out.println("BOOT countdown remaining="+remains);
        n.actions[0].actionIntent.send();
        await(false);
        assertFalse(new BootProfileSettings(app).enabled());
    }
}