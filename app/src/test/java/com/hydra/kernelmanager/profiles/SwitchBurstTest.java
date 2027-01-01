// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import static org.junit.Assert.*;

public class SwitchBurstTest {
    @Test public void ordinaryLaunchesAndRestorationNeverWait(){
        SwitchBurst b=new SwitchBurst();
        for(long t=0;t<500000;t+=500){
            b.changed(t,false);
            assertEquals(0,b.remaining(t));
        }
        b.changed(499600,true);
        assertEquals(0,b.remaining(499600));
    }
    @Test public void rapidLauncherBouncesHaveABoundedDeadline(){
        SwitchBurst b=new SwitchBurst();
        b.changed(0,false);
        b.changed(100,true);
        assertEquals(0,b.remaining(100));
        b.changed(250,false);
        b.changed(400,true);
        assertEquals(200,b.remaining(400));
        b.changed(550,false);
        b.changed(700,true);
        assertEquals(150,b.remaining(700));
        assertEquals(0,b.remaining(850));
        b.changed(900,true);
        assertEquals(0,b.remaining(900));
        b.changed(1400,true);
        assertEquals(0,b.remaining(1400));
        b.changed(1500,true);
        b.reset();
        assertEquals(0,b.remaining(1500));
    }
    @Test public void onlyLatestRapidTargetSettlesAndDuplicatesDoNotExtendDeadline(){
        SwitchBurst b=new SwitchBurst();
        b.changed(10,false);
        b.changed(100,false);
        assertEquals(250,b.remaining(100));
        b.changed(225,false);
        assertEquals(125,b.remaining(350));
        assertEquals(0,b.remaining(475));
        b.changed(500,false);
        b.reset();
        assertEquals(0,b.remaining(501));
        b.changed(502,false);
        assertEquals(0,b.remaining(502));
    }
}
