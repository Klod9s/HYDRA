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
    private final int primary, secondary, accent, heading, outline;
    private final String installed;
    private final Updates updates;

    public AboutPage(Context context, Runnable back, Consumer<String> notice) {
        super(context);
        this.notice = notice;
        setOrientation(VERTICAL);
        primary = color(R.color.hydra_on_surface);
        secondary = color(R.color.hydra_muted);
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
        badge.setBackground(SignatureStyle.surface(getContext(), SignatureStyle.control(getContext()), accent, 50));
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
        box.setBackground(SignatureStyle.surface(getContext(), ColorUtils.setAlphaComponent(primary, 13), 0, 10));
        box.addView(text(label, 11, heading, true));
        box.addView(text(value, 14, primary, true));
        return box;
    }

    private void support() {
        LinearLayout card = card();
        card.addView(section("Support development"));
        copy(card, "HYDRA is free and open source. If it helps you tune your device, consider supporting development.");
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
        card.addView(links, width(6));
    }

    private void supportIcon(MaterialButton button, int icon) {
        button.setIconResource(icon);
        button.setIconTint(null); // Preserve ONYX's two-tone coffee cup.
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setIconSize(dp(18));
        button.setIconPadding(dp(8));
    }

    private void details() {
        LinearLayout guide = card();
        guide.addView(section("How Advisor works"));
        copy(guide, "Advisor checks what your CPU and GPU were doing when FPS changed. It suggests settings to try and explains why. Analyzing a session never changes your device.");
        LinearLayout steps = new LinearLayout(getContext());
        steps.setOrientation(VERTICAL);
        steps.setVisibility(GONE);
        tip(steps, "Record a typical game",
                "Use ONYX to record at least two minutes of gameplay. Skip menus and loading screens. Record individual frames to catch short stutters. Original ONYX sessions can include kernel settings from the start and end of your run. Imported CSV files lack those snapshots.");
        tip(steps, "Choose a goal",
                "Eco looks for ways to save power. Balanced can lower limits or raise them when performance suffers. Performance looks for limits worth raising.");
        tip(steps, "When a lower limit makes sense",
                "If a game holds 60 FPS and the GPU usually runs at half load, a lower maximum may be enough. Advisor uses the FPS you recorded, so 30 FPS can be steady too. Brief spikes matter more if frames slow down at the same time.");
        tip(steps, "When a higher limit might help",
                "A drop in FPS alone cannot tell you why a game slowed down. Advisor checks whether a busy CPU core or GPU repeatedly ran near its limit during drops. If both look overloaded, it can be hard to tell which one to change.");
        tip(steps, "How Advisor picks a value",
                "Advisor checks usage and clock speeds together, including every core that shares a CPU limit. It picks a frequency your device supports and leaves room for bursts. If a busy core already runs near its limit, making its governor raise the clock faster may do little.");
        tip(steps, "Why a setting stays unchanged",
                "Heat, missing readings or a locked setting can make a change risky or impossible to verify. Open Evidence and withheld changes for details. A warning about uneven frames can still leave other suggestions available.");
        tip(steps, "Try one change",
                "Expand a suggestion to see the evidence. Save to profile keeps it for later. Apply to current settings changes compatible settings after you confirm.");
        tip(steps, "Check the result",
                "Repeat the same scene with the same graphics settings and FPS cap. Unplug to compare battery use. In Compare sessions, select the original and tuned runs, then tap Analyze to review FPS, frame lows, heat and power.");
        tip(steps, "What history means",
                "Advisor can show how a similar change worked before. It cannot see your in-game graphics settings. History notes do not change the value suggested for a single session.");
        MaterialButton learn = button("Show Advisor guide", false, null);
        learn.setIconTint(ColorStateList.valueOf(secondary));
        learn.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        learn.setIconResource(R.drawable.ic_dropdown);
        learn.setOnClickListener(v -> {
            boolean open = steps.getVisibility() == GONE;
            steps.setVisibility(open ? VISIBLE : GONE);
            learn.setText(open ? "Hide Advisor guide" : "Show Advisor guide");
            learn.setIconResource(open ? R.drawable.ic_dropdown_up : R.drawable.ic_dropdown);
        });
        guide.addView(learn, width(10));
        guide.addView(steps, width(0));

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

    private void tip(LinearLayout card, String title, String message) {
        LinearLayout line = row();
        View dot = new View(getContext());
        dot.setBackground(SignatureStyle.surface(getContext(), accent, 0, 4));
        LayoutParams mark = new LayoutParams(dp(7), dp(7));
        mark.gravity = Gravity.TOP;
        mark.topMargin = dp(7);
        line.addView(dot, mark);
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        body.addView(text(title, 14, primary, true));
        body.addView(text(message, 12, secondary, false));
        line.addView(body, weight(10));
        card.addView(line, width(10));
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
        SignatureStyle.section(view);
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
        button.setStrokeWidth(filled ? 0 : dp(1));
        button.setBackgroundTintList(ColorStateList.valueOf(filled ? accent : Color.TRANSPARENT));
        button.setTextColor(filled ? color(R.color.hydra_on_primary) : primary);
        if (action != null) button.setOnClickListener(v -> action.run());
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
            title.setCompoundDrawablesRelative(SignatureStyle.icon(getContext(), R.drawable.ic_download, 20, accent), null, null, null);
            title.setCompoundDrawablePadding(dp(10));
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
            auto.setThumbTintList(SignatureStyle.choiceTint(getContext()));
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
            card.addView(text("Checks GitHub when you open About, at most once every 6 hours after a successful check. No background checks.", 11, secondary, false), width(0));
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
                    ? "You're up to date as of the last check." : "Check GitHub for a newer version of HYDRA.";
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
