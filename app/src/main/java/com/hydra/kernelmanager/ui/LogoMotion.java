// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

/** Same sweep and breathing cadence as ION and ONYX, with HYDRA's green edge lights. */
final class LogoMotion {
    static final int PERIOD_MS = 5200;
    static final int SWEEP_MS = PERIOD_MS / 2;
    static final float BAND_WIDTH = .4f;
    static final float SKEW = -.35f;

    private LogoMotion() {}

    static boolean shouldRun(boolean enabled, boolean resumed, boolean visible,
                             boolean attached, boolean focused, boolean ready) {
        return enabled && resumed && visible && attached && focused && ready;
    }

    static int glowAlpha(long phase) {
        double angle = (phase % PERIOD_MS) * (2 * Math.PI / PERIOD_MS);
        return (int) Math.round(255 * (.01 + .495 * (1 - Math.cos(angle))));
    }

    static float bandLeft(long phase, float width, float height) {
        float overhang = Math.abs(SKEW) * height / 2;
        float band = width * BAND_WIDTH;
        return -band - overhang + (width + band + 2 * overhang) * phase / SWEEP_MS;
    }

    // Remove the black matte. Keep the chrome and a dim green outline visible
    // throughout the pulse, and isolate green light from neutral reflections.
    static void split(int[] metal, int[] glow) {
        for (int i = 0; i < metal.length; i++) {
            int rgb = metal[i];
            int r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
            int peak = Math.max(g, Math.max(r, b));
            int opacity = Math.max(0, Math.min(255, (peak - 8) * 3));
            int green = Math.max(0, g - Math.max(r, b) - 5);
            metal[i] = (opacity << 24) | (r << 16) | ((g - green / 2) << 8) | b;
            int strength = Math.min(255, green * 3 / 2);
            glow[i] = (strength << 24) | (Math.min(255, r + 28) << 16)
                    | (255 << 8) | Math.min(255, b + 8);
        }
    }
}
