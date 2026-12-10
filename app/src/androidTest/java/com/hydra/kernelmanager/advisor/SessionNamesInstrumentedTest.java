// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

public class SessionNamesInstrumentedTest {
    @Test public void sourceRenameSupersedesLocalAliasWithoutChangingOtherSessions(){
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SessionNames names=new SessionNames(context);
        String key="test:"+java.util.UUID.randomUUID(),other=key+":other";
        try{
            assertEquals("Recording",names.title(key,"","Recording"));
            assertTrue(names.save(key,"","My baseline"));
            assertTrue(names.save(other,"","Other session"));
            assertEquals("My baseline",new SessionNames(context).title(key,"","Recording"));
            assertEquals("New ONYX name",names.title(key,"New ONYX name","Recording"));
            assertEquals("Other session",names.title(other,"","Recording"));
            assertTrue(names.save(key,"New ONYX name","Local tuned"));
            assertEquals("Local tuned",names.title(key,"New ONYX name","Recording"));
            assertTrue(names.clear(key));
            assertEquals("New ONYX name",names.title(key,"New ONYX name","Recording"));
            assertEquals("Recording",names.title(key,"","Recording"));
        }finally{names.clear(key);names.clear(other);}
    }
}
