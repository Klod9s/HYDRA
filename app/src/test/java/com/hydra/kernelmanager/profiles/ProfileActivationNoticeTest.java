// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;
public class ProfileActivationNoticeTest {
    private TuningProfile profile(String name,String value){
        return TuningProfile.create(name,"phone",Collections.singletonMap("/proc/sys/vm/swappiness",value));
    }
    @Test public void initialNormalAndRepeatedVerifiedStatusAreSilent(){
        ProfileActivationNotice notice=new ProfileActivationNotice();
        TuningProfile normal=profile("Normal","60"),game=profile("Gaming","20");
        assertNull(notice.verified(normal,true));
        assertNull(notice.verified(profile("Normal","60"),true));
        assertEquals("Gaming",notice.verified(game,false));
        assertNull(notice.verified(game,false));
        assertEquals("Normal",notice.verified(normal,true));
        assertNull(notice.verified(normal,true));
        assertEquals("Gaming",notice.verified(game,false));
    }
    @Test public void verifiedEditsAndDistinctProfilesNotifyEvenWithEqualValues(){
        ProfileActivationNotice notice=new ProfileActivationNotice();
        TuningProfile a=profile("Gaming","20"),b=profile("Battery","20");
        assertEquals("Gaming",notice.verified(a,false));
        assertEquals("Battery",notice.verified(b,false));
        assertNull(notice.verified(b,false));
        TuningProfile edited=new TuningProfile(b.id,b.name,b.device,Collections.singletonMap("/proc/sys/vm/swappiness","10"));
        assertEquals("Battery",notice.verified(edited,false));
    }
}
