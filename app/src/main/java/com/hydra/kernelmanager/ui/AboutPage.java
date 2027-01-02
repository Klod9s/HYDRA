// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.graphics.ColorUtils;
import com.google.android.material.button.MaterialButton;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.settings.Appearance;
import java.util.function.Consumer;

/** Settings subpage. MainActivity owns scrolling and forwards foreground transitions. */
public final class AboutPage extends LinearLayout {
    private static final String PROJECT = "https://github.com/Klod9s/HYDRA";
    private final Consumer<String> notice;
    private final boolean light;
    private final int primary, secondary, accent, heading, outline;
    private final String installed;
    private final Updates updates;

    public AboutPage(Context context, Runnable back, Consumer<String> notice) {
        super(context);
        this.notice = notice;
        setOrientation(VERTICAL);
        primary = color(R.color.hydra_on_surface);
        light = Appearance.currentTheme(context) == Appearance.Theme.LIGHT;
        secondary = light ? 0xff92a1ae : color(R.color.hydra_muted);
        accent = SignatureStyle.accent(context);
        heading = Appearance.signatureTheme(context) ? color(R.color.hydra_signature_heading) : primary;
        outline = color(R.color.hydra_outline);
        String version = null;
        try {
            version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) {}
        installed = version;

        LinearLayout header = row();
        ImageButton arrow = new ImageButton(context, null, android.R.attr.borderlessButtonStyle);
        arrow.setImageDrawable(SignatureStyle.icon(context, R.drawable.ic_back, 22, secondary));
        arrow.setContentDescription("Back to Settings");
        arrow.setOnClickListener(v -> back.run());
        header.addView(arrow, new LayoutParams(dp(48), dp(48)));
        header.addView(text(Appearance.signatureTheme(context) ? "ABOUT" : "About", 20, primary, true));
        addView(header, width(0));
        identity();
        updates = new Updates();
        support();
        details();
    }

    public void setResumed(boolean value) { updates.setResumed(value); }

    private static String display(String version) {
        if (version == null || version.isEmpty()) return "Unknown";
        return version.startsWith("v") || version.startsWith("V") ? version : "v" + version;
    }

    private void identity() {
        LinearLayout card = card();
        LinearLayout title = row();
        title.addView(section("HYDRA Kernel Manager"), weight(0));
        TextView badge = text(display(installed), 11, accent, true);
        badge.setBackground(SignatureStyle.surface(getContext(), light ? Color.TRANSPARENT : SignatureStyle.control(getContext()), accent, 50));
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        title.addView(badge);
        card.addView(title, width(0));
        copy(card, "Tune CPU, GPU and system settings, save profiles for your apps and compare performance sessions in Advisor.");
        LinearLayout fields = row();
        fields.addView(field("DEVELOPER", "Klod9s"), weight(0));
        fields.addView(field("LICENSE", "GNU GPLv3+"), weight(8));
        card.addView(fields, width(12));
    }

