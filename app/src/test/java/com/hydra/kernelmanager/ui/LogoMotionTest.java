// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class LogoMotionTest {
    @Test public void motionRequiresEveryForegroundCondition() {
        for (int mask = 0; mask < 64; mask++) {
            assertEquals(mask == 63, LogoMotion.shouldRun((mask & 1) != 0, (mask & 2) != 0,
                    (mask & 4) != 0, (mask & 8) != 0, (mask & 16) != 0, (mask & 32) != 0));
        }
    }

    @Test public void breathingLoopsSmoothlyAndPeaksAfterTheSweep() {
        assertEquals(3, LogoMotion.glowAlpha(0));
        assertEquals(255, LogoMotion.glowAlpha(2600));
        assertEquals(LogoMotion.glowAlpha(0), LogoMotion.glowAlpha(5200));
        for (int t = 0; t < 2600; t++) {
            assertTrue(LogoMotion.glowAlpha(t) <= LogoMotion.glowAlpha(t + 1));
            assertEquals(LogoMotion.glowAlpha(t), LogoMotion.glowAlpha(5200 - t));
        }
    }

    @Test public void sweepClearsBothEdgesEvenInLandscape() {
        for (int w : new int[]{128, 176, 528}) {
            float h = w * .328f;
            float overhang = Math.abs(LogoMotion.SKEW) * h / 2;
            float band = w * LogoMotion.BAND_WIDTH;
            assertTrue(LogoMotion.bandLeft(0, w, h) + band + overhang < .001f);
            assertEquals(w / 2f, LogoMotion.bandLeft(1300, w, h) + band / 2, .001f);
            assertTrue(LogoMotion.bandLeft(2600, w, h) - overhang > w - .001f);
        }
    }

    @Test public void onlyGreenLightPulsesAndBlackIsTransparent() {
        int[] metal = {0xff000000, 0xff080808, 0xffcccccc, 0xff2cff05};
        int[] light = new int[metal.length];
        LogoMotion.split(metal, light);
        assertEquals(0, metal[0] >>> 24);
        assertEquals(0, metal[1] >>> 24);
        assertEquals(0xffcccccc, metal[2]);
        for (int i = 0; i < 3; i++) assertEquals(0, light[i] >>> 24);
        assertEquals(255, light[3] >>> 24);
        assertTrue(((metal[3] >>> 8) & 255) > 100);
    }
}
