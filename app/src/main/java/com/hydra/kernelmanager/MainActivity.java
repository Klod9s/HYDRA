// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager;

import android.content.res.ColorStateList;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import com.hydra.kernelmanager.hardware.HardwarePresentation;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import com.hydra.kernelmanager.hardware.CpuFrequencyChoices;
import com.hydra.kernelmanager.root.CpuLimitTransaction;
import com.hydra.kernelmanager.root.CpuGovernorTransaction;
import com.hydra.kernelmanager.root.CpuRestoreHistory;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import com.hydra.kernelmanager.root.GpuGovernorTransaction;
import com.hydra.kernelmanager.root.GpuRestoreHistory;
import com.hydra.kernelmanager.root.SystemTuningTransaction;
import com.hydra.kernelmanager.root.SystemRestoreHistory;
import com.hydra.kernelmanager.root.ZramTransaction;
import com.hydra.kernelmanager.root.CpusetTransaction;
import com.hydra.kernelmanager.root.UclampTransaction;
import com.hydra.kernelmanager.root.GovernorTunableTransaction;
import com.hydra.kernelmanager.root.SchedulingRestoreHistory;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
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
    private static final int SAVE_DIAGNOSTIC = 301;
    private String pendingDiagnostic;
    private final java.util.LinkedHashMap<String, View> groupAnchors = new java.util.LinkedHashMap<>();
    private final java.util.HashSet<String> expandedDetails = new java.util.HashSet<>();
    private MaterialButton groupsButton, logsButton;
    private com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton applyFab,restoreFab;
    private LinearLayout floatingActions;
    private TextView headerStatus;
    private String lastOperationDetail;
    private RootController.State previousState;
    private int renderGeneration;
    private static final class TabViews {
        final RootController.State state;
        final java.util.ArrayList<View> children=new java.util.ArrayList<>();
        final java.util.LinkedHashMap<String,View> anchors=new java.util.LinkedHashMap<>();
        final java.util.LinkedHashMap<String,CardBinding> bindings=new java.util.LinkedHashMap<>();
        final int scrollY;
        TabViews(RootController.State state,LinearLayout content,Map<String,View> groups,Map<String,CardBinding> cards,int scrollY) {
            this.state=state; this.scrollY=scrollY;
            for (int i=0;i<content.getChildCount();i++) children.add(content.getChildAt(i));
            anchors.putAll(groups); bindings.putAll(cards);
        }
    }
    private final java.util.Map<Integer,TabViews> cachedTabs=new java.util.HashMap<>();
    private int renderedTab=-1;
    private RootController.State renderedState;
    private static final class CardBinding {
        final View view;
        final List<Object> signature;
        CardBinding(View view,List<Object> signature) { this.view=view; this.signature=signature; }
    }
    private final java.util.Map<String,CardBinding> cardBindings=new java.util.LinkedHashMap<>();
    private java.util.Map<String,CardBinding> previousCards=java.util.Collections.emptyMap();
    private final java.util.IdentityHashMap<View,Boolean> temporarilyDisabled=new java.util.IdentityHashMap<>();
    private int reusedCards;

    // Called at dialog opening, never at confirmation. The dialog remains snapshot-bound.
    private HardwareSnapshot currentSnapshot() {
        RootController.State state=rootController.state().getValue();
        return state==null || state.busy || !state.connected ? null : state.snapshot;
    }

    private List<Object> cardSignature(HardwareSnapshot data,List<HardwareSnapshot.Device> devices) {
        List<Object> signature=new java.util.ArrayList<>();
        RootController.State state=rootController.state().getValue();
        signature.add(state!=null && state.connected && !state.busy);
        for (HardwareSnapshot.Device d:devices) {
            signature.add(d.path); signature.add(d.fields);
            if (d.path.matches("/sys/devices/system/cpu/cpufreq/policy[0-9]+")) {
                try {
                    int policy=Integer.parseInt(basename(d.path).substring(6));
                    for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values())
                        signature.add(rootController.originalCpuValue(policy,field));
                } catch (NumberFormatException ignored) {}
            }
            if (GpuLimitTransaction.PATH.equals(d.path))
                for (CpuRestoreHistory.Field field:CpuRestoreHistory.Field.values())
                    signature.add(rootController.originalGpuValue(field));
            if (SystemTuningTransaction.VM.equals(d.path) || d.path.endsWith("/queue"))
                for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values())
                    signature.add(rootController.originalSystemValue(d.path,setting));
            for (SchedulingRestoreHistory.Field field:SchedulingRestoreHistory.Field.values())
                if (SchedulingRestoreHistory.supported(d.path,field))
                    signature.add(rootController.originalSchedulingValue(d.path,field));
            if (CpusetTransaction.supported(d.path)) {
                signature.add(fieldsAt(data.scheduling,CpusetTransaction.ROOT));
                signature.add(fieldsAt(data.scheduling,CpusetTransaction.TOPOLOGY));
            }
            if (GovernorTunableTransaction.supported(d.path))
                signature.add(fieldsAt(data.cpu,GovernorTunableTransaction.policyPath(d.path)));
            if (ZramTransaction.validPath(d.path)) {
                signature.add(fieldsAt(data.memory,"/proc/swaps"));
                signature.add(fieldsAt(data.memory,"/proc/meminfo"));
            }
            if ("/proc/swaps".equals(d.path)) signature.add(ZramTransaction.swapTable(data));
        }
        return signature;
    }

    private static Map<String,String> fieldsAt(List<HardwareSnapshot.Device> devices,String path) {
        for (HardwareSnapshot.Device d:devices) if (d.path.equals(path)) return d.fields;
        return java.util.Collections.emptyMap();
    }

    private String nextAnchor(String title) {
        String key=title;
        for (int i=2;groupAnchors.containsKey(key);i++) key=title+" ("+i+")";
        return key;
    }

    private boolean reuseCard(String title,List<Object> signature) {
        String key=nextAnchor(title);
        CardBinding old=previousCards.get(key);
        if (old==null || !old.signature.equals(signature) || old.view.getParent()!=null) return false;
        content.addView(old.view);
        groupAnchors.put(key,old.view); cardBindings.put(key,old); reusedCards++;
        return true;
    }

    private LinearLayout boundPanel(String title,List<Object> signature) {
        LinearLayout body=panel(title);
        String key=String.valueOf(body.getTag());
        cardBindings.put(key,new CardBinding(groupAnchors.get(key),signature));
        return body;
    }

    @Override protected void onCreate(Bundle state) {
        classic = Appearance.CLASSIC.equals(Appearance.style(this));
        setTheme(classic ? R.style.Theme_Hydra_Classic : R.style.Theme_Hydra);
        getDelegate().setLocalNightMode(Appearance.nightMode(this));
        super.onCreate(state);
        if (state != null) {
            selected = state.getInt("section", HOME);
            pendingDiagnostic = state.getString("pendingDiagnostic");
            lastOperationDetail = state.getString("lastOperationDetail");
            java.util.ArrayList<String> expanded = state.getStringArrayList("expandedDetails");
            if (expanded != null) expandedDetails.addAll(expanded);
        }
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
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(10), dp(12), dp(8));
        LinearLayout brand = vertical();
        brand.addView(label("HYDRA", 26, R.color.hydra_primary, true));
        headerStatus = label("KERNEL MANAGER / DEV BUILD", 11, R.color.hydra_muted, true);
        brand.addView(headerStatus);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1f));
        groupsButton = headerAction(header, "Groups", "Open group navigation", this::showGroupNavigation);
        logsButton = headerAction(header, "Logs ⌄", "Show last operation details", this::showOperationLog);
        root.addView(header);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setFocusableInTouchMode(true);
        scroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        content = vertical();
        content.setPadding(dp(16), dp(8), dp(16), dp(20));
        scroll.addView(content);
        android.widget.FrameLayout workspace=new android.widget.FrameLayout(this);
        workspace.addView(scroll,new android.widget.FrameLayout.LayoutParams(-1,-1));
        floatingActions=new LinearLayout(this);
        floatingActions.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        restoreFab=new com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton(this);
        restoreFab.setText("Restore");
        restoreFab.setAllCaps(false);
        restoreFab.setIconResource(android.R.drawable.ic_menu_revert);
        restoreFab.setBackgroundTintList(ColorStateList.valueOf(color(R.color.hydra_card)));
        restoreFab.setTextColor(color(R.color.hydra_on_surface));
        restoreFab.setIconTint(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
        restoreFab.setOnClickListener(v->showRestoreReview());
        floatingActions.addView(restoreFab,new LinearLayout.LayoutParams(-2,-2));
        applyFab=new com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton(this);
        applyFab.setText("Apply");
        applyFab.setAllCaps(false);
        applyFab.setIconResource(android.R.drawable.checkbox_on_background);
        applyFab.setBackgroundTintList(ColorStateList.valueOf(color(R.color.hydra_primary)));
        applyFab.setTextColor(color(R.color.hydra_surface));
        applyFab.setIconTint(ColorStateList.valueOf(color(R.color.hydra_surface)));
        applyFab.setOnClickListener(v->showApplyReview());
        LinearLayout.LayoutParams applyParams=new LinearLayout.LayoutParams(-2,-2);
        applyParams.leftMargin=dp(10);
        floatingActions.addView(applyFab,applyParams);
        android.widget.FrameLayout.LayoutParams floatParams=new android.widget.FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END);
        floatParams.setMargins(dp(8),0,dp(16),dp(12));
        workspace.addView(floatingActions,floatParams);
        root.addView(workspace,new LinearLayout.LayoutParams(-1,0,1f));

        BottomNavigationView nav = new BottomNavigationView(this);
        nav.setBackgroundColor(color(R.color.hydra_card));
        ColorStateList tint = ContextCompat.getColorStateList(this, R.color.nav_item);
        nav.setItemIconTintList(tint);
        nav.setItemTextColor(tint);
        nav.setLabelVisibilityMode(NavigationBarView.LABEL_VISIBILITY_LABELED);
        nav.setItemActiveIndicatorEnabled(!classic);
        nav.setItemActiveIndicatorColor(ColorStateList.valueOf(color(R.color.hydra_outline)));
        nav.getMenu().add(Menu.NONE, HOME, 0, "Home").setIcon(R.drawable.ic_home);
        nav.getMenu().add(Menu.NONE, CPU, 1, "CPU").setIcon(R.drawable.ic_cpu);
        nav.getMenu().add(Menu.NONE, GPU, 2, "GPU").setIcon(R.drawable.ic_gpu);
        nav.getMenu().add(Menu.NONE, SYSTEM, 3, "System").setIcon(R.drawable.ic_system);
        nav.getMenu().add(Menu.NONE, SETTINGS, 4, "Settings").setIcon(R.drawable.ic_settings);
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));
        nav.setOnItemSelectedListener(item -> {
            int target=item.getItemId();
            if (target==selected && renderedTab==target) return true;
            RootController.State current=rootController.state().getValue();
            if (renderedTab==selected && current!=null && !current.busy && renderedState==current)
                cachedTabs.put(selected,new TabViews(current,content,groupAnchors,cardBindings,scroll.getScrollY()));
            selected=target;
            TabViews cached=cachedTabs.remove(target);
            if (cached!=null && cached.state==current && !current.busy) {
                renderGeneration++;
                content.removeAllViews();
                groupAnchors.clear();
                for (View child:cached.children) content.addView(child);
                groupAnchors.putAll(cached.anchors);
                cardBindings.clear(); cardBindings.putAll(cached.bindings);
                renderedTab=target; renderedState=current;
                updateHeader(current);
                final int generation=renderGeneration;
                scroll.post(()->{if (selected==target && renderGeneration==generation) scroll.scrollTo(0,cached.scrollY);});
            } else {
                render();
                final int generation=renderGeneration;
                scroll.post(()->{if (selected==target && renderGeneration==generation) scroll.scrollTo(0,0);});
            }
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
        render();
        rootController.state().observe(this, this::onRootStateChanged);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("section", selected);
        out.putString("pendingDiagnostic", pendingDiagnostic);
        out.putString("lastOperationDetail", lastOperationDetail);
        out.putStringArrayList("expandedDetails", new java.util.ArrayList<>(expandedDetails));
        super.onSaveInstanceState(out);
    }

    private void render() {
        long renderStart=System.nanoTime();
        renderGeneration++;
        renderedTab=selected; renderedState=rootController.state().getValue();
        groupAnchors.clear();
        cardBindings.clear(); reusedCards=0;
        content.removeAllViews();
        switch (selected) {
            case CPU:
                heading("CPU", "Processor, frequency policies and scheduling");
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
                renderDiagnostic();
                card("Device", device.device, "Android " + device.android + "\nABI: " + device.architecture);
                card("Kernel", device.kernel, "Read-only system property");
                card("Development", "UI6.4 / 0.5.9-dev", "Manual CPU frequency and governor tuning. No boot service, automatic enforcement or background polling.");
        }
        updateHeader(rootController.state().getValue());
        android.util.Log.i("HydraPerf","Render tab "+selected+": "+
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-renderStart)+" ms; "+reusedCards+" cards reused");
    }

    private MaterialButton headerAction(LinearLayout parent,String text,String description,Runnable click) {
        MaterialButton button=new MaterialButton(this,null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setAllCaps(false);
        button.setText(text);
        button.setContentDescription(description);
        button.setTextSize(12);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(10),0,dp(10),0);
        button.setCornerRadius(dp(classic?8:16));
        button.setStrokeColor(ColorStateList.valueOf(color(R.color.hydra_outline)));
        button.setTextColor(color(R.color.hydra_on_surface));
        button.setOnClickListener(v->click.run());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,dp(48));
        params.leftMargin=dp(4);
        parent.addView(button,params);
        return button;
    }

    private static boolean isWriteDetail(String detail) {
        if (detail==null) return false;
        for (String prefix:new String[]{"CPU policy","GPU KGSL / ","Memory / ","Storage / ",
                "ZRAM / ","Cpuset / ","Uclamp / ","WALT / ","Batch / "})
            if (detail.startsWith(prefix)) return true;
        return false;
    }

    private void updateHeader(RootController.State state) {
        boolean hardware=selected==CPU || selected==GPU || selected==SYSTEM;
        groupsButton.setVisibility(hardware?View.VISIBLE:View.GONE);
        groupsButton.setEnabled(!groupAnchors.isEmpty() && state!=null && state.snapshot!=null);
        logsButton.setEnabled(lastOperationDetail!=null);
        boolean ready=state!=null && state.connected && !state.busy && state.snapshot!=null;
        List<RootController.BatchItem> pending=rootController.stagedItems();
        int restores=ready?rootController.restoreCandidates(state.snapshot).size():0;
        floatingActions.setVisibility(hardware?View.VISIBLE:View.GONE);
        // Reserve space even when there are no queued changes; the last card stays reachable.
        content.setPadding(dp(16),dp(8),dp(16),dp(hardware?100:20));
        applyFab.setText("Apply"+(pending.isEmpty()?"":" ("+pending.size()+")"));
        restoreFab.setText("Restore"+(restores==0?"":" ("+restores+")"));
        applyFab.setEnabled(ready && !pending.isEmpty());
        restoreFab.setEnabled(ready && restores>0);
        applyFab.setAlpha(applyFab.isEnabled()?1f:0.52f);
        restoreFab.setAlpha(restoreFab.isEnabled()?1f:0.52f);
        Map<String,String> pendingValues=new java.util.HashMap<>();
        for (RootController.BatchItem item:pending) pendingValues.put(item.key,item.requested);
        updatePendingLabels(content,pendingValues);
        headerStatus.setText(state!=null && state.busy?"WORKING…":"KERNEL MANAGER / DEV BUILD");
    }

    private void onRootStateChanged(RootController.State state) {
        if (state==null) return;
        RootController.State previous=previousState;
        previousState=state;
        if (previous!=state) cachedTabs.clear();
        boolean operation=isWriteDetail(state.detail);
        if (operation && !state.busy) {
            boolean completed=previous!=null && previous.busy;
            lastOperationDetail=state.detail;
            if (completed) {
                boolean applied=state.detail.startsWith("Batch / APPLIED") || (!state.detail.startsWith("Batch / ") && state.detail.contains(": APPLIED"));
                boolean warning=state.snapshot==null || state.detail.contains("Refresh failed")
                        || state.detail.contains("changed after verification")
                        || state.detail.contains("Another policy changed")
                        || state.detail.contains("became unavailable");
                String message=state.detail.startsWith("Batch / ")?state.detail.split("\\n",2)[0]:applied ? (warning?"Applied — check logs":"Settings applied")
                        :state.detail.contains(": UNCHANGED")?"No change needed":"Not applied or outcome uncertain — check logs";
                Toast.makeText(this,message,Toast.LENGTH_SHORT).show();
            }
        }
        if (selected!=SETTINGS && renderedState!=state) {
            if (state.busy && operation && previous!=null && previous.snapshot==state.snapshot) {
                disableContentButtons(content);
            } else {
                restoreTemporarilyDisabled();
                renderPreservingPosition();
            }
        }
        updateHeader(state);
    }

    private void disableContentButtons(View view) {
        if (view instanceof MaterialButton) {
            if (!temporarilyDisabled.containsKey(view)) temporarilyDisabled.put(view,view.isEnabled());
            view.setEnabled(false);
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) disableContentButtons(group.getChildAt(i));
        }
    }

    private void restoreTemporarilyDisabled() {
        for (Map.Entry<View,Boolean> entry:temporarilyDisabled.entrySet())
            entry.getKey().setEnabled(entry.getValue());
        temporarilyDisabled.clear();
    }

    private void renderPreservingPosition() {
        int position=scroll.getScrollY();
        String anchor=null;
        int offset=0;
        for (Map.Entry<String,View> item:groupAnchors.entrySet()) {
            View card=item.getValue();
            if (card.getBottom()>position) {
                anchor=item.getKey();
                offset=position-card.getTop();
                break;
            }
        }
        final String key=anchor;
        final int delta=offset;
        final int tab=selected;
        previousCards=renderedTab==selected?new java.util.LinkedHashMap<>(cardBindings):java.util.Collections.emptyMap();
        try { render(); } finally { previousCards=java.util.Collections.emptyMap(); }
        final int generation=renderGeneration;
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (scroll.getViewTreeObserver().isAlive())
                    scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (selected==tab && renderGeneration==generation) {
                    View card=key==null?null:groupAnchors.get(key);
                    scroll.scrollTo(0,Math.max(0,card==null?position:card.getTop()+delta));
                }
                return true;
            }
        });
    }

    private void showGroupNavigation() {
        if (groupAnchors.isEmpty()) return;
        android.app.Dialog dialog=new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout sidebar=vertical();
        sidebar.setBackgroundColor(color(R.color.hydra_surface));
        sidebar.setPadding(dp(16),dp(20),dp(16),dp(16));
        sidebar.addView(label("Jump to group",22,R.color.hydra_on_surface,true));
        sidebar.addView(label("Choose a section on this tab.",13,R.color.hydra_muted,false));
        ScrollView listScroll=new ScrollView(this);
        LinearLayout list=vertical();
        listScroll.addView(list);
        sidebar.addView(listScroll,new LinearLayout.LayoutParams(-1,0,1f));
        String category=null;
        for (String key:groupAnchors.keySet()) {
            String group=key.contains(" / ")?key.substring(0,key.indexOf(" / ")):key;
            if (!group.equals(category)) {
                TextView title=label(group,13,R.color.hydra_primary,true);
                title.setPadding(0,dp(14),0,dp(4));
                list.addView(title);
                category=group;
            }
            choice(list,key,false,()->{
                dialog.dismiss();
                View target=groupAnchors.get(key);
                if (target!=null) scroll.smoothScrollTo(0,target.getTop());
            });
        }
        choice(sidebar,"Close",false,dialog::dismiss);
        dialog.setContentView(sidebar);
        dialog.show();
        android.view.Window window=dialog.getWindow();
        if (window!=null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(color(R.color.hydra_surface)));
            window.setGravity(Gravity.END|Gravity.TOP);
            window.setLayout(Math.min(dp(340),getResources().getDisplayMetrics().widthPixels-dp(32)),-1);
        }
    }

    private boolean stageOrApply(HardwareSnapshot snapshot,String key,String from,String to,RootController.BatchAction action) {
        boolean accepted=java.util.Objects.equals(from,to)
                ?rootController.removePending(snapshot,key)
                :rootController.stage(snapshot,new RootController.BatchItem(key,key+"\n"+from+" → "+to,to,action));
        if (accepted) {
            updateHeader(rootController.state().getValue());
            Toast.makeText(this,java.util.Objects.equals(from,to)?"Pending edit removed":"Pending — tap Apply to write",Toast.LENGTH_SHORT).show();
        }
        return accepted;
    }

    private String applyLabel() { return "Done"; }

    private static final class PendingLabel {
        final String key,base;
        PendingLabel(String key,String base) { this.key=key; this.base=base; }
    }

    private void bindPending(MaterialButton button,String key) {
        button.setTag(new PendingLabel(key,button.getText().toString()));
    }

    private void updatePendingLabels(View view,Map<String,String> values) {
        if (view instanceof MaterialButton && view.getTag() instanceof PendingLabel) {
            MaterialButton button=(MaterialButton)view;
            PendingLabel binding=(PendingLabel)view.getTag();
            String value=values.get(binding.key);
            String text=binding.base+(value==null?"":"\n→ "+formatBatchValue(binding.key,value)+" (pending)");
            if (!text.contentEquals(button.getText())) button.setText(text);
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) updatePendingLabels(group.getChildAt(i),values);
        }
    }

    private int pendingIndex(String key,List<?> choices,int current) {
        String pending=rootController.pendingValue(key);
        if (pending!=null)
            for (int i=0;i<choices.size();i++) if (pending.equals(String.valueOf(choices.get(i)))) return i;
        return current;
    }

    private static String formatBatchValue(String key,String value) {
        if (value==null) return "Unavailable";
        String node=key.substring(key.lastIndexOf('/')+1);
        if (node.equals("scaling_min_freq") || node.equals("scaling_max_freq") || node.equals("hispeed_freq"))
            return HardwarePresentation.frequency(value,1000);
        if (key.startsWith(GpuLimitTransaction.PATH+"/") && (node.equals("min_freq") || node.equals("max_freq")))
            return HardwarePresentation.frequency(value,1000000);
        if (node.equals("cpu.uclamp.min")) return UclampTransaction.display(UclampTransaction.Setting.MIN,value);
        if (node.equals("cpu.uclamp.max")) return UclampTransaction.display(UclampTransaction.Setting.MAX,value);
        if (node.equals("hispeed_load") || node.equals("dirty_ratio") || node.equals("dirty_background_ratio")) return value+"%";
        if (node.endsWith("_rate_limit_us")) return value+" µs";
        if (node.equals("read_ahead_kb")) return value+" KiB";
        return value;
    }

    private static String batchTitle(String key) {
        int split=key.lastIndexOf('/');
        String path=key.substring(0,split),node=key.substring(split+1),group;
        if (path.startsWith(GovernorTunableTransaction.ROOT)) {
            group="CPU / "+path.substring(GovernorTunableTransaction.ROOT.length()).replace("/walt"," / WALT");
        } else if (path.equals(GpuLimitTransaction.PATH)) group="GPU";
        else if (path.startsWith("/dev/cpuset/")) group="Cpuset / "+path.substring("/dev/cpuset/".length());
        else if (path.startsWith("/dev/cpuctl/")) group="Uclamp / "+path.substring("/dev/cpuctl/".length());
        else if (path.equals("/proc/sys/vm")) group="Virtual memory";
        else if (path.startsWith("/sys/block/")) group="Storage / "+path.substring("/sys/block/".length()).replace("/queue","");
        else group=path;
        String name;
        switch(node) {
            case "scaling_min_freq": case "min_freq": name="Minimum frequency"; break;
            case "scaling_max_freq": case "max_freq": name="Maximum frequency"; break;
            case "scaling_governor": case "governor": name="Governor"; break;
            case "cpus": name="Allowed CPUs"; break;
            case "cpu.uclamp.min": name="Minimum utilization"; break;
            case "cpu.uclamp.max": name="Maximum utilization"; break;
            case "hispeed_freq": name="Hispeed frequency"; break;
            case "hispeed_load": name="Hispeed load"; break;
            case "up_rate_limit_us": name="Up rate limit"; break;
            case "down_rate_limit_us": name="Down rate limit"; break;
            case "swappiness": name="Swappiness"; break;
            case "dirty_ratio": name="Dirty ratio"; break;
            case "dirty_background_ratio": name="Dirty background ratio"; break;
            case "scheduler": name="I/O scheduler"; break;
            case "read_ahead_kb": name="Read-ahead"; break;
            default: name=node;
        }
        return group+" / "+name;
    }

    private void showApplyReview() {
        HardwareSnapshot snapshot=currentSnapshot();
        if (snapshot!=null) showBatchReview(snapshot,rootController.stagedItems(),false);
    }

    private void showRestoreReview() {
        HardwareSnapshot snapshot=currentSnapshot();
        if (snapshot!=null) showBatchReview(snapshot,rootController.restoreCandidates(snapshot),true);
    }

    private void showBatchReview(HardwareSnapshot snapshot,List<RootController.BatchItem> items,boolean restore) {
        if (items.isEmpty()) {
            Toast.makeText(this,restore?"No eligible original values to restore":"No pending edits",Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(4),dp(20),0);
        String note="Select settings to "+(restore?"restore":"apply")+". Writes are verified in displayed order; a failure stops the batch without undoing earlier writes.";
        if (!restore) note+=" Unselected edits will be discarded on Apply.";
        else if (!rootController.stagedItems().isEmpty()) note+=" Restoring will discard pending edits.";
        body.addView(label(note,13,R.color.hydra_muted,false));
        if (!restore) {
            MaterialButton discard=choice(body,"Discard all pending edits",false,()->{});
            discard.setId(View.generateViewId());
        }
        ScrollView reviewScroll=new ScrollView(this);
        LinearLayout list=vertical();
        reviewScroll.addView(list);
        body.addView(reviewScroll,new LinearLayout.LayoutParams(-1,Math.min(dp(360),dp(88*items.size()))));
        java.util.ArrayList<com.google.android.material.checkbox.MaterialCheckBox> checks=new java.util.ArrayList<>();
        for (RootController.BatchItem item:items) {
            com.google.android.material.checkbox.MaterialCheckBox check=new com.google.android.material.checkbox.MaterialCheckBox(this);
            String from=RootController.batchValue(snapshot,item.key);
            String display=batchTitle(item.key)+"\n"+formatBatchValue(item.key,from)+" → "+formatBatchValue(item.key,item.requested);
            if (item.key.startsWith(GpuLimitTransaction.PATH+"/") &&
                    (item.key.endsWith("/min_freq") || item.key.endsWith("/max_freq")) &&
                    !RootController.batchGpuFrequencyAllowed(snapshot,Long.parseLong(item.requested)))
                display+="\nAbove reported KGSL maximum; vendor constraints may apply.";
            check.setText(display);
            check.setTextSize(14);
            check.setTextColor(color(R.color.hydra_on_surface));
            check.setPadding(0,dp(8),0,dp(8));
            check.setChecked(true);
            list.addView(check,new LinearLayout.LayoutParams(-1,-2));
            checks.add(check);
        }
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(restore?"Restore changed settings":"Review pending changes")
                .setView(body)
                .setNeutralButton("Select / clear all",null)
                .setNegativeButton("Cancel",null)
                .setPositiveButton(restore?"Restore":"Apply",(d,w)->{
                    java.util.ArrayList<RootController.BatchItem> selectedItems=new java.util.ArrayList<>();
                    for (int i=0;i<items.size();i++) if (checks.get(i).isChecked()) selectedItems.add(items.get(i));
                    if (!selectedItems.isEmpty() && !rootController.runBatch(snapshot,selectedItems))
                        Toast.makeText(this,"State changed. Reopen review.",Toast.LENGTH_SHORT).show();
                }).create();
        dialog.show();
        if (!restore) {
            MaterialButton discard=(MaterialButton)body.getChildAt(1);
            discard.setOnClickListener(v->new MaterialAlertDialogBuilder(this)
                    .setTitle("Discard all pending edits?")
                    .setMessage("No kernel values will be changed.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Discard",(d,w)->{
                        rootController.clearStaged();
                        dialog.dismiss();
                        updateHeader(rootController.state().getValue());
                    }).show());
        }
        Runnable update=()->{
            int count=0;
            for (com.google.android.material.checkbox.MaterialCheckBox check:checks) if (check.isChecked()) count++;
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(count>0);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setText((restore?"Restore":"Apply")+" ("+count+")");
        };
        for (com.google.android.material.checkbox.MaterialCheckBox check:checks)
            check.setOnCheckedChangeListener((v,checked)->update.run());
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v->{
            boolean all=true;
            for (com.google.android.material.checkbox.MaterialCheckBox check:checks) all&=check.isChecked();
            for (com.google.android.material.checkbox.MaterialCheckBox check:checks) check.setChecked(!all);
            update.run();
        });
        update.run();
    }

    private void showOperationLog() {
        if (lastOperationDetail==null) return;
        ScrollView logScroll=new ScrollView(this);
        TextView log=label(lastOperationDetail,13,R.color.hydra_on_surface,false);
        log.setTextIsSelectable(true);
        log.setPadding(dp(20),dp(12),dp(20),dp(12));
        logScroll.addView(log);
        new MaterialAlertDialogBuilder(this).setTitle("Last operation")
                .setView(logScroll).setPositiveButton("Close",null).show();
    }

    private void renderDiscovery(int section) {
        RootController.State state = rootController.state().getValue();
        if (state == null) return;
        LinearLayout actions = panel("Hardware discovery");
        actions.addView(label(isWriteDetail(state.detail) ? state.title : state.detail, 14, R.color.hydra_muted, false));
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
        String stamp="Full scan: "+java.text.DateFormat.getDateTimeInstance()
                .format(new java.util.Date(data.capturedAtMillis));
        if (data.partial)
            stamp+=" • affected settings refreshed; other values cached";
        actions.addView(label(stamp,12,R.color.hydra_muted,false));
        if (section == CPU) { showCpu(data.cpu); showScheduling(data); }
        else if (section == GPU) showGpu(data.gpu);
        else showSystem(data);
    }

    private void metric(LinearLayout body, String name, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));
        TextView key = label(name, 14, R.color.hydra_muted, false);
        TextView val = label(value, 15, R.color.hydra_on_surface, true);
        val.setGravity(Gravity.END);
        row.addView(key, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(val, new LinearLayout.LayoutParams(0, -2, 1.15f));
        body.addView(row);
    }

    private void details(LinearLayout body, List<HardwareSnapshot.Device> devices) {
        LinearLayout raw=vertical();
        String key=selected+":"+String.valueOf(body.getTag());
        boolean expanded=expandedDetails.contains(key);
        raw.setVisibility(expanded?View.VISIBLE:View.GONE);
        if (expanded) populateRawDetails(raw,devices);
        MaterialButton toggle=choice(body,expanded?"Hide raw details ⌃":"Show raw details ⌄",false,()->{});
        toggle.setOnClickListener(v->{
            boolean open=raw.getVisibility()==View.VISIBLE;
            if (!open && raw.getChildCount()==0) populateRawDetails(raw,devices);
            raw.setVisibility(open?View.GONE:View.VISIBLE);
            if (open) expandedDetails.remove(key); else expandedDetails.add(key);
            toggle.setText(open?"Show raw details ⌄":"Hide raw details ⌃");
        });
        body.addView(raw);
    }

    private void populateRawDetails(LinearLayout raw,List<HardwareSnapshot.Device> devices) {
        for (HardwareSnapshot.Device device:devices) {
            TextView path=label(device.path,13,R.color.hydra_primary,true);
            path.setPadding(0,dp(8),0,dp(4));
            raw.addView(path);
            for (Map.Entry<String,String> field:device.fields.entrySet()) {
                TextView line=label(field.getKey()+": "+field.getValue(),13,R.color.hydra_muted,false);
                line.setPadding(0,dp(3),0,dp(3));
                raw.addView(line);
            }
        }
    }

    private void showCpu(List<HardwareSnapshot.Device> devices) {
        if (devices.isEmpty()) {
            card("CPU", "Not exposed", "No matching readable CPU policy.");
            return;
        }
        for (HardwareSnapshot.Device d : devices) {
            String title="CPU / "+basename(d.path);
            List<Object> signature=cardSignature(rootController.state().getValue().snapshot,java.util.Collections.singletonList(d));
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            metric(body, "Cores", d.value("related_cpus"));
            metric(body, "Current", freq(d, "scaling_cur_freq", 1000));
            metric(body, "Configured minimum", freq(d, "scaling_min_freq", 1000));
            metric(body, "Configured maximum", freq(d, "scaling_max_freq", 1000));
            metric(body, "Hardware minimum", freq(d, "cpuinfo_min_freq", 1000));
            metric(body, "Hardware maximum", freq(d, "cpuinfo_max_freq", 1000));
            metric(body, "Governor", d.value("scaling_governor"));
            metric(body, "Driver", d.value("scaling_driver"));
            List<Long> steps = HardwarePresentation.availableCpuSteps(d);
            metric(body, "Listed frequency steps", steps.isEmpty() ? "Unavailable" : String.valueOf(steps.size()));
            if (!steps.isEmpty()) {
                metric(body, "Highest listed step", HardwarePresentation.frequency(
                        String.valueOf(steps.get(steps.size() - 1)), 1000));
            }
            addCpuControls(body, d);
            details(body, java.util.Collections.singletonList(d));
        }
    }

    private void addCpuControls(LinearLayout body, HardwareSnapshot.Device d) {
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        CpuFrequencyChoices min = CpuFrequencyChoices.from(d, CpuLimitTransaction.Limit.MIN);
        CpuFrequencyChoices max = CpuFrequencyChoices.from(d, CpuLimitTransaction.Limit.MAX);
        addFrequencyButton(body, state, min, CpuLimitTransaction.Limit.MIN);
        addFrequencyButton(body, state, max, CpuLimitTransaction.Limit.MAX);
        addGovernorButton(body, state, d);
        addRestoreControls(body, state, d);
        if (min.values.isEmpty() || max.values.isEmpty())
            body.addView(label("Some limits cannot be edited: a valid frequency table and current listed value are required.",
                    13, R.color.hydra_muted, false));
    }

    private void addRestoreControls(LinearLayout body, RootController.State state, HardwareSnapshot.Device d) {
        String prefix = "/sys/devices/system/cpu/cpufreq/policy";
        if (!d.path.startsWith(prefix)) return;
        String suffix = d.path.substring(prefix.length());
        if (!suffix.matches("0|[1-9][0-9]*")) return;
        final int policy;
        try { policy = Integer.parseInt(suffix); } catch (NumberFormatException e) { return; }
        boolean headingAdded = false;
        for (CpuRestoreHistory.Field field : CpuRestoreHistory.Field.values()) {
            CpuRestoreHistory.Entry entry = rootController.originalCpuValue(policy, field);
            if (entry == null) continue;
            if (!headingAdded) {
                TextView heading = label("Restore original values", 14, R.color.hydra_primary, true);
                heading.setPadding(0, dp(10), 0, dp(4));
                body.addView(heading);
                headingAdded = true;
            }
            String node = field == CpuRestoreHistory.Field.MIN ? "scaling_min_freq" :
                    field == CpuRestoreHistory.Field.MAX ? "scaling_max_freq" : "scaling_governor";
            String name = field == CpuRestoreHistory.Field.MIN ? "Minimum" :
                    field == CpuRestoreHistory.Field.MAX ? "Maximum" : "Governor";
            String original = field == CpuRestoreHistory.Field.GOVERNOR ? entry.original :
                    HardwarePresentation.frequency(entry.original, 1000);
            String actual = d.value(node);
            boolean allowed = entry.canRestore(actual);
            boolean supported = false;
            if (field == CpuRestoreHistory.Field.GOVERNOR) {
                supported = CpuGovernorTransaction.available(d.value("scaling_available_governors")).contains(entry.original);
            } else {
                CpuFrequencyChoices choices = CpuFrequencyChoices.from(d,
                        field == CpuRestoreHistory.Field.MIN ? CpuLimitTransaction.Limit.MIN : CpuLimitTransaction.Limit.MAX);
                try { supported = choices.values.contains(Long.parseLong(entry.original)); }
                catch (NumberFormatException ignored) {}
            }
            MaterialButton restore = choice(body, "Restore " + name + "  •  " + original, false, () -> {
                HardwareSnapshot dialogSnapshot=currentSnapshot();
                if (dialogSnapshot==null) return;
                new MaterialAlertDialogBuilder(this)
                            .setTitle("Restore " + name.toLowerCase(java.util.Locale.ROOT) + "?")
                            .setMessage("Policy " + policy + " will be restored to " + original
                                    + ". Only this setting will be written; other settings are not automatically reset.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Restore", (dialog, which) -> {
                                if (!rootController.restoreCpuValue(dialogSnapshot, policy, field, entry))
                                    Toast.makeText(this, "State changed. Scan and check the current value.", Toast.LENGTH_SHORT).show();
                            }).show();
            });
            restore.setEnabled(state.connected && !state.busy && allowed && supported);
            if (!allowed || !supported) {
                String reason = entry.uncertain ? "Previous write outcome or value ownership uncertain; restoration is blocked." :
                        entry.original.equals(actual) ? "Original value is already active." :
                        !allowed ? "Value differs from the last verified HYDRA write; restore blocked." :
                        "Original is outside the current valid choices. Adjust the other limit first if needed.";
                body.addView(label(reason, 13, R.color.hydra_muted, false));
            }
        }
        if (headingAdded)
            body.addView(label("Originals are kept in memory for this app session only.", 12, R.color.hydra_muted, false));
    }

    private void addGovernorButton(LinearLayout body, RootController.State state, HardwareSnapshot.Device d) {
        String current = d.value("scaling_governor");
        List<String> choices = CpuGovernorTransaction.available(d.value("scaling_available_governors"));
        String prefix = "/sys/devices/system/cpu/cpufreq/policy";
        int policy = -1;
        if (d.path.startsWith(prefix)) {
            String suffix = d.path.substring(prefix.length());
            if (suffix.matches("0|[1-9][0-9]*")) {
                try { policy = Integer.parseInt(suffix); } catch (NumberFormatException ignored) {}
            }
        }
        final int policyId = policy;
        MaterialButton button = choice(body, "Governor  •  " + current, false,
                () -> selectGovernor(currentSnapshot(), policyId, current, choices));
        bindPending(button,d.path+"/scaling_governor");
        button.setEnabled(state.connected && !state.busy && policyId >= 0 &&
                choices.contains(current) && choices.size() > 1);
    }

    private void selectGovernor(HardwareSnapshot snapshot, int policy, String current, List<String> choices) {
        String[] options = choices.toArray(new String[0]);
        int currentIndex = choices.indexOf(current);
        if (currentIndex < 0) return;
        final int[] selectedIndex = {currentIndex};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Policy " + policy + " — Governor")
                .setSingleChoiceItems(options, currentIndex, (d, which) -> {
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(which != currentIndex);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    String requested = choices.get(selectedIndex[0]);
                    if (requested.equals(current)) return;
                    if (!stageOrApply(snapshot,GovernorTunableTransaction.ROOT+"policy"+policy+"/scaling_governor",current,requested,(c,fresh)->c.applyCpuGovernor(fresh,policy,current,requested)))
                        Toast.makeText(this, "State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT).show();
                })
                .create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void addFrequencyButton(LinearLayout body, RootController.State state,
            CpuFrequencyChoices choices, CpuLimitTransaction.Limit limit) {
        String name = limit == CpuLimitTransaction.Limit.MIN ? "Minimum frequency" : "Maximum frequency";
        String current = HardwarePresentation.frequency(Long.toString(choices.current), 1000);
        MaterialButton button = choice(body, name + "  •  " + current, false,
                () -> selectFrequency(currentSnapshot(), choices, limit, name));
        bindPending(button,GovernorTunableTransaction.ROOT+"policy"+choices.policy+(limit==CpuLimitTransaction.Limit.MIN?"/scaling_min_freq":"/scaling_max_freq"));
        button.setEnabled(state.connected && !state.busy && choices.values.size() > 1);
    }

    private void selectFrequency(HardwareSnapshot snapshot, CpuFrequencyChoices choices,
            CpuLimitTransaction.Limit limit, String name) {
        String[] options = new String[choices.values.size()];
        for (int i = 0; i < options.length; i++)
            options[i] = HardwarePresentation.frequency(Long.toString(choices.values.get(i)), 1000);
        int currentIndex = choices.values.indexOf(choices.current);
        if (currentIndex < 0) return;
        final int[] selectedIndex = {currentIndex};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Policy " + choices.policy + " — " + name)
                .setSingleChoiceItems(options, currentIndex, (d, which) -> {
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(which != currentIndex);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    long requested = choices.values.get(selectedIndex[0]);
                    if (requested == choices.current) return;
                    boolean accepted = stageOrApply(snapshot,GovernorTunableTransaction.ROOT+"policy"+choices.policy+(limit==CpuLimitTransaction.Limit.MIN?"/scaling_min_freq":"/scaling_max_freq"),Long.toString(choices.current),Long.toString(requested),(c,fresh)->c.applyCpuLimit(fresh,choices.policy,limit,choices.current,requested));
                    if (!accepted) Toast.makeText(this, "State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT).show();
                })
                .create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void showGpu(List<HardwareSnapshot.Device> devices) {
        if (devices.isEmpty()) {
            card("GPU", "Not exposed", "No matching readable GPU interface.");
            return;
        }
        for (Map.Entry<String, List<HardwareSnapshot.Device>> group :
                HardwarePresentation.group(devices, "/devfreq").entrySet()) {
            List<HardwareSnapshot.Device> list = group.getValue();
            boolean bandwidth = false;
            for (HardwareSnapshot.Device d : list) {
                if (HardwarePresentation.isGpuBandwidthMonitor(d)) bandwidth = true;
            }
            if (bandwidth) {
                String title="GPU bandwidth / "+basename(group.getKey());
                List<Object> signature=cardSignature(rootController.state().getValue().snapshot,list);
                if (reuseCard(title,signature)) continue;
                LinearLayout body=boundPanel(title,signature);
                body.addView(label("Auxiliary bandwidth monitor, not a GPU core clock controller.", 14, R.color.hydra_muted, false));
                details(body, list);
                continue;
            }
            HardwareSnapshot.Device kgsl = null, devfreq = null;
            for (HardwareSnapshot.Device d : list) {
                if ("kgsl".equals(d.value("interface"))) kgsl = d;
                else devfreq = d;
            }
            String title=kgsl!=null?"GPU / Qualcomm KGSL":"GPU / "+basename(group.getKey());
            List<Object> signature=cardSignature(rootController.state().getValue().snapshot,list);
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            if (kgsl != null) {
                metric(body, "Current", freq(kgsl, "gpuclk", 1000000));
                metric(body, "KGSL reported maximum", freq(kgsl, "max_gpuclk", 1000000));
                metric(body, "Thermal power level", kgsl.value("thermal_pwrlevel"));
                metric(body, "Maximum power level", kgsl.value("max_pwrlevel"));
                metric(body, "Minimum power level", kgsl.value("min_pwrlevel"));
                metric(body, "Throttling (raw)", kgsl.value("throttling"));
                metric(body, "Temperature (raw)", kgsl.value("temp"));
                metric(body, "KGSL minimum", freq(kgsl, "min_gpuclk", 1000000));
                String available = HardwarePresentation.frequencyList(kgsl.value("gpu_available_frequencies"), 1000000);
                body.addView(label("Available frequencies: " + available, 13, R.color.hydra_muted, false));
            }
            if (devfreq != null) {
                metric(body, "Governor", devfreq.value("governor"));
                // Linux devfreq normally uses Hz, but vendor nodes remain raw until validated.
                if (kgsl != null) {
                    metric(body, "Devfreq minimum", freq(devfreq, "min_freq", 1000000));
                    metric(body, "Devfreq maximum", freq(devfreq, "max_freq", 1000000));
                    if (GpuLimitTransaction.PATH.equals(devfreq.path)) {
                        GpuLimitTransaction.Capabilities capability = GpuLimitTransaction.inspect(devfreq);
                        metric(body, "GPU tuning compatibility", capability.supported() ? "Supported table" : "Read-only");
                        metric(body, "Minimum node access", accessLabel(devfreq, "min_freq_writable"));
                        metric(body, "Maximum node access", accessLabel(devfreq, "max_freq_writable"));
                        metric(body, "Listed frequency steps", String.valueOf(capability.steps.size()));
                        long ceiling = GpuLimitTransaction.reportedCeiling(kgsl, capability);
                        if (!capability.steps.isEmpty())
                            metric(body, "Highest listed frequency", HardwarePresentation.frequency(
                                    Long.toString(capability.steps.get(capability.steps.size() - 1)), 1000000));
                        if (ceiling > 0)
                            body.addView(label("KGSL reports a maximum below the highest listed frequency. Higher requests may be constrained; this is not proof of overheating.",
                                    13, R.color.hydra_muted, false));
                        addGpuFrequencyControls(body, capability, ceiling);
                        addGpuGovernorControl(body, devfreq);
                        addGpuRestoreControls(body, devfreq, ceiling);
                    }
                } else {
                    metric(body, "Current (raw)", devfreq.value("cur_freq"));
                    metric(body, "Minimum (raw)", devfreq.value("min_freq"));
                    metric(body, "Maximum (raw)", devfreq.value("max_freq"));
                }
            }
            details(body, list);
        }
    }

    private void addGpuRestoreControls(LinearLayout body, HardwareSnapshot.Device device, long ceiling) {
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        boolean headingAdded = false;
        for (CpuRestoreHistory.Field field : CpuRestoreHistory.Field.values()) {
            CpuRestoreHistory.Entry entry = rootController.originalGpuValue(field);
            if (entry == null) continue;
            if (!headingAdded) {
                TextView heading = label("Restore original values", 14, R.color.hydra_primary, true);
                heading.setPadding(0, dp(10), 0, dp(4));
                body.addView(heading);
                headingAdded = true;
            }
            String name = field == CpuRestoreHistory.Field.MIN ? "Minimum" :
                    field == CpuRestoreHistory.Field.MAX ? "Maximum" : "Governor";
            String original = field == CpuRestoreHistory.Field.GOVERNOR ? entry.original :
                    HardwarePresentation.frequency(entry.original, 1000000);
            boolean above = false;
            if (field != CpuRestoreHistory.Field.GOVERNOR && ceiling > 0) {
                try { above = Long.parseLong(entry.original) > ceiling; }
                catch (NumberFormatException ignored) {}
            }
            final boolean aboveCeiling = above;
            boolean allowed = GpuRestoreHistory.eligible(device, field, entry);
            MaterialButton restore = choice(body, "Restore " + name + "  •  " + original, false, () -> {
                HardwareSnapshot dialogSnapshot=currentSnapshot();
                if (dialogSnapshot==null) return;
                String message = "Restore the original GPU " + name.toLowerCase(java.util.Locale.ROOT)
                        + " to " + original + "? Only this setting will be written.";
                if (aboveCeiling) message += "\n\nThis is above the reported KGSL maximum. The request may "
                        + "remain ineffective now and take effect later if constraints change. "
                        + "HYDRA will not modify thermal or power-level controls.";
                new MaterialAlertDialogBuilder(this)
                        .setTitle(aboveCeiling ? "Restore above reported KGSL maximum?" : "Restore " + name + "?")
                        .setMessage(message)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(aboveCeiling ? "Restore anyway" : "Restore", (dialog, which) -> {
                            if (!rootController.restoreGpuValue(dialogSnapshot, field, entry))
                                Toast.makeText(this, "State changed. Scan and check the current value.", Toast.LENGTH_SHORT).show();
                        }).show();
            });
            restore.setEnabled(state.connected && !state.busy && allowed);
            if (!allowed) {
                String actual = device.value(GpuRestoreHistory.node(field));
                String reason = entry.uncertain ? "Previous write outcome or value ownership uncertain; restoration is blocked." :
                        entry.original.equals(actual) ? "Original value is already active." :
                        !entry.canRestore(actual) ? "Current value differs from the last verified HYDRA write." :
                        "Original value is not currently available or the node is not writable. Check the other limit.";
                body.addView(label(reason, 13, R.color.hydra_muted, false));
            } else if (aboveCeiling) {
                body.addView(label("Original frequency is above the reported KGSL maximum.",
                        13, R.color.hydra_muted, false));
            }
        }
        if (headingAdded)
            body.addView(label("Originals are kept in memory for this app session only.", 12, R.color.hydra_muted, false));
    }

    private void addGpuGovernorControl(LinearLayout body, HardwareSnapshot.Device device) {
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        List<String> governors = GpuGovernorTransaction.choices(device);
        String current = device.value("governor");
        metric(body, "Governor node access", accessLabel(device, "governor_writable"));
        metric(body, "Available governors", governors.isEmpty() ? "Unavailable" : String.valueOf(governors.size()));
        MaterialButton button = choice(body, "Governor  •  " + current, false,
                () -> selectGpuGovernor(currentSnapshot(), current, governors));
        bindPending(button,GpuLimitTransaction.PATH+"/governor");
        button.setEnabled(state.connected && !state.busy && GpuGovernorTransaction.canEdit(device));
        String reason = governors.isEmpty() || !governors.contains(current)
                ? "No valid governor list or current governor."
                : governors.size() == 1 ? "Only one GPU governor is exposed by this kernel."
                : !"yes".equals(device.value("governor_writable")) ? "GPU governor node is not writable." : null;
        if (reason != null) body.addView(label(reason, 13, R.color.hydra_muted, false));
    }

    private void selectGpuGovernor(HardwareSnapshot snapshot, String current, List<String> choices) {
        int currentIndex = choices.indexOf(current);
        if (currentIndex < 0 || choices.size() < 2) return;
        final int[] selectedIndex = {currentIndex};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("GPU — Governor")
                .setSingleChoiceItems(choices.toArray(new String[0]), currentIndex, (d, which) -> {
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(which != currentIndex);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    String requested = choices.get(selectedIndex[0]);
                    if (requested.equals(current)) return;
                    if (!stageOrApply(snapshot,GpuLimitTransaction.PATH+"/governor",current,requested,(c,fresh)->c.applyGpuGovernor(fresh,current,requested)))
                        Toast.makeText(this, "State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT).show();
                }).create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void addGpuFrequencyControls(LinearLayout body, GpuLimitTransaction.Capabilities caps, long ceiling) {
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        for (GpuLimitTransaction.Limit limit : GpuLimitTransaction.Limit.values()) {
            long current = limit == GpuLimitTransaction.Limit.MIN ? caps.min : caps.max;
            String name = limit == GpuLimitTransaction.Limit.MIN ? "Minimum frequency" : "Maximum frequency";
            String display = current > 0 ? HardwarePresentation.frequency(Long.toString(current), 1000000) : "Unavailable";
            MaterialButton button = choice(body, name + "  •  " + display, false,
                    () -> selectGpuFrequency(currentSnapshot(), caps, limit, name, ceiling));
        bindPending(button,GpuLimitTransaction.PATH+(limit==GpuLimitTransaction.Limit.MIN?"/min_freq":"/max_freq"));
            button.setEnabled(state.connected && !state.busy && caps.canEdit(limit));
        }
        if (!caps.supported())
            body.addView(label("GPU tuning requires both current limits to be valid listed frequencies.",
                    13, R.color.hydra_muted, false));
        else if (!caps.minWritable || !caps.maxWritable)
            body.addView(label("A GPU limit node is not writable. HYDRA does not change node permissions.",
                    13, R.color.hydra_muted, false));
    }

    private void selectGpuFrequency(HardwareSnapshot snapshot, GpuLimitTransaction.Capabilities caps,
            GpuLimitTransaction.Limit limit, String name, long ceiling) {
        List<Long> choices = caps.choices(limit);
        long current = limit == GpuLimitTransaction.Limit.MIN ? caps.min : caps.max;
        int currentIndex = choices.indexOf(current);
        if (currentIndex < 0 || !caps.canEdit(limit)) return;
        String[] options = new String[choices.size()];
        for (int i = 0; i < options.length; i++)
            options[i] = HardwarePresentation.frequency(Long.toString(choices.get(i)), 1000000)
                    + (ceiling > 0 && choices.get(i) > ceiling ? " • Above KGSL max" : "");
        final int[] selectedIndex = {currentIndex};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("GPU — " + name)
                .setSingleChoiceItems(options, currentIndex, (d, which) -> {
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(which != currentIndex);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    long requested = choices.get(selectedIndex[0]);
                    if (requested == current) return;
                    if (ceiling > 0 && requested > ceiling) {
                        new MaterialAlertDialogBuilder(this)
                                .setTitle("Above reported KGSL maximum")
                                .setMessage("This frequency is listed but may be limited by kernel or vendor policy. "
                                        + "An accepted request might remain ineffective now and take effect later if the constraint changes. "
                                        + "HYDRA will not modify thermal or power-level controls.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton(applyLabel(), (confirm, button) ->
                                        submitGpuFrequency(snapshot, limit, current, requested))
                                .show();
                    } else submitGpuFrequency(snapshot, limit, current, requested);
                })
                .create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void submitGpuFrequency(HardwareSnapshot snapshot, GpuLimitTransaction.Limit limit,
            long current, long requested) {
        if (rootController.isStaging() && !RootController.batchGpuFrequencyAllowed(snapshot,requested)) {
            Toast.makeText(this,"Above-ceiling GPU changes must be applied individually.",Toast.LENGTH_SHORT).show();
            return;
        }
        boolean staging=rootController.isStaging();
        if (!stageOrApply(snapshot,GpuLimitTransaction.PATH+(limit==GpuLimitTransaction.Limit.MIN?"/min_freq":"/max_freq"),Long.toString(current),Long.toString(requested),(c,fresh)->(!staging || RootController.batchGpuFrequencyAllowed(fresh,requested)) && c.applyGpuLimit(fresh,limit,current,requested)))
            Toast.makeText(this, "State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT).show();
    }

    private String accessLabel(HardwareSnapshot.Device d, String key) {
        String value = d.value(key);
        return "yes".equals(value) ? "Writable probe passed" :
                "no".equals(value) ? "Not writable" : "Unavailable";
    }

    private void showScheduling(HardwareSnapshot data) {
        LinearLayout summary = panel("CPU scheduling");
        summary.addView(label("Manual cpuset and utilization clamp controls for supported leaf groups. Selected per-policy WALT controls are available; other scheduler settings remain read-only. "
                + "Configured and effective CPU lists can differ. Missing nodes stay unavailable.",
                13, R.color.hydra_muted, false));
        metric(summary, "Discovered interfaces", Integer.toString(data.scheduling.size()));
        if (data.scheduling.isEmpty()) {
            metric(summary, "Status", "No matching readable interfaces");
            return;
        }
        for (HardwareSnapshot.Device d : data.scheduling) {
            String title;
            if ("/sys/devices/system/cpu".equals(d.path)) title = "CPU topology";
            else if (d.path.startsWith("/proc/sys/")) title = "Scheduler / " + basename(d.path);
            else if (d.path.startsWith("/sys/devices/system/cpu/cpufreq/")) {
                String parent = d.path.substring(0, d.path.lastIndexOf('/'));
                title = "Governor / " + basename(parent) + " / " + basename(d.path);
            } else if (d.path.equals("/dev/cpuset") || d.path.startsWith("/dev/cpuset/"))
                title = "Cpuset / " + basename(d.path);
            else if (d.path.equals("/dev/cpuctl") || d.path.startsWith("/dev/cpuctl/"))
                title = "Uclamp / " + basename(d.path);
            else if (d.path.equals("/dev/stune") || d.path.startsWith("/dev/stune/"))
                title = "SchedTune / " + basename(d.path);
            else title = "Control group / " + d.path;
            List<Object> signature=cardSignature(data,java.util.Collections.singletonList(d));
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            body.addView(label(d.path, 12, R.color.hydra_muted, false));
            for (Map.Entry<String, String> field : d.fields.entrySet()) {
                String key = field.getKey(), value = field.getValue();
                boolean cpuMask = key.equals("possible") || key.equals("present") || key.equals("online")
                        || key.equals("offline") || key.equals("cpus") || key.equals("cpuset.cpus")
                        || key.equals("effective_cpus") || key.equals("cpuset.effective_cpus")
                        || key.equals("cpuset.cpus.effective");
                metric(body, key, cpuMask ? SchedulingPresentation.cpuSummary(value) : value);
            }
            if (CpusetTransaction.supported(d.path)) addCpusetControl(body,data,d);
            if (UclampTransaction.supported(d.path)) addUclampControls(body,data,d);
            if (GovernorTunableTransaction.supported(d.path)) addGovernorTunableControls(body,data,d);
            addSchedulingRestoreControls(body,data,d);
        }
    }

    private void addSchedulingRestoreControls(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device d) {
        RootController.State state=rootController.state().getValue();
        boolean headingAdded=false;
        for (SchedulingRestoreHistory.Field field:SchedulingRestoreHistory.Field.values()) {
            if (!SchedulingRestoreHistory.supported(d.path,field)) continue;
            CpuRestoreHistory.Entry entry=rootController.originalSchedulingValue(d.path,field);
            if (entry==null) continue;
            if (!headingAdded) {
                TextView heading=label("Restore original values",14,R.color.hydra_primary,true);
                heading.setPadding(0,dp(10),0,dp(4));
                body.addView(heading);
                headingAdded=true;
            }
            String name;
            switch(field) {
                case CPUSET: name="Allowed CPUs"; break;
                case UCLAMP_MIN: name="Minimum utilization"; break;
                case UCLAMP_MAX: name="Maximum utilization"; break;
                case HISPEED_FREQ: name="Hispeed frequency"; break;
                case HISPEED_LOAD: name="Hispeed load"; break;
                case UP_RATE: name="Up rate limit"; break;
                default: name="Down rate limit"; break;
            }
            String original=field.clamp!=null?UclampTransaction.display(field.clamp,entry.original)
                    :field.walt!=null?GovernorTunableTransaction.display(field.walt,entry.original):entry.original;
            boolean eligible=SchedulingRestoreHistory.eligible(snapshot,d,field,entry);
            MaterialButton restore=choice(body,"Restore "+name+"  •  "+original,false,() -> {
                HardwareSnapshot dialogSnapshot=currentSnapshot();
                if (dialogSnapshot==null) return;
                new MaterialAlertDialogBuilder(this)
                            .setTitle("Restore "+name+"?")
                            .setMessage(d.path+"/"+field.node+"\nRestore to "+original
                                    +"? This affects tasks in the group or CPU policy.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton("Restore",(dialog,which)->{
                                if (!rootController.restoreSchedulingValue(dialogSnapshot,d.path,field,entry))
                                    Toast.makeText(this,"State changed. Scan and check the current value.",Toast.LENGTH_SHORT).show();
                            }).show();
            });
            restore.setEnabled(state!=null && state.connected && !state.busy && state.snapshot==snapshot && eligible);
            if (!eligible) {
                String reason=entry.uncertain?"Previous write or value ownership uncertain; restoration blocked."
                        :!entry.canRestore(SchedulingRestoreHistory.current(d,field))
                        ?"Current value differs from the last verified HYDRA write."
                        :"Original value is incompatible with the current topology, clamp boundary, governor or node access.";
                body.addView(label(reason,13,R.color.hydra_muted,false));
            }
        }
        if (headingAdded) body.addView(label("Originals are kept in memory for this app session only.",
                12,R.color.hydra_muted,false));
    }

    private void addGovernorTunableControls(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device d) {
        RootController.State state=rootController.state().getValue();
        for (GovernorTunableTransaction.Setting setting:GovernorTunableTransaction.Setting.values()) {
            if (!d.fields.containsKey(setting.node)) continue;
            String expected=d.value(setting.node);
            List<String> choices=GovernorTunableTransaction.choices(snapshot,d,setting);
            String name;
            switch(setting) {
                case HISPEED_FREQ: name="Hispeed frequency"; break;
                case HISPEED_LOAD: name="Hispeed load"; break;
                case UP_RATE: name="Up rate limit"; break;
                default: name="Down rate limit"; break;
            }
            MaterialButton edit=choice(body,name+"  •  "+GovernorTunableTransaction.display(setting,expected),false,
                    () -> selectGovernorTunable(currentSnapshot(),d.path,setting,name,expected,choices));
        bindPending(edit,d.path+"/"+setting.node);
            edit.setEnabled(state!=null && state.connected && !state.busy && state.snapshot==snapshot
                    && choices.size()>1 && choices.contains(expected));
        }
        body.addView(label("Manual WALT tuning. Values and behavior depend on the kernel. "
                +"Benchmark changes before keeping them.",
                13,R.color.hydra_muted,false));
    }

    private void selectGovernorTunable(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,
            String name,String expected,List<String> choices) {
        int index=choices.indexOf(expected);
        if (index<0 || choices.size()<2) return;
        String[] options=new String[choices.size()];
        for (int i=0;i<options.length;i++) options[i]=GovernorTunableTransaction.display(setting,choices.get(i));
        final int[] selected={index};
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(basename(GovernorTunableTransaction.policyPath(path))+" — "+name)
                .setSingleChoiceItems(options,index,(d,which)->{
                    selected[0]=which;
                    ((androidx.appcompat.app.AlertDialog)d).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(which!=index);
                })
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Continue",(d,which)->{
                    String requested=choices.get(selected[0]);
                    if (expected.equals(requested)) return;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("Apply WALT tunable?")
                            .setMessage(path+"/"+setting.node+"\n"+GovernorTunableTransaction.display(setting,expected)
                                    +" → "+GovernorTunableTransaction.display(setting,requested)
                                    +"\nThis may change responsiveness or power use. Some kernels share governor state.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton(applyLabel(),(confirm,button)->{
                                if (!stageOrApply(snapshot,path+"/"+setting.node,expected,requested,(c,fresh)->c.applyGovernorTunable(fresh,path,setting,expected,requested)))
                                    Toast.makeText(this,"State changed. Scan and reopen.",Toast.LENGTH_SHORT).show();
                            }).show();
                }).create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        if (dialog.getListView()!=null) dialog.getListView().setSelection(index);
    }

    private void addUclampControls(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device group) {
        RootController.State state=rootController.state().getValue();
        for (UclampTransaction.Setting setting:UclampTransaction.Setting.values()) {
            UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN
                    ? UclampTransaction.Setting.MAX : UclampTransaction.Setting.MIN;
            String expected=UclampTransaction.normalize(setting,group.value(setting.node));
            String companion=UclampTransaction.normalize(other,group.value(other.node));
            List<String> choices=UclampTransaction.choices(group,setting);
            String name=setting==UclampTransaction.Setting.MIN?"Minimum utilization":"Maximum utilization";
            MaterialButton edit=choice(body,name+"  •  "+UclampTransaction.display(setting,expected),false,
                    () -> selectUclamp(currentSnapshot(),group.path,setting,name,expected,companion,choices));
        bindPending(edit,group.path+"/"+setting.node);
            edit.setEnabled(state!=null && state.connected && !state.busy && state.snapshot==snapshot
                    && choices.size()>1 && choices.contains(expected));
        }
        body.addView(label("Group-wide scheduling hints, not actual CPU usage or hard frequency limits. "
                +"Parent clamps and kernel policy can constrain the effective result.",
                13,R.color.hydra_muted,false));
    }

    private void selectUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String name,String expected,String companion,List<String> choices) {
        int index=choices.indexOf(expected);
        if (index<0 || choices.size()<2) return;
        String[] options=new String[choices.size()];
        for (int i=0;i<options.length;i++) options[i]=UclampTransaction.display(setting,choices.get(i));
        final int[] selected={index};
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(basename(path)+" — "+name)
                .setSingleChoiceItems(options,index,(d,which)->{
                    selected[0]=which;
                    ((androidx.appcompat.app.AlertDialog)d).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(which!=index);
                })
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Continue",(d,which)->{
                    String requested=choices.get(selected[0]);
                    if (!UclampTransaction.permits(setting,expected,companion,requested) || expected.equals(requested)) return;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("Apply utilization clamp?")
                            .setMessage(path+"/"+setting.node+"\n"+UclampTransaction.display(setting,expected)
                                    +" → "+UclampTransaction.display(setting,requested)
                                    +"\nThis affects tasks in the group and may change responsiveness or power use.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton(applyLabel(),(confirm,button)->{
                                if (!stageOrApply(snapshot,path+"/"+setting.node,expected,requested,(c,fresh)->c.applyUclamp(fresh,path,setting,expected,companion,requested)))
                                    Toast.makeText(this,"State changed. Scan and reopen.",Toast.LENGTH_SHORT).show();
                            }).show();
                }).create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        if (dialog.getListView()!=null) dialog.getListView().setSelection(index);
    }

    private void addCpusetControl(LinearLayout body, HardwareSnapshot snapshot, HardwareSnapshot.Device group) {
        List<Integer> allowed = CpusetTransaction.allowed(snapshot,group);
        String expected = CpusetTransaction.normalize(group.value("cpus"));
        RootController.State state = rootController.state().getValue();
        MaterialButton edit = choice(body,"Edit allowed CPUs",false,
                () -> selectCpuset(currentSnapshot(),group.path,expected,allowed));
        bindPending(edit,group.path+"/cpus");
        edit.setEnabled(state != null && state.connected && !state.busy && state.snapshot == snapshot
                && !allowed.isEmpty());
        if (allowed.isEmpty()) body.addView(label("Protected: requires writable leaf group, complete topology and matching effective mask.",
                13,R.color.hydra_muted,false));
        else body.addView(label("Manual group-wide change. Android or vendor services may overwrite it.",
                13,R.color.hydra_muted,false));
    }

    private void selectCpuset(HardwareSnapshot snapshot,String path,String expected,List<Integer> allowed) {
        if (allowed.isEmpty()) return;
        List<Integer> original = SchedulingPresentation.cpuList(expected);
        String[] names = new String[allowed.size()];
        boolean[] selected = new boolean[allowed.size()];
        for (int i=0;i<allowed.size();i++) {
            names[i] = "CPU " + allowed.get(i);
            selected[i] = original.contains(allowed.get(i));
        }
        java.util.function.Supplier<String> mask = () -> {
            java.util.ArrayList<Integer> values = new java.util.ArrayList<>();
            for (int i=0;i<allowed.size();i++) if (selected[i]) values.add(allowed.get(i));
            return CpusetTransaction.canonical(values);
        };
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(basename(path) + " — Allowed CPUs")
                .setMultiChoiceItems(names,selected,(d,which,checked) -> {
                    selected[which] = checked;
                    String requested = mask.get();
                    ((androidx.appcompat.app.AlertDialog)d).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(!expected.equals(requested) && CpusetTransaction.permits(path,allowed,requested));
                })
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Continue",(d,which) -> {
                    String requested = mask.get();
                    if (expected.equals(requested) || !CpusetTransaction.permits(path,allowed,requested)) return;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("Apply CPU mask?")
                            .setMessage(path + "/cpus\n" + expected + " → " + requested
                                    + "\nThis affects every task in this group and may change responsiveness. "
                                    + "Restore is available after a verified change, if the original remains compatible.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton(applyLabel(),(confirm,button) -> {
                                if (!stageOrApply(snapshot,path+"/cpus",expected,requested,(c,fresh)->c.applyCpuset(fresh,path,expected,requested)))
                                    Toast.makeText(this,"State changed. Scan and reopen.",Toast.LENGTH_SHORT).show();
                            }).show();
                }).create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void showSystem(HardwareSnapshot data) {
        if (data.memory.isEmpty()) card("Memory", "Not exposed", "No matching readable memory interface.");
        for (HardwareSnapshot.Device d : data.memory) {
            String title="/proc/meminfo".equals(d.path)?"Memory & swap":
                    "/proc/sys/vm".equals(d.path)?"Virtual memory":
                    "/proc/swaps".equals(d.path)?"Active swap devices":
                    ZramTransaction.validPath(d.path)?"ZRAM / "+basename(d.path):"Memory / "+basename(d.path);
            List<Object> signature=cardSignature(data,java.util.Collections.singletonList(d));
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            if ("/proc/meminfo".equals(d.path)) {
                metric(body, "Total RAM", HardwarePresentation.memoryKiB(d.value("MemTotal")));
                metric(body, "Available RAM", HardwarePresentation.memoryKiB(d.value("MemAvailable")));
                metric(body, "Total swap", HardwarePresentation.memoryKiB(d.value("SwapTotal")));
                metric(body, "Free swap", HardwarePresentation.memoryKiB(d.value("SwapFree")));
            } else if ("/proc/sys/vm".equals(d.path)) {
                metric(body, "Swappiness", d.value("swappiness"));
                metric(body, "Dirty ratio", percent(d.value("dirty_ratio")));
                metric(body, "Dirty background ratio", percent(d.value("dirty_background_ratio")));
                metric(body, "Dirty bytes", d.value("dirty_bytes"));
                metric(body, "Dirty background bytes", d.value("dirty_background_bytes"));
                systemCompatibility(body, d, "Swappiness", SystemTuningTransaction.Setting.SWAPPINESS);
                systemCompatibility(body, d, "Dirty ratio", SystemTuningTransaction.Setting.DIRTY_RATIO);
                systemCompatibility(body, d, "Dirty background ratio", SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO);
                addMemoryControl(body, data, d, "Swappiness", SystemTuningTransaction.Setting.SWAPPINESS, "");
                addMemoryControl(body, data, d, "Dirty ratio", SystemTuningTransaction.Setting.DIRTY_RATIO, "%");
                addMemoryControl(body, data, d, "Dirty background ratio", SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO, "%");
                addSystemRestoreControls(body, data, d, false);
                body.addView(label("Dirty ratios require percentage mode (both byte limits zero) and background below foreground.",
                        13, R.color.hydra_muted, false));
            } else if ("/proc/swaps".equals(d.path)) {
                String table = ZramTransaction.swapTable(data);
                body.addView(label(table == null ? "Swap status unavailable." : table,
                        13, R.color.hydra_muted, false));
            } else if (ZramTransaction.validPath(d.path)) {
                showZram(body, data, d);
            } else {
            }
            details(body, java.util.Collections.singletonList(d));
        }
        if (data.storage.isEmpty()) card("Storage", "Not exposed", "No matching readable block devices.");
        for (Map.Entry<String, List<HardwareSnapshot.Device>> group :
                HardwarePresentation.group(data.storage, "/queue").entrySet()) {
            String title="Storage / "+basename(group.getKey());
            List<Object> signature=cardSignature(data,group.getValue());
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            for (HardwareSnapshot.Device d : group.getValue()) {
                if (!d.path.endsWith("/queue")) continue;
                metric(body, "Schedulers", d.value("scheduler"));
                String readAhead = d.value("read_ahead_kb");
                metric(body, "Read-ahead", "Unavailable".equals(readAhead) ? readAhead : readAhead + " KiB");
                metric(body, "Rotational", d.value("rotational"));
                SystemTuningTransaction.Scheduler scheduler = SystemTuningTransaction.scheduler(d.value("scheduler"));
                metric(body, "Active scheduler", scheduler.current == null ? "Unavailable" : scheduler.current);
                systemCompatibility(body, d, "Scheduler", SystemTuningTransaction.Setting.SCHEDULER);
                systemCompatibility(body, d, "Read-ahead", SystemTuningTransaction.Setting.READ_AHEAD);
                if (!SystemTuningTransaction.supportedQueue(d.path))
                    body.addView(label("This block device type remains read-only.", 13, R.color.hydra_muted, false));
                else {
                    addStorageControl(body, data, d, "I/O scheduler", SystemTuningTransaction.Setting.SCHEDULER, "");
                    addStorageControl(body, data, d, "Read-ahead", SystemTuningTransaction.Setting.READ_AHEAD, " KiB");
                    addSystemRestoreControls(body, data, d, true);
                    body.addView(label("Changes apply only to this queue.",
                            13, R.color.hydra_muted, false));
                }
            }
            details(body, group.getValue());
        }
    }

    private void showZram(LinearLayout body, HardwareSnapshot snapshot, HardwareSnapshot.Device device) {
        ZramTransaction.SwapState swap = ZramTransaction.swapState(device.path, ZramTransaction.swapTable(snapshot));
        String size = device.value("disksize");
        String init = device.value("initstate");
        String algorithm = ZramTransaction.current(device, ZramTransaction.Setting.ALGORITHM);
        metric(body, "Swap state", swap == ZramTransaction.SwapState.ACTIVE ? "Active" :
                swap == ZramTransaction.SwapState.INACTIVE ? "Inactive" : "Unknown");
        metric(body, "Disk size", HardwarePresentation.bytes(size));
        metric(body, "Initialization", "1".equals(init) ? "Initialized" :
                "0".equals(init) ? "Uninitialized" : "Unknown");
        metric(body, "Current compression", algorithm == null ? "Unavailable" : algorithm);
        metric(body, "Available compression", device.value("comp_algorithm"));
        metric(body, "Algorithm node access", accessLabel(device, "comp_algorithm_writable"));
        metric(body, "Size node access", accessLabel(device, "disksize_writable"));
        String[] stats = device.value("mm_stat").trim().split("\\s+");
        if (stats.length >= 3) {
            metric(body, "Original data", HardwarePresentation.bytes(stats[0]));
            metric(body, "Compressed data", HardwarePresentation.bytes(stats[1]));
            metric(body, "RAM used", HardwarePresentation.bytes(stats[2]));
        }
        boolean blank = swap == ZramTransaction.SwapState.INACTIVE && "0".equals(size) && "0".equals(init);
        body.addView(label(blank
                ? "Choose compression before initializing size. Initializing does not activate swap. HYDRA cannot undo size initialization in this build."
                : "Protected: only confirmed inactive, uninitialized ZRAM devices can be configured. HYDRA will not disable swap or reset a device.",
                13, R.color.hydra_muted, false));
        RootController.State state = rootController.state().getValue();
        for (ZramTransaction.Setting setting : ZramTransaction.Setting.values()) {
            String current = ZramTransaction.current(device, setting);
            List<String> choices = ZramTransaction.choices(snapshot, device, setting);
            String name = setting == ZramTransaction.Setting.ALGORITHM ? "Compression algorithm" : "Initialize disk size";
            MaterialButton button = choice(body, name, false,
                    () -> selectZramValue(currentSnapshot(), device.path, name, setting, current, choices));
            button.setEnabled(state != null && state.connected && !state.busy && state.snapshot == snapshot
                    && current != null && !choices.isEmpty() &&
                    (setting == ZramTransaction.Setting.SIZE || (choices.size() > 1 && choices.contains(current))));
        }
    }

    private void selectZramValue(HardwareSnapshot snapshot, String path, String name,
            ZramTransaction.Setting setting, String current, List<String> choices) {
        if (choices.isEmpty() || current == null) return;
        String[] options = new String[choices.size()];
        for (int i=0; i<options.length; i++)
            options[i] = setting == ZramTransaction.Setting.SIZE
                    ? (Long.parseLong(choices.get(i))/ZramTransaction.MIB) + " MiB" : choices.get(i);
        final int[] selected = {choices.indexOf(current)};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(basename(path) + " — " + name)
                .setSingleChoiceItems(options, selected[0], (d, which) -> {
                    selected[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(!current.equals(choices.get(which)));
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Apply", (d, which) -> {
                    if (selected[0] < 0 || current.equals(choices.get(selected[0]))) return;
                    String requested = choices.get(selected[0]);
                    Runnable submit = () -> {
                        if (!rootController.configureZram(snapshot,path,setting,current,requested))
                            Toast.makeText(this,"State changed. Scan or reopen the selector.",Toast.LENGTH_SHORT).show();
                    };
                    if (setting == ZramTransaction.Setting.SIZE)
                        new MaterialAlertDialogBuilder(this)
                                .setTitle("Initialize ZRAM?")
                                .setMessage("This initializes the blank device without activating swap. "
                                        + "The size and algorithm cannot be changed again without a reset, which HYDRA does not perform.")
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Initialize",(confirm,button)->submit.run()).show();
                    else submit.run();
                }).create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void addSystemRestoreControls(LinearLayout body, HardwareSnapshot snapshot,
            HardwareSnapshot.Device device, boolean storage) {
        RootController.State state = rootController.state().getValue();
        boolean headingAdded = false;
        for (SystemTuningTransaction.Setting setting : SystemTuningTransaction.Setting.values()) {
            boolean isStorage = setting == SystemTuningTransaction.Setting.SCHEDULER
                    || setting == SystemTuningTransaction.Setting.READ_AHEAD;
            if (isStorage != storage) continue;
            CpuRestoreHistory.Entry entry = rootController.originalSystemValue(device.path, setting);
            if (entry == null) continue;
            if (!headingAdded) {
                TextView heading = label("Restore original values", 14, R.color.hydra_primary, true);
                heading.setPadding(0, dp(10), 0, dp(4));
                body.addView(heading);
                headingAdded = true;
            }
            String name;
            String suffix = "";
            switch (setting) {
                case SWAPPINESS: name = "Swappiness"; break;
                case DIRTY_RATIO: name = "Dirty ratio"; suffix = "%"; break;
                case DIRTY_BACKGROUND_RATIO: name = "Dirty background ratio"; suffix = "%"; break;
                case SCHEDULER: name = "I/O scheduler"; break;
                default: name = "Read-ahead"; suffix = " KiB"; break;
            }
            String original = entry.original + suffix;
            boolean eligible = SystemRestoreHistory.eligible(device, setting, entry);
            MaterialButton button = choice(body, "Restore " + name + "  •  " + original, false, () -> {
                HardwareSnapshot dialogSnapshot=currentSnapshot();
                if (dialogSnapshot==null) return;
                new MaterialAlertDialogBuilder(this)
                            .setTitle("Restore " + name + "?")
                            .setMessage("Restore " + device.path + "/" + setting.node + " to "
                                    + original + "? Only this setting will be written.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Restore", (dialog, which) -> {
                                if (!rootController.restoreSystemValue(dialogSnapshot, device.path, setting, entry))
                                    Toast.makeText(this, "State changed. Scan and check the current value.",
                                            Toast.LENGTH_SHORT).show();
                            }).show();
            });
            button.setEnabled(state != null && state.connected && !state.busy
                    && state.snapshot == snapshot && eligible);
            if (!eligible) {
                String actual = SystemTuningTransaction.currentValue(device, setting);
                String reason = entry.uncertain ? "Previous write outcome or value ownership uncertain; restoration is blocked."
                        : !entry.canRestore(actual) ? "Current value differs from the last verified HYDRA write."
                        : "Original value is unavailable or incompatible with the current mode, companion ratio, or node access.";
                body.addView(label(reason, 13, R.color.hydra_muted, false));
            }
        }
        if (headingAdded)
            body.addView(label("Originals are kept in memory for this app session only.",
                    12, R.color.hydra_muted, false));
    }

    private void addStorageControl(LinearLayout body, HardwareSnapshot snapshot, HardwareSnapshot.Device device,
            String name, SystemTuningTransaction.Setting setting, String suffix) {
        RootController.State state = rootController.state().getValue();
        String current = SystemTuningTransaction.currentValue(device, setting);
        List<String> choices = SystemTuningTransaction.storageChoices(device, setting);
        String display = current == null || "Unavailable".equals(current) ? "Unavailable" : current + suffix;
        MaterialButton button = choice(body, name + "  •  " + display, false,
                () -> selectStorageValue(currentSnapshot(), device.path, name, setting, current, choices, suffix));
        bindPending(button,device.path+"/"+setting.node);
        button.setEnabled(state != null && state.connected && !state.busy && state.snapshot == snapshot
                && choices.size() > 1 && choices.contains(current));
    }

    private void selectStorageValue(HardwareSnapshot snapshot, String queue, String name,
            SystemTuningTransaction.Setting setting, String current, List<String> choices, String suffix) {
        int index = choices.indexOf(current);
        if (index < 0 || choices.size() < 2) return;
        String[] options = new String[choices.size()];
        for (int i = 0; i < options.length; i++) options[i] = choices.get(i) + suffix;
        final int[] selected = {index};
        String disk = basename(queue.substring(0, queue.length() - "/queue".length()));
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(disk + " — " + name)
                .setSingleChoiceItems(options, index, (d, which) -> {
                    selected[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(which != index);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    String requested = choices.get(selected[0]);
                    if (current.equals(requested)) return;
                    if (!stageOrApply(snapshot,queue+"/"+setting.node,current,requested,(c,fresh)->c.applyStorageSetting(fresh,queue,setting,current,requested)))
                        Toast.makeText(this, "State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT).show();
                }).create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        if (dialog.getListView() != null) dialog.getListView().setSelection(index);
    }

    private void addMemoryControl(LinearLayout body, HardwareSnapshot snapshot, HardwareSnapshot.Device device,
            String name, SystemTuningTransaction.Setting setting, String suffix) {
        RootController.State state = rootController.state().getValue();
        String current = device.value(setting.node);
        List<String> choices = SystemTuningTransaction.memoryChoices(device, setting);
        String display = "Unavailable".equals(current) ? current : current + suffix;
        MaterialButton button = choice(body, name + "  •  " + display, false,
                () -> selectMemoryValue(currentSnapshot(), name, setting, current, choices, suffix));
        bindPending(button,device.path+"/"+setting.node);
        button.setEnabled(state != null && state.connected && !state.busy && state.snapshot == snapshot
                && choices.size() > 1 && choices.contains(current));
    }

    private void selectMemoryValue(HardwareSnapshot snapshot, String name, SystemTuningTransaction.Setting setting,
            String current, List<String> choices, String suffix) {
        int index = choices.indexOf(current);
        if (index < 0 || choices.size() < 2) return;
        String[] options = new String[choices.size()];
        for (int i = 0; i < options.length; i++) options[i] = choices.get(i) + suffix;
        final int[] selected = {index};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(name)
                .setSingleChoiceItems(options, index, (d, which) -> {
                    selected[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(which != index);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    String requested = choices.get(selected[0]);
                    if (current.equals(requested)) return;
                    if (!stageOrApply(snapshot,"/proc/sys/vm/"+setting.node,current,requested,(c,fresh)->c.applyMemorySetting(fresh,setting,current,requested)))
                        Toast.makeText(this, "State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT).show();
                }).create();
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        // Scroll the list to the preselected value on long numeric lists.
        if (dialog.getListView() != null) dialog.getListView().setSelection(index);
    }

    private void systemCompatibility(LinearLayout body, HardwareSnapshot.Device device, String name,
            SystemTuningTransaction.Setting setting) {
        metric(body, name + " node access", accessLabel(device, setting.node + "_writable"));
        metric(body, name + " tuning compatibility",
                SystemTuningTransaction.canEdit(device, setting) ? "Supported" : "Read-only");
    }

    private String freq(HardwareSnapshot.Device device, String key, long divisor) {
        return HardwarePresentation.frequency(device.value(key), divisor);
    }

    private String percent(String value) {
        return "Unavailable".equals(value) ? value : value + "%";
    }

    private String basename(String path) { return path.substring(path.lastIndexOf('/') + 1); }

    private void renderDiagnostic() {
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        LinearLayout body = panel("Hardware diagnostics");
        body.addView(label("Export the last captured snapshot, including raw kernel paths and values.", 14, R.color.hydra_muted, false));
        choice(body, "Copy diagnostics", false, () -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("HYDRA diagnostics", diagnostic(state.snapshot)));
                Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show();
            }
        });
        choice(body, "Export TXT", false, () -> {
            pendingDiagnostic = diagnostic(state.snapshot);
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TITLE, "hydra-diagnostics.txt");
            try { startActivityForResult(intent, SAVE_DIAGNOSTIC); }
            catch (android.content.ActivityNotFoundException e) {
                pendingDiagnostic = null;
                Toast.makeText(this, "No document picker available", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private String diagnostic(HardwareSnapshot snapshot) {
        return "HYDRA 0.5.0-dev\nDevice: " + device.device + "\nAndroid: " + device.android
                + "\nKernel: " + device.kernel + "\nABI: " + device.architecture + "\n"
                + HardwarePresentation.diagnostic(snapshot);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_DIAGNOSTIC) return;
        String report = pendingDiagnostic;
        pendingDiagnostic = null;
        if (result != RESULT_OK || data == null || data.getData() == null || report == null) return;
        Uri uri = data.getData();
        android.content.ContentResolver resolver = getContentResolver();
        Context app = getApplicationContext();
        new Thread(() -> {
            boolean success = false;
            try (OutputStream out = resolver.openOutputStream(uri, "wt")) {
                if (out != null) {
                    out.write(report.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    success = true;
                }
            } catch (Exception ignored) { success = false; }
            final boolean saved = success;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    Toast.makeText(app, saved ? "Diagnostics saved" : "Could not save diagnostics", Toast.LENGTH_SHORT).show());
        }, "HydraDiagnosticExport").start();
    }

    private void renderRoot() {
        RootController.State state = rootController.state().getValue();
        if (state == null) return;
        LinearLayout body = panel("Root access");
        TextView status = label(state.title, 21, R.color.hydra_on_surface, true);
        status.setPadding(0, dp(8), 0, dp(5));
        body.addView(status);
        TextView detail = label(isWriteDetail(state.detail) ? state.title : state.detail, 14, R.color.hydra_muted, false);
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
        card("About HYDRA", "0.5.9-dev", "Copyright © 2026 Klod9s. GPL-3.0-or-later. You may redistribute and modify this software under the license. No warranty. Source and license: github.com/Klod9s/HYDRA");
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
        String anchor=nextAnchor(title);
        body.setTag(anchor);
        groupAnchors.put(anchor,card);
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
