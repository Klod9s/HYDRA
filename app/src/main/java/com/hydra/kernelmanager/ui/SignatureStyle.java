// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.settings.Appearance;
import java.util.function.Consumer;

/** Presentation only. Resolve colors from the theme applied to this window. */
public final class SignatureStyle {
    private SignatureStyle() {}

    public static int corner(Context context, int minimal, int signature) {
        return Appearance.signatureTheme(context) ? signature : minimal;
    }

    private static int dp(Context context, int n) {
        return Math.round(n * context.getResources().getDisplayMetrics().density);
    }

    public static int accent(Context context) {
        return Appearance.color(context, Appearance.signatureTheme(context)
                ? R.color.hydra_primary : R.color.hydra_on_surface);
    }

    public static ColorStateList choiceTint(Context context) {
        if (!Appearance.signatureTheme(context)) return ColorStateList.valueOf(accent(context));
        return new ColorStateList(new int[][]{{-android.R.attr.state_enabled},
                {android.R.attr.state_checked}, {}}, new int[]{
                Appearance.color(context, R.color.hydra_outline), accent(context),
                Appearance.color(context, R.color.hydra_muted)});
    }

    public static View wordmark(Context context) {
        if (Appearance.signatureTheme(context)) return new HydraLogoView(context);
        ImageView logo = new ImageView(context);
        logo.setImageResource(R.drawable.ic_hydra_wordmark);
        logo.setImageTintList(ColorStateList.valueOf(Appearance.color(context, R.color.hydra_on_surface)));
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("HYDRA");
        return logo;
    }

    public static Drawable icon(Context context, int resource, int size, int tint) {
        Drawable d = context.getDrawable(resource).mutate();
        d.setTint(tint);
        d.setBounds(0, 0, dp(context, size), dp(context, size));
        return d;
    }

    public static void section(TextView title) {
        Context context = title.getContext();
        if (!Appearance.signatureTheme(context)) return;
        title.setAllCaps(true);
        title.setTextSize(13);
        title.setTextColor(context.getColor(R.color.hydra_signature_heading));
        Drawable mark = icon(context, R.drawable.ic_section_mark, 12, accent(context));
        title.setCompoundDrawablesRelative(mark, null, null, null);
        title.setCompoundDrawablePadding(dp(context, 7));
    }

