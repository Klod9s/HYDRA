// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatEditText;
import com.hydra.kernelmanager.settings.Appearance;
import androidx.core.graphics.ColorUtils;
import com.hydra.kernelmanager.R;

/** Shared surfaces for profile editors, system tuning, pickers and Advisor. */
public final class ProfileDialogStyle {
    private ProfileDialogStyle(){}
    private static int dp(Context context,int n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
    private static int color(Context context,int id){return Appearance.color(context,id);}
    private static GradientDrawable surface(Context context,int fill,int stroke){
        return SignatureStyle.surface(context,fill,stroke,SignatureStyle.corner(context,6,14));
    }
    /** Call after show(), when the title, message, list and action views exist. */
    public static void decorate(AlertDialog dialog){
        surface(dialog);
        actions(dialog);
    }
    private static void surface(AlertDialog dialog){
        Context context=dialog.getContext();
        Window window=dialog.getWindow();
        if(window==null)return;
        window.setBackgroundDrawable(new InsetDrawable(SignatureStyle.panel(context),dp(context,16)));
        window.setLayout(-1,-2);
        View parent=dialog.findViewById(androidx.appcompat.R.id.parentPanel);
        if(parent!=null)parent.setBackgroundColor(Color.TRANSPARENT);
        if(Appearance.signatureTheme(context)){
            TextView title=dialog.findViewById(androidx.appcompat.R.id.alertTitle);
            if(title!=null)title.setTextColor(color(context,R.color.hydra_on_surface));
            TextView message=dialog.findViewById(android.R.id.message);
            if(message!=null)message.setTextColor(color(context,R.color.hydra_on_surface));
            if(dialog.getListView()!=null){
                dialog.getListView().setBackgroundColor(Color.TRANSPARENT);
                dialog.getListView().setSelector(new RippleDrawable(
                        ColorStateList.valueOf(color(context,R.color.hydra_signature_ripple)),
                        null,surface(context,Color.WHITE,0)));
            }
        }
    }
    private static void actions(AlertDialog dialog){
        Context context=dialog.getContext();
        int accent=SignatureStyle.accent(context);
        for(int id:new int[]{DialogInterface.BUTTON_NEGATIVE,DialogInterface.BUTTON_POSITIVE,DialogInterface.BUTTON_NEUTRAL}){
            Button b=dialog.getButton(id);
            if(b==null)continue;
            int ink=id==DialogInterface.BUTTON_POSITIVE?accent:color(context,R.color.hydra_on_surface);
            b.setBackgroundTintList(null);b.setStateListAnimator(null);b.setElevation(0f);b.setAllCaps(false);
            b.setLetterSpacing(0f);b.setTextSize(14);b.setMinHeight(dp(context,48));
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent,32)),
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
        int fill=color(context,R.color.hydra_surface);
        GradientDrawable normal=surface(context,fill,color(context,R.color.hydra_outline));
        if(Appearance.signatureTheme(context)){
            StateListDrawable field=new StateListDrawable();
            field.addState(new int[]{android.R.attr.state_focused},surface(context,fill,SignatureStyle.accent(context)));
            field.addState(new int[]{},normal);
            name.setBackground(field);
        }else name.setBackground(normal);
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(48)});
        name.setText(value);return name;
    }
}
