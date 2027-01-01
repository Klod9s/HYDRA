package com.hydra.kernelmanager.profiles;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.*;
import java.lang.reflect.Field;
import static org.junit.Assert.*;
public class SwitchProbeTest {
    private Field field(String name)throws Exception{
        Field f=RootAutoProfileEngine.class.getDeclaredField(name); f.setAccessible(true);return f;
    }
    private TuningProfile profile(String n,String v){
        return TuningProfile.create(n,"device",Collections.singletonMap("/proc/sys/vm/swappiness",v));
    }
    @Test public void replay() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            try {
                TuningProfile n=profile("Normal","151"),a=profile("Underclocked","60"),b=profile("Default","100");
                Map<String,String> apps=new HashMap<>();
                apps.put("com.canta.app",a.id);apps.put("com.brave.app",b.id);apps.put("com.same.app",a.id);
                AutoProfilePlan plan=AutoProfilePlan.create(Arrays.asList(n,a,b),apps,n.id,"device","com.hydra.kernelmanager");
                RootAutoProfileEngine engine=new RootAutoProfileEngine(s->{},p->{});
                field("plan").set(engine,plan);field("inFlight").set(engine,true);
                ProfileTransitionEpoch epoch=(ProfileTransitionEpoch)field("transition").get(engine);
                RestorationGrace grace=(RestorationGrace)field("restorationGrace").get(engine);
                engine.foreground("com.canta.app");
                SwitchBurst burst=(SwitchBurst)field("burst").get(engine);
                assertEquals(0,burst.remaining(android.os.SystemClock.uptimeMillis()));
                long initial=epoch.capture();
                engine.foreground("com.launcher.home");
                assertEquals(0,burst.remaining(android.os.SystemClock.uptimeMillis()));
                assertFalse(epoch.current(initial));assertFalse(grace.pending());assertSame(n,field("desired").get(engine));
                engine.foreground("com.canta.app");
                long next=epoch.capture();
                engine.foreground("com.same.app");assertTrue(epoch.current(next));
                engine.foreground("com.brave.app");assertFalse(epoch.current(next));
                assertTrue(burst.remaining(android.os.SystemClock.uptimeMillis())>0);
                long middle=epoch.capture();
                engine.foreground("com.canta.app");assertFalse(epoch.current(middle));
                assertTrue(AutoProfilePlan.sameValues(a,(TuningProfile)field("desired").get(engine)));
                field("applied").set(engine,a);
                long verified=epoch.capture();
                engine.foreground("com.launcher.home");assertTrue(grace.pending());assertTrue(epoch.current(verified));
                engine.foreground("com.canta.app");assertFalse(grace.pending());assertTrue(epoch.current(verified));
            engine.normal();
                assertEquals(0,burst.remaining(android.os.SystemClock.uptimeMillis()));
                assertSame(n,field("desired").get(engine));
            }catch(Exception ex){throw new AssertionError(ex);}
        });
    }
}