// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.settings;

import android.content.Context;
import android.content.res.Configuration;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import com.hydra.kernelmanager.R;

public final class Appearance {
    private static final String PREFS = "hydra_appearance";
    public static final String MATERIAL = "material";
    public static final String CLASSIC = "classic";
    public static final String SIGNATURE = "signature";
    private Appearance() {}

    public static String style(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("style", MATERIAL);
    }

    public enum Theme {
        HYDRA("HYDRA"), LIGHT("Light"), DARK("Dark");

        public final String label;
        Theme(String label) { this.label = label; }
    }

    // Legacy system-following installations show the currently applied palette.
    public static Theme currentTheme(Context context) {
        if (signatureTheme(context)) return Theme.HYDRA;
        int night = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES ? Theme.DARK : Theme.LIGHT;
    }

    public static boolean selectTheme(Context context, Theme theme) {
        if (com.hydra.kernelmanager.profiles.RestoreGate.busy()) return false;
        boolean hydra = theme == Theme.HYDRA;
        int mode = theme == Theme.DARK ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO;
        if (hydra == signatureSelected(context) && (hydra || mode == nightMode(context))) return false;
        // Preserve the original style/night pair used by backups. Commit both choices together.
        android.content.SharedPreferences.Editor edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("style", hydra ? SIGNATURE : CLASSIC);
        if (!hydra) edit.putInt("night", mode);
        edit.apply();
        return true;
    }

    public static boolean signatureSelected(Context context) {
        return SIGNATURE.equals(style(context));
    }
    public static int activityTheme(Context context) {
        return signatureSelected(context) ? R.style.Theme_Hydra_Signature : R.style.Theme_Hydra_Classic;
    }
    public static int effectiveNightMode(Context context) {
        return signatureSelected(context) ? AppCompatDelegate.MODE_NIGHT_YES : nightMode(context);
    }
    /** Use the applied theme, not mutable preferences, while drawing an existing view. */
    public static boolean signatureTheme(Context context) {
        android.util.TypedValue value=new android.util.TypedValue();
        return context.getTheme().resolveAttribute(R.attr.hydraSignatureUi,value,true) && value.data!=0;
    }
    public static int color(Context context,int id) {
        if(signatureTheme(context)){
            if(id==R.color.hydra_primary)id=R.color.hydra_signature_primary;
            else if(id==R.color.hydra_on_primary)id=R.color.hydra_signature_on_primary;
            else if(id==R.color.hydra_surface)id=R.color.hydra_signature_surface;
            else if(id==R.color.hydra_on_surface)id=R.color.hydra_signature_on_surface;
            else if(id==R.color.hydra_card)id=R.color.hydra_signature_card;
            else if(id==R.color.hydra_muted)id=R.color.hydra_signature_muted;
            else if(id==R.color.hydra_outline)id=R.color.hydra_signature_outline;
        }
        return ContextCompat.getColor(context,id);
    }

    public static boolean animateLogo(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("animate_logo", true);
    }

    public static void setAnimateLogo(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("animate_logo", enabled).apply();
    }

    public static int nightMode(Context context) {
        int mode = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("night", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        if (mode == AppCompatDelegate.MODE_NIGHT_YES ||
                mode == AppCompatDelegate.MODE_NIGHT_NO) return mode;
        return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    }
}
