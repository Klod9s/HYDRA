package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import static org.junit.Assert.*;

public class ForegroundDumpParserTest {
    @Test public void topResumedWinsOverOtherDisplay() {
        assertEquals("com.game.app",ForegroundDumpParser.parseTopResumed(
                "mResumedActivity: ActivityRecord{1 u0 com.miui.home/.Home t1}\n"+
                "topResumedActivity=ActivityRecord{2 u0 com.game.app/.Main t2}\n"));
    }
    @Test public void uniqueResumedIsAccepted() {
        assertEquals("com.browser.app",ForegroundDumpParser.parseTopResumed(
                "mResumedActivity: ActivityRecord{1 u0 com.browser.app/.Main t1}\n"));
    }
    @Test public void ambiguousResumedIsNotGuessed() {
        assertEquals("",ForegroundDumpParser.parseTopResumed(
                "mResumedActivity: ActivityRecord{1 u0 com.miui.home/.Home t1}\n"+
                "mResumedActivity: ActivityRecord{2 u0 com.game.app/.Main t2}\n"));
    }
}
