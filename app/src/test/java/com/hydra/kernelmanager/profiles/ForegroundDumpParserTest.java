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

    @Test public void windowsLineEndingsAndSystemUiFocusPreserveRequestedDisplay(){
        String dump="Display: mDisplayId=0\r\n"
                +"  mCurrentFocus=Window{1 u0 com.android.systemui/.Shade}\r\n"
                +"  mFocusedApp=ActivityRecord{2 u0 com.game.app/.Main t1}\r\n"
                +"Display: mDisplayId=2\r\n"
                +"  mCurrentFocus=Window{3 u0 com.other.app/.Main}\r\n";
        assertEquals("com.game.app",ForegroundDumpParser.parseDisplay(dump,0));
        assertEquals("com.other.app",ForegroundDumpParser.parseDisplay(dump,2));
        assertEquals("",ForegroundDumpParser.parseDisplay(dump,9));
        assertEquals("",ForegroundDumpParser.parseDisplay("Display: mDisplayId=0\r\n"
                +"mFocusedApp=ActivityRecord{1 u0 com.android.systemui/.Shade t1}\r\n",0));
    }
}