    /** Match ION's pill-shaped branded picker and compact Light/Dark corners. */
    public static LinearLayout themePicker(Context context, Appearance.Theme selected,
                                           Consumer<Appearance.Theme> choose) {
        LinearLayout row = new LinearLayout(context);
        row.setBaselineAligned(false);
        int inset = dp(context, 3);
        row.setPadding(inset, inset, inset, inset);
        boolean hydra = Appearance.signatureTheme(context);
        int ink = accent(context);
        int base = Appearance.color(context, R.color.hydra_surface);
        int track = hydra ? control(context) : androidx.core.graphics.ColorUtils.blendARGB(base, ink, .08f);
        int highlight = hydra ? androidx.core.graphics.ColorUtils.blendARGB(base, ink, .10f) : base;
        int ripple = androidx.core.graphics.ColorUtils.setAlphaComponent(ink, 31);
        row.setBackground(surface(context, track, 0, hydra ? 24 : 6));
        for (Appearance.Theme theme : Appearance.Theme.values()) {
            boolean active = theme == selected;
            MaterialButton button = new MaterialButton(context, null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle);
            button.setAllCaps(false);
            button.setText(theme.label);
            button.setSelected(active);
            button.setTextSize(13);
            button.setTypeface(Typeface.DEFAULT_BOLD);
            button.setLetterSpacing(0f);
            button.setGravity(Gravity.CENTER);
            button.setInsetTop(0);
            button.setInsetBottom(0);
            button.setMinWidth(0);
            button.setMinHeight(dp(context, 42));
            button.setMinimumHeight(dp(context, 42));
            button.setPadding(inset, dp(context, 6), inset, dp(context, 6));
            button.setCornerRadius(dp(context, hydra ? 21 : 6));
            button.setTextColor(Appearance.color(context, R.color.hydra_on_surface));
            button.setBackgroundTintList(ColorStateList.valueOf(active ? highlight : android.graphics.Color.TRANSPARENT));
            button.setStrokeColor(ColorStateList.valueOf(ink));
            button.setStrokeWidth(active ? dp(context, 1) : 0);
            button.setRippleColor(ColorStateList.valueOf(ripple));
            button.setOnClickListener(v -> choose.accept(theme));
            row.addView(button, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        }
        return row;
    }

    public static int control(Context context) {
        return Appearance.signatureTheme(context) ? context.getColor(R.color.hydra_signature_control)
                : Appearance.color(context, R.color.hydra_card);
    }

    public static Drawable header(Context context) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{
                context.getColor(R.color.hydra_signature_card),
                context.getColor(R.color.hydra_signature_chrome)});
    }

    public static Drawable glint(Context context) {
        int green = accent(context);
        int edge = green & 0x00ffffff;
        return new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{edge, androidx.core.graphics.ColorUtils.setAlphaComponent(green, 115), edge});
    }

    public static Drawable page(Context context) {
        return new SignatureSurface(context, 0);
    }

    /** Page cards let the backdrop through. Floating windows stay opaque. */
    public static Drawable card(Context context) {
        return Appearance.signatureTheme(context)
                ? new SignatureSurface(context, dp(context, 14), true) : panel(context);
    }

    /** Signature retains its glass fill; Minimal uses a solid selection. */
    public static Drawable pinnedSession(Context context,int accent) {
        return Appearance.signatureTheme(context)?new SignatureSurface(context,dp(context,14),true,accent)
                :surface(context,accent,accent,6);
    }

    public static Drawable panel(Context context) {
        if (Appearance.signatureTheme(context)) return new SignatureSurface(context, dp(context, 14));
        return surface(context, Appearance.color(context, R.color.hydra_card),
                Appearance.color(context, R.color.hydra_outline), 6);
    }

    public static GradientDrawable surface(Context context, int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        if (Appearance.signatureTheme(context) && fill == Appearance.color(context, R.color.hydra_card)) {
            d.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            d.setColors(new int[]{fill, context.getColor(R.color.hydra_signature_card_bottom)});
        } else d.setColor(fill);
        d.setCornerRadius(dp(context, radius));
        if (stroke != 0) d.setStroke(dp(context, 1), stroke);
        return d;
    }

    /** Wait for button callbacks to dismiss their dialog before choosing the visible window. */
    public static void notice(Activity owner, Iterable<AlertDialog> dialogs, CharSequence text, int duration) {
        if (owner.isFinishing() || owner.isDestroyed() || !Appearance.signatureTheme(owner)) {
            Toast.makeText(owner.getApplicationContext(), text, duration).show();
            return;
        }
        owner.getWindow().getDecorView().post(() -> {
            Window window = owner.getWindow();
            for (AlertDialog dialog : dialogs) {
                Window candidate = dialog.getWindow();
                if (dialog.isShowing() && candidate != null && candidate.getDecorView().hasWindowFocus()) {
                    window = candidate;
                    break;
                }
            }
            View host = window.findViewById(android.R.id.content);
            if (owner.isFinishing() || owner.isDestroyed() || host == null || !host.isShown()
                    || host.getWindowVisibility() != View.VISIBLE) {
                Toast.makeText(owner.getApplicationContext(), text, duration).show();
                return;
            }
            Snackbar bar = Snackbar.make(host, text,
                    duration == Toast.LENGTH_LONG ? Snackbar.LENGTH_LONG : Snackbar.LENGTH_SHORT);
            View anchor = host.findViewById(R.id.hydra_notice_anchor);
            if (anchor == null && window != owner.getWindow()) {
                anchor = host.findViewById(androidx.appcompat.R.id.buttonPanel);
            }
            if (anchor != null && anchor.isShown()) bar.setAnchorView(anchor);
            bar.setTextMaxLines(5);
            bar.setTextColor(Appearance.color(owner, R.color.hydra_on_surface));
            bar.getView().setBackgroundTintList(null);
            bar.getView().setBackground(panel(owner));
            bar.show();
        });
    }
}
