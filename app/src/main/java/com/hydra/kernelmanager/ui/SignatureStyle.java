// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import androidx.core.content.ContextCompat;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.settings.Appearance;

/** Presentation only: static drawables, no animations, polling, or background work. */
public final class SignatureStyle {
    private SignatureStyle(){}
    public static int corner(Context context,int minimal,int signature){
        return Appearance.signatureTheme(context)?signature:minimal;
    }
    private static int dp(Context context,int n){
        return Math.round(n*context.getResources().getDisplayMetrics().density);
    }
    public static GradientDrawable page(Context context){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{
                Appearance.color(context,R.color.hydra_surface),
                ContextCompat.getColor(context,R.color.hydra_signature_page_bottom)});
        return d;
    }
    /** Cards and dialogs share one restrained, static steel-blue glass surface. */
    public static GradientDrawable surface(Context context,int fill,int stroke,int radius){
        boolean signature=Appearance.signatureTheme(context);
        GradientDrawable d=new GradientDrawable();
        if(signature && fill==Appearance.color(context,R.color.hydra_card)){
            d.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            d.setColors(new int[]{fill,ContextCompat.getColor(context,R.color.hydra_signature_card_bottom)});
        }else d.setColor(fill);
        d.setCornerRadius(dp(context,radius));
        if(stroke!=0)d.setStroke(dp(context,1),stroke);
        return d;
    }
}