    private LinearLayout field(String label, String value) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.setBackground(SignatureStyle.surface(getContext(),
                light ? Color.TRANSPARENT : ColorUtils.setAlphaComponent(primary, 13), light ? outline : 0, 10));
        box.addView(text(label, 11, heading, true));
        box.addView(text(value, 14, primary, true));
        return box;
    }

    private void support() {
        LinearLayout card = card();
        card.addView(section("Support development"));
        copy(card, "HYDRA is free, ad-free and open source. If it helps you tune your device, consider supporting the project.");
        MaterialButton coffee = button("BUY ME A COFFEE", true, () -> open("https://buymeacoffee.com/klod9s"));
        MaterialButton github = button("GITHUB", false, () -> open(PROJECT));
        if (Appearance.signatureTheme(getContext())) {
            coffee.setBackgroundTintList(ColorStateList.valueOf(color(R.color.hydra_signature_action)));
            coffee.setTextColor(Color.WHITE);
            supportIcon(coffee, R.drawable.ic_coffee);
            supportIcon(github, R.drawable.ic_github);
        }
        card.addView(coffee, width(12));
        LinearLayout links = row();
        links.addView(github, weight(0));
        links.addView(button("REPORT ISSUE", false, () -> open(PROJECT + "/issues/new")), weight(8));
        card.addView(links, width(light ? 4 : 6));
    }

    private void supportIcon(MaterialButton button, int icon) {
        button.setIconResource(icon);
        button.setIconTint(null); // Preserve ONYX's two-tone coffee cup.
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setIconSize(dp(18));
        button.setIconPadding(dp(8));
    }

    private void details() {
        LinearLayout credits = card();
        credits.addView(section("Credits & acknowledgments"));
        copy(credits, "HYDRA’s theme and release checks are adapted from Klod9s’ ION and ONYX.");
        TextView notices = text("HYDRA uses AndroidX and Material Components for Android, both distributed under the Apache License 2.0.", 12, secondary, false);
        notices.setVisibility(GONE);
        MaterialButton toggle = button("Third-party notices", false, () -> {
            notices.setVisibility(notices.getVisibility() == GONE ? VISIBLE : GONE);
        });
        credits.addView(toggle, width(10));
        credits.addView(notices, width(8));
        copy(credits, "© 2026 Klod9s. GNU GPL v3 or later. Provided without warranty.");
        credits.addView(button("View license", false, () -> open(PROJECT + "/blob/main/LICENSE")), width(10));
    }

    private void open(String url) {
        try {
            getContext().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException | SecurityException e) {
            notice.accept("Couldn't open the link. Check your browser settings.");
        }
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private int color(int id) { return Appearance.color(getContext(), id); }

    private LayoutParams width(int top) {
        LayoutParams params = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(top);
        return params;
    }

    private LayoutParams weight(int start) {
        LayoutParams params = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        params.setMarginStart(dp(start));
        return params;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBaselineAligned(false);
        return row;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(SignatureStyle.card(getContext()));
        addView(card, width(14));
        return card;
    }

    private TextView text(String value, int size, int tint, boolean bold) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextColor(tint);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private TextView section(String value) {
        TextView view = text(value, 15, primary, true);
        if (light) {
            view.setAllCaps(true);
            view.setTextSize(13);
        } else SignatureStyle.section(view);
        return view;
    }

    private void copy(LinearLayout card, String value) {
        card.addView(text(value, 12, secondary, false), width(8));
    }

    private MaterialButton button(String label, boolean filled, Runnable action) {
        MaterialButton button = new MaterialButton(getContext());
        button.setText(label);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinHeight(dp(48));
        button.setPaddingRelative(dp(8), dp(6), dp(8), dp(6));
        button.setCornerRadius(dp(SignatureStyle.corner(getContext(), 6, filled ? 12 : 24)));
        button.setStrokeColor(ColorStateList.valueOf(outline));
        boolean solid = filled && !light;
        button.setStrokeWidth(solid ? 0 : dp(1));
        if (light) {
            button.setInsetTop(dp(2));
            button.setInsetBottom(dp(2));
            button.setLetterSpacing(0);
            button.setTypeface(Typeface.DEFAULT_BOLD);
            button.setStateListAnimator(null);
            button.setElevation(0);
        }
        button.setBackgroundTintList(ColorStateList.valueOf(solid ? accent : Color.TRANSPARENT));
        button.setTextColor(solid ? color(R.color.hydra_on_primary) : primary);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private final class Updates {
        private final SharedPreferences prefs = getContext().getSharedPreferences("release_updates", Context.MODE_PRIVATE);
        private final String prefix = installed + "_";
        private final TextView status = text("", 12, secondary, false);
        private final TextView available = text("", 14, heading, true);
        private final TextView notes = text("", 12, secondary, false);
        private final LinearLayout actions = row();
        private final MaterialButton later, check;
        private final SwitchCompat auto = new SwitchCompat(getContext());
        private final Handler main = new Handler(Looper.getMainLooper());
        private ReleaseUpdateClient.Release update;
        private ReleaseUpdateClient request;
        private boolean resumed, automatic, failed;

        Updates() {
            LinearLayout card = card();
            TextView title = text("App updates", 15, primary, true);
            if (!light) {
                title.setCompoundDrawablesRelative(SignatureStyle.icon(getContext(), R.drawable.ic_download, 20, accent), null, null, null);
                title.setCompoundDrawablePadding(dp(10));
            }
            card.addView(title);
            status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            card.addView(status, width(5));
            card.addView(text("Installed", 11, secondary, false), width(14));
            LinearLayout versions = row();
            versions.addView(text(display(installed), 14, primary, true), weight(0));
            versions.addView(available, weight(8));
            card.addView(versions, width(0));
            card.addView(notes, width(10));
            later = button("Later", false, () -> {
                prefs.edit().putString(prefix + "hidden", hidden() ? "" : update.tag).apply();
                render();
            });
            actions.addView(later, weight(0));
            actions.addView(button("View release", true, () -> open(update.url())), weight(8));
            card.addView(actions, width(8));
            auto.setText("Automatically check for updates");
            auto.setTextSize(13);
            auto.setTextColor(primary);
            if (light) {
                android.graphics.drawable.GradientDrawable thumb = SignatureStyle.surface(getContext(), Color.WHITE, 0, 9);
                thumb.setSize(dp(16), dp(16));
                auto.setThumbDrawable(thumb);
                android.graphics.drawable.GradientDrawable track = SignatureStyle.surface(getContext(), outline, 0, 9);
                track.setSize(dp(32), dp(16));
                auto.setTrackDrawable(track);
                auto.setSwitchMinWidth(dp(32));
                auto.setThumbTintList(new ColorStateList(
                        new int[][]{{android.R.attr.state_checked}, {}},
                        new int[]{accent, color(R.color.hydra_muted)}));
            } else auto.setThumbTintList(SignatureStyle.choiceTint(getContext()));
            auto.setTrackTintList(ColorStateList.valueOf(outline));
            auto.setSwitchPadding(dp(10));
            auto.setMinHeight(dp(48));
            auto.setChecked(prefs.getBoolean("auto", false));
            auto.setOnCheckedChangeListener((button, enabled) -> {
                prefs.edit().putBoolean("auto", enabled).apply();
                if (enabled) check(false);
                else if (automatic) cancel();
            });
            card.addView(auto, width(8));
            card.addView(text("Checks when About is opened, at most every 6 hours after a successful check. No background checks.", 11, secondary, false), width(0));
            check = button("Check for updates", false, () -> check(true));
            card.addView(check, width(10));
            String tag = prefs.getString(prefix + "tag", "");
            if (ReleaseVersion.eligible(tag, false, installed)) {
                update = new ReleaseUpdateClient.Release(tag, prefs.getString(prefix + "notes", ""));
            }
            render();
        }

        boolean hidden() {
            return update != null && update.tag.equals(prefs.getString(prefix + "hidden", ""));
        }

        void render() {
            boolean valid = ReleaseVersion.parse(installed) != null;
            boolean busy = request != null;
            String message = prefs.contains(prefix + "success")
                    ? "You're up to date as of the last check." : "Check GitHub for a newer version.";
            if (!valid) message = "Can't compare this installed version.";
            if (update != null) message = "A newer version of HYDRA is available.";
            if (failed) message = "Couldn't check GitHub. Check your connection and try again.";
            if (busy) message = "Checking GitHub…";
            status.setText(message);
            available.setText(update == null ? "" : "Available " + display(update.tag));
            available.setVisibility(update == null ? GONE : VISIBLE);
            notes.setText(update == null ? "" : update.notes);
            notes.setVisibility(update == null || hidden() ? GONE : VISIBLE);
            actions.setVisibility(update == null ? GONE : VISIBLE);
            later.setText(hidden() ? "What's new" : "Later");
            auto.setEnabled(valid);
            check.setEnabled(valid && !busy);
            check.setText(busy ? "Checking…" : "Check for updates");
        }

        void setResumed(boolean value) {
            if (resumed == value) return;
            resumed = value;
            if (value) check(false);
            else cancel();
        }

        void cancel() {
            if (request == null) return;
            request.cancel();
            request = null;
            render();
        }

        void check(boolean manual) {
            if (!resumed || request != null || ReleaseVersion.parse(installed) == null) return;
            long now = System.currentTimeMillis();
            if (!manual && !UpdateSchedule.due(auto.isChecked(), now,
                    prefs.getLong(prefix + "success", 0), prefs.getLong(prefix + "attempt", 0))) return;
            prefs.edit().putLong(prefix + "attempt", now).apply();
            automatic = !manual;
            failed = false;
            ReleaseUpdateClient client = new ReleaseUpdateClient();
            request = client;
            render();
            new Thread(() -> {
                try {
                    ReleaseUpdateClient.Release result = client.fetch(installed);
                    main.post(() -> finish(client, result, true));
                } catch (Exception e) {
                    main.post(() -> finish(client, null, false));
                }
            }, "HydraReleaseCheck").start();
        }

        void finish(ReleaseUpdateClient client, ReleaseUpdateClient.Release result, boolean success) {
            if (!resumed || request != client) return;
            request = null;
            failed = !success;
            if (success) {
                update = result;
                SharedPreferences.Editor edit = prefs.edit().putLong(prefix + "success", System.currentTimeMillis());
                if (result == null) edit.remove(prefix + "tag").remove(prefix + "notes");
                else edit.putString(prefix + "tag", result.tag).putString(prefix + "notes", result.notes);
                edit.apply();
            }
            render();
        }
    }
}
