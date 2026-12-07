// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager;

import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.lifecycle.ViewModelProvider;
import com.hydra.kernelmanager.root.RootController;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.List;
import java.util.Map;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.navigation.NavigationBarView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.hydra.kernelmanager.model.DeviceInfo;
import com.hydra.kernelmanager.settings.Appearance;

public final class MainActivity extends AppCompatActivity {
    private static final int HOME = 1, CPU = 2, GPU = 3, SYSTEM = 4, SETTINGS = 5;
    private int selected = HOME;
    private boolean classic;
    private LinearLayout content;
    private ScrollView scroll;
    private DeviceInfo device;
    private RootController rootController;

    @Override protected void onCreate(Bundle state) {
        classic = Appearance.CLASSIC.equals(Appearance.style(this));
        setTheme(classic ? R.style.Theme_Hydra_Classic : R.style.Theme_Hydra);
        getDelegate().setLocalNightMode(Appearance.nightMode(this));
        super.onCreate(state);
        if (state != null) selected = state.getInt("section", HOME);
        device = DeviceInfo.read();
        rootController = new ViewModelProvider(this).get(RootController.class);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        boolean light = (getResources().getConfiguration().uiMode &
                Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightStatusBars(light);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(light);

        LinearLayout root = vertical();
        root.setBackgroundColor(color(R.color.hydra_surface));
        LinearLayout header = vertical();
        header.setPadding(dp(20), dp(14), dp(20), dp(12));
        header.addView(label("HYDRA", 26, R.color.hydra_primary, true));
        header.addView(label("KERNEL MANAGER  /  DEV BUILD", 11, R.color.hydra_muted, true));
        root.addView(header);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = vertical();
        content.setPadding(dp(16), dp(8), dp(16), dp(20));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        BottomNavigationView nav = new BottomNavigationView(this);
        nav.setBackgroundColor(color(R.color.hydra_card));
        ColorStateList tint = ContextCompat.getColorStateList(this, R.color.nav_item);
        nav.setItemIconTintList(tint);
        nav.setItemTextColor(tint);
        nav.setLabelVisibilityMode(NavigationBarView.LABEL_VISIBILITY_LABELED);
        nav.setItemActiveIndicatorEnabled(!classic);
        nav.getMenu().add(Menu.NONE, HOME, 0, "Home").setIcon(R.drawable.ic_home);
        nav.getMenu().add(Menu.NONE, CPU, 1, "CPU").setIcon(R.drawable.ic_cpu);
        nav.getMenu().add(Menu.NONE, GPU, 2, "GPU").setIcon(R.drawable.ic_gpu);
        nav.getMenu().add(Menu.NONE, SYSTEM, 3, "System").setIcon(R.drawable.ic_system);
        nav.getMenu().add(Menu.NONE, SETTINGS, 4, "Settings").setIcon(R.drawable.ic_settings);
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        nav.setOnItemSelectedListener(item -> {
            selected = item.getItemId();
            render();
            return true;
        });
        nav.setSelectedItemId(selected);
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() |
                    WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
        rootController.state().observe(this, stateValue -> {
            if (selected != SETTINGS) render();
        });
        render();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("section", selected);
        super.onSaveInstanceState(out);
    }

    private void render() {
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        switch (selected) {
            case CPU:
                heading("CPU", "Processor and frequency policies");
                renderDiscovery(CPU);
                break;
            case GPU:
                heading("GPU", "Graphics device and frequency policies");
                renderDiscovery(GPU);
                break;
            case SYSTEM:
                heading("System", "Memory, storage and scheduling");
                renderDiscovery(SYSTEM);
                card("Kernel", device.kernel, "Read-only system property");
                break;
            case SETTINGS:
                renderSettings();
                break;
            default:
                heading("Overview", "Device information and access");
                renderRoot();
                card("Device", device.device, "Android " + device.android + "\nABI: " + device.architecture);
                card("Kernel", device.kernel, "Read-only system property");
                card("Development", "K1.3 / 0.1.2-dev", "Read-only root session. No kernel writes, boot service or background polling.");
        }
    }

    private void renderDiscovery(int section) {
        RootController.State state = rootController.state().getValue();
        if (state == null) return;
        LinearLayout actions = panel("Hardware discovery");
        actions.addView(label(state.detail, 14, R.color.hydra_muted, false));
        if (state.connected) {
            choice(actions, state.busy ? "Working…" : "Scan hardware", false, rootController::scan)
                    .setEnabled(!state.busy);
        } else {
            choice(actions, "Connect to root", false, rootController::connect)
                    .setEnabled(!state.busy);
        }
        HardwareSnapshot data = state.snapshot;
        if (data == null) {
            card("Snapshot", "Not scanned", "Connect and scan to discover exposed interfaces.");
            return;
        }
        actions.addView(label("Captured: " + java.text.DateFormat.getDateTimeInstance()
                .format(new java.util.Date(data.capturedAtMillis)), 12, R.color.hydra_muted, false));
        if (section == CPU) showDevices("CPU policies (kHz)", data.cpu);
        else if (section == GPU) showDevices("GPU interfaces (raw kernel units)", data.gpu);
        else {
            showDevices("Memory & ZRAM", data.memory);
            showDevices("Block devices & I/O", data.storage);
        }
    }

    private void showDevices(String title, List<HardwareSnapshot.Device> devices) {
        if (devices.isEmpty()) {
            card(title, "Not exposed", "No matching readable interface discovered.");
            return;
        }
        for (HardwareSnapshot.Device device : devices) {
            LinearLayout body = panel(title);
            body.addView(label(device.path, 13, R.color.hydra_on_surface, true));
            for (Map.Entry<String, String> field : device.fields.entrySet()) {
                TextView row = label(field.getKey() + ": " + field.getValue(), 14, R.color.hydra_muted, false);
                row.setPadding(0, dp(4), 0, dp(2));
                body.addView(row);
            }
        }
    }

    private void renderRoot() {
        RootController.State state = rootController.state().getValue();
        if (state == null) return;
        LinearLayout body = panel("Root access");
        TextView status = label(state.title, 21, R.color.hydra_on_surface, true);
        status.setPadding(0, dp(8), 0, dp(5));
        body.addView(status);
        TextView detail = label(state.detail, 14, R.color.hydra_muted, false);
        detail.setPadding(0, 0, 0, dp(8));
        body.addView(detail);
        if (!state.connected) {
            choice(body, "Connect to root", false, rootController::connect)
                    .setEnabled(!state.busy);
        } else {
            choice(body, "Test connection", false, rootController::test)
                    .setEnabled(!state.busy);
            choice(body, "Scan hardware", false, rootController::scan)
                    .setEnabled(!state.busy);
            choice(body, "Disconnect", false, rootController::disconnect)
                    .setEnabled(!state.busy);
        }
    }

    private void renderSettings() {
        heading("Settings", "Personalize HYDRA");
        LinearLayout style = panel("Interface style");
        choice(style, "Material 3", !classic, () -> changeStyle(Appearance.MATERIAL));
        choice(style, "Classic", classic, () -> changeStyle(Appearance.CLASSIC));
        LinearLayout night = panel("Color mode");
        int mode = Appearance.nightMode(this);
        choice(night, "System default", mode == AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
                () -> changeNight(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM));
        choice(night, "Light", mode == AppCompatDelegate.MODE_NIGHT_NO,
                () -> changeNight(AppCompatDelegate.MODE_NIGHT_NO));
        choice(night, "Dark", mode == AppCompatDelegate.MODE_NIGHT_YES,
                () -> changeNight(AppCompatDelegate.MODE_NIGHT_YES));
        card("About HYDRA", "0.1.2-dev", "Copyright © 2026 Klod9s. GPL-3.0-or-later. You may redistribute and modify this software under the license. No warranty. Source and license: github.com/Klod9s/HYDRA");
    }

    private void changeStyle(String value) {
        if (value.equals(Appearance.style(this))) return;
        Appearance.setStyle(this, value);
        recreate();
    }

    private void changeNight(int value) {
        if (value == Appearance.nightMode(this)) return;
        Appearance.setNightMode(this, value);
        getDelegate().setLocalNightMode(value);
        // A mode change matching the current configuration may not recreate the Activity.
        render();
    }

    private MaterialButton choice(LinearLayout parent, String text, boolean checked, Runnable action) {
        MaterialButton button = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(checked ? text + "  •  Selected" : text);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        button.setTextColor(color(checked ? R.color.hydra_primary : R.color.hydra_on_surface));
        button.setStrokeColor(ColorStateList.valueOf(color(checked ? R.color.hydra_primary : R.color.hydra_outline)));
        button.setCornerRadius(dp(classic ? 8 : 18));
        button.setOnClickListener(v -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    private void heading(String title, String subtitle) {
        content.addView(label(title, 27, R.color.hydra_on_surface, true));
        TextView description = label(subtitle, 14, R.color.hydra_muted, false);
        description.setPadding(0, dp(4), 0, dp(16));
        content.addView(description);
    }

    private LinearLayout panel(String title) {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(classic ? 8 : 22));
        card.setCardElevation(0);
        card.setCardBackgroundColor(color(R.color.hydra_card));
        card.setStrokeWidth(dp(classic ? 1 : 0));
        card.setStrokeColor(color(R.color.hydra_outline));
        LinearLayout body = vertical();
        body.setPadding(dp(16), dp(14), dp(16), dp(14));
        body.addView(label(title, 15, R.color.hydra_primary, true));
        card.addView(body);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        content.addView(card, lp);
        return body;
    }

    private void card(String title, String value, String description) {
        LinearLayout body = panel(title);
        TextView metric = label(value, 21, R.color.hydra_on_surface, true);
        metric.setPadding(0, dp(8), 0, dp(5));
        body.addView(metric);
        body.addView(label(description, 14, R.color.hydra_muted, false));
    }

    private LinearLayout vertical() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private TextView label(String text, int size, int tint, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color(tint));
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private int color(int res) { return ContextCompat.getColor(this, res); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
