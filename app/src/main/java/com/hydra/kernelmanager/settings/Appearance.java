// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.settings;

import android.content.Context;
import androidx.appcompat.app.AppCompatDelegate;

public final class Appearance {
    private static final String PREFS = "hydra_appearance";
    public static final String MATERIAL = "material";
    public static final String CLASSIC = "classic";
    private Appearance() {}

    public static String style(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("style", MATERIAL);
    }

    public static void setStyle(Context context, String style) {
        if(com.hydra.kernelmanager.profiles.RestoreGate.busy())return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("style", CLASSIC.equals(style) ? CLASSIC : MATERIAL).apply();
    }

    public static int nightMode(Context context) {
        int mode = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("night", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        if (mode == AppCompatDelegate.MODE_NIGHT_YES ||
                mode == AppCompatDelegate.MODE_NIGHT_NO) return mode;
        return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    }

    public static boolean setNightMode(Context context, int mode) {
        if(com.hydra.kernelmanager.profiles.RestoreGate.busy())return false;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("night", mode).apply();
        return true;
    }
}
