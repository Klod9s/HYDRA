// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatEditText;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import com.hydra.kernelmanager.R;

/** Shared HYDRA minimalist profile dialog treatment. */
public final class ProfileDialogStyle {
    private ProfileDialogStyle(){}
    private static int dp(Context context,int n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
    private static int color(Context context,int id){return ContextCompat.getColor(context,id);}
    private static GradientDrawable surface(Context context,int fill,int stroke){
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(fill);bg.setCornerRadius(dp(context,6));
        if(stroke!=0)bg.setStroke(dp(context,1),stroke);
        return bg;
    }
    public static void surface(AlertDialog dialog){
        Context context=dialog.getContext();
        Window window=dialog.getWindow();
        if(window==null)return;
        GradientDrawable panel=surface(context,color(context,R.color.hydra_card),color(context,R.color.hydra_outline));
        window.setBackgroundDrawable(new InsetDrawable(panel,dp(context,16)));
        window.setLayout(-1,-2);
        View parent=dialog.findViewById(androidx.appcompat.R.id.parentPanel);
        if(parent!=null)parent.setBackgroundColor(Color.TRANSPARENT);
    }
    public static void actions(AlertDialog dialog){
        Context context=dialog.getContext();
        int ink=color(context,R.color.hydra_on_surface);
        for(int id:new int[]{DialogInterface.BUTTON_NEGATIVE,DialogInterface.BUTTON_POSITIVE,DialogInterface.BUTTON_NEUTRAL}){
            Button b=dialog.getButton(id);
            if(b==null)continue;
            b.setBackgroundTintList(null);b.setStateListAnimator(null);b.setElevation(0f);b.setAllCaps(false);
            b.setLetterSpacing(0f);b.setTextSize(14);b.setMinHeight(dp(context,48));
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink,32)),
                    null,surface(context,Color.WHITE,0)));
            b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                    new int[]{ColorUtils.setAlphaComponent(ink,100),ink}));
        }
    }
    public static EditText nameField(Context context,String value){
        EditText name=new AppCompatEditText(context);
        name.setSingleLine(true);name.setHint("Profile name");name.setTextSize(16);
        name.setTextColor(color(context,R.color.hydra_on_surface));name.setHintTextColor(color(context,R.color.hydra_muted));
        name.setPadding(dp(context,14),dp(context,12),dp(context,14),dp(context,12));
        name.setMinHeight(dp(context,48));name.setBackgroundTintList(null);
        name.setBackground(surface(context,color(context,R.color.hydra_surface),color(context,R.color.hydra_outline)));
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(48)});
        name.setText(value);return name;
    }
}
