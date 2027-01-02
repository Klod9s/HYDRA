// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager;

import android.content.res.ColorStateList;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import com.hydra.kernelmanager.hardware.HardwarePresentation;
import com.hydra.kernelmanager.hardware.GpuAdapterCatalog;
import com.hydra.kernelmanager.hardware.VendorGpuReport;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import com.hydra.kernelmanager.hardware.SchedutilCatalog;
import com.hydra.kernelmanager.hardware.CpuFrequencyChoices;
import com.hydra.kernelmanager.root.CpuLimitTransaction;
import com.hydra.kernelmanager.root.CpuHotplugTransaction;
import com.hydra.kernelmanager.root.CpuGovernorTransaction;
import com.hydra.kernelmanager.root.CpuRestoreHistory;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import com.hydra.kernelmanager.root.GpuGovernorTransaction;
import com.hydra.kernelmanager.root.StandardGpuTransaction;
import com.hydra.kernelmanager.root.GpuRestoreHistory;
import com.hydra.kernelmanager.root.SystemTuningTransaction;
import com.hydra.kernelmanager.root.SystemRestoreHistory;
import com.hydra.kernelmanager.root.ZramTransaction;
import com.hydra.kernelmanager.root.ZramSwap;
import com.hydra.kernelmanager.profiles.ZramBootSettings;
import com.hydra.kernelmanager.root.CpusetTransaction;
import com.hydra.kernelmanager.root.UclampTransaction;
import com.hydra.kernelmanager.root.GovernorTunableTransaction;
import com.hydra.kernelmanager.root.SchedulingRestoreHistory;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.hydra.kernelmanager.root.RootController;
import com.hydra.kernelmanager.root.ProfilePlanner;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.profiles.ProfileStore;
import com.hydra.kernelmanager.profiles.ProfileEvidence;
import com.hydra.kernelmanager.profiles.ProfileHistory;
import com.hydra.kernelmanager.profiles.ProfileExchange;
import com.hydra.kernelmanager.profiles.AppAssignments;
import com.hydra.kernelmanager.profiles.AutoProfilePlan;
import com.hydra.kernelmanager.profiles.AutoProfileService;
import com.hydra.kernelmanager.profiles.AutoProfileSettings;
import com.hydra.kernelmanager.profiles.ProfilePriority;
import com.hydra.kernelmanager.profiles.ProfileDraft;
import com.hydra.kernelmanager.profiles.BackupArchive;
import com.hydra.kernelmanager.profiles.BackupStore;
import com.hydra.kernelmanager.profiles.RestoreGate;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.card.MaterialCardView;
import com.hydra.kernelmanager.model.DeviceInfo;
import com.hydra.kernelmanager.settings.Appearance;
import com.hydra.kernelmanager.ui.SignatureStyle;
import com.hydra.kernelmanager.ui.HydraLogoView;
import com.hydra.kernelmanager.ui.AboutPage;
import com.hydra.kernelmanager.ui.ProfileDialogStyle;

public final class MainActivity extends AppCompatActivity {
    private static final int HOME = 1, CPU = 2, GPU = 3, SYSTEM = 4, SETTINGS = 5;
    private int selected = HOME;
    private static final String[] CPU_PAGES={"Policies","Cpuset","Uclamp","Advanced"};
    private static final String[] SYSTEM_PAGES={"Memory","ZRAM","Storage","Extras"};
    private int cpuPage,systemPage;
    private String governorPolicyPath,governorName,ioQueuePath,ioSchedulerName;
    private int renderedPage=-1, categoryStripPage=-1;
    private com.google.android.material.tabs.TabLayout categoryTabs;
    private boolean updatingCategories;
    private final Map<Integer,Integer> pageScrollPositions=new java.util.HashMap<>();
    private boolean classic;
    private LinearLayout content;
    private ScrollView scroll;
    private View wordmark;
    private AboutPage aboutPage;
    private boolean resumed;
    private DeviceInfo device;
    private RootController rootController;
    private ProfileStore profileStore;
    private TuningProfile editingProfile;
    private ProfileDraft profileDraft;
    private final TextView[] navLabels=new TextView[5];
    private final View[] navIndicators=new View[5];
    private static final int SAVE_DIAGNOSTIC = 301, IMPORT_PROFILE=302, EXPORT_PROFILE=303, IMPORT_BACKUP=304, EXPORT_BACKUP=305;
    private AppAssignments appAssignments;
    private String pendingProfileExport;
    private String pendingDiagnosticFile;
    private final java.util.Set<androidx.appcompat.app.AlertDialog> activeDialogs=
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private boolean pendingAutomaticStart;
    private static final int NOTIFICATION_PERMISSION=7410, BOOT_NOTIFICATION_PERMISSION=7411;
    private final java.util.LinkedHashMap<String, View> groupAnchors = new java.util.LinkedHashMap<>();
    private FloatingActionButton applyFab,restoreFab,cancelFab;
    private static final int TUNING_ACTION_DP = 60;
    private static final int TUNING_ICON_DP = 36;
    private RootController.State previousState;
    private int renderGeneration;
    private static final class TabViews {
        final List<Object> signature;
        final java.util.ArrayList<View> children=new java.util.ArrayList<>();
        final java.util.LinkedHashMap<String,View> anchors=new java.util.LinkedHashMap<>();
        final java.util.LinkedHashMap<String,CardBinding> bindings=new java.util.LinkedHashMap<>();
        final int scrollY;
        TabViews(LinearLayout content,Map<String,View> groups,Map<String,CardBinding> cards,int scrollY,List<Object> signature) {
            this.scrollY=scrollY; this.signature=signature;
            for (int i=0;i<content.getChildCount();i++) children.add(content.getChildAt(i));
            anchors.putAll(groups); bindings.putAll(cards);
        }
    }
    private final java.util.Map<Integer,TabViews> cachedTabs=new java.util.HashMap<>();
    private final AppPickerLoader pickerLoader=new AppPickerLoader();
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
    private final java.util.Set<String> expandedKernelGuides=new java.util.HashSet<>();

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
            if(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(d.path)){
                signature.add(editingProfile!=null);
                signature.add(rootController.automaticMode());
                signature.add(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(data,d.path)!=null);
            }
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
            if (SystemTuningTransaction.VM.equals(d.path) || d.path.endsWith("/queue")){
                for (SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values())
                    signature.add(rootController.originalSystemValue(d.path,setting));
                signature.add(rootController.automaticMode());
            }
            for (SchedulingRestoreHistory.Field field:SchedulingRestoreHistory.Field.values())
                if (SchedulingRestoreHistory.supported(d.path,field))
                    signature.add(rootController.originalSchedulingValue(d.path,field));
            if (CpusetTransaction.supported(d.path)) {
                signature.add(fieldsAt(data.scheduling,CpusetTransaction.parent(d.path)));
                signature.add(fieldsAt(data.scheduling,CpusetTransaction.TOPOLOGY));
            }
            if (GovernorTunableTransaction.supported(d.path))
                signature.add(fieldsAt(data.cpu,GovernorTunableTransaction.policyPath(d.path)));
            if(SchedutilCatalog.supported(d.path)){
                signature.add(data);
                signature.add(rootController.previousSchedutilRate(data,d.path));
                signature.add(rootController.automaticMode());
                for(HardwareSnapshot.Device policy:data.cpu){
                    signature.add(policy.path);signature.add(policy.value("scaling_governor"));
                    signature.add(policy.value("related_cpus"));
                }
                for(HardwareSnapshot.Device dir:data.scheduling)if(SchedutilCatalog.supported(dir.path)){
                    signature.add(dir.path);signature.add(dir.fields);
                }
            }
            if (ZramTransaction.validPath(d.path)) {
                signature.add(data);
                signature.add(coreUiReady(data));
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
        if(editingProfile!=null)return false;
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

    private android.widget.FrameLayout.LayoutParams tuningActionParams(int edge) {
        android.widget.FrameLayout.LayoutParams params =
                new android.widget.FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|edge);
        params.bottomMargin=dp(12);
        params.setMarginStart(dp(edge==Gravity.START?16:8));
        params.setMarginEnd(dp(edge==Gravity.END?16:8));
        return params;
    }

    private FloatingActionButton tuningAction() {
        FloatingActionButton button =
                new FloatingActionButton(this);
        button.setCustomSize(dp(TUNING_ACTION_DP));
        button.setMaxImageSize(dp(TUNING_ICON_DP));
        return button;
    }

    private void showNotice(CharSequence message, int duration) {
        SignatureStyle.notice(this, activeDialogs, message, duration);
    }

    @Override protected void attachBaseContext(android.content.Context base) {
        // AppCompat creates the activity's configuration context during attachment.
        // Apply the same palette to the initial chrome and later asynchronous renders.
        getDelegate().setLocalNightMode(Appearance.effectiveNightMode(base));
        super.attachBaseContext(base);
    }

    @Override protected void onCreate(Bundle state) {
        classic = true; // Preserve existing control layout and behavior in both appearances.
        setTheme(Appearance.activityTheme(this));
        super.onCreate(state);
        if (android.os.Build.VERSION.SDK_INT >= 29) getWindow().getDecorView().setForceDarkAllowed(false);
        if (state != null) {
            selected = state.getInt("section", HOME);
            int savedCpuPage=state.getInt("cpuPage",0);
            if(!state.getBoolean("combinedPolicies",false)){
                if(savedCpuPage==3)savedCpuPage=0;
                else if(savedCpuPage==4)savedCpuPage=3;
            }
            cpuPage=Math.max(0,Math.min(CPU_PAGES.length-1,savedCpuPage));
            systemPage=Math.max(0,Math.min(SYSTEM_PAGES.length-1,state.getInt("systemPage",0)));
            if(selected==CPU && cpuPage==0){
                String path=state.getString("governorPolicyPath"),name=state.getString("governorName");
                if(path!=null && path.matches(SchedutilCatalog.ROOT+"policy(0|[1-9][0-9]{0,5})")
                        && SchedulingPresentation.configurableGovernor(name)){
                    governorPolicyPath=path;governorName=name;
                }
            }
            if(selected==SYSTEM && systemPage==2){
                String path=state.getString("ioQueuePath"),name=state.getString("ioSchedulerName");
                if(SystemTuningTransaction.supportedQueue(path)&&ioSupported(name)){ioQueuePath=path;ioSchedulerName=name;}
            }
            pendingDiagnosticFile = state.getString("pendingDiagnosticFile");
            pendingProfileExport=state.getString("pendingProfileExport");
            pendingAutomaticStart=state.getBoolean("pendingAutomaticStart",false);
            try{
                String original=state.getString("editingProfile"),draft=state.getString("profileDraft");
                if(original!=null && draft!=null){
                    editingProfile=TuningProfile.decodeStored(original);
                    profileDraft=new ProfileDraft(TuningProfile.decodeStored(draft).values);
                }
            }catch(RuntimeException ignored){editingProfile=null;profileDraft=null;}
        }
        device = DeviceInfo.read();
        rootController = ((HydraApplication)getApplication()).rootController();
        rootController.reconcileCoreEdits(rootController.state().getValue());
        if(rootController.hasPendingCoreEdits()){
            selected=CPU;cpuPage=0;governorPolicyPath=null;governorName=null;
            ioQueuePath=null;ioSchedulerName=null;editingProfile=null;profileDraft=null;
        }
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        boolean light = (getResources().getConfiguration().uiMode &
                Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightStatusBars(light);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(light);

        LinearLayout root = vertical();
        if(Appearance.signatureTheme(this))root.setBackground(SignatureStyle.page(this));
        else root.setBackgroundColor(color(R.color.hydra_surface));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER);
        boolean signatureHeader=Appearance.signatureTheme(this);
        boolean compact=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        int logoWidth=signatureHeader?(compact?128:202):120;
        int logoHeight=signatureHeader?(compact?42:66):32;
        int padding=dp(signatureHeader?2:8);
        // At 66dp the portrait wordmark has 12dp above the letters. Let 10dp of that
        // margin overlap the status inset while keeping the lettering below the cutout.
        int headerTop=signatureHeader && !compact ? -dp(10) : padding;
        if(signatureHeader)header.setBackground(SignatureStyle.header(this));
        header.setPadding(0,Math.max(0,headerTop),0,padding);
        wordmark=SignatureStyle.wordmark(this);
        header.addView(wordmark,new LinearLayout.LayoutParams(dp(logoWidth),dp(logoHeight)));
        root.addView(header,new LinearLayout.LayoutParams(-1,-2));
        addBarDivider(root);
        categoryTabs=new com.google.android.material.tabs.TabLayout(this);
        categoryTabs.setBackgroundColor(signatureHeader?android.graphics.Color.TRANSPARENT:color(R.color.hydra_surface));
        categoryTabs.setTabTextColors(color(R.color.hydra_muted),color(R.color.hydra_primary));
        categoryTabs.setSelectedTabIndicatorColor(color(R.color.hydra_primary));
        categoryTabs.setTabIndicatorFullWidth(false);
        categoryTabs.setTabRippleColor(ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(SignatureStyle.accent(this),24)));
        categoryTabs.setVisibility(View.GONE);
        categoryTabs.addOnTabSelectedListener(new com.google.android.material.tabs.TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(com.google.android.material.tabs.TabLayout.Tab tab) {
                if (!updatingCategories) switchCategory(tab.getPosition());
            }
            @Override public void onTabUnselected(com.google.android.material.tabs.TabLayout.Tab tab) {}
            @Override public void onTabReselected(com.google.android.material.tabs.TabLayout.Tab tab) {}
        });
        root.addView(categoryTabs,new LinearLayout.LayoutParams(-1,dp(44)));

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setFocusableInTouchMode(true);
        scroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        content = vertical();
        content.setPadding(dp(16), dp(8), dp(16), dp(20));
        scroll.addView(content);
        android.widget.FrameLayout workspace=new android.widget.FrameLayout(this);
        workspace.addView(scroll,new android.widget.FrameLayout.LayoutParams(-1,-1));
        // Keep all three elevated buttons directly in the workspace. A tight
        // intermediate row can crop their shadows even with clipChildren off.
        restoreFab=tuningAction();
        restoreFab.setImageResource(R.drawable.ic_restore_tuning);
        restoreFab.setBackgroundTintList(ColorStateList.valueOf(color(R.color.hydra_card)));
        restoreFab.setImageTintList(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
        restoreFab.setOnClickListener(v->showRestoreReview());
        workspace.addView(restoreFab,tuningActionParams(Gravity.END));
        applyFab=tuningAction();
        applyFab.setImageResource(R.drawable.ic_apply_tuning);
        applyFab.setBackgroundTintList(ColorStateList.valueOf(color(signatureHeader
                ? R.color.hydra_signature_action : R.color.hydra_primary)));
        applyFab.setImageTintList(ColorStateList.valueOf(signatureHeader
                ? android.graphics.Color.WHITE : color(R.color.hydra_on_primary)));
        applyFab.setOnClickListener(v->showApplyReview());
        workspace.addView(applyFab,tuningActionParams(Gravity.END));
        cancelFab=tuningAction();
        cancelFab.setImageResource(R.drawable.ic_cancel_rename);
        cancelFab.setBackgroundTintList(ColorStateList.valueOf(color(R.color.hydra_card)));
        cancelFab.setImageTintList(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
        cancelFab.setContentDescription("Exit profile editor");
        cancelFab.setTooltipText("Exit profile editor");
        cancelFab.setVisibility(View.GONE);
        cancelFab.setOnClickListener(v->{
            if(editingProfile!=null)confirmExitProfileEditorButton();
            else confirmDiscardPendingEdits();
        });
        workspace.addView(cancelFab,tuningActionParams(Gravity.START));
        root.addView(workspace,new LinearLayout.LayoutParams(-1,0,1f));

        addBarDivider(root);
        LinearLayout nav=new LinearLayout(this);
        nav.setId(R.id.hydra_notice_anchor);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setBackgroundColor(signatureHeader?getColor(R.color.hydra_signature_chrome):color(R.color.hydra_surface));
        int[] icons={R.drawable.ic_nav_home,R.drawable.ic_nav_cpu,R.drawable.ic_nav_gpu,
                R.drawable.ic_nav_system,R.drawable.ic_nav_advisor,R.drawable.ic_nav_settings};
        String[] tabs={"Home","CPU","GPU","System","Advisor","Settings"};
        int[] targets={HOME,CPU,GPU,SYSTEM,0,SETTINGS};
        for(int i=0;i<tabs.length;i++){
            final int target=targets[i];
            LinearLayout item=vertical();item.setGravity(Gravity.CENTER);
            item.setPadding(dp(2),dp(4),dp(2),dp(4));
            TextView title=label(tabs[i],signatureHeader?10:12,R.color.hydra_on_surface,true);
            if(signatureHeader){
                title.setCompoundDrawablesRelative(null,SignatureStyle.icon(this,icons[i],20,color(R.color.hydra_muted)),null,null);
                title.setCompoundDrawablePadding(dp(2));
                title.setAutoSizeTextTypeUniformWithConfiguration(8,10,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            }
            title.setGravity(Gravity.CENTER);title.setSingleLine(true);
            item.addView(title,new LinearLayout.LayoutParams(-1,-2));
            View indicator=new View(this);
            LinearLayout.LayoutParams indicatorParams=new LinearLayout.LayoutParams(dp(28),dp(2));
            indicatorParams.topMargin=dp(4);item.addView(indicator,indicatorParams);
            if(target!=0){navLabels[target-1]=title;navIndicators[target-1]=indicator;}
            else title.setTextColor(color(R.color.hydra_muted));
            item.setContentDescription(tabs[i]);item.setFocusable(true);
            item.setOnClickListener(v->{if(target==0)openAdvisor();else selectNavigation(target);});
            nav.addView(item,new LinearLayout.LayoutParams(0,-1,1f));
        }
        root.addView(nav,new LinearLayout.LayoutParams(-1,dp(signatureHeader?56:52)));
        refreshNavigationAppearance();
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() |
                    WindowInsetsCompat.Type.displayCutout());
            // Extend the Signature gradient behind the status bar. Inset the logo exactly once.
            view.setPadding(safe.left, signatureHeader ? 0 : safe.top, safe.right, safe.bottom);
            if (signatureHeader) header.setPadding(0, Math.max(0, safe.top + headerTop), 0, padding);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
        if(selected==SETTINGS && state!=null && state.getBoolean("about",false))aboutPage=createAbout();
        render();
        getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){
                if(aboutPage!=null){selectNavigation(SETTINGS);return;}
                if(governorPolicyPath!=null){closeGovernorSettings();return;}
                if(ioQueuePath!=null){closeIoSettings();return;}
                if(editingProfile!=null){confirmExitProfileEditor(()->selectNavigation(HOME));return;}
                if(rootController.hasPendingCoreEdits()){confirmDiscardPendingEdits();return;}
                setEnabled(false);getOnBackPressedDispatcher().onBackPressed();setEnabled(true);
            }
        });
        rootController.state().observe(this, this::onRootStateChanged);
        BackupStore.restoring().observe(this,this::showRestoreProgress);
        rootController.startAutomatically();
        requestActivePage();
    }

    private void addBarDivider(LinearLayout parent){
        if(!Appearance.signatureTheme(this)){addChromeDivider(parent);return;}
        View glint=new View(this);
        glint.setBackground(SignatureStyle.glint(this));
        parent.addView(glint,new LinearLayout.LayoutParams(-1,dp(1)));
    }

    private void addChromeDivider(LinearLayout parent){
        View divider=new View(this);
        divider.setBackgroundColor(color(R.color.hydra_outline));
        parent.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
    }

    private void refreshNavigationAppearance(){
        for(int i=0;i<navLabels.length;i++){
            if(navLabels[i]==null)continue;
            boolean active=selected==i+1;
            int tint=color(active?R.color.hydra_primary:R.color.hydra_muted);
            navLabels[i].setTextColor(tint);
            navLabels[i].setCompoundDrawableTintList(ColorStateList.valueOf(tint));
            navIndicators[i].setBackgroundColor(active?color(R.color.hydra_primary):android.graphics.Color.TRANSPARENT);
            ((View)navLabels[i].getParent()).setSelected(active);
        }
    }

    private void openAdvisor(){
        if(blockCoreNavigation())return;
        if(editingProfile!=null){confirmExitProfileEditor(this::openAdvisor);return;}
        startActivity(new Intent(this,com.hydra.kernelmanager.advisor.AdvisorActivity.class));
    }

    private boolean blockCoreNavigation(){
        if(!rootController.hasPendingCoreEdits())return false;
        showNotice("Apply or discard pending CPU core edits first.", Toast.LENGTH_SHORT);
        return true;
    }

    private void selectNavigation(int target){
        if(target<HOME || target>SETTINGS)return;
        if(target!=selected&&blockCoreNavigation())return;
        if(editingProfile!=null && (target==HOME || target==SETTINGS)){
            confirmExitProfileEditor(()->selectNavigation(target));return;
        }
        if(aboutPage!=null){
            rememberPage();
            aboutPage.setResumed(false);
            aboutPage=null;
        }else if(governorPolicyPath!=null||ioQueuePath!=null){
            rememberPage();governorPolicyPath=null;governorName=null;ioQueuePath=null;ioSchedulerName=null;
        }else{
            if(target==selected && renderedPage==pageKey())return;
            rememberPage();
        }
        selected=target;
        refreshNavigationAppearance();
        openPage();
    }

    @Override protected void onResume(){
        super.onResume();
        resumed=true;
        if(wordmark instanceof HydraLogoView)((HydraLogoView)wordmark).setResumed(true);
        if(aboutPage!=null)aboutPage.setResumed(true);
    }

    @Override protected void onPause(){
        resumed=false;
        if(wordmark instanceof HydraLogoView)((HydraLogoView)wordmark).setResumed(false);
        if(aboutPage!=null)aboutPage.setResumed(false);
        super.onPause();
    }

    @Override protected void onStart(){
        super.onStart();
        if(rootController!=null)rootController.manualUiVisible(true);
    }

    @Override protected void onStop(){
        if(rootController!=null)rootController.manualUiVisible(false);
        super.onStop();
    }

    @Override protected void onDestroy(){
        pickerLoader.close();
        for(androidx.appcompat.app.AlertDialog d:new java.util.ArrayList<>(activeDialogs)){
            if(d!=null&&d.isShowing()){try{d.dismiss();}catch(RuntimeException ignored){}}
        }
        activeDialogs.clear();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("section", selected);
        out.putBoolean("about",aboutPage!=null);
        out.putInt("cpuPage",cpuPage);
        out.putBoolean("combinedPolicies",true);
        out.putString("governorPolicyPath",governorPolicyPath);
        out.putString("governorName",governorName);
        out.putString("ioQueuePath",ioQueuePath);out.putString("ioSchedulerName",ioSchedulerName);
        out.putInt("systemPage",systemPage);
        out.putString("pendingDiagnosticFile", pendingDiagnosticFile);
        out.putString("pendingProfileExport",pendingProfileExport);
        out.putBoolean("pendingAutomaticStart",pendingAutomaticStart);
        if(editingProfile!=null && profileDraft!=null){
            out.putString("editingProfile",editingProfile.encodeStored());
            out.putString("profileDraft",new TuningProfile(editingProfile.id,editingProfile.name,editingProfile.device,profileDraft.values()).encodeStored());
        }
        super.onSaveInstanceState(out);
    }

    private int pageKey() {
        if(aboutPage!=null)return SETTINGS*10+1;
        if(governorPolicyPath!=null)return 25;
        if(ioQueuePath!=null)return 44;
        return selected*10+(selected==CPU?cpuPage:selected==SYSTEM?systemPage:0);
    }

    private void updateCategoryTabs() {
        String[] names=governorPolicyPath!=null||ioQueuePath!=null?null:selected==CPU?CPU_PAGES:selected==SYSTEM?SYSTEM_PAGES:null;
        if (names==null) {
            categoryTabs.setVisibility(View.GONE);
            categoryStripPage=-1;
            return;
        }
        categoryTabs.setVisibility(View.VISIBLE);
        int index=selected==CPU?cpuPage:systemPage;
        if (categoryStripPage==pageKey()) return;
        updatingCategories=true;
        try {
            if (categoryStripPage/10!=selected || categoryTabs.getTabCount()!=names.length) {
                categoryTabs.removeAllTabs();
                // Four CPU categories share the full available width, just like System.
                categoryTabs.setTabMode(com.google.android.material.tabs.TabLayout.MODE_FIXED);
                categoryTabs.setTabGravity(com.google.android.material.tabs.TabLayout.GRAVITY_FILL);
                for (String name:names) categoryTabs.addTab(categoryTabs.newTab().setText(name),false);
            }
            com.google.android.material.tabs.TabLayout.Tab active=categoryTabs.getTabAt(index);
            if (active!=null && !active.isSelected()) active.select();
            categoryStripPage=pageKey();
        } finally { updatingCategories=false; }
    }

    // Cache detached views by the data and restore entries they actually use,
    // rather than by the identity of an unrelated page's snapshot.
    private List<Object> pageSignature(RootController.State state,int key) {
        if(editingProfile!=null)return null;
        if (state==null || state.busy || !state.connected || state.snapshot==null) return null;
        HardwareSnapshot data=state.snapshot;
        HardwareSnapshot.Page page;
        switch(key) {
            case 20: page=HardwareSnapshot.Page.GOVERNOR; break;
            case 21: page=HardwareSnapshot.Page.CPUSET; break;
            case 22: page=HardwareSnapshot.Page.UCLAMP; break;
            case 23: page=HardwareSnapshot.Page.ADVANCED; break;
            case 30: page=HardwareSnapshot.Page.GPU; break;
            case 40: page=HardwareSnapshot.Page.MEMORY; break;
            case 41: page=HardwareSnapshot.Page.ZRAM; break;
            case 42: page=HardwareSnapshot.Page.STORAGE; break;
            default: return null;
        }
        if (!data.loaded(page)) return null;
        List<HardwareSnapshot.Device> devices=new java.util.ArrayList<>();
        switch(page) {
            case CPU: devices.addAll(data.cpu); break;
            case GPU: devices.addAll(data.gpu); break;
            case STORAGE: devices.addAll(data.storage); break;
            case GOVERNOR:
                devices.addAll(data.cpu); devices.addAll(SchedulingPresentation.governorCards(data));
                HardwareSnapshot.Device cores=CpusetTransaction.find(data,CpuHotplugTransaction.INFO);
                if(cores!=null)devices.add(cores);
                break;
            case MEMORY: case ZRAM:
                for (HardwareSnapshot.Device d:data.memory) {
                    boolean swap="/proc/swaps".equals(d.path) || ZramTransaction.validPath(d.path);
                    if ((page==HardwareSnapshot.Page.ZRAM)==swap) devices.add(d);
                }
                break;
            default:
                for (HardwareSnapshot.Device d:data.scheduling) {
                    if(CpusetTransaction.unified(d.path)){
                        if((key==21&&d.fields.containsKey("cpuset.cpus"))||(key==22&&d.fields.containsKey("cpu.uclamp.min")))devices.add(d);
                        continue;
                    }
                    int category=CpusetTransaction.supported(d.path)?21:
                            UclampTransaction.supported(d.path)?22:
                            SchedulingPresentation.governorSettingsPath(d.path)?-1:23;
                    if (category==key) devices.add(d);
                }
        }
        List<Object> signature=cardSignature(data,devices);
        if(page==HardwareSnapshot.Page.GOVERNOR||page==HardwareSnapshot.Page.STORAGE)signature.add(rootController.automaticMode());
        if(page==HardwareSnapshot.Page.GOVERNOR){
            signature.add(rootController.coreEdits().desired(data));
            signature.add(rootController.coreEdits().restoreTarget(data));
            signature.add(rootController.stagedItems().isEmpty());
            signature.add(AutoProfileService.isActive());
        }
        if(page==HardwareSnapshot.Page.GPU){
            GpuAdapterCatalog.Candidate candidate=GpuAdapterCatalog.inspect(data).preferred;
            if(candidate!=null&&candidate.adapter==GpuAdapterCatalog.Adapter.STANDARD_DEVFREQ){
                signature.add(data);
                signature.add(rootController.standardGpuUndo(data));
                signature.add(rootController.automaticMode());
            }
        }
        return signature;
    }

    private void rememberPage() {
        if (renderedPage!=pageKey()) return;
        int position=scroll.getScrollY();
        pageScrollPositions.put(renderedPage,position);
        RootController.State current=rootController.state().getValue();
        if (current!=null && !current.busy && renderedState==current) {
            List<Object> signature=pageSignature(current,renderedPage);
            if (signature!=null)
                cachedTabs.put(renderedPage,new TabViews(content,groupAnchors,cardBindings,position,signature));
        }
    }

    private void switchCategory(int index) {
        if (selected!=CPU && selected!=SYSTEM) return;
        if (index<0 || index>=(selected==CPU?CPU_PAGES.length:SYSTEM_PAGES.length)) return;
        if (index==(selected==CPU?cpuPage:systemPage)) return;
        if(blockCoreNavigation()){
            updatingCategories=true;
            try{
                com.google.android.material.tabs.TabLayout.Tab tab=categoryTabs.getTabAt(selected==CPU?cpuPage:systemPage);
                if(tab!=null)tab.select();
            }finally{updatingCategories=false;}
            return;
        }
        rememberPage();
        if (selected==CPU) cpuPage=index; else systemPage=index;
        openPage();
    }

    private HardwareSnapshot.Page activeDiscoveryPage() {
        if (selected==CPU) return new HardwareSnapshot.Page[]{
                HardwareSnapshot.Page.GOVERNOR,HardwareSnapshot.Page.CPUSET,HardwareSnapshot.Page.UCLAMP,
                HardwareSnapshot.Page.ADVANCED}[cpuPage];
        if (selected==SYSTEM) return new HardwareSnapshot.Page[]{
                HardwareSnapshot.Page.MEMORY,HardwareSnapshot.Page.ZRAM,HardwareSnapshot.Page.STORAGE,HardwareSnapshot.Page.EXTRAS}[systemPage];
        return selected==GPU?HardwareSnapshot.Page.GPU:null;
    }

    private void requestActivePage() {
        // Post outside LiveData dispatch; resolve the active page at execution time.
        content.post(()->{
            if (!isFinishing() && !isDestroyed()){
                rootController.ensurePage(activeDiscoveryPage(),false);
                if(selected==CPU&&cpuPage==0&&governorPolicyPath==null&&editingProfile==null
                        &&!AutoProfileService.isActive()&&!pendingAutomaticStart)rootController.ensureCoreControl();
            }
        });
    }

    private void openPage() {
        int target=pageKey();
        RootController.State current=rootController.state().getValue();
        TabViews cached=cachedTabs.remove(target);
        final int position;
        long cacheStart=System.nanoTime();
        List<Object> signature=pageSignature(current,target);
        if (cached!=null && signature!=null && signature.equals(cached.signature)) {
            renderGeneration++;
            content.removeAllViews();
            groupAnchors.clear();
            for (View child:cached.children) content.addView(child);
            groupAnchors.putAll(cached.anchors);
            cardBindings.clear(); cardBindings.putAll(cached.bindings);
            renderedTab=selected; renderedPage=target; renderedState=current;
            position=cached.scrollY;
            updateHeader(current);
            android.util.Log.i("HydraPerf","Cache page "+target+": "+
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-cacheStart)+" ms; "+
                    cached.bindings.size()+" cards retained");
        } else {
            previousCards=cached==null?java.util.Collections.emptyMap():cached.bindings;
            try { render(); } finally { previousCards=java.util.Collections.emptyMap(); }
            position=pageScrollPositions.getOrDefault(target,0);
        }
        requestActivePage();
        final int generation=renderGeneration;
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (scroll.getViewTreeObserver().isAlive())
                    scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (pageKey()==target && renderGeneration==generation) scroll.scrollTo(0,position);
                return true;
            }
        });
    }

    private void render() {
        long renderStart=System.nanoTime();
        renderGeneration++;
        renderedTab=selected; renderedPage=pageKey(); renderedState=rootController.state().getValue();
        groupAnchors.clear();
        cardBindings.clear(); reusedCards=0;
        content.removeAllViews();
        if(editingProfile!=null){
            LinearLayout banner=panel("Editing · "+editingProfile.name);
            banner.addView(label("Profile draft only. Current kernel settings will not be changed. Apply to review and save.",13,R.color.hydra_muted,false));
        }
        switch (selected) {
            case CPU:
                if(governorPolicyPath!=null)renderGovernorSettings();
                else renderDiscovery(CPU);
                break;
            case GPU:
                heading("GPU", "");
                renderDiscovery(GPU);
                break;
            case SYSTEM:
                if(ioQueuePath!=null)renderIoSettings();else renderDiscovery(SYSTEM);
                break;
            case SETTINGS:
                if(aboutPage!=null)content.addView(aboutPage,new LinearLayout.LayoutParams(-1,-2));
                else renderSettings();
                break;
            default:
                heading("Overview", "");
                renderRoot();
                renderProfiles();
                renderDiagnostic();
                String chipset = device.chipset();
                card("Device", device.device, (chipset.isEmpty() ? "" : "Chipset: " + chipset + "\n")
                        + "Android " + device.android + "\nABI: " + device.architecture);
                card("Kernel", device.kernel, "");
        }
        updateHeader(rootController.state().getValue());
        android.util.Log.i("HydraPerf","Render page "+pageKey()+": "+
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-renderStart)+" ms; "+reusedCards+" cards reused");
    }

    private MaterialButton compactIcon(LinearLayout parent,int drawable,String description,Runnable click){
        MaterialButton button=new MaterialButton(this,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText("");button.setContentDescription(description);button.setTooltipText(description);
        button.setIconResource(drawable);button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setIconTint(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{color(R.color.hydra_muted),color(R.color.hydra_on_surface)}));
        button.setIconSize(dp(24));button.setIconPadding(0);button.setPadding(0,0,0,0);
        button.setMinWidth(0);button.setMinimumWidth(0);button.setMinHeight(0);button.setMinimumHeight(0);
        button.setInsetTop(0);button.setInsetBottom(0);button.setGravity(Gravity.CENTER);
        outlineButton(button,false);button.setStrokeWidth(0);
        button.setBackgroundTintList(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT));
        button.setOnClickListener(v->click.run());
        parent.addView(button,new LinearLayout.LayoutParams(dp(40),dp(48)));
        return button;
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
        button.setCornerRadius(dp(6));
        outlineButton(button,false);
        button.setOnClickListener(v->click.run());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,dp(48));
        params.leftMargin=dp(4);
        parent.addView(button,params);
        return button;
    }

    private static boolean isWriteDetail(String detail) {
        if (detail==null) return false;
        for (String prefix:new String[]{"CPU policy","GPU KGSL / ","GPU Devfreq / ","Memory / ","Storage / ",
                "ZRAM / ","Cpuset / ","Uclamp / ","WALT / ","Schedutil / ","CPU hotplug / ","CPU boost / ","Extras / ","Batch / "})
            if (detail.startsWith(prefix)) return true;
        return false;
    }

    private void updateHeader(RootController.State state) {
        updateCategoryTabs();
        boolean hardware=selected==CPU || selected==GPU || selected==SYSTEM;
        boolean ready=state!=null && state.connected && !state.busy && state.snapshot!=null && !rootController.automaticMode();
        List<RootController.BatchItem> pending=rootController.stagedItems();
        boolean editing=editingProfile!=null;
        int corePending=state==null?0:rootController.coreEdits().pendingCount(state.snapshot);
        int pendingCount=pending.size()+corePending;
        int restores=ready && !editing && corePending==0?rootController.restoreCandidates(state.snapshot).size():0;
        int coreRestores=ready && !editing && pendingCount==0?rootController.coreEdits().restoreCount(state.snapshot):0;
        restores+=coreRestores;
        // One left-side X: exit the profile editor or discard staged manual edits.
        // The two modes cannot overlap.
        cancelFab.setVisibility(hardware&&(editing||pendingCount>0)?View.VISIBLE:View.GONE);
        String cancelDescription=editing?"Exit profile editor":"Discard pending settings ("+pendingCount+")";
        cancelFab.setContentDescription(cancelDescription);
        cancelFab.setTooltipText(cancelDescription);
        cancelFab.setEnabled(editing?(state==null||!state.busy):ready&&pendingCount>0);
        cancelFab.setAlpha(cancelFab.isEnabled()?1f:.52f);
        boolean showApply=hardware && (editing || pendingCount>0);
        applyFab.setVisibility(showApply?View.VISIBLE:View.GONE);
        restoreFab.setVisibility(hardware && restores>0?View.VISIBLE:View.GONE);
        int restoreEnd=dp(16)+(showApply?dp(TUNING_ACTION_DP)+dp(10):0);
        android.widget.FrameLayout.LayoutParams restoreParams=
                (android.widget.FrameLayout.LayoutParams)restoreFab.getLayoutParams();
        if(restoreParams.getMarginEnd()!=restoreEnd){
            restoreParams.setMarginEnd(restoreEnd);
            restoreFab.setLayoutParams(restoreParams);
        }
        boolean hasActions = hardware && (editing || pendingCount > 0 || restores > 0);
        content.setPadding(dp(16),dp(8),dp(16),dp(hasActions ? TUNING_ACTION_DP + 36 : 20));
        applyFab.setContentDescription(editing?"Review and save profile":"Apply pending settings ("+pendingCount+")");
        restoreFab.setContentDescription("Restore changed settings ("+restores+")");
        applyFab.setTooltipText(editing?"Review and save profile":"Apply pending settings ("+pendingCount+")");
        restoreFab.setTooltipText("Restore changed settings ("+restores+")");
        applyFab.setEnabled(editing?profileDraft!=null && (state==null||!state.busy):ready && pendingCount>0);
        restoreFab.setEnabled(ready && restores>0);
        applyFab.setAlpha(applyFab.isEnabled()?1f:0.52f);
        restoreFab.setAlpha(restoreFab.isEnabled()?1f:0.52f);
        Map<String,String> pendingValues=new java.util.HashMap<>();
        if(editing)pendingValues.putAll(profileDraft.values());
        else for (RootController.BatchItem item:pending) pendingValues.put(item.key,item.requested);
        updatePendingLabels(content,pendingValues);
    }

    private void onRootStateChanged(RootController.State state) {
        if (state==null) return;
        RootController.State previous=previousState;
        previousState=state;
        boolean hadCoreDraft=rootController.hasPendingCoreEdits();
        rootController.reconcileCoreEdits(state);
        if(hadCoreDraft&&!rootController.hasPendingCoreEdits())cachedTabs.remove(20);
        if(!state.busy&&previous!=null&&previous.busy&&state.detail.startsWith("Thermal profiles:")
                &&!isFinishing()&&!isDestroyed())showThermalProfiles(state.detail);
        // Disconnect or uncertain outcomes invalidate every detached control.
        // Otherwise verify each page against its current dependencies when opened.
        if (!state.connected || state.snapshot==null) cachedTabs.clear();
        if (!state.busy && state.detail.contains("Pending edits changed externally:"))
            showNotice("Some pending values changed outside HYDRA. Review your edits.", Toast.LENGTH_LONG);
        boolean operation=isWriteDetail(state.detail);
        if (operation && !state.busy) {
            boolean completed=previous!=null && previous.busy;
            if (completed) {
                boolean applied=state.detail.startsWith("Batch / APPLIED") || (!state.detail.startsWith("Batch / ") && state.detail.contains(": APPLIED"));
                boolean warning=state.snapshot==null || state.detail.contains("Refresh failed")
                        || state.detail.contains("changed after verification")
                        || state.detail.contains("Another policy changed")
                        || state.detail.contains("became unavailable");
                String message=state.detail.startsWith("Batch / ")?state.detail.split("\\n",2)[0]:applied ? (warning?"Applied — refresh to verify":"Settings applied")
                        :state.detail.contains(": UNCHANGED")?"No change needed":"Not applied or outcome uncertain — refresh hardware";
                if(state.gpuNotice!=null)showNotice(state.gpuNotice,Toast.LENGTH_LONG);
                else if(state.cpuNotice!=null)showNotice(state.cpuNotice+
                        (state.detail.startsWith("Batch / ")?" Check Operations for batch results.":""),Toast.LENGTH_LONG);
                else if(state.detail.startsWith("ZRAM / ")&&!applied&&!isFinishing()&&!isDestroyed()){
                    trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Check ZRAM")
                            .setMessage(state.detail.split("\\n",2)[0]).setPositiveButton("OK",null).show());
                }else if((state.detail.startsWith("CPU hotplug / ")||state.detail.startsWith("CPU boost / "))&&!applied&&!isFinishing()&&!isDestroyed()){
                    trackAlert(new MaterialAlertDialogBuilder(this).setTitle(state.detail.startsWith("CPU boost / ")?"CPU boost":"CPU core control")
                            .setMessage(state.detail.split("\n",2)[0]).setPositiveButton("OK",null).show());
                }else showNotice(message, Toast.LENGTH_SHORT);
            }
        }
        if (renderedState!=state) {
            HardwareSnapshot.Page active=activeDiscoveryPage();
            if (state.busy && active!=null && state.snapshot!=null && state.snapshot.loaded(active)
                    && previous!=null && previous.snapshot==state.snapshot
                    && renderedPage==pageKey() && renderedState==previous) {
                disableContentButtons(content);
            } else {
                restoreTemporarilyDisabled();
                renderPreservingPosition();
            }
        }
        updateHeader(state);
        if (!state.busy) requestActivePage();
    }

    private void disableContentButtons(View view) {
        if (view instanceof MaterialButton || view instanceof androidx.appcompat.widget.SwitchCompat) {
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
        final int tab=pageKey();
        previousCards=renderedPage==pageKey()?new java.util.LinkedHashMap<>(cardBindings):java.util.Collections.emptyMap();
        try { render(); } finally { previousCards=java.util.Collections.emptyMap(); }
        final int generation=renderGeneration;
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                if (scroll.getViewTreeObserver().isAlive())
                    scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (pageKey()==tab && renderGeneration==generation) {
                    View card=key==null?null:groupAnchors.get(key);
                    scroll.scrollTo(0,Math.max(0,card==null?position:card.getTop()+delta));
                }
                return true;
            }
        });
    }

    private boolean stageOrApply(HardwareSnapshot snapshot,String key,String from,String to,RootController.BatchAction action) {
        if(rootController.hasPendingCoreEdits())return false;
        if(editingProfile!=null){
            if(snapshot==null || currentSnapshot()!=snapshot || rootController.automaticMode())return false;
            try{profileDraft.put(key,to);}
            catch(IllegalArgumentException ex){profileError(ex);return false;}
            renderPreservingPosition();
            showNotice("Profile draft updated", Toast.LENGTH_SHORT);
            return true;
        }
        boolean wasEmpty=rootController.stagedItems().isEmpty();
        boolean accepted=java.util.Objects.equals(from,to)
                ?rootController.removePending(snapshot,key)
                :rootController.stage(snapshot,new RootController.BatchItem(key,key+"\n"+from+" → "+to,to,action));
        if (accepted) {
            if(wasEmpty!=rootController.stagedItems().isEmpty()&&pageKey()==20){
                renderPreservingPosition();requestActivePage();
            }else updateHeader(rootController.state().getValue());
            showNotice(java.util.Objects.equals(from,to)?"Pending edit removed":"Pending — tap Apply to write", Toast.LENGTH_SHORT);
        }
        return accepted;
    }

    private String applyLabel() { return "Done"; }

    private static final class PendingLabel {
        final String key, name, original;
        final TextView value;
        PendingLabel(String key,String name,String original,TextView value) {
            this.key=key; this.name=name; this.original=original; this.value=value;
        }
    }

    // Preserve the actual MaterialButton for focus, click handling, and busy-state protection.
    private final class ControlButton extends MaterialButton {
        View visual;
        ControlButton() {
            super(MainActivity.this,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);
        }
        @Override public boolean performClick() {
            if (getTag() instanceof PendingLabel && rootController!=null && rootController.automaticMode()) {
                showNotice("Stop automatic switching before manual tuning.", Toast.LENGTH_SHORT);
                return true;
            }
            return super.performClick();
        }
        @Override public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            if (visual!=null) visual.setAlpha(enabled?1f:.45f);
        }
    }

    private void bindPending(MaterialButton button,String key) {
        String[] parts=button.getText().toString().split("  •  ",2);
        String name=parts[0],value=parts.length==2?parts[1]:"";
        String node=key.substring(key.lastIndexOf('/')+1);
        boolean numeric=key.contains("/queue/iosched/") || key.startsWith("/proc/sys/vm/") || SchedutilCatalog.rateKey(key) || node.equals("read_ahead_kb") || node.startsWith("cpu.uclamp.") ||
                (key.contains("/walt/") && java.util.Arrays.asList("hispeed_load","boost","up_rate_limit_us","down_rate_limit_us","pl").contains(node));
        TextView displayed=splitControl(button,name,value,!numeric);
        button.setTag(new PendingLabel(key,name,value,displayed));
    }

    private TextView splitControl(MaterialButton button,String name,String value) {
        return splitControl(button,name,value,true);
    }

    private TextView splitControl(MaterialButton button,String name,String value,boolean showChevron) {
        LinearLayout parent=(LinearLayout)button.getParent();
        int index=parent.indexOfChild(button);
        parent.removeView(button);
        android.widget.FrameLayout frame=new android.widget.FrameLayout(this);
        GuideValueRow visual=new GuideValueRow();
        visual.setGravity(Gravity.CENTER_VERTICAL);
        visual.setPadding(dp(12),dp(12),dp(12),dp(12));
        visual.setMinimumHeight(dp(52));
        visual.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        TextView left=label(name,14,R.color.hydra_on_surface,false);
        com.hydra.kernelmanager.hardware.KernelGuide.Entry guide=kernelGuide(name);
        TextView explanation=guide==null?null:guideText();
        if(guide!=null){
            visual.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            visual.setPadding(dp(12),dp(6),dp(12),dp(6));
            visual.addView(guideLabel(parent,left,name,guide,explanation),new LinearLayout.LayoutParams(0,-2,1f));
        }else visual.addView(left,new LinearLayout.LayoutParams(0,-2,1f));
        TextView right=label(value,14,R.color.hydra_on_surface,true);
        right.setGravity(Gravity.END);
        right.setPadding(dp(8),0,showChevron?dp(8):0,0);
        visual.value=right;
        visual.addView(right,new LinearLayout.LayoutParams(-2,-2));
        android.widget.ImageView arrow=new android.widget.ImageView(this);
        arrow.setImageResource(R.drawable.ic_dropdown);
        arrow.setColorFilter(color(R.color.hydra_muted));
        if (showChevron) visual.addView(arrow,new LinearLayout.LayoutParams(dp(20),dp(20)));
        button.setText("");
        button.setIcon(null);
        button.setContentDescription(name+(value.isEmpty()?"":", "+value));
        button.setMinimumHeight(dp(52));
        button.setInsetTop(0);
        button.setInsetBottom(0);
        frame.addView(button,new android.widget.FrameLayout.LayoutParams(-1,-1));
        frame.addView(visual,new android.widget.FrameLayout.LayoutParams(-1,-2,Gravity.CENTER_VERTICAL));
        if (button instanceof ControlButton) {
            ((ControlButton)button).visual=visual;
            visual.setAlpha(button.isEnabled()?1f:.45f);
        }
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=dp(5);
        parent.addView(frame,index,lp);
        if(explanation!=null)parent.addView(explanation,index+1,new LinearLayout.LayoutParams(-1,-2));
        return right;
    }

    /** Give the label the remaining width, rather than reserving half the row
     * for short values such as On/Off. Bound long values on narrow screens. */
    private final class GuideValueRow extends LinearLayout {
        TextView value;
        MaterialButton gear;
        GuideValueRow(){super(MainActivity.this);}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            if(value!=null&&View.MeasureSpec.getMode(widthSpec)!=View.MeasureSpec.UNSPECIFIED){
                int available=Math.max(0,View.MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight());
                int reserved=gear!=null&&gear.getVisibility()!=View.GONE?dp(40):0;
                int arrow=0;
                for(int i=0;i<getChildCount();i++)
                    if(getChildAt(i) instanceof android.widget.ImageView&&getChildAt(i).getVisibility()!=View.GONE)
                        arrow+=dp(20);
                int cap=Math.max(dp(56),(int)(available*(reserved>0?.55f:.48f))-reserved-arrow);
                if(value.getMaxWidth()!=cap)value.setMaxWidth(cap);
            }
            super.onMeasure(widthSpec,heightSpec);
        }
    }

    /** Inline span: the chevron travels with the last line of the label. */
    private final class GuideChevron extends android.text.style.ReplacementSpan {
        private final boolean expanded;
        private final android.graphics.Paint ink=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        GuideChevron(boolean expanded){
            this.expanded=expanded;
            ink.setColor(color(R.color.hydra_muted));
            ink.setStyle(android.graphics.Paint.Style.STROKE);
            ink.setStrokeWidth(dp(2));
            ink.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            ink.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }
        @Override public int getSize(android.graphics.Paint paint,CharSequence text,int start,int end,android.graphics.Paint.FontMetricsInt fm){
            return dp(17);
        }
        @Override public void draw(android.graphics.Canvas canvas,CharSequence text,int start,int end,float x,int top,int y,int bottom,android.graphics.Paint paint){
            float cx=x+dp(9),cy=y+(paint.ascent()+paint.descent())/2f;
            float dx=dp(3),dy=dp(2)*(expanded?-1f:1f);
            canvas.drawLine(cx-dx,cy-dy,cx,cy+dy,ink);
            canvas.drawLine(cx,cy+dy,cx+dx,cy-dy,ink);
        }
    }

    private void setGuideLabelText(TextView title,String name,boolean expanded){
        // A word joiner keeps the inline icon attached to the final word.
        android.text.SpannableString text=new android.text.SpannableString(name+"\u2060\uFFFC");
        text.setSpan(new GuideChevron(expanded),text.length()-1,text.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        title.setText(text);
    }

    private com.hydra.kernelmanager.hardware.KernelGuide.Entry kernelGuide(String name){
        return com.hydra.kernelmanager.hardware.KernelGuide.find(name,selected==GPU);
    }

    private TextView guideText(){
        TextView text=label("",13,R.color.hydra_muted,false);
        text.setPadding(dp(12),dp(8),dp(12),dp(8));
        text.setVisibility(View.GONE);
        return text;
    }

    /** A separate read-only target above the existing picker. No root or tuning callbacks. */
    private LinearLayout guideLabel(LinearLayout body,TextView title,String name,
            com.hydra.kernelmanager.hardware.KernelGuide.Entry guide,TextView explanation){
        LinearLayout header=new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(40));
        header.setFocusable(true);
        header.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(title,new LinearLayout.LayoutParams(-2,-2));
        String key=pageKey()+":"+String.valueOf(body.getTag())+":"+body.getChildCount()+":"+name.replace(" • Pending","");
        java.util.function.Consumer<Boolean> show=expanded->{
            if(expanded && explanation.getText().length()==0)explanation.setText(guide.text());
            explanation.setVisibility(expanded?View.VISIBLE:View.GONE);
            setGuideLabelText(title,name,expanded);
            header.setContentDescription(name+(expanded?", collapse explanation":", expand explanation"));
        };
        show.accept(expandedKernelGuides.contains(key));
        header.setOnClickListener(v->{
            boolean expanded=explanation.getVisibility()!=View.VISIBLE;
            if(expanded){
                if(expandedKernelGuides.size()>=256)expandedKernelGuides.clear();
                expandedKernelGuides.add(key);
            }else expandedKernelGuides.remove(key);
            show.accept(expanded);
        });
        // Wrap the actual label target at its natural width so the arrow follows the text.
        LinearLayout slot=new LinearLayout(this);
        slot.setGravity(Gravity.CENTER_VERTICAL);
        slot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        slot.addView(header,new LinearLayout.LayoutParams(-2,-2));
        return slot;
    }

    /** Gear sits immediately before the selected value, not after the label. */
    private void addControlGear(MaterialButton button,String key,String current,String description,Runnable action,boolean enabled){
        GuideValueRow visual=(GuideValueRow)((ControlButton)button).visual;
        visual.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        MaterialButton gear=compactIcon(visual,R.drawable.ic_settings,description,action);
        visual.removeView(gear);
        visual.addView(gear,visual.indexOfChild(visual.value),new LinearLayout.LayoutParams(dp(40),dp(48)));
        visual.gear=gear;
        visual.setPadding(dp(12),dp(2),dp(12),dp(2));
        gear.setIconSize(dp(20));
        gear.setTag(new GovernorGear(key,current));
        gear.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        gear.setEnabled(enabled);
    }

    private static final class GovernorGear{
        final String key,active;
        GovernorGear(String key,String active){this.key=key;this.active=active;}
    }
    private void updatePendingLabels(View view,Map<String,String> values) {
        if(view.getTag() instanceof GovernorGear){
            GovernorGear gear=(GovernorGear)view.getTag();
            String pending=values.get(gear.key);
            view.setVisibility(pending==null||pending.equals(gear.active)?View.VISIBLE:View.GONE);
        }
        if (view instanceof MaterialButton && view.getTag() instanceof PendingLabel) {
            MaterialButton button=(MaterialButton)view;
            PendingLabel binding=(PendingLabel)view.getTag();
            String value=values.get(binding.key);
            String saved=editingProfile==null?null:editingProfile.values.get(binding.key);
            String state=editingProfile==null?(value==null?"":"pending"):
                    value==null?"not saved":java.util.Objects.equals(saved,value)?"saved":"pending";
            String shown=editingProfile!=null?
                    (value==null?binding.original+"  ×":formatBatchValue(binding.key,value)+(state.equals("saved")?"  ✓":"  –")):
                    value==null?binding.original:(binding.original.isEmpty()?"":binding.original+" → ")+formatBatchValue(binding.key,value)+"  –";
            com.hydra.kernelmanager.hardware.ExtraControls.Spec extra=com.hydra.kernelmanager.hardware.ExtraControls.forKey(binding.key);
            if(extra!=null&&editingProfile==null)shown=value==null?binding.original:formatBatchValue(binding.key,value);
            binding.value.setText(shown);
            button.setContentDescription(binding.name+(shown.isEmpty()?"":", "+shown)+(state.isEmpty()?"":", "+state));
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) updatePendingLabels(group.getChildAt(i),values);
        }
    }

    private String pendingValue(String key){
        return editingProfile!=null?profileDraft.values().get(key):rootController.pendingValue(key);
    }
    private int pendingIndex(String key,List<?> choices,int current) {
        String pending=pendingValue(key);
        if (pending!=null)
            for (int i=0;i<choices.size();i++) if (pending.equals(String.valueOf(choices.get(i)))) return i;
        return current;
    }

    private static String formatBatchValue(String key,String value) {
        if (value==null) return "Unavailable";
        SystemTuningTransaction.Setting io=SystemTuningTransaction.schedulerSetting(key);
        if(io!=null){
            if(io.min==0 && io.max==1)return "1".equals(value)?"On":"Off";
            return io.unit.isEmpty()?value:value+" "+io.unit;
        }
        com.hydra.kernelmanager.hardware.ExtraControls.Spec extra=com.hydra.kernelmanager.hardware.ExtraControls.forKey(key);
        if(extra!=null)return com.hydra.kernelmanager.hardware.ExtraControls.display(extra,value);
        String node=key.substring(key.lastIndexOf('/')+1);
        if(SchedutilCatalog.rateKey(key))return value+" µs";
        GovernorTunableTransaction.Setting governorSetting=GovernorTunableTransaction.fromNode(node);
        if (key.contains("/walt/") && governorSetting!=null)
            return GovernorTunableTransaction.display(governorSetting,value);
        if (node.equals("scaling_min_freq") || node.equals("scaling_max_freq"))
            return HardwarePresentation.frequency(value,1000);
        if ((key.startsWith(GpuLimitTransaction.PATH+"/")||TuningProfile.standardGpuKey(key)) && (node.equals("min_freq") || node.equals("max_freq")))
            return HardwarePresentation.frequency(value,1000000);
        if (node.equals("cpu.uclamp.min")) return UclampTransaction.display(UclampTransaction.Setting.MIN,value);
        if (node.equals("cpu.uclamp.max")) return UclampTransaction.display(UclampTransaction.Setting.MAX,value);
        if (node.equals("hispeed_load") || node.equals("dirty_ratio") || node.equals("dirty_background_ratio")) return value+"%";
        if (node.endsWith("_rate_limit_us")) return value+" µs";
        if (node.equals("read_ahead_kb")) return value+" KiB";
        if (node.equals("dirty_expire_centisecs")||node.equals("dirty_writeback_centisecs"))return value+" cs";
        if (node.equals("cpus")||node.equals("cpuset.cpus")) return SchedulingPresentation.policyCores(value);
        return value;
    }

    private static String batchTitle(String key) {
        SystemTuningTransaction.Setting io=SystemTuningTransaction.schedulerSetting(key);
        if(io!=null)return "Storage / "+key.substring("/sys/block/".length(),key.indexOf("/queue/"))
                +" / "+io.requiredScheduler+" / "+io.label;
        com.hydra.kernelmanager.hardware.ExtraControls.Spec extra=com.hydra.kernelmanager.hardware.ExtraControls.forKey(key);
        if(extra!=null)return "Extras / "+extra.label;
        int split=key.lastIndexOf('/');
        String path=key.substring(0,split),node=key.substring(split+1),group;
        if(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(path)){
            group="CPU / "+path.substring("/sys/devices/system/cpu/".length(),path.length()-"/cpufreq".length());
        } else if (path.startsWith(GovernorTunableTransaction.ROOT)) {
            group="CPU / "+path.substring(GovernorTunableTransaction.ROOT.length()).replace("/walt"," / WALT");
        } else if (path.equals(GpuLimitTransaction.PATH)) group="GPU";
        else if (TuningProfile.standardGpuKey(key)) group="GPU / Devfreq";
        else if (TuningProfile.unifiedCpusetKey(key)) group="Cpuset / "+path.substring(path.lastIndexOf('/')+1)+" (v2)";
        else if (TuningProfile.unifiedClampKey(key)) group="Uclamp / "+path.substring(path.lastIndexOf('/')+1)+" (v2)";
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
            case "cpuset.cpus": case "cpus": name="Allowed CPUs"; break;
            case "cpu.uclamp.min": name="Minimum utilization"; break;
            case "cpu.uclamp.max": name="Maximum utilization"; break;
            case "hispeed_freq": name="Hispeed frequency"; break;
            case "hispeed_load": name="Hispeed load"; break;
            case "rate_limit_us": name="Rate limit"; break;
            case "up_rate_limit_us": name="Up rate limit"; break;
            case "down_rate_limit_us": name="Down rate limit"; break;
            case "rtg_boost_freq": name="RTG boost frequency"; break;
            case "hispeed_cond_freq": name="Conditional hispeed frequency"; break;
            case "adaptive_level_1": name="Adaptive level 1"; break;
            case "adaptive_low_freq": name="Adaptive low frequency"; break;
            case "adaptive_high_freq": name="Adaptive high frequency"; break;
            case "adaptive_level_2": name="Adaptive level 2"; break;
            case "pl": name="Predictive load"; break;
            case "boost": name="Governor boost"; break;
            case "swappiness": name="Swappiness"; break;
            case "vfs_cache_pressure": name="VFS cache pressure"; break;
            case "dirty_expire_centisecs": name="Dirty expiration"; break;
            case "dirty_writeback_centisecs": name="Dirty writeback interval"; break;
            case "page-cluster": name="Swap page cluster"; break;
            case "compaction_proactiveness": name="Compaction proactiveness"; break;
            case "dirty_ratio": name="Dirty ratio"; break;
            case "dirty_background_ratio": name="Dirty background ratio"; break;
            case "scheduler": name="I/O scheduler"; break;
            case "read_ahead_kb": name="Read-ahead"; break;
            case "nr_requests": name="Request queue depth"; break;
            case "nomerges": name="Request merging"; break;
            case "rq_affinity": name="Request affinity"; break;
            case "rotational": name="Rotational storage"; break;
            case "iostats": name="I/O statistics"; break;
            case "add_random": name="Add random"; break;
            default: name=node;
        }
        return group+" / "+name;
    }

    private void scanWithPendingWarning() { confirmPendingDiscard("Refresh hardware?",rootController::scan); }
    private void disconnectWithPendingWarning() { confirmPendingDiscard("Disconnect root?",rootController::disconnect); }
    private void confirmPendingDiscard(String title,Runnable action) {
        if (rootController.stagedItems().isEmpty()&&!rootController.hasPendingCoreEdits()) { action.run(); return; }
        trackAlert(new MaterialAlertDialogBuilder(this).setTitle(title)
                .setMessage("This discards pending edits without writing them.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Continue",(d,w)->{
                    rootController.clearStaged();rootController.discardCoreEdits();
                    updateHeader(rootController.state().getValue());
                    action.run();
                }).show());
    }

    private void confirmDiscardPendingEdits() {
        RootController.State state=rootController.state().getValue();
        if(editingProfile!=null||state==null||!state.connected||state.busy
                ||rootController.automaticMode()||state.snapshot==null)return;
        final HardwareSnapshot snapshot=state.snapshot;
        final List<RootController.BatchItem> pending=rootController.stagedItems();
        final java.util.Set<Integer> coreTarget=rootController.coreEdits().desired(snapshot);
        final int coreCount=rootController.coreEdits().pendingCount(snapshot);
        final int count=pending.size()+coreCount;
        if(count==0)return;
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle("Discard pending edits?")
                .setMessage("Discard all "+count+" pending "+(count==1?"edit":"edits")
                        +"? Current kernel settings and saved profiles will stay unchanged.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Discard",(d,w)->{
                    RootController.State current=rootController.state().getValue();
                    if(editingProfile!=null||current==null||!current.connected||current.busy
                            ||rootController.automaticMode()||current.snapshot!=snapshot
                            ||!pending.equals(rootController.stagedItems())
                            ||coreCount!=rootController.coreEdits().pendingCount(snapshot)
                            ||!coreTarget.equals(rootController.coreEdits().desired(snapshot))){
                        updateHeader(current);
                        showNotice("Pending edits changed. Review them again.", Toast.LENGTH_SHORT);
                        return;
                    }
                    rootController.clearStaged();rootController.discardCoreEdits();
                    if(pageKey()==20||pageKey()==25)renderPreservingPosition();else updateHeader(current);
                    requestActivePage();
                }).create();
        dialog.show();styleDialog(dialog);
    }

    private void showApplyReview() {
        if(editingProfile!=null){
            reviewProfileDraftWithCurrentSettings();
            return;
        }
        HardwareSnapshot snapshot=currentSnapshot();
        if(snapshot==null)return;
        if(rootController.hasPendingCoreEdits()){
            confirmCoreMask(CpuHotplugTransaction.inspect(snapshot),rootController.coreEdits().desired(snapshot),false);
            return;
        }
        showBatchReview(snapshot,rootController.stagedItems(),false);
    }


    /** Choose the scope of a profile save before doing any additional hardware reads. */
    private void reviewProfileDraftWithCurrentSettings(){
        if(editingProfile==null||profileDraft==null)return;
        final TuningProfile original=editingProfile;
        final ProfileDraft draft=profileDraft;
        final Map<String,String> selectedValues=draft.values();
        LinearLayout body=vertical();body.setPadding(dp(20),dp(8),dp(20),dp(12));
        final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
        choice(body,"Save edited settings",false,()->{
            holder[0].dismiss();
            persistProfileDraft(original,draft,selectedValues);
        });
        TextView edited=label("Keep previously saved and newly edited settings only.",13,R.color.hydra_muted,false);
        edited.setPadding(dp(4),dp(2),dp(4),dp(12));body.addView(edited);
        choice(body,"Include current settings",false,()->{
            holder[0].dismiss();
            saveDraftWithAllCurrentSettings(original,draft,selectedValues);
        });
        TextView all=label("Add current CPU, GPU, scheduling, memory and storage settings. Only saved or edited Extras are included.",13,R.color.hydra_muted,false);
        all.setPadding(dp(4),dp(2),dp(4),dp(8));body.addView(all);
        TextView notice=label("No kernel settings are applied.",12,R.color.hydra_muted,false);
        notice.setPadding(0,dp(8),0,0);
        body.addView(notice);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(body);
        holder[0]=new MaterialAlertDialogBuilder(this).setTitle("Save profile").setView(scroll)
                .setNegativeButton("Cancel",null).create();
        holder[0].show();styleDialog(holder[0]);
    }

    private void saveDraftWithAllCurrentSettings(TuningProfile original,ProfileDraft draft,Map<String,String> selectedValues){
        if(editingProfile!=original||profileDraft!=draft||!selectedValues.equals(draft.values()))return;
        final java.util.EnumSet<HardwareSnapshot.Page> pages=java.util.EnumSet.of(
                HardwareSnapshot.Page.CPU,HardwareSnapshot.Page.GPU,HardwareSnapshot.Page.CPUSET,
                HardwareSnapshot.Page.UCLAMP,HardwareSnapshot.Page.GOVERNOR,HardwareSnapshot.Page.MEMORY,
                HardwareSnapshot.Page.STORAGE);
        if(!rootController.prepareProfilePages(pages,fresh->{
            if(isFinishing()||isDestroyed()||editingProfile!=original||profileDraft!=draft)return;
            if(!selectedValues.equals(draft.values())){
                showNotice("Draft changed. Open save again.", Toast.LENGTH_SHORT);return;
            }
            if(fresh==null||currentSnapshot()!=fresh){
                showNotice("Could not read all settings. Retry or save edited settings only.", Toast.LENGTH_LONG);return;
            }
            for(HardwareSnapshot.Page page:pages)if(!fresh.loaded(page)){
                showNotice("Could not read all settings. Retry or save edited settings only.", Toast.LENGTH_LONG);return;
            }
            Map<String,String> candidates=ProfileDraft.withCurrentOptions(selectedValues,ProfilePlanner.capture(fresh,pages));
            persistProfileDraft(original,draft,candidates);
        }))showNotice("Root is not ready. Retry or save edited settings only.", Toast.LENGTH_LONG);
    }

    private void persistProfileDraft(TuningProfile original,ProfileDraft draft,Map<String,String> values){
        if(isFinishing()||isDestroyed()||editingProfile!=original||profileDraft!=draft)return;
        try{
            if(values.size()>TuningProfile.MAX_SETTINGS){
                showNotice("All settings exceed the "+TuningProfile.MAX_SETTINGS+" setting profile limit. Save edited settings only.", Toast.LENGTH_LONG);return;
            }
            ProfileDraft.validatePairs(values);
            boolean current=false;
            for(TuningProfile stored:profiles().list())
                if(stored.id.equals(original.id)&&stored.encode().equals(original.encode())){current=true;break;}
            if(!current){showNotice("Profile changed. Reopen it before saving.", Toast.LENGTH_LONG);return;}
            TuningProfile profile=new TuningProfile(original.id,original.name,original.device,values);
            if(!profiles().save(profile)){showNotice("Could not save profile", Toast.LENGTH_LONG);return;}
            showNotice("Profile saved", Toast.LENGTH_SHORT);
            endProfileEditor();selectNavigation(HOME);showProfiles();
        }catch(RuntimeException e){profileError(e);}
    }

    private void showRestoreReview() {
        HardwareSnapshot snapshot=currentSnapshot();
        if(snapshot==null||rootController.hasPendingCoreEdits())return;
        List<RootController.BatchItem> regular=rootController.restoreCandidates(snapshot);
        java.util.Set<Integer> cores=rootController.stagedItems().isEmpty()
                ?rootController.coreEdits().restoreTarget(snapshot):java.util.Collections.emptySet();
        if(cores.isEmpty()){showBatchReview(snapshot,regular,true);return;}
        Runnable restoreCores=()->confirmCoreMask(CpuHotplugTransaction.inspect(snapshot),cores,true);
        if(regular.isEmpty()){restoreCores.run();return;}
        // A restore may recreate policies: never combine both types of writes.
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle("Restore").setItems(new String[]{"Kernel settings","CPU cores"},(d,w)->{
                    if(currentSnapshot()!=snapshot)return;
                    if(w==0)showBatchReview(snapshot,regular,true);else restoreCores.run();
                }).setNegativeButton("Cancel",null).create();
        dialog.show();styleDialog(dialog);
    }

    private int dialogBorder() {
        return color(R.color.hydra_outline);
    }

    // Keep native Material dialogs in Minimalist, including nested confirmations.
    private void trackAlert(androidx.appcompat.app.AlertDialog dialog) {
        activeDialogs.add(dialog);
        if(Appearance.signatureTheme(this))ProfileDialogStyle.decorate(dialog);
    }

    private void styleDialog(androidx.appcompat.app.AlertDialog dialog) {
        activeDialogs.add(dialog);
        ProfileDialogStyle.decorate(dialog);
    }

    private android.graphics.drawable.Drawable selectionBackground(boolean selected) {
        int surface=color(R.color.hydra_surface),ink=SignatureStyle.accent(this);
        android.graphics.drawable.GradientDrawable fill=selected?roundedSurface(
                androidx.core.graphics.ColorUtils.blendARGB(surface,ink,.10f),ink,6):null;
        return new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(ink,32)),
                fill,roundedSurface(android.graphics.Color.WHITE,0,6));
    }

    private void styleValuePicker(androidx.appcompat.app.AlertDialog dialog,int initial) {
        styleValuePicker(dialog,initial,null);
    }

    private void styleValuePicker(androidx.appcompat.app.AlertDialog dialog,int initial,boolean[] blocked) {
        styleDialog(dialog);
        android.widget.ListView list=dialog.getListView();
        if (list==null) return;
        android.widget.ListAdapter original=list.getAdapter();
        if (original==null) return;
        final int selected=initial;
        final int[] activePosition={initial};
        final android.widget.AdapterView.OnItemClickListener listener=list.getOnItemClickListener();
        final int count=original.getCount();
        final String[] labels=new String[count];
        for(int i=0;i<count;i++) labels[i]=String.valueOf(original.getItem(i));
        android.widget.ArrayAdapter<String> adapter=new android.widget.ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,labels) {
            @Override public boolean areAllItemsEnabled(){return blocked==null;}
            @Override public boolean isEnabled(int position){return blocked==null || !blocked[position];}
            @Override public View getView(int position,View convertView,android.view.ViewGroup parent) {
                android.widget.FrameLayout wrapper;
                LinearLayout row;
                TextView title,marker;
                if(convertView instanceof android.widget.FrameLayout && convertView.getTag() instanceof View[]){
                    wrapper=(android.widget.FrameLayout)convertView;
                    View[] views=(View[])wrapper.getTag();
                    row=(LinearLayout)views[0];title=(TextView)views[1];marker=(TextView)views[2];
                }else{
                    row=new LinearLayout(MainActivity.this);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(14),dp(10),dp(14),dp(10));
                    row.setMinimumHeight(dp(52));
                    title=label("",15,R.color.hydra_on_surface,false);
                    row.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
                    marker=label("",17,R.color.hydra_primary,true);
                    marker.setGravity(Gravity.CENTER);
                    row.addView(marker,new LinearLayout.LayoutParams(dp(24),-2));
                    wrapper=new android.widget.FrameLayout(MainActivity.this);
                    wrapper.setPadding(dp(20),dp(3),dp(20),dp(3));
                    wrapper.addView(row,new android.widget.FrameLayout.LayoutParams(-1,-2));
                    wrapper.setTag(new View[]{row,title,marker});
                }
                boolean active=activePosition[0]==position;
                wrapper.setEnabled(isEnabled(position));
                row.setAlpha(isEnabled(position)?1f:.55f);
                row.setBackground(selectionBackground(active));
                title.setText(getItem(position));
                title.setTextColor(active?SignatureStyle.accent(MainActivity.this):color(R.color.hydra_on_surface));
                title.setTypeface(null,active?android.graphics.Typeface.BOLD:android.graphics.Typeface.NORMAL);
                marker.setText(active?"✓":"");
                return wrapper;
            }
        };
        list.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        list.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setPadding(0,dp(6),0,dp(6));
        list.setClipToPadding(false);
        list.setAdapter(adapter);
        list.setChoiceMode(android.widget.ListView.CHOICE_MODE_SINGLE);
        list.clearChoices();
        if(selected>=0 && selected<count)list.setItemChecked(selected,true);
        adapter.notifyDataSetChanged();
        list.setOnItemClickListener((parent,view,position,id)->{
            if(!adapter.isEnabled(position))return;
            activePosition[0]=position;list.setItemChecked(position,true);
            if(listener!=null) listener.onItemClick(parent,view,position,id);
            adapter.notifyDataSetChanged();
        });
        if(selected>=0) list.setSelection(selected);
    }

    private void showBatchReview(HardwareSnapshot snapshot,List<RootController.BatchItem> items,boolean restore) {
        if (items.isEmpty()) {
            showNotice(restore?"Nothing to restore":"No pending changes", Toast.LENGTH_SHORT);
            return;
        }
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(18),dp(20),dp(18));
        body.addView(label(restore?"Restore":"Apply",22,R.color.hydra_on_surface,true));
        LinearLayout toolbar=new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        MaterialButton select=headerAction(toolbar,"Clear all","Toggle all settings",()->{});
        MaterialButton save=null;
        if (!restore) {
            save=headerAction(toolbar,"Save to profile","Save selected settings to a profile",()->{});
        }
        // Equal-width actions fit the review on narrow screens without horizontal clipping.
        for(int i=0;i<toolbar.getChildCount();i++){
            MaterialButton action=(MaterialButton)toolbar.getChildAt(i);
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,-2,1f);
            if(i>0)slot.setMarginStart(dp(6));
            action.setLayoutParams(slot);action.setMinHeight(dp(48));
            action.setPadding(dp(4),dp(6),dp(4),dp(6));
            action.setLetterSpacing(0f);action.setGravity(Gravity.CENTER);
            action.setMaxLines(2);
        }
        TextView selectedCount=label("",13,R.color.hydra_muted,false);
        selectedCount.setPadding(0,dp(6),0,0);
        body.addView(selectedCount);
        LinearLayout.LayoutParams toolbarParams=new LinearLayout.LayoutParams(-1,-2);
        toolbarParams.topMargin=dp(8);
        toolbarParams.bottomMargin=dp(8);
        body.addView(toolbar,toolbarParams);

        ScrollView reviewScroll=new ScrollView(this);
        reviewScroll.setFillViewport(false);
        LinearLayout list=vertical();
        reviewScroll.addView(list);
        int screenHeight=getResources().getDisplayMetrics().heightPixels;
        body.addView(reviewScroll,new LinearLayout.LayoutParams(-1,
                Math.min(Math.min(dp(360),screenHeight/3),dp(72*items.size()))));
        java.util.ArrayList<com.google.android.material.checkbox.MaterialCheckBox> checks=new java.util.ArrayList<>();
        java.util.ArrayList<LinearLayout> rows=new java.util.ArrayList<>();
        for (int i=0;i<items.size();i++) {
            RootController.BatchItem item=items.get(i);
            String from=RootController.batchValue(snapshot,item.key);
            String name=batchTitle(item.key);
            String change=formatBatchValue(item.key,from)+" → "+formatBatchValue(item.key,item.requested);
            boolean gpuWarning=item.key.startsWith(GpuLimitTransaction.PATH+"/") &&
                    (item.key.endsWith("/min_freq") || item.key.endsWith("/max_freq")) &&
                    RootController.batchGpuWarningRequired(snapshot,Long.parseLong(item.requested));
            LinearLayout row=new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(64));
            row.setPadding(dp(6),dp(6),dp(10),dp(6));
            row.setBackground(selectionBackground(true));
            com.google.android.material.checkbox.MaterialCheckBox check=new com.google.android.material.checkbox.MaterialCheckBox(this);
            styleCheck(check);
            check.setChecked(true);
            check.setContentDescription(name+", "+change+(gpuWarning?", above reported GPU maximum":""));
            row.addView(check,new LinearLayout.LayoutParams(dp(48),dp(48)));
            LinearLayout detail=vertical();
            detail.addView(label(name,14,R.color.hydra_on_surface,true));
            TextView value=label(change,13,R.color.hydra_muted,false);
            value.setPadding(0,dp(3),0,0);
            detail.addView(value);
            if (gpuWarning) detail.addView(label("Above reported GPU maximum",12,R.color.hydra_muted,false));
            com.hydra.kernelmanager.hardware.ExtraControls.Spec extra=com.hydra.kernelmanager.hardware.ExtraControls.forKey(item.key);
            if(extra!=null&&!extra.warning.isEmpty()){
                TextView caution=label(extra.warning,12,R.color.hydra_muted,false);
                caution.setPadding(0,dp(5),0,0);detail.addView(caution);
            }
            row.addView(detail,new LinearLayout.LayoutParams(0,-2,1f));
            detail.setOnClickListener(v->check.setChecked(!check.isChecked()));
            LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(-1,-2);
            rowParams.bottomMargin=dp(6);
            list.addView(row,rowParams);
            rows.add(row);
            checks.add(check);
        }
        TextView note=label("",12,R.color.hydra_muted,false);
        note.setPadding(0,dp(8),0,0);
        ScrollView warningScroll=new ScrollView(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int cap=Math.min(dp(112),getResources().getDisplayMetrics().heightPixels/6);
                super.onMeasure(widthSpec,View.MeasureSpec.makeMeasureSpec(cap,View.MeasureSpec.AT_MOST));
            }
        };
        warningScroll.addView(note,new ScrollView.LayoutParams(-1,-2));
        body.addView(warningScroll,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout actions=new LinearLayout(this);
        actions.setId(R.id.hydra_notice_anchor);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        MaterialButton cancel=headerAction(actions,"Cancel","Cancel",()->{});
        MaterialButton confirm=headerAction(actions,restore?"Restore":"Apply",restore?"Restore":"Apply",()->{});
        for (MaterialButton b:new MaterialButton[]{cancel,confirm}) {
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(48),1f);
            p.setMarginStart(dp(4)); p.setMarginEnd(dp(4));
            b.setLayoutParams(p);
            b.setTextSize(14);
            b.setGravity(Gravity.CENTER);
        }
        outlineButton(confirm,Appearance.signatureTheme(this));
        LinearLayout.LayoutParams actionParams=new LinearLayout.LayoutParams(-1,-2);
        actionParams.topMargin=dp(14);
        body.addView(actions,actionParams);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setView(body).create();
        dialog.show();
        styleDialog(dialog);
        cancel.setOnClickListener(v->dialog.dismiss());
        confirm.setOnClickListener(v->{
            java.util.ArrayList<RootController.BatchItem> selectedItems=new java.util.ArrayList<>();
            for (int k=0;k<items.size();k++) if (checks.get(k).isChecked()) selectedItems.add(items.get(k));
            if (selectedItems.isEmpty()) return;
            String problem=ProfilePlanner.selectionProblem(snapshot,selectedItems);
            if (problem!=null) {
                showNotice(problem, Toast.LENGTH_SHORT);
                return;
            }
            dialog.dismiss();
            boolean accepted=restore?rootController.runRestoreBatch(snapshot,selectedItems):rootController.runBatch(snapshot,selectedItems);
            if (!accepted)
                showNotice("State changed. Reopen review.", Toast.LENGTH_SHORT);
        });
        final MaterialButton saveButton=save;
        if (!restore) {
            save.setOnClickListener(v->{
                if (currentSnapshot()!=snapshot) {
                    showNotice("State changed. Reopen review.", Toast.LENGTH_SHORT); return;
                }
                Map<String,String> values=new java.util.LinkedHashMap<>();
                for (int i=0;i<items.size();i++)
                    if (checks.get(i).isChecked() && TuningProfile.valid(items.get(i).key,items.get(i).requested))
                        values.put(items.get(i).key,items.get(i).requested);
                if (values.isEmpty()) return;
                dialog.dismiss();
                chooseProfileSaveTarget(values);
            });
        }
        Runnable update=()->{
            int count=0;
            List<RootController.BatchItem> selection=new ArrayList<>();
            boolean cpuset=false,profileEligible=false,sharedSchedutil=false,advancedVm=false,ioTunable=false;
            for (int i=0;i<checks.size();i++) if (checks.get(i).isChecked()) {
                count++;
                RootController.BatchItem item=items.get(i);
                selection.add(item);
                cpuset|=item.key.startsWith("/dev/cpuset/")||TuningProfile.unifiedCpusetKey(item.key);
                profileEligible|=TuningProfile.valid(item.key,item.requested);
                ioTunable|=SystemTuningTransaction.schedulerSetting(item.key)!=null;
                sharedSchedutil|=item.key.equals(SchedutilCatalog.GLOBAL+"/"+SchedutilCatalog.RATE);
                if(item.key.startsWith(SystemTuningTransaction.VM+"/")){
                    SystemTuningTransaction.Setting setting=TuningProfile.system(item.key.substring(item.key.lastIndexOf('/')+1));
                    advancedVm|=setting!=null&&setting.advancedVm();
                }
            }
            selectedCount.setText(count+" of "+items.size()+" selected");
            String problem=ProfilePlanner.selectionProblem(snapshot,selection);
            confirm.setEnabled(count>0&&problem==null);
            for (int k=0;k<checks.size();k++) rows.get(k).setBackground(selectionBackground(checks.get(k).isChecked()));
            select.setText(count==checks.size()?"Clear all":"Select all");
            if (saveButton!=null) saveButton.setEnabled(profileEligible&&!sharedSchedutil&&!advancedVm&&!ioTunable);
            String warning=count>1?"Stops on failure; earlier changes remain.":"";
            if(problem!=null)warning=problem;
            if(sharedSchedutil)warning+=(warning.isEmpty()?"":"\n")+"Shared schedutil affects all active policies and cannot be saved in a profile.";
            if(ioTunable)warning+=(warning.isEmpty()?"":"\n")+"Scheduler settings are manual only. Review changes to I/O latency and throughput.";
            if(advancedVm)warning+=(warning.isEmpty()?"":"\n")+"Advanced VM changes affect system-wide memory behavior and are manual only. Use small adjustments; review before applying.";
            for(int i=0;i<items.size();i++)if(checks.get(i).isChecked()){
                String key=items.get(i).key;
                if(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(key.substring(0,key.lastIndexOf('/')))){
                    warning+=(warning.isEmpty()?"":"\n")+"Legacy CPU controls require a verified shared policy. Manual edits have no restore history.";
                    break;
                }
            }
            // Detailed Extras warnings stay inside the scrollable review rows.
            for(int i=0;i<items.size();i++)if(checks.get(i).isChecked()
                    && com.hydra.kernelmanager.hardware.ExtraControls.forKey(items.get(i).key)!=null){
                warning+=(warning.isEmpty()?"":"\n")+"Review the warnings under each Extras setting.";
                break;
            }
            if (cpuset) warning+=(warning.isEmpty()?"":"\n")+"CPU masks affect the whole group.";
            if ((!restore && count<checks.size()) || (restore && !rootController.stagedItems().isEmpty()))
                warning+=(warning.isEmpty()?"":"\n")+(restore?"Pending changes will be discarded.":"Unselected changes will be discarded.");
            note.setText(warning);
            warningScroll.setVisibility(warning.isEmpty()?View.GONE:View.VISIBLE);
        };
        final boolean[] bulk={false};
        for (com.google.android.material.checkbox.MaterialCheckBox check:checks)
            check.setOnCheckedChangeListener((v,checked)->{if(!bulk[0])update.run();});
        select.setOnClickListener(v->{
            boolean all=true;
            for (com.google.android.material.checkbox.MaterialCheckBox check:checks) all&=check.isChecked();
            bulk[0]=true;
            for (com.google.android.material.checkbox.MaterialCheckBox check:checks) check.setChecked(!all);
            bulk[0]=false;
            update.run();
        });
        update.run();
    }

    private void renderDiscovery(int section) {
        RootController.State state=rootController.state().getValue();
        if (state==null) return;
        HardwareSnapshot data=state.snapshot;
        if (data==null || !state.connected) {
            LinearLayout actions=panel(state.busy?"Loading hardware":"Hardware unavailable");
            actions.addView(label(state.busy?"Discovering supported kernel settings…":state.title,
                    14,R.color.hydra_muted,false));
            if (!state.busy) {
                if (!isWriteDetail(state.detail))
                    actions.addView(label(state.detail,13,R.color.hydra_muted,false));
                choice(actions,state.connected?"Retry":"Connect to root",false,
                        state.connected?this::scanWithPendingWarning:rootController::connect);
            }
            return;
        }
        HardwareSnapshot.Page page=activeDiscoveryPage();
        if(section==CPU && cpuPage==0 && !data.loaded(HardwareSnapshot.Page.GOVERNOR)
                && data.loaded(HardwareSnapshot.Page.CPU)){
            // A missing governor interface must not make basic CPU controls unavailable.
            LinearLayout actions=panel("Governor settings");
            if(state.busy)actions.addView(label("Discovering governor controls…",13,R.color.hydra_muted,false));
            else choice(actions,"Retry governor discovery",false,()->rootController.ensurePage(HardwareSnapshot.Page.GOVERNOR,true));
            showCpu(data);
            return;
        }
        if (page!=null && !data.loaded(page)) {
            LinearLayout actions=panel(state.busy?"Loading…":"Hardware");
            if (state.busy) {
                android.widget.ProgressBar progress=new android.widget.ProgressBar(this);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(32),dp(32));
                lp.gravity=Gravity.CENTER_HORIZONTAL;
                lp.topMargin=dp(12); lp.bottomMargin=dp(12);
                actions.addView(progress,lp);
            } else {
                choice(actions,"Retry",false,()->rootController.ensurePage(page,true));
                if(section==CPU && cpuPage==0)
                    choice(actions,"Load CPU policies only",false,()->rootController.ensurePage(HardwareSnapshot.Page.CPU,true));
            }
            return;
        }
        if (section==CPU) {
            if (cpuPage==0) showCpu(data); else showScheduling(data);
        }
        else if (section==GPU) showGpu(data.gpu);
        else showSystem(data);
    }

    private LinearLayout metric(LinearLayout body, String name, String value) {
        GuideValueRow row = new GuideValueRow();
        row.setGravity(Gravity.CENTER_VERTICAL);
        // Match the inner horizontal inset of outlined tuning controls.
        row.setPadding(dp(12), dp(9), dp(12), dp(9));
        TextView key = label(name, 13, R.color.hydra_muted, false);
        TextView val = label(value, 14, R.color.hydra_on_surface, true);
        val.setGravity(Gravity.END);
        com.hydra.kernelmanager.hardware.KernelGuide.Entry guide=kernelGuide(name);
        TextView explanation=guide==null?null:guideText();
        row.addView(guide==null?key:guideLabel(body,key,name,guide,explanation),new LinearLayout.LayoutParams(0,-2,1f));
        val.setPadding(dp(12),0,0,0);
        row.value=val;
        row.addView(val, new LinearLayout.LayoutParams(-2, -2));
        if(guide!=null)row.setPadding(dp(12),dp(3),dp(12),dp(3));
        body.addView(row);
        if(explanation!=null)body.addView(explanation,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }

    /** Match ONYX's compact information affordance: same baseline as the
     * card heading, at its trailing edge. Details stay read-only and lazy. */
    private void details(LinearLayout body, List<HardwareSnapshot.Device> devices) {
        details(body,devices,null);
    }

    private void details(LinearLayout body,List<HardwareSnapshot.Device> devices,View control) {
        if(devices.isEmpty() || body.getChildCount()==0 || !(body.getChildAt(0) instanceof TextView))return;
        String name=((TextView)body.getChildAt(0)).getText().toString();
        attachPanelInfo(body,control,()->showHardwareDetails(name,devices));
    }

    /** Shared trailing information affordance for hardware and Settings cards. */
    private void attachPanelInfo(LinearLayout body,View control,Runnable action){
        if(body.getChildCount()==0||!(body.getChildAt(0) instanceof TextView))return;
        TextView title=(TextView)body.getChildAt(0);
        String name=title.getText().toString();
        body.removeViewAt(0);
        LinearLayout header=new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
        if(control!=null)header.addView(control,new LinearLayout.LayoutParams(-2,-2));
        TextView info=new TextView(this);
        info.setText("ⓘ");
        info.setTextSize(20);
        info.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        info.setTextColor(color(R.color.hydra_muted));
        info.setGravity(Gravity.CENTER);
        info.setIncludeFontPadding(false);
        info.setPadding(0,0,0,0);
        info.setContentDescription(name+" information");
        info.setTooltipText("Details");
        info.setFocusable(true);
        info.setOnClickListener(v->action.run());
        header.addView(info,new LinearLayout.LayoutParams(dp(32),dp(24)));
        body.addView(header,0,new LinearLayout.LayoutParams(-1,-2));
    }

    private void settingsInfo(LinearLayout body,String message){
        if(body.getChildCount()==0||!(body.getChildAt(0) instanceof TextView))return;
        String name=((TextView)body.getChildAt(0)).getText().toString();
        attachPanelInfo(body,null,()->{
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                    .setTitle(name).setMessage(message).setPositiveButton("OK",null).create();
            dialog.show();styleDialog(dialog);
            TextView text=dialog.findViewById(android.R.id.message);
            if(text!=null)text.setTextIsSelectable(true);
        });
    }

    private void showHardwareDetails(String title,List<HardwareSnapshot.Device> devices){
        StringBuilder message=new StringBuilder();
        for(HardwareSnapshot.Device device:devices){
            if(message.length()>0)message.append("\n\n");
            String vendor = VendorGpuReport.describe(device);
            if (!vendor.isEmpty()) message.append(vendor).append("\n\nRaw details\n");
            message.append(device.path);
            for(Map.Entry<String,String> field:device.fields.entrySet())
                message.append('\n').append(field.getKey()).append(": ").append(field.getValue());
        }
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(title).setMessage(message.toString()).setPositiveButton("OK",null).create();
        dialog.show();
        styleDialog(dialog);
        TextView text=dialog.findViewById(android.R.id.message);
        if(text!=null)text.setTextIsSelectable(true);
    }

    private void showCpu(HardwareSnapshot data) {
        if(editingProfile==null)showCoreControl(data);
        List<HardwareSnapshot.Device> devices=data.cpu;
        if (devices.isEmpty()) {
            card("CPU", "Unavailable", "");
            return;
        }
        for (HardwareSnapshot.Device d : devices) {
            String title="CPU / "+(com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(d.path)
                    ? basename(d.path.substring(0,d.path.length()-"/cpufreq".length())) : basename(d.path));
            List<HardwareSnapshot.Device> governors=data.loaded(HardwareSnapshot.Page.GOVERNOR)
                    ?SchedulingPresentation.policyGovernorCards(data,d.path):java.util.Collections.emptyList();
            List<HardwareSnapshot.Device> dependencies=new ArrayList<>();
            dependencies.add(d);dependencies.addAll(governors);
            List<Object> signature=cardSignature(data,dependencies);
            signature.add(rootController.automaticMode());
            signature.add(rootController.stagedItems().isEmpty());
            signature.add(AutoProfileService.isActive());
            signature.add(hasPendingCoreChanges(data));
            for(HardwareSnapshot.Device shared:SchedulingPresentation.sharedGovernorCards(data)){
                signature.add(shared.path);signature.add(shared.fields);
            }
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            metric(body, "Cores", SchedulingPresentation.policyCores(d.value("related_cpus")));
            metric(body, "Current frequency", freq(d, "scaling_cur_freq", 1000));
            if (com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.isLegacy(d.path)) {
                addLegacyCpuControls(body,d);
            } else addCpuControls(body, d, data);
            if(rootController.hasPendingCoreEdits())lockPolicyControls(body);
            details(body, java.util.Collections.singletonList(d));
        }
    }

    private void lockPolicyControls(View view){
        if(view instanceof MaterialButton||view instanceof androidx.appcompat.widget.SwitchCompat)view.setEnabled(false);
        if(view instanceof android.view.ViewGroup){
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)lockPolicyControls(group.getChildAt(i));
        }
    }
    private boolean coreDraftUiReady(HardwareSnapshot snapshot){
        return snapshot!=null&&currentSnapshot()==snapshot&&editingProfile==null&&!pendingAutomaticStart
                &&!AutoProfileService.isActive()&&!rootController.automaticMode()&&rootController.stagedItems().isEmpty();
    }
    private boolean coreUiReady(HardwareSnapshot snapshot){
        return coreDraftUiReady(snapshot)&&!rootController.hasPendingCoreEdits();
    }

    private void showCoreControl(HardwareSnapshot data){
        LinearLayout body=panel("CPU core control");
        CpuHotplugTransaction.Topology topology=CpuHotplugTransaction.inspect(data);
        boolean ready=coreDraftUiReady(currentSnapshot());
        // Automatic discovery runs once; explicit refresh remains available for retry.
        TextView title=(TextView)body.getChildAt(0);
        body.removeViewAt(0);
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        TextView coreExplanation=guideText();
        header.addView(guideLabel(body,title,"CPU core control",kernelGuide("CPU core control"),coreExplanation),new LinearLayout.LayoutParams(0,-2,1f));
        MaterialButton refresh=compactIcon(header,R.drawable.ic_core_refresh,"Refresh CPU core control",()->{
            HardwareSnapshot live=currentSnapshot();
            if(!coreUiReady(live)||!rootController.loadCoreControl(live))
                showNotice("Stop automatic profiles and finish pending edits first.", Toast.LENGTH_LONG);
        });
        refresh.setIconSize(dp(17));
        refresh.setLayoutParams(new LinearLayout.LayoutParams(dp(40),dp(40)));
        refresh.setTooltipText("Refresh cores");
        refresh.setEnabled(coreUiReady(currentSnapshot()));
        TextView info=new TextView(this);
        info.setText("ⓘ");info.setTextSize(20);info.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        info.setGravity(Gravity.CENTER);info.setTextColor(color(R.color.hydra_muted));
        info.setContentDescription("CPU core control information");info.setTooltipText("Details");
        info.setOnClickListener(v->{
            String message="Select cores, then Apply. To reuse a tested mask at boot, enable a boot profile without CPU or scheduling settings. Restore returns to the original verified mask in this app session. CPU0 and at least two online cores are protected. Each offline write checks Cpuset dependencies. Core changes can invalidate CPU policy restore history.";
            HardwareSnapshot.Device device=CpusetTransaction.find(data,CpuHotplugTransaction.INFO);
            if(device!=null)message+="\n\n"+device.fields.toString();
            trackAlert(new MaterialAlertDialogBuilder(this).setTitle("CPU core control").setMessage(message).setPositiveButton("OK",null).show());
        });
        header.addView(info,new LinearLayout.LayoutParams(dp(32),dp(40)));
        body.addView(header,0,new LinearLayout.LayoutParams(-1,-2));
        body.addView(coreExplanation,1,new LinearLayout.LayoutParams(-1,-2));
        if(topology==null){
            body.addView(label(CpusetTransaction.find(data,CpuHotplugTransaction.INFO)==null
                    ?(!rootController.stagedItems().isEmpty()?"Finish pending edits to load core controls.":
                            AutoProfileService.isActive()||rootController.automaticMode()?"Stop automatic profiles to load core controls.":"Discovering core controls…")
                    :"Core controls unavailable or read-only.",12,R.color.hydra_muted,false));
            addGlobalBoostControl(body,data);
            return;
        }
        java.util.Set<Integer> desired=rootController.coreEdits().desired(data);
        for(int start=0;start<topology.present.size();start+=4){
            LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
            body.addView(row,new LinearLayout.LayoutParams(-1,-2));
            for(int col=0;col<4;col++){
                int index=start+col;
                if(index>=topology.present.size()){
                    row.addView(new View(this),new LinearLayout.LayoutParams(0,1,1f));continue;
                }
                int cpu=topology.present.get(index);
                boolean online=desired.contains(cpu),pending=online!=topology.online.contains(cpu);
                String status=cpu==0?"Protected":online?"Online":"Offline";
                java.util.Set<Integer> next=new java.util.TreeSet<>(desired);
                if(online)next.remove(cpu);else next.add(cpu);
                MaterialButton tile=choice(row,"CPU "+cpu+"\n"+status+(pending?" *":""),online,()->{
                    HardwareSnapshot live=currentSnapshot();
                    if(!coreDraftUiReady(live)||!topology.sameTopology(CpuHotplugTransaction.inspect(live))
                            ||!rootController.stageCoreMask(live,next))return;
                    cachedTabs.remove(20);renderPreservingPosition();
                });
                tile.setGravity(Gravity.CENTER);tile.setTextSize(12);tile.setPadding(dp(2),dp(4),dp(2),dp(4));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(62),1f);
                lp.setMargins(dp(2),dp(2),dp(2),dp(2));tile.setLayoutParams(lp);
                tile.setEnabled(ready&&topology.canToggle(cpu)&&CpuHotplugTransaction.plan(topology,next)!=null);
                if(Appearance.signatureTheme(this)){
                    int gray=color(R.color.hydra_signature_core_inactive);
                    tile.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},
                            new int[]{gray,online?android.graphics.Color.WHITE:gray}));
                }
            }
        }
        if(rootController.hasPendingCoreEdits())
            body.addView(label("Apply or discard pending core edits first.",13,R.color.hydra_muted,false));
        else if(!rootController.stagedItems().isEmpty())
            body.addView(label("Apply or discard other pending edits before changing cores.",13,R.color.hydra_muted,false));
        addGlobalBoostControl(body,data);
    }

    // Global boost is a separate, verified operation within the core card.
    // It does not require the optional hotplug topology to be available.
    private void addGlobalBoostControl(LinearLayout body,HardwareSnapshot data){
        addCpuBoostControl(body,data,com.hydra.kernelmanager.hardware.CpuBoost.ROOT+"/boost","Global boost");
    }

    private void confirmCoreMask(CpuHotplugTransaction.Topology reviewed,java.util.Set<Integer> desired,boolean restore){
        HardwareSnapshot snapshot=currentSnapshot();
        CpuHotplugTransaction.Topology live=CpuHotplugTransaction.inspect(snapshot);
        Map<Integer,Boolean> plan=CpuHotplugTransaction.plan(live,desired);
        if(!coreDraftUiReady(snapshot)||reviewed==null||!reviewed.sameTopology(live)||plan==null||plan.isEmpty()){
            showNotice("Core state changed or manual tuning is unavailable. Refresh hardware.", Toast.LENGTH_LONG);return;
        }
        StringBuilder summary=new StringBuilder();
        for(Map.Entry<Integer,Boolean> item:plan.entrySet())
            summary.append("CPU ").append(item.getKey()).append(item.getValue()?" → Online":" → Offline").append('\n');
        summary.append("\nHYDRA enables cores before disabling and verifies every write. Cpuset checks may block unsafe changes. CPU policy settings may change.");
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(restore?"Restore CPU cores?":"Apply CPU core changes?")
                .setMessage(summary.toString()).setNegativeButton("Cancel",null)
                .setPositiveButton(restore?"Restore":"Apply",(d,w)->{
                    if(!coreDraftUiReady(snapshot)||!rootController.applyReviewedCoreMask(snapshot,desired,restore))
                        showNotice("State changed. Refresh hardware.", Toast.LENGTH_SHORT);
                }).create();
        dialog.show();styleDialog(dialog);
    }

    private void openGovernorSettings(String policy,String name){
        if(blockCoreNavigation())return;
        HardwareSnapshot data=currentSnapshot();
        if(data==null || SchedulingPresentation.activeGovernorCards(data,policy,name).isEmpty())return;
        String pending=pendingValue(policy+"/scaling_governor");
        if(pending!=null && !name.equals(pending))return;
        rememberPage();governorPolicyPath=policy;governorName=name;
        pageScrollPositions.remove(25);openPage();
    }
    private void closeGovernorSettings(){
        if(governorPolicyPath==null)return;
        governorPolicyPath=null;governorName=null;openPage();
    }
    private void renderGovernorSettings(){
        LinearLayout header=new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        compactIcon(header,R.drawable.ic_back,"Back to policies",this::closeGovernorSettings);
        LinearLayout titles=vertical();
        titles.addView(label(basename(governorPolicyPath)+" / "+governorName,23,R.color.hydra_on_surface,true));
        titles.addView(label("Governor settings",14,R.color.hydra_muted,false));
        header.addView(titles,new LinearLayout.LayoutParams(0,-2,1f));
        LinearLayout.LayoutParams headerParams=new LinearLayout.LayoutParams(-1,-2);
        headerParams.bottomMargin=dp(12);
        content.addView(header,headerParams);
        RootController.State state=rootController.state().getValue();
        HardwareSnapshot data=state==null?null:state.snapshot;
        if(data==null || !state.connected || !data.loaded(HardwareSnapshot.Page.GOVERNOR)){
            card("Governor settings",state!=null&&state.busy?"Loading…":"Unavailable","");
            return;
        }
        List<HardwareSnapshot.Device> cards=SchedulingPresentation.activeGovernorCards(data,governorPolicyPath,governorName);
        if(cards.isEmpty()){
            card("Governor settings","No longer available","Return to Policies to select the active governor.");
            return;
        }
        for(HardwareSnapshot.Device d:cards){
            boolean shared=SchedulingPresentation.sharedGovernorPath(d.path);
            LinearLayout body=panel(shared?"Shared "+governorName:governorName);
            if(GovernorTunableTransaction.supported(d.path)){
                addGovernorTunableControls(body,data,d);
                addSchedulingRestoreControls(body,data,d);
            }else if(SchedutilCatalog.supported(d.path)){
                showSchedutil(body,data,d);
            }else{
                metric(body,"Access","Read-only");
                body.addView(label("Discovered kernel settings. Editing this governor is not supported yet.",13,R.color.hydra_muted,false));
                for(Map.Entry<String,String> field:d.fields.entrySet())
                    if(!"interface".equals(field.getKey()))metric(body,field.getKey().replace('_',' '),field.getValue());
            }
            details(body,java.util.Collections.singletonList(d));
        }
    }

    private void addLegacyCpuControls(LinearLayout body,HardwareSnapshot.Device d){
        RootController.State state=rootController.state().getValue();
        if(state==null || com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(state.snapshot,d.path)==null){
            metric(body,"Minimum frequency",freq(d,"scaling_min_freq",1000));
            metric(body,"Maximum frequency",freq(d,"scaling_max_freq",1000));
            metric(body,"Governor",d.value("scaling_governor"));
            body.addView(label("Legacy CPUFreq · Identity unavailable; read-only",13,R.color.hydra_muted,false));
            return;
        }
        body.addView(label("Legacy CPUFreq · Shared policy",13,R.color.hydra_muted,false));
        for(CpuLimitTransaction.Limit limit:CpuLimitTransaction.Limit.values()){
            CpuFrequencyChoices choices=CpuFrequencyChoices.legacy(d,limit);
            List<String> values=new ArrayList<>();
            for(long value:choices.values)values.add(Long.toString(value));
            String node=limit==CpuLimitTransaction.Limit.MIN?"scaling_min_freq":"scaling_max_freq";
            addLegacyCpuPicker(body,state,d,node,limit==CpuLimitTransaction.Limit.MIN?"Minimum frequency":"Maximum frequency",values);
        }
        addLegacyCpuPicker(body,state,d,"scaling_governor","Governor",CpuGovernorTransaction.available(d.value("scaling_available_governors")));
    }

    private void addLegacyCpuPicker(LinearLayout body,RootController.State state,HardwareSnapshot.Device d,
            String node,String title,List<String> values){
        String key=d.path+"/"+node,current=d.value(node);
        MaterialButton button=choice(body,title+"  •  "+formatBatchValue(key,current),false,()->{
            HardwareSnapshot snapshot=currentSnapshot();
            HardwareSnapshot.Device live=com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.writableRepresentative(snapshot,d.path);
            if(rootController.automaticMode() ||
                    !com.hydra.kernelmanager.hardware.LegacyCpuDiscovery.sameIdentity(d,live) || !current.equals(live.value(node)))return;
            String[] options=new String[values.size()];
            for(int i=0;i<options.length;i++)options[i]=formatBatchValue(key,values.get(i));
            int initial=pendingIndex(key,values,values.indexOf(current));
            if(initial<0 || initial>=values.size())return;
            final int[] selected={initial};
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                    .setTitle(basename(d.path.substring(0,d.path.length()-"/cpufreq".length()))+" — "+title)
                    .setSingleChoiceItems(options,initial,(dlg,which)->{
                        selected[0]=which;
                        ((androidx.appcompat.app.AlertDialog)dlg).getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(which!=initial);
                    })
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton(applyLabel(),(dlg,which)->{
                        String requested=values.get(selected[0]);
                        if(!stageOrApply(snapshot,key,current,requested,(controller,fresh)->controller.applyLegacyCpu(fresh,d,node,current,requested)))
                            showNotice("State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT);
                    }).create();
            dialog.show();styleValuePicker(dialog,initial);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        });
        bindPending(button,key);
        button.setEnabled(state.connected && !state.busy && !rootController.automaticMode() && values.contains(current) && values.size()>1);
    }

    private void addCpuControls(LinearLayout body, HardwareSnapshot.Device d,HardwareSnapshot data) {
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        CpuFrequencyChoices min = CpuFrequencyChoices.from(d, CpuLimitTransaction.Limit.MIN,draftFrequency(d.path+"/scaling_max_freq"));
        CpuFrequencyChoices max = CpuFrequencyChoices.from(d, CpuLimitTransaction.Limit.MAX,draftFrequency(d.path+"/scaling_min_freq"));
        addFrequencyButton(body, state, min, CpuLimitTransaction.Limit.MIN);
        addFrequencyButton(body, state, max, CpuLimitTransaction.Limit.MAX);
        addGovernorButton(body, state, d,data);
        if(editingProfile==null)addCpuBoostControl(body,data,d.path+"/boost","Policy boost");
        addRestoreControls(body, state, d);
        if (min.values.isEmpty() || max.values.isEmpty())
            body.addView(label("Frequency controls unavailable.",
                    13, R.color.hydra_muted, false));
    }

    private boolean hasPendingCoreChanges(HardwareSnapshot snapshot){
        return rootController.coreEdits().pendingCount(snapshot)>0;
    }

    private boolean boostUiReady(HardwareSnapshot snapshot){
        return coreUiReady(snapshot)&&!hasPendingCoreChanges(snapshot);
    }

    /** One outlined control: tapping the current text requests its opposite.
     * Keep the displayed state tied to the reviewed snapshot or pending draft. */
    private void binaryToggle(LinearLayout body,String name,boolean checked,
            boolean ready,java.util.function.Consumer<Boolean> action){
        String value=checked?"On":"Off";
        MaterialButton button=choice(body,name+"  •  "+value,false,()->action.accept(!checked));
        splitControl(button,name,value,false);
        button.setEnabled(ready);
    }
    private void addCpuBoostControl(LinearLayout body,HardwareSnapshot data,String path,String name){
        String value=com.hydra.kernelmanager.hardware.CpuBoost.switchValue(data,path);
        if(!"0".equals(value)&&!"1".equals(value))return;
        String target="1".equals(value)?"0":"1";
        boolean writable=com.hydra.kernelmanager.hardware.CpuBoost.writableSwitch(data,path);
        if(!writable){metric(body,name,"1".equals(value)?"Enabled (read-only)":"Disabled (read-only)");return;}
        binaryToggle(body,name,"1".equals(value),boostUiReady(currentSnapshot()),enabled->{
            HardwareSnapshot snapshot=currentSnapshot();
            if(!boostUiReady(snapshot)||!value.equals(com.hydra.kernelmanager.hardware.CpuBoost.switchValue(snapshot,path)))return;
            trackAlert(new MaterialAlertDialogBuilder(this).setTitle(("1".equals(target)?"Enable ":"Disable ")+name.toLowerCase(java.util.Locale.ROOT)+"?")
                    .setMessage("0".equals(target)&&path.equals(com.hydra.kernelmanager.hardware.CpuBoost.ROOT+"/boost")
                            ?"Lower affected maximum frequencies to verified ordinary steps, disable policy boost switches, then disable global boost. Minimum limits are not changed. If any step fails, stop and retain verified changes."
                            :"Uses the kernel's own boost switch. Available frequency steps may change. HYDRA does not override thermal limits.")
                    .setNegativeButton("Cancel",null).setPositiveButton("1".equals(target)?"Enable":"Disable",(dialog,which)->{
                        if(!boostUiReady(snapshot)||!rootController.changeCpuBoost(snapshot,path,value,target))
                            showNotice("State changed or pending edits exist. Review and try again.", Toast.LENGTH_LONG);
                    }).show());
        });
    }

    private Long draftFrequency(String key){
        if(editingProfile==null)return null;
        String value=profileDraft.values().get(key);
        try{return value==null?null:Long.valueOf(value);}catch(NumberFormatException e){return null;}
    }

    private void addRestoreControls(LinearLayout body, RootController.State state, HardwareSnapshot.Device d) {
        if(editingProfile!=null)return;
        String prefix = "/sys/devices/system/cpu/cpufreq/policy";
        if (!d.path.startsWith(prefix)) return;
        String suffix = d.path.substring(prefix.length());
        if (!suffix.matches("0|[1-9][0-9]*")) return;
        final int policy;
        try { policy = Integer.parseInt(suffix); } catch (NumberFormatException e) { return; }
        for (CpuRestoreHistory.Field field : CpuRestoreHistory.Field.values()) {
            CpuRestoreHistory.Entry entry = rootController.originalCpuValue(policy, field);
            if (entry == null) continue;
            String node = field == CpuRestoreHistory.Field.MIN ? "scaling_min_freq" :
                    field == CpuRestoreHistory.Field.MAX ? "scaling_max_freq" : "scaling_governor";
            String name = field == CpuRestoreHistory.Field.MIN ? "Minimum" :
                    field == CpuRestoreHistory.Field.MAX ? "Maximum" : "Governor";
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

            if (!allowed || !supported) {
                String reason = entry.uncertain ? "Previous write outcome or value ownership uncertain; restoration is blocked." :
                        entry.original.equals(actual) ? "Original value is already active." :
                        !allowed ? "Value differs from the last verified HYDRA write; restore blocked." :
                        "Original is outside the current valid choices. Adjust the other limit first if needed.";
                body.addView(label(name+" restore unavailable",13,R.color.hydra_muted,false));
                // Keep the exact reason accessible without expanding the card.
                body.getChildAt(body.getChildCount()-1).setContentDescription(name+" restore unavailable. "+reason);
                body.getChildAt(body.getChildCount()-1).setTooltipText(reason);
            }
        }
    }

    private void addGovernorButton(LinearLayout body, RootController.State state, HardwareSnapshot.Device d,HardwareSnapshot data) {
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
        if(!SchedulingPresentation.activeGovernorCards(data,d.path,current).isEmpty()){
            addControlGear(button,d.path+"/scaling_governor",current,
                    "Open "+current+" settings for policy "+policyId,
                    ()->openGovernorSettings(d.path,current),state.connected&&!state.busy);
        }
    }

    private void selectGovernor(HardwareSnapshot snapshot, int policy, String current, List<String> choices) {
        String[] options = choices.toArray(new String[0]);
        int currentIndex = choices.indexOf(current);
        if (currentIndex < 0) return;
        final int initial=pendingIndex(GovernorTunableTransaction.ROOT+"policy"+policy+"/scaling_governor",choices,currentIndex);
        final int[] selectedIndex = {initial};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Policy " + policy + " — Governor")
                .setSingleChoiceItems(options, initial, (d, which) -> {
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(editingProfile!=null || which != initial);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    String requested = choices.get(selectedIndex[0]);
                    
                    if (!stageOrApply(snapshot,GovernorTunableTransaction.ROOT+"policy"+policy+"/scaling_governor",current,requested,(c,fresh)->c.applyCpuGovernor(fresh,policy,current,requested)))
                        showNotice("State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT);
                })
                .create();
        dialog.show();
        styleValuePicker(dialog,initial);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(editingProfile!=null && selectedIndex[0]>=0);
    }

    private void addFrequencyButton(LinearLayout body, RootController.State state,
            CpuFrequencyChoices choices, CpuLimitTransaction.Limit limit) {
        String name = limit == CpuLimitTransaction.Limit.MIN ? "Minimum frequency" : "Maximum frequency";
        String current = HardwarePresentation.frequency(Long.toString(choices.current), 1000);
        MaterialButton button = choice(body, name + "  •  " + current, false,
                () -> selectFrequency(currentSnapshot(), choices, limit, name));
        bindPending(button,GovernorTunableTransaction.ROOT+"policy"+choices.policy+(limit==CpuLimitTransaction.Limit.MIN?"/scaling_min_freq":"/scaling_max_freq"));
        boolean alternative=choices.values.stream().anyMatch(v->v!=choices.current);
        button.setEnabled(state.connected && !state.busy && !rootController.automaticMode()
                && (editingProfile!=null?!choices.values.isEmpty():alternative));
    }

    private void selectFrequency(HardwareSnapshot snapshot, CpuFrequencyChoices choices,
            CpuLimitTransaction.Limit limit, String name) {
        String[] options = new String[choices.values.size()];
        HardwareSnapshot.Device policy=null;
        if(snapshot!=null)for(HardwareSnapshot.Device d:snapshot.cpu)
            if(d.path.equals(GovernorTunableTransaction.ROOT+"policy"+choices.policy)){policy=d;break;}
        for (int i = 0; i < options.length; i++){
            long value=choices.values.get(i);
            options[i] = HardwarePresentation.frequency(Long.toString(value), 1000);
            if(policy!=null && com.hydra.kernelmanager.hardware.CpuBoost.boostOnlyStep(policy,value))
                options[i]+=" (Boost)";
        }
        int currentIndex = choices.values.indexOf(choices.current);
        if(options.length==0)return;
        if(currentIndex<0 && editingProfile==null)
            showNotice("Current limit is not a listed step. It may not be restorable after changing it.", Toast.LENGTH_LONG);
        final int initial=pendingIndex(GovernorTunableTransaction.ROOT+"policy"+choices.policy+(limit==CpuLimitTransaction.Limit.MIN?"/scaling_min_freq":"/scaling_max_freq"),choices.values,currentIndex);
        final int[] selectedIndex = {initial};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Policy " + choices.policy + " — " + name)
                .setSingleChoiceItems(options, initial, (d, which) -> {
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(editingProfile!=null || which != initial);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    long requested = choices.values.get(selectedIndex[0]);
                    
                    boolean accepted = stageOrApply(snapshot,GovernorTunableTransaction.ROOT+"policy"+choices.policy+(limit==CpuLimitTransaction.Limit.MIN?"/scaling_min_freq":"/scaling_max_freq"),Long.toString(choices.current),Long.toString(requested),(c,fresh)->c.applyCpuLimit(fresh,choices.policy,limit,choices.current,requested));
                    if (!accepted) showNotice("State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT);
                })
                .create();
        dialog.show();
        styleValuePicker(dialog,initial);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(editingProfile!=null && selectedIndex[0]>=0);
    }

    private void showGpu(List<HardwareSnapshot.Device> devices) {
        List<HardwareSnapshot.Device> visible=new ArrayList<>();
        boolean truncated=false;
        for(HardwareSnapshot.Device device:devices){
            if(GpuAdapterCatalog.SCAN_STATUS_PATH.equals(device.path)){
                truncated|="truncated".equals(device.value("scan_status"));
            }else visible.add(device);
        }
        if(truncated)card("GPU discovery","Incomplete","Device scan limit reached. Export hardware diagnostics.");
        if (visible.isEmpty()) {
            if(!truncated)card("GPU", "Unavailable", "");
            return;
        }
        for (Map.Entry<String, List<HardwareSnapshot.Device>> group :
                HardwarePresentation.group(visible, "/devfreq").entrySet()) {
            List<HardwareSnapshot.Device> list = group.getValue();
            if(list.size()==1&&"mali_hints".equals(list.get(0).value("interface"))){
                String title="GPU / Mali hints";
                List<Object> signature=cardSignature(rootController.state().getValue().snapshot,list);
                if(reuseCard(title,signature))continue;
                LinearLayout body=boundPanel(title,signature);
                metric(body,"Mali frequency hints","Read-only");
                body.addView(label("Open Details for the driver’s raw hints. These are separate from frequency limits.",12,R.color.hydra_muted,false));
                details(body,list);
                continue;
            }
            if(list.size()==1&&GpuAdapterCatalog.vendorReport(list.get(0).path)){
                HardwareSnapshot.Device vendor=list.get(0);
                String title="GPU / MediaTek "+(vendor.path.endsWith("v2")?"DVFS v2":"DVFS");
                List<Object> signature=cardSignature(rootController.state().getValue().snapshot,list);
                if(reuseCard(title,signature))continue;
                LinearLayout body=boundPanel(title,signature);
                metric(body,vendor.path.endsWith("v2")?"GPU scaling (DVFS v2)":"GPU scaling (DVFS)","Read-only");
                metric(body,"Interface",vendor.path);
                body.addView(label("Open Details for a sample of the driver report. Units can vary by kernel.",12,R.color.hydra_muted,false));
                details(body,list);
                continue;
            }
            boolean bandwidth = false;
            for (HardwareSnapshot.Device d : list) {
                if (HardwarePresentation.isGpuBandwidthMonitor(d)) bandwidth = true;
            }
            if (bandwidth) {
                String title="GPU bandwidth / "+basename(group.getKey());
                List<Object> signature=cardSignature(rootController.state().getValue().snapshot,list);
                if (reuseCard(title,signature)) continue;
                LinearLayout body=boundPanel(title,signature);
                LinearLayout accessRow=metric(body,"Access","Read-only");
                accessRow.setPadding(dp(12),dp(17),dp(12),dp(9));
                details(body, list);
                continue;
            }
            HardwareSnapshot.Device kgsl = null, devfreq = null;
            for (HardwareSnapshot.Device d : list) {
                if ("kgsl".equals(d.value("interface"))) kgsl = d;
                else devfreq = d;
            }
            String title=kgsl!=null?"GPU / Qualcomm KGSL":"GPU / "+basename(group.getKey());
            HardwareSnapshot gpuSnapshot=rootController.state().getValue().snapshot;
            List<Object> signature=cardSignature(gpuSnapshot,list);
            if(kgsl==null){
                // Generic selection depends on every discovered GPU, not just this card.
                signature.add(gpuSnapshot);
                signature.add(rootController.standardGpuUndo(gpuSnapshot));
                signature.add(editingProfile!=null);
                signature.add(rootController.automaticMode());
            }
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            if (kgsl != null) {
                metric(body, "Current (snapshot)", freq(kgsl, "gpuclk", 1000000));
                metric(body, "KGSL reported maximum", freq(kgsl, "max_gpuclk", 1000000));

            }
            if (devfreq != null) {
                // Linux devfreq normally uses Hz, but vendor nodes remain raw until validated.
                if (kgsl != null) {
                    if (GpuLimitTransaction.PATH.equals(devfreq.path)) {
                        GpuLimitTransaction.Capabilities capability = GpuLimitTransaction.inspect(devfreq);
                        long ceiling = GpuLimitTransaction.reportedCeiling(kgsl, capability);
                        addGpuFrequencyControls(body, capability, ceiling);
                        addGpuGovernorControl(body, devfreq);
                        addGpuRestoreControls(body, devfreq, ceiling);
                    } else {
                        metric(body,"Minimum",freq(devfreq,"min_freq",1000000));
                        metric(body,"Maximum",freq(devfreq,"max_freq",1000000));
                        metric(body,"Governor",devfreq.value("governor"));
                    }
                } else {
                    if(!showStandardGpu(body,gpuSnapshot,devfreq)){
                        metric(body,"Access","Read-only");
                        body.addView(label(GpuAdapterCatalog.inspect(gpuSnapshot).restriction(devfreq.path),12,R.color.hydra_muted,false));
                        metric(body,"Governor",devfreq.value("governor"));
                        metric(body, "Current (raw)", devfreq.value("cur_freq"));
                        metric(body, "Minimum (raw)", devfreq.value("min_freq"));
                        metric(body, "Maximum (raw)", devfreq.value("max_freq"));
                    }
                }
            }
            details(body, list);
        }
    }

    private boolean showStandardGpu(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device device){
        GpuAdapterCatalog catalog=GpuAdapterCatalog.inspect(snapshot);
        GpuAdapterCatalog.Candidate candidate=catalog.preferred;
        if(candidate==null||candidate.adapter!=GpuAdapterCatalog.Adapter.STANDARD_DEVFREQ
                ||!candidate.path.equals(device.path))return false;
        metric(body,"Access",candidate.family()+" · Experimental devfreq");
        metric(body,"Driver",candidate.driver);
        metric(body,"Current (snapshot)",freq(device,"cur_freq",1000000));
        if(editingProfile!=null){
            body.addView(label("Profiles require a stable driver and a verified return value. Restore uses the observed limits.",13,R.color.hydra_muted,false));
            for(StandardGpuTransaction.Field field:StandardGpuTransaction.Field.values()){
                String key=candidate.path+"/"+field.node;
                String current=StandardGpuTransaction.current(snapshot,field);
                Long bound=field==StandardGpuTransaction.Field.GOVERNOR?null:
                        draftFrequency(candidate.path+(field==StandardGpuTransaction.Field.MIN?"/max_freq":"/min_freq"));
                List<String> values=StandardGpuTransaction.draftChoices(snapshot,field,bound);
                String saved=pendingValue(key);
                if(!TuningProfile.standardGpuKey(key)||values.size()<2){
                    metric(body,standardGpuFieldName(field),standardGpuDisplay(field,saved==null?current:saved));continue;
                }
                MaterialButton edit=choice(body,standardGpuFieldName(field)+"  •  "+standardGpuDisplay(field,saved==null?current:saved),false,
                        ()->selectStandardGpuProfile(snapshot,field,key,values,current));
                splitControl(edit,standardGpuFieldName(field),standardGpuDisplay(field,saved==null?current:saved));
                edit.setEnabled(currentSnapshot()==snapshot&&!rootController.automaticMode());
            }
            return true;
        }
        body.addView(label("Unverified hardware support. Changes apply individually after confirmation, not through pending edits. Effective frequency limits cannot be restored exactly on all kernels.",13,R.color.hydra_muted,false));
        for(StandardGpuTransaction.Field field:StandardGpuTransaction.Field.values()){
            String current=StandardGpuTransaction.current(snapshot,field);
            List<String> values=StandardGpuTransaction.choices(snapshot,field);
            String name=standardGpuFieldName(field);
            if(values.size()<2||!values.contains(current)){
                metric(body,name,standardGpuDisplay(field,current));
                continue;
            }
            MaterialButton control=choice(body,name+"  •  "+standardGpuDisplay(field,current),false,
                    ()->selectStandardGpu(snapshot,field,values,current));
            splitControl(control,name,standardGpuDisplay(field,current));
            control.setEnabled(currentSnapshot()==snapshot&&!rootController.automaticMode());
        }
        StandardGpuTransaction.Undo previous=rootController.standardGpuUndo(snapshot);
        if(previous!=null){
            String name=standardGpuFieldName(previous.field);
            String value=standardGpuDisplay(previous.field,previous.previous);
            MaterialButton undo=choice(body,"Restore · "+name+" · "+value,false,()->{
                if(!standardGpuReady(snapshot)||previous!=rootController.standardGpuUndo(snapshot))return;
                String warning=previous.field==StandardGpuTransaction.Field.GOVERNOR?
                        "The GPU interface and current governor will be verified again.":
                        "This restores the previous displayed limit. Android or the driver may have constrained it.";
                trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Restore "+name.toLowerCase(java.util.Locale.ROOT))
                        .setMessage("Return to "+value+"? "+warning)
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Restore",(d,w)->{
                            if(standardGpuReady(snapshot) && (previous!=rootController.standardGpuUndo(snapshot)
                                    ||!rootController.applyStandardGpu(snapshot,previous.field,previous.previous)))
                                showNotice("State changed. Refresh GPU and try again.", Toast.LENGTH_LONG);
                        }).show());
            });
            undo.setEnabled(currentSnapshot()==snapshot&&!rootController.automaticMode());
        }
        return true;
    }

    private String standardGpuFieldName(StandardGpuTransaction.Field field){
        return field==StandardGpuTransaction.Field.MIN?"Minimum frequency":
                field==StandardGpuTransaction.Field.MAX?"Maximum frequency":"Governor";
    }

    private String standardGpuDisplay(StandardGpuTransaction.Field field,String value){
        if(value==null)return "Unavailable";
        return field==StandardGpuTransaction.Field.GOVERNOR?value:HardwarePresentation.frequency(value,1000000);
    }

    private void selectStandardGpuProfile(HardwareSnapshot snapshot,StandardGpuTransaction.Field field,String key,List<String> values,String current){
        if(editingProfile==null||currentSnapshot()!=snapshot||rootController.automaticMode())return;
        String[] options=new String[values.size()];
        for(int i=0;i<options.length;i++)options[i]=standardGpuDisplay(field,values.get(i));
        int initial=pendingIndex(key,values,values.indexOf(current));
        int[] chosen={initial};
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle("GPU — "+standardGpuFieldName(field))
                .setSingleChoiceItems(options,initial,(d,w)->chosen[0]=w)
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Done",(d,w)->{
                    if(editingProfile!=null&&chosen[0]>=0)stageOrApply(snapshot,key,current,values.get(chosen[0]),(c,f)->false);
                }).create();
        dialog.show();styleValuePicker(dialog,initial);
    }
    private boolean standardGpuReady(HardwareSnapshot snapshot){
        if(snapshot==null||currentSnapshot()!=snapshot||editingProfile!=null||pendingAutomaticStart
                ||AutoProfileService.isActive()||rootController.automaticMode()||!rootController.stagedItems().isEmpty()){
            showNotice("Stop automatic profiles and finish pending edits, then refresh GPU.", Toast.LENGTH_LONG);
            return false;
        }
        return true;
    }

    private void selectStandardGpu(HardwareSnapshot snapshot,StandardGpuTransaction.Field field,List<String> values,String current){
        if(!standardGpuReady(snapshot))return;
        String[] options=new String[values.size()];
        for(int i=0;i<options.length;i++)options[i]=standardGpuDisplay(field,values.get(i));
        int initial=values.indexOf(current);
        if(initial<0||options.length<2)return;
        int[] index={initial};
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle("GPU — "+standardGpuFieldName(field))
                .setSingleChoiceItems(options,initial,(d,which)->{
                    index[0]=which;
                    ((androidx.appcompat.app.AlertDialog)d).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(which!=initial);
                })
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Review",(d,which)->{
                    String requested=values.get(index[0]);
                    if(requested.equals(current)||!standardGpuReady(snapshot))return;
                    String warning=field==StandardGpuTransaction.Field.GOVERNOR?
                            "Record the original governor. You can reselect it manually if it remains available.":
                            "The kernel may expose effective limits rather than the original request. Reapplying the old displayed value may not restore the previous policy.";
                    trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Experimental GPU write")
                            .setMessage(standardGpuFieldName(field)+": "+standardGpuDisplay(field,current)+" → "+
                                    standardGpuDisplay(field,requested)+"\n\n"+warning+
                                    "\n\nNo automatic retry or rollback. This device has not been verified by HYDRA.")
                            .setNegativeButton("Cancel",null)
                            .setPositiveButton("Apply now",(confirm,w)->{
                                if(standardGpuReady(snapshot)&&!rootController.applyStandardGpu(snapshot,field,requested))
                                    showNotice("State changed. Refresh GPU and try again.", Toast.LENGTH_LONG);
                            }).show());
                }).create();
        dialog.show();
        styleValuePicker(dialog,initial);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void addGpuRestoreControls(LinearLayout body, HardwareSnapshot.Device device, long ceiling) {
        if(editingProfile!=null)return;
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        for (CpuRestoreHistory.Field field : CpuRestoreHistory.Field.values()) {
            CpuRestoreHistory.Entry entry = rootController.originalGpuValue(field);
            if (entry == null) continue;
            String name = field == CpuRestoreHistory.Field.MIN ? "Minimum" :
                    field == CpuRestoreHistory.Field.MAX ? "Maximum" : "Governor";
            boolean allowed = GpuRestoreHistory.eligible(device, field, entry);

            if (!allowed) {
                String actual = device.value(GpuRestoreHistory.node(field));
                String reason = entry.uncertain ? "Previous write outcome or value ownership uncertain; restoration is blocked." :
                        entry.original.equals(actual) ? "Original value is already active." :
                        !entry.canRestore(actual) ? "Current value differs from the last verified HYDRA write." :
                        "Original value is not currently available or the node is not writable. Check the other limit.";
                body.addView(label(name+" restore unavailable",13,R.color.hydra_muted,false));
                // Keep the exact reason accessible without expanding the card.
                body.getChildAt(body.getChildCount()-1).setContentDescription(name+" restore unavailable. "+reason);
                body.getChildAt(body.getChildCount()-1).setTooltipText(reason);
            }
        }
    }

    private void addGpuGovernorControl(LinearLayout body, HardwareSnapshot.Device device) {
        RootController.State state = rootController.state().getValue();
        if (state == null || state.snapshot == null) return;
        List<String> governors = GpuGovernorTransaction.choices(device);
        String current = device.value("governor");
        MaterialButton button = choice(body, "Governor  •  " + current, false,
                () -> selectGpuGovernor(currentSnapshot(), current, governors));
        bindPending(button,GpuLimitTransaction.PATH+"/governor");
        button.setEnabled(state.connected && !state.busy && GpuGovernorTransaction.canEdit(device));
        String reason = governors.isEmpty() || !governors.contains(current)
                ? "Governor unavailable."
                : governors.size() == 1 ? "Only one governor available."
                : !"yes".equals(device.value("governor_writable")) ? "Governor is read-only." : null;
        if (reason != null) body.addView(label(reason, 13, R.color.hydra_muted, false));
    }

    private void selectGpuGovernor(HardwareSnapshot snapshot, String current, List<String> choices) {
        int currentIndex = choices.indexOf(current);
        if (currentIndex < 0 || choices.size() < 2) return;
        final int initial=pendingIndex(GpuLimitTransaction.PATH+"/governor",choices,currentIndex);
        final int[] selectedIndex = {initial};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("GPU — Governor")
                .setSingleChoiceItems(choices.toArray(new String[0]), initial, (d, which) -> {
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(editingProfile!=null || which != initial);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    String requested = choices.get(selectedIndex[0]);
                    
                    if (!stageOrApply(snapshot,GpuLimitTransaction.PATH+"/governor",current,requested,(c,fresh)->c.applyGpuGovernor(fresh,current,requested)))
                        showNotice("State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT);
                }).create();
        dialog.show();
        styleValuePicker(dialog,initial);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(editingProfile!=null && selectedIndex[0]>=0);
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
            button.setEnabled(state.connected && !state.busy && (editingProfile==null?caps.canEdit(limit):
                    caps.supported() && (limit==GpuLimitTransaction.Limit.MIN?caps.minWritable:caps.maxWritable) && !draftGpuChoices(caps,limit).isEmpty()));
        }
        if (!caps.supported())
            body.addView(label("Frequency controls unavailable.",
                    13, R.color.hydra_muted, false));
        else if (!caps.minWritable || !caps.maxWritable)
            body.addView(label("Some frequency controls are read-only.",
                    13, R.color.hydra_muted, false));
    }

    private List<Long> draftGpuChoices(GpuLimitTransaction.Capabilities caps,GpuLimitTransaction.Limit limit){
        if(editingProfile==null)return caps.choices(limit);
        Long opposite=draftFrequency(GpuLimitTransaction.PATH+(limit==GpuLimitTransaction.Limit.MIN?"/max_freq":"/min_freq"));
        if(opposite==null)return caps.choices(limit);
        List<Long> out=new java.util.ArrayList<>();
        for(long step:caps.steps)if(limit==GpuLimitTransaction.Limit.MIN?step<=opposite:step>=opposite)out.add(step);
        return out;
    }
    private void selectGpuFrequency(HardwareSnapshot snapshot, GpuLimitTransaction.Capabilities caps,
            GpuLimitTransaction.Limit limit, String name, long ceiling) {
        List<Long> choices = caps.steps;
        List<Long> allowed = draftGpuChoices(caps,limit);
        long current = limit == GpuLimitTransaction.Limit.MIN ? caps.min : caps.max;
        if (allowed.isEmpty() || (editingProfile==null && !caps.canEdit(limit))) return;
        int currentIndex = choices.indexOf(current);
        String[] options = new String[choices.size()];
        boolean[] blocked = new boolean[choices.size()];
        for (int i = 0; i < options.length; i++) {
            long step = choices.get(i);
            String reason = "";
            if (caps.aboveIndependentCeiling(step,ceiling)) reason = "Above KGSL limit";
            else if (!allowed.contains(step)) reason = limit == GpuLimitTransaction.Limit.MIN
                    ? "Above maximum" : "Below minimum";
            blocked[i] = !reason.isEmpty();
            options[i] = HardwarePresentation.frequency(Long.toString(step), 1000000)
                    + (blocked[i] ? " • " + reason : "");
        }
        final int initial=pendingIndex(GpuLimitTransaction.PATH+(limit==GpuLimitTransaction.Limit.MIN?"/min_freq":"/max_freq"),choices,currentIndex);
        final int[] selectedIndex = {initial};
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("GPU — " + name)
                .setSingleChoiceItems(options, initial, (d, which) -> {
                    if (blocked[which]) return;
                    selectedIndex[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(editingProfile!=null || which != initial);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    int index = selectedIndex[0];
                    if (index >= 0 && !blocked[index]) submitGpuFrequency(snapshot, limit, current, choices.get(index));
                })
                .create();
        dialog.show();
        styleValuePicker(dialog,initial,blocked);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(editingProfile!=null && initial>=0 && !blocked[initial]);
    }

    private void submitGpuFrequency(HardwareSnapshot snapshot, GpuLimitTransaction.Limit limit,
            long current, long requested) {
        final long reviewedCeiling=RootController.batchGpuCeiling(snapshot);
        if (editingProfile==null && requested!=current && !RootController.batchGpuFrequencyReviewed(snapshot,requested,reviewedCeiling)) {
            showNotice("GPU interface unavailable. Scan again.", Toast.LENGTH_SHORT);
            return;
        }
        if (!stageOrApply(snapshot,GpuLimitTransaction.PATH+(limit==GpuLimitTransaction.Limit.MIN?"/min_freq":"/max_freq"),
                Long.toString(current),Long.toString(requested),
                (c,fresh)->RootController.batchGpuFrequencyReviewed(fresh,requested,reviewedCeiling)
                        && c.applyGpuLimit(fresh,limit,current,requested)))
            showNotice("State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT);
    }

    private void showScheduling(HardwareSnapshot data) {
        boolean found=false;
        List<HardwareSnapshot.Device> cards=data.scheduling;
        for (HardwareSnapshot.Device d : cards) {
            if(CpuHotplugTransaction.INFO.equals(d.path))continue;
            boolean unified=CpusetTransaction.unified(d.path);
            if(unified&& !((cpuPage==1&&d.fields.containsKey("cpuset.cpus"))||(cpuPage==2&&d.fields.containsKey("cpu.uclamp.min"))))continue;
            int category=unified?cpuPage:CpusetTransaction.supported(d.path)?1:
                    UclampTransaction.supported(d.path)?2:
                    SchedulingPresentation.governorSettingsPath(d.path)?-1:3;
            if (category!=cpuPage) continue;
            found=true;
            String title;
            if ("/sys/devices/system/cpu".equals(d.path)) title = "CPU topology";
            else if (d.path.startsWith("/proc/sys/")) title = "Scheduler / " + basename(d.path);
            else if (d.path.startsWith("/sys/devices/system/cpu/cpufreq/")) {
                String parent = d.path.substring(0, d.path.lastIndexOf('/'));
                title = "Governor / " + basename(parent) + " / " + basename(d.path);
            } else if (d.path.equals("/dev/cpuset") || d.path.startsWith("/dev/cpuset/"))
                title = "Cpuset / " + basename(d.path);
            else if (unified)
                title = (cpuPage==1?"Cpuset / ":"Uclamp / ")+basename(d.path)+" (v2)";
            else if (d.path.equals("/dev/cpuctl") || d.path.startsWith("/dev/cpuctl/"))
                title = "Uclamp / " + basename(d.path);
            else if (d.path.equals("/dev/stune") || d.path.startsWith("/dev/stune/"))
                title = "SchedTune / " + basename(d.path);
            else title = "Control group / " + d.path;
            List<Object> signature=cardSignature(data,java.util.Collections.singletonList(d));
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            if (CpusetTransaction.supported(d.path)&&(!unified||cpuPage==1)) {
                if (!CpusetTransaction.normalize(d.value(CpusetTransaction.node(d.path))).equals(CpusetTransaction.normalize(d.value(CpusetTransaction.effectiveNode(d.path)))))
                    metric(body,"Effective CPUs",SchedulingPresentation.cpuSummary(d.value(CpusetTransaction.effectiveNode(d.path))));
                addCpusetControl(body,data,d);
            } else if (UclampTransaction.supported(d.path)) {
                addUclampControls(body,data,d);
                if(com.hydra.kernelmanager.hardware.CgroupV2.clampGroup(d.path)){
                    if(d.fields.containsKey("cpuset.cpus.effective"))
                        metric(body,"Effective CPUs",SchedulingPresentation.cpuSummary(d.value("cpuset.cpus.effective")));
                    body.addView(label("Parent groups may constrain these limits.",12,R.color.hydra_muted,false));
                }
            } else if (GovernorTunableTransaction.supported(d.path)) {
                addGovernorTunableControls(body,data,d);
            } else if(SchedutilCatalog.supported(d.path)){
                showSchedutil(body,data,d);
            } else if (CpusetTransaction.TOPOLOGY.equals(d.path)) {
                metric(body,"Online CPUs",SchedulingPresentation.cpuSummary(d.value("online")));
                metric(body,"Possible CPUs",SchedulingPresentation.cpuSummary(d.value("possible")));
            } else {
                if (d.fields.containsKey("cpus")) metric(body,"Allowed CPUs",SchedulingPresentation.cpuSummary(d.value("cpus")));
                if (d.path.startsWith("/sys/fs/cgroup/")||d.path.equals("/sys/fs/cgroup")) {
                    if(d.fields.containsKey("cpuset.cpus")) {
                        String configured=d.value("cpuset.cpus");
                        metric(body,"Configured CPUs","<empty>".equals(configured)?"Inherited":SchedulingPresentation.cpuSummary(configured));
                    }
                    if(d.fields.containsKey("cpuset.cpus.effective"))
                        metric(body,"Effective CPUs",SchedulingPresentation.cpuSummary(d.value("cpuset.cpus.effective")));
                    if(d.fields.containsKey("cpu.uclamp.min"))
                        metric(body,"Uclamp min",UclampTransaction.display(UclampTransaction.Setting.MIN,d.value("cpu.uclamp.min")));
                    if(d.fields.containsKey("cpu.uclamp.max"))
                        metric(body,"Uclamp max",UclampTransaction.display(UclampTransaction.Setting.MAX,d.value("cpu.uclamp.max")));
                }
                metric(body,"Access","Read-only");
            }
            addSchedulingRestoreControls(body,data,d);
            details(body,java.util.Collections.singletonList(d));
        }
        if (!found) card(CPU_PAGES[cpuPage],"Unavailable","");
    }

    private void showSchedutil(LinearLayout body,HardwareSnapshot data,HardwareSnapshot.Device d){
        SchedutilCatalog.Candidate candidate=SchedutilCatalog.find(data,d.path);
        metric(body,"Scope",SchedutilCatalog.GLOBAL.equals(d.path)?"Shared":"Per policy");
        if(candidate!=null&&!candidate.policies.isEmpty()){
            List<String> names=new ArrayList<>();
            for(String policy:candidate.policies)names.add(basename(policy));
            metric(body,"Active policies",String.join(", ",names));
        }
        for(String node:new String[]{"rate_limit_us","up_rate_limit_us","down_rate_limit_us"}){
            if(d.fields.containsKey(node)){
                String name=node.equals("rate_limit_us")?"Rate limit":node.startsWith("up_")?"Up rate limit":"Down rate limit";
                String value=d.value(node);
                metric(body,name,SchedutilCatalog.validRate(value)?value+" µs":value+" (raw)");
            }
        }
        boolean eligible=candidate!=null&&candidate.eligible;
        boolean profileEligible=SchedutilCatalog.profileEligible(data,d.path);
        metric(body,"Access",editingProfile!=null?(profileEligible?"Profile compatible":"Read-only"):
                eligible?"Writable":"Read-only");
        if(editingProfile!=null&&!profileEligible){
            body.addView(label("Only eligible policy-local schedutil rates can be saved in profiles.",13,R.color.hydra_muted,false));
            return;
        }
        if(!eligible){
            if(candidate!=null)body.addView(label(candidate.reason,13,R.color.hydra_muted,false));
            return;
        }
        if(SchedutilCatalog.GLOBAL.equals(d.path))
            body.addView(label("Shared rate limits affect every listed active policy. Manual edits only.",13,R.color.hydra_muted,false));
        String key=d.path+"/"+SchedutilCatalog.RATE;
        MaterialButton edit=choice(body,"Rate limit  •  "+candidate.rate+" µs",false,
                ()->selectSchedutil(currentSnapshot(),candidate));
        bindPending(edit,key);
        edit.setEnabled(currentSnapshot()==data&&!rootController.automaticMode());
        if(editingProfile==null){
            String previous=rootController.previousSchedutilRate(data,d.path);
            if(previous!=null){
                MaterialButton undo=choice(body,"Restore previous rate · "+previous+" µs",false,
                        ()->{
                            HardwareSnapshot snapshot=currentSnapshot();
                            if(snapshot!=null && previous.equals(rootController.previousSchedutilRate(snapshot,d.path)))
                                stageSchedutil(snapshot,candidate,previous);
                        });
                undo.setEnabled(currentSnapshot()==data&&!rootController.automaticMode());
            }
        }
    }

    private boolean stageSchedutil(HardwareSnapshot snapshot,SchedutilCatalog.Candidate candidate,String requested){
        if(snapshot==null || snapshot!=currentSnapshot() || pendingAutomaticStart
                || AutoProfileService.isActive() || rootController.automaticMode())return false;
        SchedutilCatalog.Candidate live=SchedutilCatalog.find(snapshot,candidate.path);
        if(live==null || !live.eligible || !candidate.rate.equals(live.rate)
                || !candidate.policies.equals(live.policies) || !SchedutilCatalog.validRate(requested)
                || editingProfile!=null&&!SchedutilCatalog.profileEligible(snapshot,candidate.path))return false;
        return stageOrApply(snapshot,candidate.path+"/"+SchedutilCatalog.RATE,candidate.rate,requested,
                (c,f)->c.applyStagedSchedutil(f,snapshot,candidate.path,candidate.rate,requested));
    }
    private void selectSchedutil(HardwareSnapshot snapshot,SchedutilCatalog.Candidate candidate){
        if(snapshot==null || snapshot!=currentSnapshot() || rootController.automaticMode())return;
        String key=candidate.path+"/"+SchedutilCatalog.RATE;
        String pending=pendingValue(key);
        String initial=pending==null?candidate.rate:pending;
        if(!SchedutilCatalog.validRate(initial))return;
        showLinearPicker("Schedutil rate limit",0,1000000,Integer.parseInt(initial),1,"µs",
                n->stageSchedutil(snapshot,candidate,Integer.toString(n)));
    }

    private void addSchedulingRestoreControls(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device d) {
        RootController.State state=rootController.state().getValue();
        for (SchedulingRestoreHistory.Field field:SchedulingRestoreHistory.Field.values()) {
            if (!SchedulingRestoreHistory.supported(d.path,field)) continue;
            if(CpusetTransaction.unified(d.path)&&((cpuPage==1)!=(field==SchedulingRestoreHistory.Field.CPUSET)))continue;
            CpuRestoreHistory.Entry entry=rootController.originalSchedulingValue(d.path,field);
            if (entry==null) continue;
            String name;
            switch(field) {
                case CPUSET: name="Allowed CPUs"; break;
                case UCLAMP_MIN: name="Minimum utilization"; break;
                case UCLAMP_MAX: name="Maximum utilization"; break;
                case HISPEED_FREQ: name="Hispeed frequency"; break;
                case HISPEED_LOAD: name="Hispeed load"; break;
                case UP_RATE: name="Up rate limit"; break;
                case DOWN_RATE: name="Down rate limit"; break;
                default: name=GovernorTunableTransaction.label(field.walt); break;
            }
            boolean eligible=SchedulingRestoreHistory.eligible(snapshot,d,field,entry);

            if (!eligible) {
                String reason=entry.uncertain?"Previous write or value ownership uncertain; restoration blocked."
                        :!entry.canRestore(SchedulingRestoreHistory.current(d,field))
                        ?"Current value differs from the last verified HYDRA write."
                        :"Original value is incompatible with the current topology, clamp boundary, governor or node access.";
                body.addView(label(name+" restore unavailable",13,R.color.hydra_muted,false));
                // Keep the exact reason accessible without expanding the card.
                body.getChildAt(body.getChildCount()-1).setContentDescription(name+" restore unavailable. "+reason);
                body.getChildAt(body.getChildCount()-1).setTooltipText(reason);
            }
        }
    }

    private void addGovernorTunableControls(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device d) {
        RootController.State state=rootController.state().getValue();
        for (GovernorTunableTransaction.Setting setting:GovernorTunableTransaction.Setting.values()) {
            if (!d.fields.containsKey(setting.node)) continue;
            String expected=d.value(setting.node);
            List<String> choices=GovernorTunableTransaction.choices(snapshot,d,setting);
            String name=GovernorTunableTransaction.label(setting);
            if(setting==GovernorTunableTransaction.Setting.PREDICTIVE_LOAD&&choices.contains("0")&&choices.contains("1")&&choices.contains(expected)){
                String key=d.path+"/"+setting.node;
                String pending=pendingValue(key);
                binaryToggle(body,name+ (pending!=null&&!pending.equals(expected)?" • Pending":""),
                        "1".equals(pending==null?expected:pending),state!=null&&state.connected&&!state.busy
                                &&state.snapshot==snapshot&&!rootController.automaticMode(),enabled->{
                    String requested=enabled?"1":"0";
                    if(stageOrApply(currentSnapshot(),key,expected,requested,
                            (c,fresh)->c.applyGovernorTunable(fresh,d.path,setting,expected,requested))){
                        cachedTabs.remove(20);renderPreservingPosition();
                    }else showNotice("State changed. Scan and reopen.", Toast.LENGTH_SHORT);
                });
                continue;
            }
            MaterialButton edit=choice(body,name+"  •  "+GovernorTunableTransaction.display(setting,expected),false,
                    () -> selectGovernorTunable(currentSnapshot(),d.path,setting,name,expected,choices));
        bindPending(edit,d.path+"/"+setting.node);
            edit.setEnabled(state!=null && state.connected && !state.busy && state.snapshot==snapshot
                    && choices.size()>1 && choices.contains(expected));
        }
    }

    private void selectGovernorTunable(HardwareSnapshot snapshot,String path,GovernorTunableTransaction.Setting setting,
            String name,String expected,List<String> choices) {
        int index=choices.indexOf(expected);
        if (index<0 || choices.size()<2) return;
        String key=path+"/"+setting.node;
        String pending=pendingValue(key);
        String initialValue=pending==null?expected:pending;
        if(setting==GovernorTunableTransaction.Setting.PREDICTIVE_LOAD){
            String requested="1".equals(initialValue)?"0":"1";
            if(!stageOrApply(snapshot,key,expected,requested,(c,fresh)->c.applyGovernorTunable(fresh,path,setting,expected,requested)))
                showNotice("State changed. Scan and reopen.", Toast.LENGTH_SHORT);
            return;
        }
        if(!GovernorTunableTransaction.frequency(setting)){
            int low=setting==GovernorTunableTransaction.Setting.BOOST?-100:0;
            int high=setting==GovernorTunableTransaction.Setting.BOOST?1000:
                    setting==GovernorTunableTransaction.Setting.HISPEED_LOAD?100:1000000;
            String unit=setting==GovernorTunableTransaction.Setting.BOOST || setting==GovernorTunableTransaction.Setting.HISPEED_LOAD?"%":"µs";
            showLinearPicker(basename(GovernorTunableTransaction.policyPath(path))+" — "+name,low,high,Integer.parseInt(initialValue),1,unit,n->{
                String requested=Integer.toString(n);
                return GovernorTunableTransaction.valid(setting,requested) &&
                        stageOrApply(snapshot,key,expected,requested,(c,fresh)->c.applyGovernorTunable(fresh,path,setting,expected,requested));
            });
            return;
        }
        String[] options=new String[choices.size()];
        for (int i=0;i<options.length;i++) options[i]=GovernorTunableTransaction.display(setting,choices.get(i));
        final int initial=pendingIndex(path+"/"+setting.node,choices,index);
        final int[] selected={initial};
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(basename(GovernorTunableTransaction.policyPath(path))+" — "+name)
                .setSingleChoiceItems(options,initial,(d,which)->{
                    selected[0]=which;
                    ((androidx.appcompat.app.AlertDialog)d).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                            .setEnabled(editingProfile!=null || which!=initial);
                })
                .setNegativeButton("Cancel",null)
                .setPositiveButton(applyLabel(),(d,which)->{
                    String requested=choices.get(selected[0]);
                    
                    if (!stageOrApply(snapshot,path+"/"+setting.node,expected,requested,(c,fresh)->c.applyGovernorTunable(fresh,path,setting,expected,requested)))
                        showNotice("State changed. Scan and reopen.", Toast.LENGTH_SHORT);
                }).create();
        dialog.show();
        styleValuePicker(dialog,initial);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(editingProfile!=null && initial>=0);
        if (dialog.getListView()!=null) dialog.getListView().setSelection(initial);
    }

    private void addUclampControls(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device group) {
        RootController.State state=rootController.state().getValue();
        for (UclampTransaction.Setting setting:UclampTransaction.Setting.values()) {
            UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN
                    ? UclampTransaction.Setting.MAX : UclampTransaction.Setting.MIN;
            String expected=UclampTransaction.normalize(setting,group.value(setting.node));
            String planned=editingProfile==null?null:pendingValue(group.path+"/"+other.node);
            String companion=UclampTransaction.normalize(other,planned==null?group.value(other.node):planned);
            List<String> choices=UclampTransaction.choices(group,setting,planned);
            String name=setting==UclampTransaction.Setting.MIN?"Minimum utilization":"Maximum utilization";
            MaterialButton edit=choice(body,name+"  •  "+UclampTransaction.display(setting,expected),false,
                    () -> selectUclamp(currentSnapshot(),group.path,setting,name,expected,companion,choices));
        bindPending(edit,group.path+"/"+setting.node);
            edit.setEnabled(state!=null && state.connected && !state.busy && state.snapshot==snapshot
                    && choices.size()>1 && (editingProfile!=null||choices.contains(expected)));
        }
    }

    private void selectUclamp(HardwareSnapshot snapshot,String path,UclampTransaction.Setting setting,
            String name,String expected,String companion,List<String> choices) {
        if(choices.isEmpty())return;
        UclampTransaction.Setting other=setting==UclampTransaction.Setting.MIN?UclampTransaction.Setting.MAX:UclampTransaction.Setting.MIN;
        int boundary=UclampTransaction.hundredths(other,companion);
        if(boundary<0)return;
        int low=setting==UclampTransaction.Setting.MIN?0:boundary;
        int high=setting==UclampTransaction.Setting.MIN?boundary:10000;
        String key=path+"/"+setting.node;
        String pending=pendingValue(key);
        int initial=UclampTransaction.hundredths(setting,pending==null?expected:pending);
        showLinearPicker(basename(path)+" — "+name,low,high,initial,100,"%",n->{
            String requested=UclampTransaction.normalize(setting,java.math.BigDecimal.valueOf(n,2).toPlainString());
            // A draft can move both bounds beyond the live range. Only the
            // final pair matters here. The planner validates each actual write.
            if(!UclampTransaction.permits(setting,editingProfile==null?expected:requested,companion,requested))return false;
            return stageOrApply(snapshot,key,expected,requested,(c,fresh)->c.applyUclamp(fresh,path,setting,expected,companion,requested));
        });
    }

    private void addCpusetControl(LinearLayout body, HardwareSnapshot snapshot, HardwareSnapshot.Device group) {
        List<Integer> allowed = CpusetTransaction.allowed(snapshot,group);
        String expected = CpusetTransaction.normalize(group.value(CpusetTransaction.node(group.path)));
        RootController.State state = rootController.state().getValue();
        MaterialButton edit = choice(body,"Allowed CPUs  •  "+SchedulingPresentation.policyCores(expected),false,
                () -> selectCpuset(currentSnapshot(),group.path,expected,allowed));
        bindPending(edit,group.path+"/"+CpusetTransaction.node(group.path));
        edit.setEnabled(state != null && state.connected && !state.busy && state.snapshot == snapshot
                && !allowed.isEmpty());
        if (allowed.isEmpty()) body.addView(label("Read-only or unavailable",13,R.color.hydra_muted,false));
    }

    private void styleCheck(com.google.android.material.checkbox.MaterialCheckBox check){
        check.setButtonTintList(new ColorStateList(new int[][]{
                new int[]{android.R.attr.state_checked},new int[]{}},
                new int[]{SignatureStyle.accent(this),color(R.color.hydra_muted)}));
        check.setButtonIconTintList(ColorStateList.valueOf(color(R.color.hydra_surface)));
    }

    private void selectCpuset(HardwareSnapshot snapshot,String path,String expected,List<Integer> allowed) {
        if(allowed.isEmpty())return;
        String pending=pendingValue(path+"/"+CpusetTransaction.node(path));
        String initial=pending!=null && CpusetTransaction.permits(path,allowed,pending)?pending:expected;
        List<Integer> original=SchedulingPresentation.cpuList(initial);
        LinearLayout body=vertical();body.setPadding(dp(20),dp(6),dp(20),dp(8));
        ScrollView scroll=new ScrollView(this);LinearLayout list=vertical();scroll.addView(list);
        List<com.google.android.material.checkbox.MaterialCheckBox> checks=new java.util.ArrayList<>();
        // Two columns fit a typical eight-core phone in four compact rows.
        LinearLayout coreRow=null;
        for(int i=0;i<allowed.size();i++){
            int cpu=allowed.get(i);
            if(i%2==0){coreRow=new LinearLayout(this);list.addView(coreRow,new LinearLayout.LayoutParams(-1,-2));}
            com.google.android.material.checkbox.MaterialCheckBox check=new com.google.android.material.checkbox.MaterialCheckBox(this);
            check.setText("CPU "+cpu);check.setTextColor(color(R.color.hydra_on_surface));
            styleCheck(check);
            check.setChecked(original.contains(cpu));check.setMinHeight(dp(48));
            check.setBackground(selectionBackground(check.isChecked()));checks.add(check);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(48),1f);
            lp.setMargins(dp(2),0,dp(2),dp(4));coreRow.addView(check,lp);
        }
        if(allowed.size()%2!=0)coreRow.addView(new View(this),new LinearLayout.LayoutParams(0,dp(48),1f));
        int gridHeight=dp(52*((allowed.size()+1)/2));
        int available=Math.max(dp(104),getResources().getDisplayMetrics().heightPixels-dp(220));
        body.addView(scroll,new LinearLayout.LayoutParams(-1,Math.min(gridHeight,available)));
        java.util.function.Supplier<String> mask=()->{
            List<Integer> values=new java.util.ArrayList<>();
            for(int i=0;i<checks.size();i++)if(checks.get(i).isChecked())values.add(allowed.get(i));
            return CpusetTransaction.canonical(values);
        };
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(basename(path)+" — Allowed CPUs").setView(body)
                .setNegativeButton("Cancel",null).setPositiveButton("Done",null).create();
        dialog.show();styleDialog(dialog);
        Runnable update=()->dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setEnabled(CpusetTransaction.permits(path,allowed,mask.get()));
        for(com.google.android.material.checkbox.MaterialCheckBox check:checks)
            check.setOnCheckedChangeListener((v,checked)->{check.setBackground(selectionBackground(checked));update.run();});
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            String requested=mask.get();
            if(!CpusetTransaction.permits(path,allowed,requested))return;
            if(editingProfile==null && requested.equals(initial)){dialog.dismiss();return;}
            if(stageOrApply(snapshot,path+"/"+CpusetTransaction.node(path),expected,requested,(c,fresh)->c.applyCpuset(fresh,path,expected,requested)))dialog.dismiss();
            else showNotice("State changed. Scan and reopen.", Toast.LENGTH_SHORT);
        });
        update.run();
    }

    private boolean extrasReady(HardwareSnapshot snapshot){
        RootController.State state=rootController.state().getValue();
        return state!=null&&state.connected&&!state.busy&&state.snapshot==snapshot
                &&!rootController.automaticMode()&&!AutoProfileService.isActive()&&!pendingAutomaticStart
                &&!hasPendingCoreChanges(snapshot);
    }

    private void showExtras(HardwareSnapshot data){
        LinearLayout refresh=panel("Extras");
        choice(refresh,"Refresh controls",false,()->rootController.refreshExtras(currentSnapshot()))
                .setEnabled(editingProfile==null&&boostUiReady(currentSnapshot()));
        refresh.addView(label("Changes are staged until Apply. Supported network and memory/power controls can use automatic profiles. SELinux is runtime only.",13,R.color.hydra_muted,false));
        Map<String,LinearLayout> groups=new java.util.LinkedHashMap<>();
        for(com.hydra.kernelmanager.hardware.ExtraControls.Spec spec:com.hydra.kernelmanager.hardware.ExtraControls.specs()){
            HardwareSnapshot.Device node=com.hydra.kernelmanager.hardware.ExtraControls.observed(data,spec);
            if(node==null)continue;
            if(editingProfile!=null&&(spec.kind==com.hydra.kernelmanager.hardware.ExtraControls.Kind.SELINUX||spec.kind==com.hydra.kernelmanager.hardware.ExtraControls.Kind.READ_ONLY))continue;
            LinearLayout body=groups.get(spec.group);
            if(body==null){body=panel(spec.group);groups.put(spec.group,body);}
            String key=com.hydra.kernelmanager.hardware.ExtraControls.BASE+"/"+spec.id;
            String value=com.hydra.kernelmanager.hardware.ExtraControls.current(node);
            if(!com.hydra.kernelmanager.hardware.ExtraControls.editable(spec,node)){
                metric(body,spec.label,com.hydra.kernelmanager.hardware.ExtraControls.display(spec,value)+" (read-only)");continue;
            }
            MaterialButton control=choice(body,spec.label,false,()->{
                if(!extrasReady(data))return;
                String pending=pendingValue(key);
                String initial=pending!=null&&com.hydra.kernelmanager.hardware.ExtraControls.valid(spec,node,pending)?pending:value;
                if(com.hydra.kernelmanager.hardware.ExtraControls.isBinary(spec)){
                    String next=com.hydra.kernelmanager.hardware.ExtraControls.toggled(spec,initial,!com.hydra.kernelmanager.hardware.ExtraControls.on(initial));
                    if(!stageExtra(data,spec,value,next))showNotice("State changed. Refresh Extras.", Toast.LENGTH_SHORT);
                }else if(spec.kind==com.hydra.kernelmanager.hardware.ExtraControls.Kind.INTEGER){
                    showLinearPicker(spec.label,spec.min,spec.max,Integer.parseInt(initial),1,"",
                        n->stageExtra(data,spec,value,Integer.toString(n)));
                }else{
                    List<String> options=com.hydra.kernelmanager.hardware.ExtraControls.choices(spec,node);
                    String[] names=new String[options.size()];
                    for(int i=0;i<names.length;i++)names[i]=com.hydra.kernelmanager.hardware.ExtraControls.display(spec,options.get(i));
                    int initialIndex=options.indexOf(initial);
                    final int[] chosen={initialIndex};
                    androidx.appcompat.app.AlertDialog picker=new MaterialAlertDialogBuilder(this).setTitle(spec.label)
                        .setSingleChoiceItems(names,initialIndex,(dialog,which)->{
                            chosen[0]=which;
                            ((androidx.appcompat.app.AlertDialog)dialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                                    .setEnabled(which!=initialIndex);
                        })
                        .setNegativeButton("Cancel",null).setPositiveButton(applyLabel(),null).create();
                    picker.show();styleValuePicker(picker,initialIndex);
                    android.widget.Button done=picker.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                    done.setEnabled(false);
                    done.setOnClickListener(v->{
                        if(chosen[0]>=0&&stageExtra(data,spec,value,options.get(chosen[0])))picker.dismiss();
                        else showNotice("State changed. Refresh Extras.", Toast.LENGTH_SHORT);
                    });
                }
            });
            String shown=com.hydra.kernelmanager.hardware.ExtraControls.display(spec,value);
            TextView display=splitControl(control,spec.label,shown,
                !com.hydra.kernelmanager.hardware.ExtraControls.isBinary(spec)&&spec.kind!=com.hydra.kernelmanager.hardware.ExtraControls.Kind.INTEGER);
            control.setTag(new PendingLabel(key,spec.label,shown,display));
            control.setEnabled(extrasReady(data));
            if(spec.kind==com.hydra.kernelmanager.hardware.ExtraControls.Kind.SELINUX&&"0".equals(value))
                body.addView(label("Permissive — SELinux policy is not enforced.",12,R.color.hydra_muted,false));
        }
        if(groups.isEmpty())refresh.addView(label("No supported Extras interfaces detected.",13,R.color.hydra_muted,false));
    }

    private boolean stageExtra(HardwareSnapshot snapshot,com.hydra.kernelmanager.hardware.ExtraControls.Spec spec,String expected,String requested){
        if(!extrasReady(snapshot)||!com.hydra.kernelmanager.hardware.ExtraControls.valid(spec,com.hydra.kernelmanager.hardware.ExtraControls.observed(snapshot,spec),requested))return false;
        return stageOrApply(snapshot,com.hydra.kernelmanager.hardware.ExtraControls.BASE+"/"+spec.id,expected,requested,
                (c,fresh)->c.changeExtra(fresh,spec.id,expected,requested));
    }

    private void showSystem(HardwareSnapshot data) {
        if(systemPage==3){showExtras(data);return;}
        if (systemPage!=2) {
            boolean found=false;
            for (HardwareSnapshot.Device d : data.memory) {
                boolean swap="/proc/swaps".equals(d.path) || ZramTransaction.validPath(d.path);
                if ((systemPage==1)!=swap) continue;
                found=true;
                String title="/proc/meminfo".equals(d.path)?"Memory & swap":
                        "/proc/sys/vm".equals(d.path)?"Virtual memory":
                        "/proc/swaps".equals(d.path)?"Active swap devices":
                        ZramTransaction.validPath(d.path)?"ZRAM / "+basename(d.path):"Memory / "+basename(d.path);
                List<Object> signature=cardSignature(data,java.util.Collections.singletonList(d));
                if (reuseCard(title,signature)) continue;
                LinearLayout body=boundPanel(title,signature);
                View headerControl=null;
                if ("/proc/meminfo".equals(d.path)) {
                    metric(body, "Total RAM", HardwarePresentation.memoryKiB(d.value("MemTotal")));
                    metric(body, "Available RAM", HardwarePresentation.memoryKiB(d.value("MemAvailable")));
                    metric(body, "Total swap", HardwarePresentation.memoryKiB(d.value("SwapTotal")));
                    metric(body, "Free swap", HardwarePresentation.memoryKiB(d.value("SwapFree")));
                } else if ("/proc/sys/vm".equals(d.path)) {
                    addMemoryControl(body, data, d, "Swappiness", SystemTuningTransaction.Setting.SWAPPINESS, "");
                    addMemoryControl(body, data, d, "Dirty ratio", SystemTuningTransaction.Setting.DIRTY_RATIO, "%");
                    addMemoryControl(body, data, d, "Dirty background ratio", SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO, "%");
                    if(editingProfile==null){
                        addAdvancedMemoryControl(body,data,d,SystemTuningTransaction.Setting.VFS_CACHE_PRESSURE);
                        addAdvancedMemoryControl(body,data,d,SystemTuningTransaction.Setting.DIRTY_EXPIRE);
                        addAdvancedMemoryControl(body,data,d,SystemTuningTransaction.Setting.DIRTY_WRITEBACK);
                        addAdvancedMemoryControl(body,data,d,SystemTuningTransaction.Setting.PAGE_CLUSTER);
                        addAdvancedMemoryControl(body,data,d,SystemTuningTransaction.Setting.COMPACTION_PROACTIVENESS);
                        addMemoryInfo(body,d,"Minimum free memory","min_free_kbytes"," KiB");
                        addMemoryInfo(body,d,"Watermark scale factor","watermark_scale_factor","");
                        addMemoryInfo(body,d,"Watermark boost factor","watermark_boost_factor","");
                        addMemoryInfo(body,d,"VFS cache pressure denominator","vfs_cache_pressure_denom","");
                        if(d.fields.containsKey("swap_vma_readahead_sysfs"))
                            addMemoryInfo(body,d,"VMA swap readahead","swap_vma_readahead_sysfs","");
                        else addMemoryInfo(body,d,"VMA swap readahead","swap_vma_readahead","");
                    }
                    addSystemRestoreControls(body, data, d, false);
                    if (!SystemTuningTransaction.canEdit(d,SystemTuningTransaction.Setting.DIRTY_RATIO)
                            || !SystemTuningTransaction.canEdit(d,SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO))
                        body.addView(label("Dirty ratio controls unavailable.",13,R.color.hydra_muted,false));
                } else if ("/proc/swaps".equals(d.path)) {
                    String table = ZramTransaction.swapTable(data);
                    body.addView(label(table == null ? "Swap status unavailable." : table,
                            13, R.color.hydra_muted, false));
                } else if (ZramTransaction.validPath(d.path)) {
                    headerControl=showZram(body,data,d);
                }
                details(body,java.util.Collections.singletonList(d),headerControl);
            }
            if (!found) card(SYSTEM_PAGES[systemPage],"Unavailable","");
            return;
        }
        if (data.storage.isEmpty()) card("Storage", "Unavailable", "");
        for (Map.Entry<String, List<HardwareSnapshot.Device>> group :
                HardwarePresentation.group(data.storage, "/queue").entrySet()) {
            String title="Storage / "+basename(group.getKey());
            List<Object> signature=cardSignature(data,group.getValue());
            if (reuseCard(title,signature)) continue;
            LinearLayout body=boundPanel(title,signature);
            for (HardwareSnapshot.Device d : group.getValue()) {
                if (!d.path.endsWith("/queue")) continue;
                if (!SystemTuningTransaction.supportedQueue(d.path))
                    metric(body,"Access","Read-only");
                else {
                    addStorageControl(body, data, d, "I/O scheduler", SystemTuningTransaction.Setting.SCHEDULER, "");
                    addStorageControl(body, data, d, "Read-ahead", SystemTuningTransaction.Setting.READ_AHEAD, " KiB");
                    if(editingProfile==null){
                        addExperimentalQueueControl(body,data,d,"Request queue depth",SystemTuningTransaction.Setting.NR_REQUESTS);
                        addExperimentalQueueControl(body,data,d,"Request merging",SystemTuningTransaction.Setting.NOMERGES);
                        addExperimentalQueueControl(body,data,d,"Request affinity",SystemTuningTransaction.Setting.RQ_AFFINITY);
                        addExperimentalQueueControl(body,data,d,"Rotational storage",SystemTuningTransaction.Setting.ROTATIONAL);
                        addExperimentalQueueControl(body,data,d,"I/O statistics",SystemTuningTransaction.Setting.IOSTATS);
                        addExperimentalQueueControl(body,data,d,"Add random",SystemTuningTransaction.Setting.ADD_RANDOM);
                    }
                    addSystemRestoreControls(body, data, d, true);
                }
            }
            details(body, group.getValue());
        }
    }

    private MaterialButton zramPill(String path,boolean active,boolean enabled,Runnable request){
        MaterialButton pill=new MaterialButton(this,null,com.google.android.material.R.attr.materialButtonOutlinedStyle){
            // Only a refreshed swap table can confirm a change, including after cancellation.
            @Override public void toggle() {}
            @Override public CharSequence getAccessibilityClassName(){return android.widget.Switch.class.getName();}
        };
        pill.setSaveEnabled(false);
        pill.setCheckable(true);
        pill.setChecked(active);
        pill.setContentDescription(basename(path)+" swap");
        pill.setText(active?"ON":"OFF");
        pill.setSingleLine(true);
        pill.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        pill.setTextSize(10);
        pill.setLetterSpacing(.08f);
        pill.setGravity(Gravity.CENTER);
        pill.setMinimumWidth(dp(60));
        pill.setMinWidth(dp(60));
        pill.setMinHeight(dp(48));
        pill.setInsetTop(dp(12));
        pill.setInsetBottom(dp(12));
        pill.setPaddingRelative(dp(8),dp(12),dp(8),dp(12));
        pill.setCornerRadius(dp(50));
        outlineButton(pill,active);
        android.graphics.drawable.GradientDrawable dot=new android.graphics.drawable.GradientDrawable();
        dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dot.setColor(android.graphics.Color.WHITE);
        pill.setIconSize(dp(6));
        pill.setIcon(dot);
        pill.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        pill.setIconPadding(dp(5));
        pill.setIconTint(ColorStateList.valueOf(active?SignatureStyle.accent(this):color(R.color.hydra_muted)));
        pill.setEnabled(enabled);
        pill.setOnClickListener(v->request.run());
        return pill;
    }

    private View showZram(LinearLayout body, HardwareSnapshot snapshot, HardwareSnapshot.Device device) {
        ZramTransaction.SwapState swap = ZramTransaction.swapState(device.path, ZramTransaction.swapTable(snapshot));
        String size = device.value("disksize");
        String init = device.value("initstate");
        String algorithm = ZramTransaction.current(device, ZramTransaction.Setting.ALGORITHM);
        boolean active=swap==ZramTransaction.SwapState.ACTIVE;
        boolean readOnly=editingProfile!=null || swap==ZramTransaction.SwapState.UNKNOWN;
        if(readOnly)metric(body,"Swap state",active?"Active":
                swap==ZramTransaction.SwapState.INACTIVE?"Inactive":"Unknown");
        metric(body, "Disk size", HardwarePresentation.bytes(size));
        metric(body, "Initialization", "1".equals(init) ? "Initialized" :
                "0".equals(init) ? "Uninitialized" : "Unknown");
        metric(body, "Current compression", algorithm == null ? "Unavailable" : algorithm);
        String[] stats = device.value("mm_stat").trim().split("\\s+");
        if (stats.length >= 3) {
            metric(body, "Original data", HardwarePresentation.bytes(stats[0]));
            metric(body, "Compressed data", HardwarePresentation.bytes(stats[1]));
            metric(body, "RAM used", HardwarePresentation.bytes(stats[2]));
        }
        boolean blank = swap == ZramTransaction.SwapState.INACTIVE && "0".equals(size) && "0".equals(init);
        if(readOnly){
            metric(body,"Access","Read-only");
            return null;
        }
        List<Long> sizes=ZramSwap.sizes(snapshot,device);
        List<String> algorithms=ZramSwap.algorithms(device);
        boolean ready=coreUiReady(snapshot);
        boolean canConfigure=!sizes.isEmpty() && !algorithms.isEmpty();
        Runnable configure=()->chooseSwapSize(snapshot,device,sizes,algorithms,active);
        Runnable reset=()->confirmSwap(snapshot,new ZramSwap.Target(device.path,0,""),active);
        View pill=zramPill(device.path,active,ready && (active || canConfigure),active?reset:configure);
        if (!ready) body.addView(label("Finish pending edits and stop automatic profiles to change ZRAM.",
                13,R.color.hydra_muted,false));
        else if (!active && !canConfigure) body.addView(label("Disk sizes or compression options unavailable.",
                13,R.color.hydra_muted,false));
        if(active)choice(body,"Change size or compression",false,configure).setEnabled(ready && canConfigure);
        else if(!blank)choice(body,"Reset empty ZRAM",false,reset).setEnabled(ready);
        if(!blank)return pill;

        LinearLayout setup=vertical();
        setup.setVisibility(View.GONE);
        String title="Set up without activating swap";
        MaterialButton expand=choice(body,title,false,()->{});
        expand.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        expand.setIconSize(dp(20));
        expand.setIconTint(ColorStateList.valueOf(color(R.color.hydra_muted)));
        expand.setIconResource(R.drawable.ic_dropdown);
        expand.setContentDescription(title+", collapsed");
        expand.setOnClickListener(v->{
            boolean open=setup.getVisibility()!=View.VISIBLE;
            setup.setVisibility(open?View.VISIBLE:View.GONE);
            expand.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
            expand.setContentDescription(title+(open?", expanded":", collapsed"));
        });
        expand.setEnabled(ready);
        body.addView(setup,new LinearLayout.LayoutParams(-1,-2));
        RootController.State state = rootController.state().getValue();
        for (ZramTransaction.Setting setting : ZramTransaction.Setting.values()) {
            String current = ZramTransaction.current(device, setting);
            List<String> choices = ZramTransaction.choices(snapshot, device, setting);
            String name = setting == ZramTransaction.Setting.ALGORITHM ? "Compression algorithm" : "Initialize disk size";
            MaterialButton button = choice(setup, name, false,
                    () -> selectZramValue(currentSnapshot(), device.path, name, setting, current, choices));
            splitControl(button,name,setting==ZramTransaction.Setting.SIZE?HardwarePresentation.bytes(current):current==null?"Unavailable":current);
            button.setEnabled(editingProfile==null && state != null && state.connected && !state.busy && state.snapshot == snapshot
                    && current != null && !choices.isEmpty() &&
                    (setting == ZramTransaction.Setting.SIZE || (choices.size() > 1 && choices.contains(current))));
        }
        return pill;
    }

    private void chooseSwapSize(HardwareSnapshot snapshot,HardwareSnapshot.Device device,
            List<Long> sizes,List<String> algorithms,boolean active) {
        List<String> labels=new ArrayList<>();
        int current=-1;
        for(long mib:sizes){
            if(Long.toString(mib*ZramTransaction.MIB).equals(device.value("disksize")))current=labels.size();
            labels.add(mib+" MiB");
        }
        pickSwapOption("Disk size",labels,current,size->{
            String algorithm=ZramTransaction.current(device,ZramTransaction.Setting.ALGORITHM);
            pickSwapOption("Compression algorithm",algorithms,algorithms.indexOf(algorithm),
                    index->confirmSwap(snapshot,new ZramSwap.Target(device.path,sizes.get(size),algorithms.get(index)),active));
        });
    }

    private void pickSwapOption(String title,List<String> labels,int selected,java.util.function.IntConsumer next){
        int[] position={selected};
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle(title)
                .setSingleChoiceItems(labels.toArray(new String[0]),selected,(d,i)->{
                    position[0]=i;
                    ((androidx.appcompat.app.AlertDialog)d).getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(true);
                }).setNegativeButton("Cancel",null)
                .setPositiveButton("Next",(d,i)->{if(position[0]>=0)next.accept(position[0]);}).create();
        dialog.show();styleValuePicker(dialog,selected);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(selected>=0);
    }

    private void confirmSwap(HardwareSnapshot snapshot,ZramSwap.Target target,boolean active){
        boolean remember=active || target.mib>0;
        ZramBootSettings boot=new ZramBootSettings(getApplicationContext());
        ZramSwap.Target previous=boot.selected();
        String startup=remember?(!boot.restoreOnSave()?
                "This saves the setting. ZRAM restoration stays off in Apply on boot.":
                "Hydra will try to restore this setting after unlock on future boots.") :
                "This reset leaves the saved startup setting unchanged.";
        if(remember && previous!=null && !previous.path.equals(target.path))
            startup+=" This replaces the saved setting for "+basename(previous.path)+".";
        String message=basename(target.path)+" · "+target.label()+"\n\n"+
                (active?"Hydra checks available RAM before moving swapped pages back into memory. Apps may close. " : "")+
                (target.mib==0?(active?"This stops swap and resets this device.":"This clears the initialized disk if it is empty."):
                        "This resets and formats this ZRAM device for swap. If setup fails, swap may remain off.")+
                "\n\n"+startup;
        trackAlert(new MaterialAlertDialogBuilder(this).setTitle(target.mib==0?(active?"Disable ZRAM?":"Reset empty ZRAM?"):active?"Reconfigure ZRAM?":"Enable ZRAM?")
                .setMessage(message).setNegativeButton("Cancel",null).setPositiveButton(remember?"Apply and save":"Reset",(d,i)->{
                    if(!coreUiReady(snapshot)){
                        showNotice("Settings changed. Refresh hardware and try again.",Toast.LENGTH_LONG);
                        return;
                    }
                    if(remember && !boot.beginManual()){
                        showNotice("Could not prepare the saved ZRAM setting. Nothing was changed.",Toast.LENGTH_LONG);
                        return;
                    }
                    if(!rootController.changeSwap(snapshot,target,()->true,result->{
                        if(!remember)return;
                        boolean saved=boot.finishManual(target,result);
                        if(isFinishing() || isDestroyed())return;
                        if(selected==SETTINGS)renderPreservingPosition();
                        if(!saved && result.success)
                            showNotice("ZRAM changed, but could not be saved for startup.",Toast.LENGTH_LONG);
                    })){
                        if(remember)boot.finishManual(target,null);
                        showNotice("Settings changed. Refresh hardware and try again.",Toast.LENGTH_LONG);
                    }
                }).show());
    }

    private void addZramBootToggle(LinearLayout body,boolean ready){
        ZramBootSettings boot=new ZramBootSettings(this);
        ZramSwap.Target target=boot.selected();
        boolean enabled=boot.enabled();
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundedSurface(color(R.color.hydra_card),color(R.color.hydra_outline),6));
        row.setClipToOutline(true);
        TextView title=label("ZRAM",14,R.color.hydra_on_surface,false);
        title.setPadding(dp(12),dp(8),dp(8),dp(8));
        row.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
        View separator=new View(this);separator.setBackgroundColor(color(R.color.hydra_outline));
        row.addView(separator,new LinearLayout.LayoutParams(dp(1),dp(24)));
        TextView toggle=bootSegment(enabled?"On":"Off",true,()->{
            RootController.State current=rootController.state().getValue();
            if(current==null || current.busy || !boot.setEnabled(!enabled))
                showNotice("Could not change ZRAM startup. Check the saved setting in System.",Toast.LENGTH_LONG);
            cachedTabs.clear();renderPreservingPosition();
        });
        RootController.State state=rootController.state().getValue();
        toggle.setEnabled(ready && target!=null && !boot.changing() && state!=null && !state.busy);
        toggle.setAlpha(toggle.isEnabled()?1f:.45f);
        toggle.setContentDescription("Restore saved ZRAM after unlock, "+(enabled?"On":"Off"));
        row.addView(toggle,new LinearLayout.LayoutParams(dp(88),-2));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(8);body.addView(row,params);
        String status=boot.status();
        if(!"Off".equals(status)&&!"Saved for next boot".equals(status))
            body.addView(label(status,13,R.color.hydra_muted,false));
    }

    private void selectZramValue(HardwareSnapshot snapshot, String path, String name,
            ZramTransaction.Setting setting, String current, List<String> choices) {
        if(editingProfile!=null){
            showNotice("ZRAM initialization cannot be saved in a profile.", Toast.LENGTH_SHORT);return;
        }
        if (rootController.automaticMode()) {
            showNotice("Stop automatic switching before manual tuning.", Toast.LENGTH_SHORT); return;
        }
        if (choices.isEmpty() || current == null) return;
        if (!rootController.stagedItems().isEmpty()) {
            showNotice("Apply or discard pending edits before configuring ZRAM.", Toast.LENGTH_LONG);
            return;
        }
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
                            showNotice("State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT);
                    };
                    if (setting == ZramTransaction.Setting.SIZE)
                        trackAlert(new MaterialAlertDialogBuilder(this)
                                .setTitle("Initialize ZRAM?")
                                .setMessage("This initializes the blank device without activating swap. "
                                        + "Enabling swap later will reset and format this empty disk.")
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Initialize",(confirm,button)->submit.run()).show());
                    else submit.run();
                }).create();
        dialog.show();
        styleValuePicker(dialog,selected[0]);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }

    private void addSystemRestoreControls(LinearLayout body, HardwareSnapshot snapshot,
            HardwareSnapshot.Device device, boolean storage) {
        RootController.State state = rootController.state().getValue();
        for (SystemTuningTransaction.Setting setting : SystemTuningTransaction.Setting.values()) {
            boolean isStorage = setting.storage();
            if(setting.schedulerTunable() || editingProfile!=null && (setting.experimentalQueue()||setting.advancedVm()))continue;
            if (isStorage != storage) continue;
            CpuRestoreHistory.Entry entry = rootController.originalSystemValue(device.path, setting);
            if (entry == null) continue;
            String name;
            switch (setting) {
                case SWAPPINESS: name = "Swappiness"; break;
                case DIRTY_RATIO: name = "Dirty ratio"; break;
                case DIRTY_BACKGROUND_RATIO: name = "Dirty background ratio"; break;
                case SCHEDULER: name = "I/O scheduler"; break;
                case NR_REQUESTS: name = "Request queue depth"; break;
                case NOMERGES: name = "Request merging"; break;
                case RQ_AFFINITY: name="Request affinity"; break;
                case ROTATIONAL: name="Rotational storage"; break;
                case IOSTATS: name="I/O statistics"; break;
                case ADD_RANDOM: name="Add random"; break;
                default: name = setting.advancedVm()?setting.label:"Read-ahead"; break;
            }
            boolean eligible = SystemRestoreHistory.eligible(device, setting, entry);

            if (!eligible) {
                String actual = SystemTuningTransaction.currentValue(device, setting);
                String reason = entry.uncertain ? "Previous write outcome or value ownership uncertain; restoration is blocked."
                        : !entry.canRestore(actual) ? "Current value differs from the last verified HYDRA write."
                        : "Original value is unavailable or incompatible with the current mode, companion ratio, or node access.";
                body.addView(label(name+" restore unavailable",13,R.color.hydra_muted,false));
                // Keep the exact reason accessible without expanding the card.
                body.getChildAt(body.getChildCount()-1).setContentDescription(name+" restore unavailable. "+reason);
                body.getChildAt(body.getChildCount()-1).setTooltipText(reason);
            }
        }
    }

    private static String queueSettingDisplay(SystemTuningTransaction.Setting setting,String value){
        if(setting==SystemTuningTransaction.Setting.ROTATIONAL||setting==SystemTuningTransaction.Setting.IOSTATS||
                setting==SystemTuningTransaction.Setting.ADD_RANDOM)
            return "1".equals(value)?"Enabled":"0".equals(value)?"Disabled":value;
        if(setting!=SystemTuningTransaction.Setting.NOMERGES)return value;
        switch(value){
            case "0": return "All merges (0)";
            case "1": return "Simple merges only (1)";
            case "2": return "No merges (2)";
            default: return value;
        }
    }
    private boolean experimentalQueueReady(HardwareSnapshot snapshot){
        if(snapshot==null || currentSnapshot()!=snapshot || editingProfile!=null || pendingAutomaticStart
                || AutoProfileService.isActive() || rootController.automaticMode() || !rootController.stagedItems().isEmpty()){
            showNotice("Stop automatic profiles, finish pending edits and refresh Storage.", Toast.LENGTH_LONG);
            return false;
        }
        return true;
    }
    private void addExperimentalQueueControl(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device device,
            String name,SystemTuningTransaction.Setting setting){
        if(!device.fields.containsKey(setting.node))return;
        String current=device.value(setting.node);
        List<String> choices=SystemTuningTransaction.storageChoices(device,setting);
        if(choices.size()<2){
            metric(body,name,queueSettingDisplay(setting,current)+" (read-only)");
            return;
        }
        if(choices.size()==2&&choices.contains("0")&&choices.contains("1")&&choices.contains(current)){
            binaryToggle(body,name,"1".equals(current),currentSnapshot()==snapshot&&!rootController.automaticMode(),enabled->{
                HardwareSnapshot live=currentSnapshot();
                if(experimentalQueueReady(live))confirmExperimentalQueue(live,device.path,name,setting,current,enabled?"1":"0");
            });
            return;
        }
        MaterialButton edit=choice(body,name+"  •  "+queueSettingDisplay(setting,current),false,
                ()->selectExperimentalQueue(currentSnapshot(),device.path,name,setting,current,choices));
        splitControl(edit,name,queueSettingDisplay(setting,current));
        edit.setEnabled(currentSnapshot()==snapshot&&!rootController.automaticMode());
    }
    private void selectExperimentalQueue(HardwareSnapshot snapshot,String path,String name,
            SystemTuningTransaction.Setting setting,String current,List<String> choices){
        if(!experimentalQueueReady(snapshot))return;
        int initial=choices.indexOf(current);
        if(initial<0)return;
        String[] options=new String[choices.size()];
        for(int i=0;i<options.length;i++)options[i]=queueSettingDisplay(setting,choices.get(i));
        int[] index={initial};
        androidx.appcompat.app.AlertDialog picker=new MaterialAlertDialogBuilder(this)
                .setTitle(name).setSingleChoiceItems(options,initial,(d,which)->{
                    index[0]=which;
                    ((androidx.appcompat.app.AlertDialog)d).getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(which!=initial);
                }).setNegativeButton("Cancel",null).setPositiveButton("Review",(d,w)->{
                    if(!experimentalQueueReady(snapshot))return;
                    String requested=choices.get(index[0]);
                    confirmExperimentalQueue(snapshot,path,name,setting,current,requested);
                }).create();
        picker.show();styleValuePicker(picker,initial);
        picker.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }
    private void confirmExperimentalQueue(HardwareSnapshot snapshot,String path,String name,
            SystemTuningTransaction.Setting setting,String current,String requested){
        if(!experimentalQueueReady(snapshot)||current.equals(requested))return;
        trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Experimental storage write")
                .setMessage(path+"\n"+name+": "+queueSettingDisplay(setting,current)+" → "+queueSettingDisplay(setting,requested)
                        +"\n\nManual only. This can affect I/O latency and throughput. HYDRA verifies the current scheduler, access and effective read-back. No automatic retry or rollback.")
                .setNegativeButton("Cancel",null).setPositiveButton("Apply now",(confirm,which)->{
                    if(experimentalQueueReady(snapshot)&&!rootController.applyStorageSetting(snapshot,path,setting,current,requested))
                        showNotice("State changed. Refresh Storage and try again.", Toast.LENGTH_LONG);
                }).show());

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
        if(setting==SystemTuningTransaction.Setting.SCHEDULER && editingProfile==null && ioHasSettings(device,current)){
            addControlGear(button,device.path+"/scheduler",current,
                    "Open "+current+" scheduler settings",
                    ()->openIoSettings(device.path,current),state!=null&&state.connected&&!state.busy);
        }
    }

    private static boolean ioSupported(String name){return "bfq".equals(name)||"kyber".equals(name)||"mq-deadline".equals(name);}
    private static boolean ioHasSettings(HardwareSnapshot.Device d,String name){
        if(d==null||!ioSupported(name))return false;
        for(SystemTuningTransaction.Setting s:SystemTuningTransaction.Setting.values())
            if(s.supportsScheduler(name)&&d.fields.containsKey(s.node))return true;
        return ("bfq".equals(name)&&d.fields.containsKey("iosched/strict_guarantees"))
                ||("mq-deadline".equals(name)&&d.fields.containsKey("iosched/async_depth"));
    }
    private void openIoSettings(String path,String name){
        HardwareSnapshot data=currentSnapshot();
        HardwareSnapshot.Device d=SystemRestoreHistory.find(data,path);
        if(d==null||!name.equals(SystemTuningTransaction.scheduler(d.value("scheduler")).current)||!ioHasSettings(d,name))return;
        String pending=pendingValue(path+"/scheduler");
        if(pending!=null&&!name.equals(pending))return;
        rememberPage();ioQueuePath=path;ioSchedulerName=name;pageScrollPositions.remove(44);openPage();
    }
    private void closeIoSettings(){ioQueuePath=null;ioSchedulerName=null;openPage();}
    private void renderIoSettings(){
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        compactIcon(header,R.drawable.ic_back,"Back to storage",this::closeIoSettings);
        LinearLayout titles=vertical();
        titles.addView(label(basename(ioQueuePath.substring(0,ioQueuePath.length()-6))+" / "+ioSchedulerName,23,R.color.hydra_on_surface,true));
        titles.addView(label("Scheduler settings",14,R.color.hydra_muted,false));
        header.addView(titles,new LinearLayout.LayoutParams(0,-2,1f));content.addView(header);
        RootController.State state=rootController.state().getValue();
        HardwareSnapshot data=state==null?null:state.snapshot;
        HardwareSnapshot.Device d=SystemRestoreHistory.find(data,ioQueuePath);
        if(state==null||!state.connected||d==null||!ioSchedulerName.equals(SystemTuningTransaction.scheduler(d.value("scheduler")).current)||!ioHasSettings(d,ioSchedulerName)){
            card("Scheduler settings",state!=null&&state.busy?"Loading…":"Unavailable","Return to Storage and select the active scheduler.");return;
        }
        LinearLayout body=panel(ioSchedulerName);
        body.addView(label("Manual only. Review pending changes with Apply. Restore tracked values before switching schedulers.",13,R.color.hydra_muted,false));
        for(SystemTuningTransaction.Setting setting:SystemTuningTransaction.Setting.values()){
            if(!setting.supportsScheduler(ioSchedulerName)||!d.fields.containsKey(setting.node))continue;
            if(setting==SystemTuningTransaction.Setting.BFQ_SLICE_IDLE&&d.fields.containsKey("iosched/slice_idle_us"))continue;
            String current=d.value(setting.node),suffix=setting.unit.isEmpty()?"":" "+setting.unit;
            if(!SystemTuningTransaction.canEdit(d,setting)){
                metric(body,setting.label,current+suffix+" (read-only)");continue;
            }
            String key=d.path+"/"+setting.node;
            MaterialButton edit=choice(body,setting.label+"  •  "+formatBatchValue(key,current),false,()->{
                String pending=rootController.pendingValue(key);
                String initial=pending==null?current:pending;
                if(setting.min==0 && setting.max==1){
                    stageIoTunable(data,d,setting,current,"1".equals(initial)?"0":"1");
                }else{
                    showLinearPicker(setting.label,setting.min,setting.max,Integer.parseInt(initial),1,setting.unit,
                            n->stageIoTunable(data,d,setting,current,Integer.toString(n)));
                }
            });
            bindPending(edit,key);
            edit.setEnabled(!state.busy && editingProfile==null && !pendingAutomaticStart
                    && !AutoProfileService.isActive() && !rootController.automaticMode());
        }
        if("bfq".equals(ioSchedulerName)&&d.fields.containsKey("iosched/strict_guarantees"))
            metric(body,"Strict guarantees",d.value("iosched/strict_guarantees")+" (read-only)");
        if("mq-deadline".equals(ioSchedulerName)&&d.fields.containsKey("iosched/async_depth")){
            MaterialButton depth=choice(body,"Async depth",false,()->{});
            splitControl(depth,"Async depth",d.value("iosched/async_depth"),false);
            depth.setContentDescription("Async depth, "+d.value("iosched/async_depth")+", read-only");
            depth.setEnabled(false);
        }
        details(body,java.util.Collections.singletonList(d));
    }
    private boolean stageIoTunable(HardwareSnapshot snapshot,HardwareSnapshot.Device device,
            SystemTuningTransaction.Setting setting,String current,String requested){
        String queue=device.path;
        if(editingProfile!=null || pendingAutomaticStart || AutoProfileService.isActive()
                || rootController.pendingValue(queue+"/scheduler")!=null
                || !stageOrApply(snapshot,queue+"/"+setting.node,current,requested,
                        (controller,fresh)->controller.applyStorageSetting(fresh,queue,setting,current,requested))){
            showNotice("Cannot stage this setting. Check pending edits and refresh Storage.",Toast.LENGTH_LONG);
            return false;
        }
        return true;
    }

    private void selectStorageValue(HardwareSnapshot snapshot, String queue, String name,
            SystemTuningTransaction.Setting setting, String current, List<String> choices, String suffix) {
        int index = choices.indexOf(current);
        if (index < 0 || choices.size() < 2) return;
        if(setting==SystemTuningTransaction.Setting.READ_AHEAD){
            String key=queue+"/"+setting.node;
            String pending=pendingValue(key);
            showLinearPicker(basename(queue.substring(0,queue.length()-"/queue".length()))+" — "+name,
                    0,4096,Integer.parseInt(pending==null?current:pending),1,"KiB",n->{
                String requested=Integer.toString(n);
                return stageOrApply(snapshot,key,current,requested,(c,fresh)->c.applyStorageSetting(fresh,queue,setting,current,requested));
            });
            return;
        }
        String[] options = new String[choices.size()];
        for (int i = 0; i < options.length; i++) options[i] = choices.get(i) + suffix;
        final int initial=pendingIndex(queue+"/"+setting.node,choices,index);
        final int[] selected = {initial};
        String disk = basename(queue.substring(0, queue.length() - "/queue".length()));
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(disk + " — " + name)
                .setSingleChoiceItems(options, initial, (d, which) -> {
                    selected[0] = which;
                    ((androidx.appcompat.app.AlertDialog) d)
                            .getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(editingProfile!=null || which != initial);
                })
                .setNegativeButton("Cancel", null)
                .setPositiveButton(applyLabel(), (d, which) -> {
                    String requested = choices.get(selected[0]);
                    
                    if(setting==SystemTuningTransaction.Setting.SCHEDULER && editingProfile==null){
                        for(RootController.BatchItem item:rootController.stagedItems()){
                            if(item.key.startsWith(queue+"/iosched/")){
                                showNotice("Apply or discard pending scheduler settings first.",Toast.LENGTH_LONG);
                                return;
                            }
                        }
                    }
                    if (!stageOrApply(snapshot,queue+"/"+setting.node,current,requested,(c,fresh)->c.applyStorageSetting(fresh,queue,setting,current,requested)))
                        showNotice("State changed. Scan or reopen the selector.", Toast.LENGTH_SHORT);
                }).create();
        dialog.show();
        styleValuePicker(dialog,initial);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(editingProfile!=null && initial>=0);
        if (dialog.getListView() != null) dialog.getListView().setSelection(initial);
    }

    private void addMemoryInfo(LinearLayout body,HardwareSnapshot.Device d,String name,String node,String suffix){
        if(!d.fields.containsKey(node))return;
        String value=d.value(node);
        if(node.startsWith("swap_vma_readahead")){
            if("true".equalsIgnoreCase(value)||"1".equals(value))value="Enabled";
            else if("false".equalsIgnoreCase(value)||"0".equals(value))value="Disabled";
        }
        metric(body,name,value+suffix+" (read-only)");
    }
    private void addAdvancedMemoryControl(LinearLayout body,HardwareSnapshot snapshot,HardwareSnapshot.Device device,
            SystemTuningTransaction.Setting setting){
        if(!device.fields.containsKey(setting.node))return;
        String current=device.value(setting.node),suffix=setting.unit.isEmpty()?"":" "+setting.unit;
        int[] bounds=SystemTuningTransaction.memoryBounds(device,setting);
        if(bounds==null){
            metric(body,setting.label,current+suffix+" (read-only)");
            return;
        }
        String key=device.path+"/"+setting.node;
        MaterialButton edit=choice(body,setting.label+"  •  "+current+suffix,false,()->{
            HardwareSnapshot live=currentSnapshot();
            HardwareSnapshot.Device fresh=SystemRestoreHistory.find(live,device.path);
            // Cached cards can outlive their original snapshot; re-resolve the live device.
            int[] liveBounds=SystemTuningTransaction.memoryBounds(fresh,setting);
            if(liveBounds==null||!current.equals(fresh.value(setting.node))||rootController.automaticMode()||editingProfile!=null)return;
            String pending=pendingValue(key);
            showLinearPicker(setting.label,liveBounds[0],liveBounds[1],Integer.parseInt(pending==null?current:pending),
                    1,setting.unit,n->{
                String requested=Integer.toString(n);
                return SystemTuningTransaction.canSetMemory(fresh,setting,requested)
                        && stageOrApply(live,key,current,requested,
                        (c,f)->c.applyMemorySetting(f,setting,current,requested));
            });
        });
        bindPending(edit,key);
        edit.setEnabled(currentSnapshot()==snapshot&&!rootController.automaticMode());
    }

    private void addMemoryControl(LinearLayout body, HardwareSnapshot snapshot, HardwareSnapshot.Device device,
            String name, SystemTuningTransaction.Setting setting, String suffix) {
        RootController.State state = rootController.state().getValue();
        String current = device.value(setting.node);
        String other=setting==SystemTuningTransaction.Setting.DIRTY_RATIO?"dirty_background_ratio":
                setting==SystemTuningTransaction.Setting.DIRTY_BACKGROUND_RATIO?"dirty_ratio":null;
        String planned=editingProfile==null||other==null?null:pendingValue(device.path+"/"+other);
        List<String> choices = SystemTuningTransaction.memoryChoices(device,setting,planned==null?null:Integer.valueOf(planned));
        String display = "Unavailable".equals(current) ? current : current + suffix;
        MaterialButton button = choice(body, name + "  •  " + display, false,
                () -> selectMemoryValue(currentSnapshot(), name, setting, current, choices, suffix));
        bindPending(button,device.path+"/"+setting.node);
        button.setEnabled(state != null && state.connected && !state.busy && state.snapshot == snapshot
                && choices.size() > 1 && (editingProfile!=null||choices.contains(current)));
    }

    private void selectMemoryValue(HardwareSnapshot snapshot,String name,SystemTuningTransaction.Setting setting,
            String current,List<String> choices,String suffix){
        if((editingProfile==null&&!choices.contains(current)) || choices.size()<2)return;
        String key=SystemTuningTransaction.VM+"/"+setting.node;
        String pending=pendingValue(key);
        showLinearPicker(name,Integer.parseInt(choices.get(0)),Integer.parseInt(choices.get(choices.size()-1)),
                Integer.parseInt(pending==null?current:pending),1,suffix.trim(),n->{
            String requested=Integer.toString(n);
            return choices.contains(requested) && stageOrApply(snapshot,key,current,requested,
                    (c,fresh)->c.applyMemorySetting(fresh,setting,current,requested));
        });
    }

    /** Integer ticks avoid floating point drift; scale 100 preserves clamp hundredths. */
    /** ONYX Minimal stepper appearance: no individual outline, centered symbol and ripple. */
    private android.widget.Button linearStepButton(LinearLayout row,String symbol,String description){
        android.widget.Button button=new androidx.appcompat.widget.AppCompatButton(this);
        button.setText(symbol);button.setAllCaps(false);
        int ink=SignatureStyle.accent(this);
        button.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{androidx.core.graphics.ColorUtils.setAlphaComponent(ink,100),ink}));
        button.setTextSize(15);button.setTypeface(Typeface.DEFAULT);
        button.setGravity(Gravity.CENTER);button.setIncludeFontPadding(false);
        button.setMinHeight(0);button.setMinimumHeight(0);
        button.setMinWidth(0);button.setMinimumWidth(0);
        button.setPadding(0,0,0,0);button.setElevation(0f);button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(ink,34)),
                null,roundedSurface(android.graphics.Color.WHITE,0,6)));
        button.setContentDescription(description);
        button.setTooltipText(description);
        // Preserve a comfortable touch target in the larger numeric dialog.
        row.addView(button,new LinearLayout.LayoutParams(dp(40),dp(48)));
        return button;
    }

    private void showLinearPicker(String title,int low,int high,int initial,int scale,String unit,
            java.util.function.IntPredicate submit){
        if(low>high)return;
        int start=Math.max(low,Math.min(high,initial));
        LinearLayout body=vertical();body.setPadding(dp(20),dp(8),dp(20),dp(12));
        java.util.function.IntFunction<String> format=n->com.hydra.kernelmanager.settings.LinearPickerValue.format(n,scale);
        body.addView(label("Range: "+format.apply(low)+" – "+format.apply(high)+(unit.isEmpty()?"":" "+unit),
                13,R.color.hydra_muted,false));
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.Button down=linearStepButton(row,"−","Decrease "+title);
        android.widget.EditText input=new androidx.appcompat.widget.AppCompatEditText(this);
        input.setSingleLine(true);input.setGravity(Gravity.CENTER);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER |
                (scale==100?android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL:0) |
                (low<0?android.text.InputType.TYPE_NUMBER_FLAG_SIGNED:0));
        input.setTextColor(color(R.color.hydra_on_surface));input.setTextSize(20);
        input.setBackgroundTintList(null);
        input.setBackground(roundedSurface(color(R.color.hydra_surface),dialogBorder(),6));
        input.setPadding(dp(8),dp(8),dp(8),dp(8));input.setText(format.apply(initial));input.setSelectAllOnFocus(true);
        if(initial!=start)body.addView(label("Saved or pending value is outside the current allowed range. Adjust it before continuing.",12,R.color.hydra_muted,false));
        LinearLayout.LayoutParams inputParams=new LinearLayout.LayoutParams(0,dp(48),1f);inputParams.setMargins(dp(6),0,dp(6),0);
        row.addView(input,inputParams);
        android.widget.Button up=linearStepButton(row,"+","Increase "+title);
        body.addView(row,new LinearLayout.LayoutParams(-1,dp(60)));
        androidx.appcompat.widget.AppCompatSeekBar slider=new androidx.appcompat.widget.AppCompatSeekBar(this);
        slider.setMax(high-low);slider.setProgress(start-low);
        slider.setProgressTintList(ColorStateList.valueOf(color(R.color.hydra_primary)));
        slider.setThumbTintList(ColorStateList.valueOf(color(R.color.hydra_primary)));
        slider.setContentDescription(title+" slider");body.addView(slider,new LinearLayout.LayoutParams(-1,dp(48)));
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle(title)
                .setView(body).setNegativeButton("Cancel",null).setPositiveButton("Done",null).create();
        dialog.show();styleDialog(dialog);
        if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        final boolean[] syncing={false};
        java.util.function.Supplier<Integer> read=()->com.hydra.kernelmanager.settings.LinearPickerValue.parse(
                input.getText().toString(),low,high,scale);
        Runnable update=()->{
            Integer n=read.get();
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(n!=null);
            down.setEnabled(n!=null && n>low);up.setEnabled(n!=null && n<high);
            if(n!=null){syncing[0]=true;slider.setProgress(n-low);syncing[0]=false;}
        };
        java.util.function.IntConsumer set=n->{input.setText(format.apply(n));input.setSelection(input.length());};
        down.setOnClickListener(v->{Integer n=read.get();if(n!=null && n>low)set.accept(n-1);});
        up.setOnClickListener(v->{Integer n=read.get();if(n!=null && n<high)set.accept(n+1);});
        slider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean fromUser){
                if(fromUser && !syncing[0])set.accept(low+progress);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar bar){}
            @Override public void onStopTrackingTouch(android.widget.SeekBar bar){}
        });
        input.addTextChangedListener(new android.text.TextWatcher(){
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count){update.run();}
            @Override public void afterTextChanged(android.text.Editable s){}
        });
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            Integer n=read.get();if(n==null)return;
            if(editingProfile==null && n==initial){dialog.dismiss();return;}
            if(submit.test(n))dialog.dismiss();
            else showNotice("Value unavailable or state changed. Reopen the setting.", Toast.LENGTH_SHORT);
        });
        update.run();body.setFocusableInTouchMode(true);body.requestFocus();
    }

    private String freq(HardwareSnapshot.Device device, String key, long divisor) {
        return HardwarePresentation.frequency(device.value(key), divisor);
    }

    private String basename(String path) { return path.substring(path.lastIndexOf('/') + 1); }

    private void renderDiagnostic() {
        RootController.State state=rootController.state().getValue();
        LinearLayout body=panel("Hardware diagnostics");
        boolean ready=state!=null&&state.connected&&!state.busy&&!rootController.automaticMode();
        actionRow(body,"Collect full diagnostics",R.drawable.ic_activity,()->confirmPendingDiscard(
                "Collect full diagnostics?",rootController::collectSupportDiagnostics)).setEnabled(ready);
        if(!ready)body.addView(label("Connect root and stop automatic profiles for a full scan. Basic reports are available without root.",12,R.color.hydra_muted,false));
        MaterialButton export=actionRow(body,"Export TXT",R.drawable.ic_upload,()->{
            RootController.State latest=rootController.state().getValue();
            if(latest!=null&&latest.busy)return;
            trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Export diagnostics?")
                    .setMessage("Includes device and ROM details, detected kernel paths, GPU driver reports, access checks and recent operation logs. Review the file before sharing; profile or app names may appear in logs. No serial number or account information is intentionally collected.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("Export",(d,w)->exportSupportReport()).show());
        });
        export.setEnabled(state==null||!state.busy);
        actionRow(body,"View log",R.drawable.ic_log,this::showDiagnosticLog);
        MaterialButton thermal=choice(body,"Thermal profiles",false,()->{
            if(!rootController.inspectThermalProfiles(currentSnapshot()))
                showNotice("Stop automatic profiles and finish pending edits first.", Toast.LENGTH_LONG);
        });
        if(Appearance.signatureTheme(this)){
            thermal.setBackgroundTintList(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT));
            thermal.setStrokeWidth(0);
        }
        splitControl(thermal,"Thermal profiles","Open",false);
        thermal.setEnabled(coreUiReady(currentSnapshot()));
    }

    private void exportSupportReport(){
        RootController.State latest=rootController.state().getValue();
        if(latest!=null&&latest.busy)return;
        String report=diagnostic(latest);
        String cacheName="pending-diagnostic.txt";
        java.io.File staged=new java.io.File(getCacheDir(),cacheName);
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(staged)){
            out.write(report.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }catch(Exception e){
            staged.delete();
            showNotice("Could not prepare diagnostics", Toast.LENGTH_SHORT);
            return;
        }
        pendingDiagnosticFile=cacheName;
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE,"hydra-diagnostics.txt");
        try{startActivityForResult(intent,SAVE_DIAGNOSTIC);}
        catch(android.content.ActivityNotFoundException e){
            pendingDiagnosticFile=null;
            staged.delete();
            showNotice("No document picker available", Toast.LENGTH_SHORT);
        }
    }

    private void showThermalProfiles(String report){
        com.hydra.kernelmanager.hardware.ThermalProfiles profiles=rootController.thermalProfiles();
        LinearLayout body=vertical();body.setPadding(dp(20),dp(8),dp(20),dp(12));
        body.addView(label(report,13,R.color.hydra_on_surface,false));
        final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
        if(profiles!=null&&profiles.writable)for(String name:profiles.choices){
            MaterialButton button=choice(body,name,name.equals(profiles.current),()->{
                HardwareSnapshot live=currentSnapshot();
                if(!boostUiReady(live)||!rootController.selectThermalProfile(live,profiles,name))
                    showNotice("Profile changed or pending edits exist. Review again.", Toast.LENGTH_LONG);
                holder[0].dismiss();
            });
            button.setEnabled(profiles.canSelect(name)&&boostUiReady(currentSnapshot()));
        }
        holder[0]=new MaterialAlertDialogBuilder(this).setTitle("Thermal profiles").setView(body)
                .setPositiveButton("Close",null).create();
        holder[0].show();styleDialog(holder[0]);
    }

    private void copyHardwareLog(CharSequence displayed){
        try{
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if(clipboard==null)throw new IllegalStateException("Clipboard unavailable");
            android.content.ClipData clip=android.content.ClipData.newPlainText("HYDRA hardware log",displayed.toString());
            // Logs may contain package and profile names. Hide the clipboard preview.
            android.os.PersistableBundle extras=new android.os.PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
            clip.getDescription().setExtras(extras);
            clipboard.setPrimaryClip(clip);
            if(android.os.Build.VERSION.SDK_INT<33)showNotice("Log copied",Toast.LENGTH_SHORT);
        }catch(RuntimeException unavailable){
            showNotice("Could not copy log",Toast.LENGTH_SHORT);
        }
    }

    private void showDiagnosticLog(){
        LinearLayout body=vertical();
        LinearLayout tabs=new LinearLayout(this);
        tabs.setPadding(dp(16),0,dp(16),dp(6));
        body.addView(tabs);
        ScrollView scroll=new ScrollView(this);
        TextView text=label("",12,R.color.hydra_on_surface,false);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextIsSelectable(true);
        text.setPadding(dp(20),dp(8),dp(20),dp(12));
        scroll.addView(text);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle("Hardware log").setView(body)
                .setPositiveButton("Copy log",null)
                .setNeutralButton("Clear",null)
                .setNegativeButton("Close",null).create();
        class LogPage {
            final MaterialButton operations=choice(tabs,"Operations",false,()->select(false));
            final MaterialButton checks=choice(tabs,"Profiles",false,()->select(true));
            void select(boolean profileTab){
                for(MaterialButton tab:new MaterialButton[]{operations,checks}){
                    boolean active=(tab==checks)==profileTab;
                    tab.setSelected(active);
                    outlineButton(tab,active);
                }
                try{
                    text.setText(profileTab?ProfileHistory.report(MainActivity.this,profiles().list()):rootController.diagnosticLog());
                }catch(RuntimeException e){text.setText("Could not load log.");}
                scroll.scrollTo(0,0);
                dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v->{
                    if(profileTab){
                        trackAlert(new MaterialAlertDialogBuilder(MainActivity.this)
                                .setTitle("Clear checks for all profiles?")
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Clear",(d,w)->{ProfileHistory.clear(MainActivity.this);select(true);}).show());
                    }else{
                        rootController.clearDiagnosticLog();
                        select(false);
                    }
                });
            }
        }
        LogPage page=new LogPage();
        for(MaterialButton tab:new MaterialButton[]{page.operations,page.checks}){
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1f);
            params.setMargins(dp(3),dp(4),dp(3),0);
            tab.setLayoutParams(params);
            tab.setGravity(Gravity.CENTER);
        }
        dialog.show();styleDialog(dialog);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(v->copyHardwareLog(text.getText()));
        page.select(false);
        // Check once per dialog. Switching tabs or clearing the log must not start another scan.
        HardwareSnapshot live=currentSnapshot();
        if(coreUiReady(live)&&rootController.checkCpuOverrides(live)){
            Runnable detach=RootController.observeCpuCheck(this,rootController.state(),()->{
                if(dialog.isShowing()&&page.operations.isSelected())
                    text.setText(rootController.diagnosticLog());
            });
            dialog.setOnDismissListener(d->detach.run());
        }
    }

    private String diagnostic(RootController.State state) {
        String version="Unavailable";
        try{version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
        StringBuilder out=new StringBuilder("HYDRA ").append(version)
                .append("\nReport epoch ms: ").append(System.currentTimeMillis())
                .append("\nDevice: ").append(device.device)
                .append("\nCodename: ").append(android.os.Build.DEVICE)
                .append("\nBoard: ").append(android.os.Build.BOARD)
                .append("\nHardware: ").append(android.os.Build.HARDWARE)
                .append("\nProduct: ").append(android.os.Build.PRODUCT)
                .append("\nAndroid: ").append(device.android)
                .append("\nROM: ").append(android.os.Build.DISPLAY)
                .append("\nBuild fingerprint: ").append(android.os.Build.FINGERPRINT)
                .append("\nKernel: ").append(device.kernel)
                .append("\nABI: ").append(device.architecture);
        if(android.os.Build.VERSION.SDK_INT>=31){
            out.append("\nSoC manufacturer: ").append(android.os.Build.SOC_MANUFACTURER)
                    .append("\nSoC model: ").append(android.os.Build.SOC_MODEL);
        }else out.append("\nSoC: Android Build SoC fields unavailable; see root platform properties if collected.");
        out.append("\n\n[ROOT STATE]\n").append(state==null?"Not initialized":state.title+"; connected="+state.connected)
                .append("\n").append(state==null?"":state.detail);
        out.append("\n\n[AUTOMATION AND COMPANION]\nAutomatic profiles: ")
                .append(com.hydra.kernelmanager.profiles.AutoProfileService.isActive())
                .append(" / ").append(com.hydra.kernelmanager.profiles.AutoProfileService.status());
        com.hydra.kernelmanager.profiles.BootProfileSettings boot=new com.hydra.kernelmanager.profiles.BootProfileSettings(this);
        out.append("\nApply on boot: ").append(boot.enabled()).append(" / ").append(boot.status());
        out.append("\nForeground bridge: ").append(com.hydra.kernelmanager.profiles.ForegroundBridgeService.diagnosticStatus());
        try{out.append("\nONYX session access: ").append(new com.hydra.kernelmanager.advisor.OnyxSessionSource(this).availability());}
        catch(RuntimeException e){out.append("\nONYX session access: query failed (").append(e.getClass().getSimpleName()).append(")");}
        appendSupportSection(out,"HYDRA SESSION LOG",rootController.diagnosticLog(),32768);
        appendSupportSection(out,"LIFECYCLE LOG",com.hydra.kernelmanager.root.SupportDiagnostics.report(),32768);
        HardwareSnapshot snapshot=state==null?null:state.snapshot;
        String gpuReport = VendorGpuReport.export(snapshot);
        if (!gpuReport.isEmpty()) appendSupportSection(out,"GPU INTERFACES",gpuReport,12000);
        appendSupportSection(out,"KNOWN HARDWARE AND COMPATIBILITY",
                snapshot==null?"No hardware snapshot available. Root may be unavailable or discovery failed."
                        :HardwarePresentation.diagnostic(snapshot),60000);
        appendSupportSection(out,"ADVANCED PATH INVENTORY",rootController.supportInventory(),393216);
        return out.toString();
    }

    private static void appendSupportSection(StringBuilder out,String title,String value,int limit){
        out.append("\n\n=== ").append(title).append(" ===\n");
        if(value.length()>limit)out.append(value,0,limit).append("\n[Section truncated at report limit]");
        else out.append(value);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if(request==IMPORT_BACKUP || request==EXPORT_BACKUP){
            handleBackupDocument(request,result,data);return;
        }
        if (request==IMPORT_PROFILE || request==EXPORT_PROFILE) {
            handleProfileDocument(request,result,data);
            return;
        }
        if (request != SAVE_DIAGNOSTIC) return;
        String cacheName = pendingDiagnosticFile;
        pendingDiagnosticFile = null;
        if (cacheName == null) return;
        java.io.File staged = new java.io.File(getCacheDir(), cacheName);
        if (result != RESULT_OK || data == null || data.getData() == null) {
            staged.delete();
            return;
        }
        Uri uri = data.getData();
        android.content.ContentResolver resolver = getContentResolver();
        new Thread(() -> {
            boolean success = false;
            try (java.io.InputStream in = new java.io.FileInputStream(staged);
                 OutputStream out = resolver.openOutputStream(uri, "wt")) {
                if (out != null) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.flush();
                    success = true;
                }
            } catch (Exception ignored) { success = false; }
            finally { staged.delete(); }
            final boolean saved = success;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    showNotice(saved ? "Diagnostics saved" : "Could not save diagnostics", Toast.LENGTH_SHORT));
        }, "HydraDiagnosticExport").start();
    }

    private String profileDevice() {
        return android.os.Build.DEVICE+" | "+device.kernel;
    }

    private ProfileStore profiles() {
        if (profileStore==null) profileStore=new ProfileStore(this);
        return profileStore;
    }

    private void profileError(RuntimeException e) {
        android.util.Log.w("HydraProfiles","Profile operation failed: "+e.getClass().getSimpleName()+": "+e.getMessage());
        String message=e instanceof IllegalArgumentException?e.getMessage():"Profile storage unavailable";
        showNotice(message==null?"Profile operation failed":message, Toast.LENGTH_LONG);
    }

    private void renderProfiles() {
        LinearLayout body=panel("Profiles");
        actionRow(body,"Manage profiles",R.drawable.ic_nav_system,this::showProfiles);
        actionRow(body,"App profiles",R.drawable.ic_profiles,this::showAppProfiles);
    }

    private void showProfiles() {
        ProfileStore.ReadResult result;
        try { result=profiles().read(); }
        catch (RuntimeException e) { profileError(e); return; }
        List<TuningProfile> saved=result.profiles;
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(8),dp(20),dp(12));
        RootController.State state=rootController.state().getValue();
        HardwareSnapshot snapshot=currentSnapshot();
        ScrollView listScroll=new ScrollView(this);
        LinearLayout list=vertical();
        listScroll.addView(list);
        if (result.unreadable>0)
            body.addView(label(result.unreadable+" unreadable profile(s) preserved. Check HydraProfiles logs.",13,R.color.hydra_muted,false));
        if (saved.isEmpty()) list.addView(label(result.unreadable>0?"No readable profiles":"No profiles yet",14,R.color.hydra_muted,false));
        final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
        for (TuningProfile profile:saved) {
            LinearLayout row=new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundedSurface(color(R.color.hydra_card),color(R.color.hydra_outline),6));
            MaterialButton name=choice(row,profile.name,false,()->{
                holder[0].dismiss();
                showProfileActions(profile);
            });
            name.setStrokeWidth(0);
            name.setBackgroundTintList(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT));
            name.setPadding(dp(12),dp(8),dp(4),dp(8));
            name.setMinWidth(0);name.setMinimumWidth(0);name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1f));
            MaterialButton apply=compactIcon(row,R.drawable.ic_apply_tuning,"Apply "+profile.name,
                    ()->confirmProfileApply(profile,holder[0]));
            apply.setLayoutParams(new LinearLayout.LayoutParams(dp(44),dp(48)));
            apply.setEnabled(canApplySavedProfile(profile));
            MaterialButton delete=compactIcon(row,R.drawable.ic_cancel_rename,"Delete "+profile.name,
                    ()->confirmProfileDelete(profile,holder[0]));
            delete.setLayoutParams(new LinearLayout.LayoutParams(dp(44),dp(48)));
            LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(-1,-2);
            rowParams.bottomMargin=dp(6);list.addView(row,rowParams);
        }
        body.addView(listScroll,new LinearLayout.LayoutParams(-1,Math.min(dp(320),dp(Math.max(48,saved.size()*60)))));
        MaterialButton current=choice(body,"New from current settings",false,()->{
            holder[0].dismiss();
            createFromCurrent(null);
        });
        current.setEnabled(snapshot!=null);
        choice(body,"Import profile",false,()->{
            holder[0].dismiss();
            importProfile();
        });
        holder[0]=new MaterialAlertDialogBuilder(this).setTitle("Profiles").setView(body)
                .setNegativeButton("Close",null).create();
        holder[0].show();
        styleDialog(holder[0]);
    }

    private boolean canApplySavedProfile(TuningProfile profile){
        RootController.State live=rootController.state().getValue();
        return profile!=null&&profile.device.equals(profileDevice())&&live!=null&&live.connected&&!live.busy
                &&live.snapshot!=null&&!rootController.automaticMode()&&!AutoProfileService.isActive()
                &&!pendingAutomaticStart&&rootController.stagedItems().isEmpty()&&editingProfile==null;
    }

    private void confirmProfileApply(TuningProfile profile,androidx.appcompat.app.AlertDialog list){
        if(!canApplySavedProfile(profile)){
            showNotice("Connect root, stop automatic profiles and finish pending edits first.", Toast.LENGTH_LONG);return;
        }
        androidx.appcompat.app.AlertDialog confirm=new MaterialAlertDialogBuilder(this)
                .setTitle("Apply "+profile.name+"?")
                .setMessage("Apply "+profile.values.size()+" saved "+(profile.values.size()==1?"setting":"settings")+
                        " to the live kernel? Settings affect the device globally.")
                .setNegativeButton("Cancel",null).setPositiveButton("Apply",(d,w)->{
                    if(!canApplySavedProfile(profile)){
                        showNotice("Profile state changed. Try again.", Toast.LENGTH_SHORT);return;
                    }
                    list.dismiss();applyProfileDirect(profile);
                }).create();
        confirm.show();styleDialog(confirm);
    }

    private void confirmProfileDelete(TuningProfile profile,androidx.appcompat.app.AlertDialog list){
        androidx.appcompat.app.AlertDialog confirm=new MaterialAlertDialogBuilder(this)
                .setTitle("Delete "+profile.name+"?")
                .setMessage("This removes the saved profile and its app assignments. Current kernel settings stay unchanged.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete",(d,w)->{
                    try{
                        if(!profiles().delete(profile)){
                            showNotice("Could not delete profile. It may have changed.", Toast.LENGTH_SHORT);return;
                        }
                        if(!assignments().removeProfile(profile.id))
                            showNotice("Profile deleted; stale assignments can be removed in App profiles.", Toast.LENGTH_LONG);
                        list.dismiss();showProfiles();
                    }catch(RuntimeException e){profileError(e);}
                }).create();
        confirm.show();styleDialog(confirm);
    }

    private AppAssignments assignments() {
        if (appAssignments==null) appAssignments=new AppAssignments(this);
        return appAssignments;
    }

    private void importProfile() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try { startActivityForResult(intent,IMPORT_PROFILE); }
        catch (android.content.ActivityNotFoundException e) {
            showNotice("No document picker available", Toast.LENGTH_SHORT);
        }
    }

    private void exportProfile(TuningProfile profile) {
        pendingProfileExport=profile.encode();
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE,profile.name.replaceAll("[^A-Za-z0-9._ -]","_")+".hydraprofile");
        try { startActivityForResult(intent,EXPORT_PROFILE); }
        catch (android.content.ActivityNotFoundException e) {
            pendingProfileExport=null;
            showNotice("No document picker available", Toast.LENGTH_SHORT);
        }
    }

    private void handleProfileDocument(int request,int result,Intent data) {
        final String payload=pendingProfileExport;
        if (request==EXPORT_PROFILE) pendingProfileExport=null;
        if (result!=RESULT_OK || data==null || data.getData()==null) return;
        final Uri uri=data.getData();
        if (!"content".equals(uri.getScheme())) {
            showNotice("Unsupported document URI", Toast.LENGTH_SHORT);
            return;
        }
        final android.content.ContentResolver resolver=getContentResolver();
        new Thread(()->{
            try {
                if (request==IMPORT_PROFILE) {
                    final TuningProfile imported;
                    try (java.io.InputStream in=resolver.openInputStream(uri)) {
                        imported=ProfileExchange.read(in);
                    }
                    runOnUiThread(()->{
                        if (!isFinishing() && !isDestroyed()) showImportReview(imported);
                    });
                } else {
                    if (payload==null) throw new java.io.IOException("Missing export");
                    try (OutputStream out=resolver.openOutputStream(uri,"wt")) {
                        ProfileExchange.write(out,TuningProfile.decode(payload));
                    }
                    runOnUiThread(()->showNotice("Profile exported", Toast.LENGTH_SHORT));
                }
            } catch (Exception e) {
                android.util.Log.w("HydraProfiles","Profile document failed: "+e.getClass().getSimpleName());
                runOnUiThread(()->showNotice(request==IMPORT_PROFILE?
                        "Invalid or unreadable profile file":"Could not export profile", Toast.LENGTH_LONG));
            }
        },"HydraProfileDocument").start();
    }

    private void showImportReview(TuningProfile imported) {
        showImportReview(imported,"Import profile");
    }

    private void showImportReview(TuningProfile imported,String heading) {
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(8),dp(20),0);
        body.addView(label(imported.values.size()+(imported.values.size()==1?" setting • ":" settings • ")+imported.device,14,R.color.hydra_muted,false));
        if (!imported.device.equals(profileDevice()))
            body.addView(label("Different device or kernel. You can save and compare, but cannot apply this profile.",13,R.color.hydra_muted,false));
        android.widget.EditText name=profileNameField(imported.name);
        name.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        name.setContentDescription("Profile name");
        LinearLayout.LayoutParams nameParams=new LinearLayout.LayoutParams(-1,-2);
        nameParams.topMargin=dp(12);
        nameParams.bottomMargin=dp(8);
        body.addView(name,nameParams);
        ScrollView sc=new ScrollView(this); LinearLayout list=vertical(); sc.addView(list);
        for (Map.Entry<String,String> entry:imported.values.entrySet()) {
            LinearLayout row=vertical();
            row.setPadding(dp(12),dp(10),dp(12),dp(10));
            row.setBackground(roundedSurface(color(R.color.hydra_card),color(R.color.hydra_outline),6));
            row.addView(label(batchTitle(entry.getKey()),14,R.color.hydra_on_surface,true));
            TextView value=label(formatBatchValue(entry.getKey(),entry.getValue()),13,R.color.hydra_muted,false);
            value.setPadding(0,dp(4),0,0);row.addView(value);
            LinearLayout.LayoutParams itemParams=new LinearLayout.LayoutParams(-1,-2);
            itemParams.bottomMargin=dp(6);list.addView(row,itemParams);
        }
        body.addView(sc,new LinearLayout.LayoutParams(-1,Math.min(dp(300),dp(imported.values.size()*64))));
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle(heading).setView(body).setNegativeButton("Cancel",null)
                .setPositiveButton("Save copy",null).create();
        dialog.show();
        styleDialog(dialog);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            String title=name.getText()==null?"":name.getText().toString().trim();
            try {
                TuningProfile copy=ProfileExchange.copyForImport(imported,title);
                if (!profiles().save(copy)) {
                    showNotice("Could not save profile", Toast.LENGTH_LONG); return;
                }
                dialog.dismiss(); showProfiles();
            } catch(IllegalArgumentException e) { name.setError(e.getMessage()); }
            catch(RuntimeException e) { profileError(e); }
        });
    }

    private void chooseComparison(TuningProfile left) {
        try {
            List<TuningProfile> others=new java.util.ArrayList<>(profiles().list());
            others.removeIf(p->p.id.equals(left.id));
            if (others.isEmpty()) {
                showNotice("Create or import another profile first.", Toast.LENGTH_SHORT);
                showProfileActions(left); return;
            }
            String[] names=new String[others.size()];
            for (int i=0;i<names.length;i++) names[i]=others.get(i).name;
            LinearLayout body=vertical();
            body.setPadding(dp(20),dp(8),dp(20),dp(8));
            final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
            for (TuningProfile other:others) {
                TextView row=label(other.name,15,R.color.hydra_on_surface,false);
                row.setPadding(dp(14),dp(14),dp(14),dp(14));
                row.setBackground(selectionBackground(false));
                row.setOnClickListener(v->{holder[0].dismiss();showProfileComparison(left,other);});
                body.addView(row,new LinearLayout.LayoutParams(-1,-2));
            }
            ScrollView scroll=new ScrollView(this);scroll.addView(body);
            holder[0]=new MaterialAlertDialogBuilder(this).setTitle("Compare with").setView(scroll)
                    .setNegativeButton("Back",(d,w)->showProfileActions(left)).create();
            holder[0].show();styleDialog(holder[0]);
        } catch(RuntimeException e) { profileError(e); }
    }

    private void showProfileComparison(TuningProfile left,TuningProfile right) {
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(8),dp(20),0);
        List<ProfileExchange.Difference> rows=ProfileExchange.compare(left,right);
        int changed=0;
        for (ProfileExchange.Difference row:rows) if (!row.same()) changed++;
        body.addView(label(left.name+" → "+right.name,16,R.color.hydra_on_surface,true));
        body.addView(label(changed+" different • "+(rows.size()-changed)+" identical",13,R.color.hydra_muted,false));
        if (!left.device.equals(right.device))
            body.addView(label("Different device or kernel identifiers",13,R.color.hydra_muted,false));
        ScrollView sc=new ScrollView(this); LinearLayout list=vertical(); sc.addView(list);
        for (ProfileExchange.Difference row:rows) {
            if (row.same()) continue;
            String from=row.left==null?"Not set":formatBatchValue(row.key,row.left);
            String to=row.right==null?"Not set":formatBatchValue(row.key,row.right);
            TextView text=label(batchTitle(row.key)+"\n"+from+" → "+to,14,R.color.hydra_on_surface,false);
            text.setPadding(0,dp(8),0,dp(8)); list.addView(text);
        }
        if (changed==0) list.addView(label("Same settings",14,R.color.hydra_muted,false));
        body.addView(sc,new LinearLayout.LayoutParams(-1,Math.min(dp(420),dp(Math.max(1,changed)*70))));
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle("Compare profiles").setView(body)
                .setNegativeButton("Back",(d,w)->chooseComparison(left)).setPositiveButton("Done",null).create();
        dialog.show();styleDialog(dialog);
    }

    private android.graphics.drawable.GradientDrawable roundedSurface(int fill,int stroke,int radius) {
        return SignatureStyle.surface(this,fill,stroke,radius);
    }

    private int tone(int base,float fraction) {
        return androidx.core.graphics.ColorUtils.blendARGB(base,color(R.color.hydra_primary),fraction);
    }

    private final class ProfileAppRow extends LinearLayout {
        final android.widget.ImageView icon,arrow;
        private java.util.concurrent.Future<?> pendingIcon;
        final TextView title,subtitle;
        final com.google.android.material.checkbox.MaterialCheckBox check;
        ProfileAppRow(boolean selectable) {
            super(MainActivity.this);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(64));
            setPadding(dp(10),dp(7),dp(10),dp(7));
            icon=new android.widget.ImageView(MainActivity.this);
            icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(icon,new LinearLayout.LayoutParams(dp(38),dp(38)));
            LinearLayout labels=vertical();
            title=label("",14,R.color.hydra_on_surface,true);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            subtitle=label("",12,R.color.hydra_muted,false);
            subtitle.setMaxLines(2);
            subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            labels.addView(title); labels.addView(subtitle);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1f);
            lp.setMarginStart(dp(10)); lp.setMarginEnd(dp(8));
            addView(labels,lp);
            check=new com.google.android.material.checkbox.MaterialCheckBox(MainActivity.this);
            styleCheck(check);
            check.setClickable(false); check.setFocusable(false);
            check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            check.setVisibility(selectable?VISIBLE:GONE);
            addView(check,new LinearLayout.LayoutParams(-2,-2));
            arrow=new android.widget.ImageView(MainActivity.this);
            arrow.setImageResource(R.drawable.ic_dropdown);
            arrow.setRotation(-90f);
            arrow.setImageTintList(ColorStateList.valueOf(color(R.color.hydra_muted)));
            arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            arrow.setVisibility(selectable?GONE:VISIBLE);
            addView(arrow,new LinearLayout.LayoutParams(dp(22),dp(22)));
            setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,-2));
        }
        void bind(String pkg,String name,String detail,boolean selected,boolean selectable) {
            if(!pkg.equals(icon.getTag())){
                if(pendingIcon!=null)pendingIcon.cancel(false);
                pendingIcon=pickerLoader.icon(getApplicationContext(),pkg,icon);
            }
            title.setText(name); subtitle.setText(detail);
            check.setChecked(selected);
            setBackground(selectionBackground(selected && selectable));
            setContentDescription(name+", "+detail+(selectable?(selected?", selected":", not selected"):""));
        }
    }

    private void chooseAssignedApp(TuningProfile profile) {
        androidx.appcompat.app.AlertDialog loading=new MaterialAlertDialogBuilder(this)
                .setMessage("Loading apps…").setNegativeButton("Cancel",null).show();
        styleDialog(loading);
        java.lang.ref.WeakReference<MainActivity> owner=new java.lang.ref.WeakReference<>(this);
        java.lang.ref.WeakReference<androidx.appcompat.app.AlertDialog> progress=new java.lang.ref.WeakReference<>(loading);
        java.util.concurrent.Future<?> request=pickerLoader.apps(getApplicationContext(),(apps,error)->{
            MainActivity activity=owner.get();
            androidx.appcompat.app.AlertDialog dialog=progress.get();
            if(activity==null || activity.isFinishing() || activity.isDestroyed() || dialog==null || !dialog.isShowing())return;
            dialog.dismiss();
            if(error!=null)activity.profileError(error);
            else activity.showAssignedApps(profile,apps);
        });
        loading.setOnDismissListener(d->request.cancel(true));
    }

    private void showAssignedApps(TuningProfile profile,Map<String,String> apps) {
        try {
            Map<String,String> reviewed=assignments().list();
            Map<String,String> profileNames=new java.util.HashMap<>();
            for (TuningProfile saved:profiles().list()) profileNames.put(saved.id,saved.name);
            java.util.Set<String> selectedApps=new java.util.HashSet<>();
            for (Map.Entry<String,String> entry:reviewed.entrySet()) {
                if (profile.id.equals(entry.getValue())) {
                    selectedApps.add(entry.getKey());
                    // Allow users to remove assignments for uninstalled apps.
                    apps.putIfAbsent(entry.getKey(),entry.getKey());
                }
            }
            boolean removeOnly=!profile.device.equals(profileDevice())||!AutoProfilePlan.exclusions(profile,false).isEmpty();
            if(removeOnly){
                if(selectedApps.isEmpty()){if(profile.device.equals(profileDevice()))reviewProfileCompatibility(profile,false);return;}
                apps.keySet().retainAll(selectedApps);
            }
            List<String> packages=new java.util.ArrayList<>(apps.keySet());
            packages.sort(java.util.Comparator.comparing((String p)->apps.get(p),String.CASE_INSENSITIVE_ORDER).thenComparing(p->p));
            LinearLayout body=vertical();
            body.setPadding(dp(20),dp(8),dp(20),0);
            android.widget.EditText search=new androidx.appcompat.widget.AppCompatEditText(this);
            search.setSingleLine(true);
            search.setHint("Search apps or package names");
            search.setTextSize(14);
            search.setTextColor(color(R.color.hydra_on_surface));
            search.setHintTextColor(color(R.color.hydra_muted));
            search.setPadding(dp(14),dp(10),dp(14),dp(10));
            search.setMinHeight(dp(46));
            android.graphics.drawable.StateListDrawable searchBackground=new android.graphics.drawable.StateListDrawable();
            searchBackground.addState(new int[]{android.R.attr.state_focused},
                    roundedSurface(color(R.color.hydra_surface),color(R.color.hydra_primary),classic?8:22));
            searchBackground.addState(new int[]{},
                    roundedSurface(color(R.color.hydra_surface),color(R.color.hydra_outline),classic?8:22));
            search.setBackgroundTintList(null);
            search.setBackground(searchBackground);
            body.addView(search,new LinearLayout.LayoutParams(-1,-2));
            TextView count=label("",13,R.color.hydra_muted,false);
            count.setPadding(0,dp(8),0,dp(4)); body.addView(count);
            android.widget.ListView list=new android.widget.ListView(this);
            list.setDivider(null);
            list.setDividerHeight(dp(4));
            list.setSelector(android.R.color.transparent);
            body.addView(list,new LinearLayout.LayoutParams(-1,dp(320)));
            List<String> visible=new java.util.ArrayList<>();
            android.widget.ArrayAdapter<String> adapter=new android.widget.ArrayAdapter<String>(
                    this,android.R.layout.simple_list_item_1,visible) {
                @Override public View getView(int position,View convertView,android.view.ViewGroup parent) {
                    ProfileAppRow row=convertView instanceof ProfileAppRow?(ProfileAppRow)convertView:new ProfileAppRow(true);
                    String pkg=getItem(position);
                    String other=reviewed.get(pkg);
                    String detail=pkg;
                    if (other!=null && !profile.id.equals(other))
                        detail+=" • "+profileNames.getOrDefault(other,"Other profile");
                    row.bind(pkg,apps.get(pkg),detail,selectedApps.contains(pkg),true);
                    return row;
                }
            };
            adapter.setNotifyOnChange(false);
            list.setAdapter(adapter);
            Runnable refreshCount=()->count.setText(selectedApps.size()+" selected");
            Runnable filter=()->{
                String q=search.getText()==null?"":search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
                visible.clear();
                for (String pkg:packages)
                    if (apps.get(pkg).toLowerCase(java.util.Locale.ROOT).contains(q) ||
                            pkg.toLowerCase(java.util.Locale.ROOT).contains(q)) visible.add(pkg);
                adapter.notifyDataSetChanged();
                refreshCount.run();
            };
            list.setOnItemClickListener((parent,view,position,id)->{
                String pkg=visible.get(position);
                if (!selectedApps.remove(pkg)) selectedApps.add(pkg);
                adapter.notifyDataSetChanged();
                refreshCount.run();
            });
            search.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text,int start,int count,int after) {}
                @Override public void onTextChanged(CharSequence text,int start,int before,int count) { filter.run(); }
                @Override public void afterTextChanged(android.text.Editable text) {}
            });
            filter.run();
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                    .setTitle(profile.name+(removeOnly?" · Remove assignments":" · Select apps"))
                    .setView(body).setNegativeButton("Cancel",(d,w)->showAppProfiles())
                    .setPositiveButton("Done",null).create();
            dialog.show();
        styleDialog(dialog);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
                java.util.Set<String> chosen=new java.util.HashSet<>(selectedApps);
                int moved=0;
                for (String pkg:chosen) {
                    String previous=reviewed.get(pkg);
                    if (previous!=null && !profile.id.equals(previous)) moved++;
                }
                Runnable save=()->{
                    try {
                        List<TuningProfile> latest=profiles().list();
                        boolean stillExists=latest.stream().anyMatch(p->p.id.equals(profile.id)
                                && p.device.equals(profile.device) && p.values.equals(profile.values));
                        if(stillExists)AutoProfilePlan.validateMembership(latest,profile,reviewed,chosen);
                        if (!stillExists || !assignments().replaceMembership(profile.id,reviewed,chosen)) {
                            showNotice("Assignments changed. Reopen the picker.", Toast.LENGTH_LONG);
                            dialog.dismiss(); showAppProfiles(); return;
                        }
                        dialog.dismiss(); showAppProfiles();
                    } catch(RuntimeException e) { profileError(e); }
                };
                if (moved==0) save.run();
                else trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Move "+moved+" app(s)?")
                        .setMessage("These apps will use "+profile.name+" instead of their previous profiles.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Move",(d,w)->save.run()).show());
            });
        } catch(RuntimeException e) { profileError(e); }
    }

    private void showAppProfiles() {
        try {
            List<TuningProfile> saved=profiles().list();
            Map<String,String> assigned=assignments().list();
            LinearLayout body=vertical(); body.setPadding(dp(20),dp(8),dp(20),0);
            ScrollView sc=new ScrollView(this); LinearLayout list=vertical(); sc.addView(list);
            if (saved.isEmpty()) list.addView(label("Create a profile first",14,R.color.hydra_muted,false));
            final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
            LinearLayout switchRow=new LinearLayout(this);
            switchRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView switchLabel=label(AutoProfileService.isActive()?"Enabled":"Disabled",15,R.color.hydra_on_surface,true);
            switchRow.addView(switchLabel,
                    new LinearLayout.LayoutParams(0,-2,1f));
            androidx.appcompat.widget.SwitchCompat toggle=new androidx.appcompat.widget.SwitchCompat(this);
            toggle.setChecked(AutoProfileService.isActive());
            toggle.setContentDescription("Enable app profiles");
            toggle.setThumbTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},
                    new int[]{color(R.color.hydra_primary),color(R.color.hydra_muted)}));
            toggle.setTrackTintList(ColorStateList.valueOf(color(R.color.hydra_outline)));
            switchRow.addView(toggle,new LinearLayout.LayoutParams(-2,-2));
            body.addView(switchRow,new LinearLayout.LayoutParams(-1,dp(48)));
            toggle.setOnCheckedChangeListener((v,enabled)->{
                switchLabel.setText(enabled?"Enabled":"Disabled");
                holder[0].dismiss();
                if(enabled) startAutomaticProfiles();
                else try {AutoProfileService.stop(this);}catch(RuntimeException e){profileError(e);}
            });
            ProfilePriority priority=AutoProfileSettings.priority(this,saved);
            LinearLayout priorityRow=new LinearLayout(this);priorityRow.setGravity(Gravity.CENTER_VERTICAL);
            priorityRow.setBackground(roundedSurface(color(R.color.hydra_card),color(R.color.hydra_outline),6));
            priorityRow.setClipToOutline(true);
            TextView priorityLabel=splitActionSegment("Profile priority",false,()->{
                holder[0].dismiss();showPrioritySettings();
            });
            priorityLabel.setContentDescription("Configure profile priority");
            priorityRow.addView(priorityLabel,new LinearLayout.LayoutParams(0,-2,1f));
            View priorityDivider=new View(this);priorityDivider.setBackgroundColor(color(R.color.hydra_outline));
            priorityRow.addView(priorityDivider,new LinearLayout.LayoutParams(dp(1),dp(24)));
            TextView priorityToggle=splitActionSegment(priority.enabled?"On":"Off",true,()->{
                try{
                    ProfilePriority latest=AutoProfileSettings.priority(this,profiles().list());
                    if(!AutoProfileSettings.savePriority(this,!latest.enabled,latest.order)){
                        showNotice("Could not save priority", Toast.LENGTH_LONG);return;
                    }
                    holder[0].dismiss();showAppProfiles();
                }catch(RuntimeException ex){profileError(ex);}
            });
            priorityToggle.setContentDescription("Profile priority, "+(priority.enabled?"On, tap to turn off":"Off, tap to turn on"));
            priorityRow.addView(priorityToggle,new LinearLayout.LayoutParams(dp(88),-2));
            LinearLayout.LayoutParams priorityParams=new LinearLayout.LayoutParams(-1,-2);
            priorityParams.topMargin=dp(5);priorityParams.bottomMargin=dp(8);body.addView(priorityRow,priorityParams);
            addChromeDivider(body);
            java.util.Set<String> known=new java.util.HashSet<>();
            for (TuningProfile profile:saved) {
                known.add(profile.id);
                int count=0;
                for (String id:assigned.values()) if (profile.id.equals(id)) count++;
                boolean compatible=profile.device.equals(profileDevice());
                MaterialButton button=choice(list,profile.name+"\n"+count+(count==1?" app":" apps")+
                        (!compatible?" • Different kernel":!AutoProfilePlan.exclusions(profile,false).isEmpty()?
                            " • Unavailable for apps":profile.values.keySet().stream().anyMatch(TuningProfile::standardGpuKey)?
                            " • Experimental GPU":""),false,()->{
                    holder[0].dismiss(); chooseAssignedApp(profile);
                });
                button.setEnabled(compatible||count>0);
            }
            // Keep orphaned assignments removable even when a profile is unreadable.
            for (Map.Entry<String,String> entry:assigned.entrySet()) {
                if (known.contains(entry.getValue())) continue;
                String pkg=entry.getKey();
                choice(list,pkg+"\nProfile unavailable",false,()->{
                    holder[0].dismiss(); showAssignedApp(pkg,pkg,null,false);
                });
            }
            body.addView(sc,new LinearLayout.LayoutParams(-1,Math.min(Math.min(dp(300),getResources().getDisplayMetrics().heightPixels/3),dp(Math.max(1,list.getChildCount())*72))));
            if(AutoProfileService.isActive()) body.addView(label(AutoProfileService.status(),13,R.color.hydra_muted,false));
            holder[0]=new MaterialAlertDialogBuilder(this).setTitle("App profiles").setView(body)
                    .setNegativeButton("Close",null).create();
            holder[0].show();
        styleDialog(holder[0]);
        } catch(RuntimeException e) { profileError(e); }
    }

    private LinearLayout prioritySwitchRow(String title,String description,androidx.appcompat.widget.SwitchCompat toggle){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name=label(title,14,R.color.hydra_on_surface,false);
        row.addView(name,new LinearLayout.LayoutParams(0,-2,1f));
        TextView info=label("ⓘ",20,R.color.hydra_muted,true);
        info.setGravity(Gravity.CENTER);info.setIncludeFontPadding(false);
        info.setContentDescription(title+" information");info.setTooltipText("Details");info.setFocusable(true);
        info.setOnClickListener(v->{
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                    .setTitle(title).setMessage(description).setPositiveButton("OK",null).create();
            dialog.show();styleDialog(dialog);
        });
        row.addView(info,new LinearLayout.LayoutParams(dp(40),dp(48)));
        toggle.setContentDescription(title);row.addView(toggle,new LinearLayout.LayoutParams(-2,-2));
        name.setOnClickListener(v->toggle.setChecked(!toggle.isChecked()));
        return row;
    }

    private void showPrioritySettings(){
        try{
            List<TuningProfile> saved=profiles().list();
            ProfilePriority config=AutoProfileSettings.priority(this,saved);
            List<String> order=new java.util.ArrayList<>(config.order);
            Map<String,String> names=new java.util.HashMap<>();
            for(TuningProfile p:saved)names.put(p.id,p.name);
            LinearLayout body=vertical();body.setPadding(dp(20),dp(8),dp(20),dp(8));
            androidx.appcompat.widget.SwitchCompat toggle=new androidx.appcompat.widget.SwitchCompat(this);
            toggle.setChecked(config.enabled);
            toggle.setTextColor(color(R.color.hydra_on_surface));
            toggle.setThumbTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},
                    new int[]{color(R.color.hydra_primary),color(R.color.hydra_muted)}));
            toggle.setTrackTintList(ColorStateList.valueOf(color(R.color.hydra_outline)));
            body.addView(prioritySwitchRow("Enable profile priority",
                    "Highest priority at the top. Drag or tap the chevrons to reorder. Normal is always lowest and cannot be moved.",toggle),
                    new LinearLayout.LayoutParams(-1,dp(48)));
            addChromeDivider(body);
            androidx.recyclerview.widget.RecyclerView list=new androidx.recyclerview.widget.RecyclerView(this);
            list.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(this));
            final androidx.recyclerview.widget.ItemTouchHelper[] dragHandle=new androidx.recyclerview.widget.ItemTouchHelper[1];
            class RankRow extends androidx.recyclerview.widget.RecyclerView.ViewHolder{
                final TextView title,grip;
                final android.widget.ImageView lock;
                final MaterialButton up,down;
                RankRow(LinearLayout row,TextView title,TextView grip,android.widget.ImageView lock,MaterialButton up,MaterialButton down){
                    super(row);this.title=title;this.grip=grip;this.lock=lock;this.up=up;this.down=down;
                }
            }
            androidx.recyclerview.widget.RecyclerView.Adapter<RankRow> adapter=new androidx.recyclerview.widget.RecyclerView.Adapter<RankRow>(){
                @Override public RankRow onCreateViewHolder(android.view.ViewGroup parent,int type){
                    LinearLayout row=new LinearLayout(MainActivity.this);row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setLayoutParams(new androidx.recyclerview.widget.RecyclerView.LayoutParams(-1,dp(60)));
                    row.setPadding(dp(8),dp(4),dp(8),dp(4));row.setBackground(selectionBackground(false));
                    TextView grip=label("≡",26,R.color.hydra_muted,true);grip.setGravity(Gravity.CENTER);
                    grip.setContentDescription("Drag to reorder profile");
                    android.widget.FrameLayout handleSlot=new android.widget.FrameLayout(MainActivity.this);
                    handleSlot.addView(grip,new android.widget.FrameLayout.LayoutParams(-1,-1));
                    android.widget.ImageView lock=new android.widget.ImageView(MainActivity.this);
                    lock.setImageResource(R.drawable.ic_priority_lock);
                    lock.setImageTintList(ColorStateList.valueOf(color(R.color.hydra_muted)));
                    lock.setContentDescription("Locked at lowest priority");
                    lock.setVisibility(View.GONE);
                    handleSlot.addView(lock,new android.widget.FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER));
                    row.addView(handleSlot,new LinearLayout.LayoutParams(dp(40),-1));
                    TextView title=label("",14,R.color.hydra_on_surface,true);
                    row.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
                    MaterialButton up=compactIcon(row,R.drawable.ic_dropdown_up,"Move profile up",()->{});
                    MaterialButton down=compactIcon(row,R.drawable.ic_dropdown,"Move profile down",()->{});
                    RankRow holder=new RankRow(row,title,grip,lock,up,down);
                    grip.setOnTouchListener((v,event)->{
                        if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN && dragHandle[0]!=null){
                            dragHandle[0].startDrag(holder);return true;
                        }
                        return false;
                    });
                    return holder;
                }
                @Override public void onBindViewHolder(RankRow holder,int pos){
                    boolean normal=pos==order.size();
                    holder.title.setText(normal?"Normal":names.get(order.get(pos)));
                    // INVISIBLE retains identical columns and text alignment for Normal.
                    int visibility=normal?View.INVISIBLE:View.VISIBLE;
                    holder.grip.setVisibility(visibility);
                    holder.lock.setVisibility(normal?View.VISIBLE:View.GONE);
                    holder.up.setVisibility(visibility);holder.down.setVisibility(visibility);
                    holder.up.setEnabled(!normal&&pos>0);holder.down.setEnabled(!normal&&pos<order.size()-1);
                    holder.up.setOnClickListener(v->move(holder,-1));
                    holder.down.setOnClickListener(v->move(holder,1));
                }
                private void move(RankRow holder,int delta){
                    int from=holder.getBindingAdapterPosition(),to=from+delta;
                    if(from<0 || from>=order.size() || to<0 || to>=order.size())return;
                    java.util.Collections.swap(order,from,to);notifyDataSetChanged();
                }
                @Override public int getItemCount(){return order.size()+1;}
            };
            list.setAdapter(adapter);
            androidx.recyclerview.widget.ItemTouchHelper drag=new androidx.recyclerview.widget.ItemTouchHelper(
                    new androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
                        androidx.recyclerview.widget.ItemTouchHelper.UP|androidx.recyclerview.widget.ItemTouchHelper.DOWN,0){
                        @Override public boolean isLongPressDragEnabled(){return true;}
                        @Override public int getMovementFlags(androidx.recyclerview.widget.RecyclerView rv,
                                androidx.recyclerview.widget.RecyclerView.ViewHolder holder){
                            int pos=holder.getBindingAdapterPosition();
                            return pos>=0&&pos<order.size()?super.getMovementFlags(rv,holder):0;
                        }
                        @Override public boolean canDropOver(androidx.recyclerview.widget.RecyclerView rv,
                                androidx.recyclerview.widget.RecyclerView.ViewHolder current,androidx.recyclerview.widget.RecyclerView.ViewHolder target){
                            int pos=target.getBindingAdapterPosition();
                            return pos>=0&&pos<order.size();
                        }
                        @Override public boolean onMove(androidx.recyclerview.widget.RecyclerView rv,
                                androidx.recyclerview.widget.RecyclerView.ViewHolder a,androidx.recyclerview.widget.RecyclerView.ViewHolder b){
                            int from=a.getBindingAdapterPosition(),to=b.getBindingAdapterPosition();
                            if(from<0 || to<0 || from>=order.size() || to>=order.size())return false;
                            order.add(to,order.remove(from));adapter.notifyItemMoved(from,to);return true;
                        }
                        @Override public void clearView(androidx.recyclerview.widget.RecyclerView rv,androidx.recyclerview.widget.RecyclerView.ViewHolder holder){
                            super.clearView(rv,holder);adapter.notifyDataSetChanged();
                        }
                        @Override public void onSwiped(androidx.recyclerview.widget.RecyclerView.ViewHolder holder,int direction){}
                    });
            dragHandle[0]=drag;
            drag.attachToRecyclerView(list);
            body.addView(list,new LinearLayout.LayoutParams(-1,Math.min(Math.min(dp(320),getResources().getDisplayMetrics().heightPixels/3),dp((order.size()+1)*60))));
            addChromeDivider(body);
            androidx.appcompat.widget.SwitchCompat delayToggle=new androidx.appcompat.widget.SwitchCompat(this);
            delayToggle.setChecked(AutoProfileSettings.enabled(this));
            delayToggle.setTextColor(color(R.color.hydra_on_surface));
            delayToggle.setThumbTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},
                    new int[]{color(R.color.hydra_primary),color(R.color.hydra_muted)}));
            delayToggle.setTrackTintList(ColorStateList.valueOf(color(R.color.hydra_outline)));
            LinearLayout delayRow=prioritySwitchRow("Delay profile activation",
                    "Lower-priority profiles (including Normal) wait before activation. Higher-priority profiles activate immediately.",delayToggle);
            body.addView(delayRow,new LinearLayout.LayoutParams(-1,dp(48)));
            LinearLayout delayDetails=vertical();
            TextView delayValue=label("Delay · "+AutoProfileSettings.seconds(this)+" s",14,R.color.hydra_on_surface,true);
            delayValue.setPadding(0,dp(8),0,0);delayDetails.addView(delayValue);
            androidx.appcompat.widget.AppCompatSeekBar delaySlider=new androidx.appcompat.widget.AppCompatSeekBar(this);
            delaySlider.setMax(AutoProfileSettings.MAX_SECONDS-1);
            delaySlider.setProgress(AutoProfileSettings.seconds(this)-1);
            delaySlider.setProgressTintList(ColorStateList.valueOf(color(R.color.hydra_primary)));
            delaySlider.setThumbTintList(ColorStateList.valueOf(color(R.color.hydra_primary)));
            delaySlider.setContentDescription("Profile activation delay in seconds");
            delayDetails.addView(delaySlider,new LinearLayout.LayoutParams(-1,dp(40)));
            body.addView(delayDetails);
            Runnable delayVisibility=()->{
                delayRow.setVisibility(toggle.isChecked()?View.VISIBLE:View.GONE);
                delayDetails.setVisibility(toggle.isChecked()&&delayToggle.isChecked()?View.VISIBLE:View.GONE);
            };
            toggle.setOnCheckedChangeListener((v,enabled)->delayVisibility.run());
            delayToggle.setOnCheckedChangeListener((v,enabled)->delayVisibility.run());
            delaySlider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
                @Override public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean fromUser){
                    delayValue.setText("Delay · "+(progress+1)+" s");
                }
                @Override public void onStartTrackingTouch(android.widget.SeekBar bar){}
                @Override public void onStopTrackingTouch(android.widget.SeekBar bar){}
            });
            delayVisibility.run();
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle("Profile priority").setView(body)
                    .setNegativeButton("Cancel",(d,w)->showAppProfiles()).setPositiveButton("Apply",(d,w)->{
                        try{
                            List<String> fresh=ProfilePriority.normalize(order,profiles().list());
                            if(!AutoProfileSettings.savePriorityAndDelay(this,toggle.isChecked(),fresh,
                                    delayToggle.isChecked(),delaySlider.getProgress()+1))
                                showNotice("Could not save priority", Toast.LENGTH_LONG);
                            showAppProfiles();
                        }catch(RuntimeException ex){profileError(ex);}
                    }).create();
            dialog.show();styleDialog(dialog);
        }catch(RuntimeException ex){profileError(ex);}
    }

    private void startAutomaticProfiles() {startAutomaticProfiles(true);}
    private void startAutomaticProfiles(boolean promptForNotifications) {
        if(new BackupStore(this).recoveryPending()){
            showNotice("Backup recovery pending. Restart HYDRA first.", Toast.LENGTH_LONG);return;
        }
        RootController.State state=rootController.state().getValue();
        if (state==null || state.busy || !state.connected || state.snapshot==null ||
                rootController.hasPendingCoreEdits() || !rootController.stagedItems().isEmpty() || rootController.automaticMode()) {
            showNotice("Connect root and clear pending edits first.", Toast.LENGTH_LONG);
            return;
        }
        java.util.Set<String> assignedKeys;
        try { assignedKeys=AutoProfilePlan.assignedKeys(profiles().list(),assignments().list(),profileDevice()); }
        catch(RuntimeException e) { profileError(e);return; }
        if (promptForNotifications && android.os.Build.VERSION.SDK_INT>=33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingAutomaticStart=true;
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},NOTIFICATION_PERMISSION);
            return;
        }
        if(assignedKeys.stream().anyMatch(TuningProfile::standardGpuKey)){
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                    .setTitle("Use experimental GPU limits?")
                    .setMessage("Hydra restores the limits reported at startup. Thermal constraints can hide the original request. If the helper stops unexpectedly, check the GPU manually before restarting.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Enable",(d,w)->launchAutomaticProfiles()).create();
            dialog.show();styleDialog(dialog);return;
        }
        launchAutomaticProfiles();
    }

    private void launchAutomaticProfiles() {
        try { AutoProfileService.start(this); }
        catch(RuntimeException e) { profileError(e); }
    }

    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] grantResults) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults);
        if(requestCode==NOTIFICATION_PERMISSION && pendingAutomaticStart) {
            pendingAutomaticStart=false;
            // Notification access is optional. A cancelled request has no result.
            if(grantResults.length>0 && !isFinishing() && !isDestroyed())startAutomaticProfiles(false);
        }
    }

    private void showAssignedApp(String pkg,String name,TuningProfile profile,boolean installed) {
        LinearLayout body=vertical(); body.setPadding(dp(20),dp(8),dp(20),0);
        ProfileAppRow appHeader=new ProfileAppRow(false);
        appHeader.bind(pkg,name,pkg,false,false);
        appHeader.arrow.setVisibility(View.GONE);
        body.addView(appHeader,new LinearLayout.LayoutParams(-1,-2));
        body.addView(label(profile==null?"Profile unavailable":profile.name,16,R.color.hydra_on_surface,true));
        if (!installed) body.addView(label("App is not launchable or installed",13,R.color.hydra_muted,false));
        final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
        choice(body,"Remove assignment",false,()->{
            holder[0].dismiss();
            try {
                if (assignments().remove(pkg)) showAppProfiles();
                else showNotice("Could not remove assignment", Toast.LENGTH_SHORT);
            } catch(RuntimeException e) { profileError(e); }
        });
        holder[0]=new MaterialAlertDialogBuilder(this).setTitle(name).setView(body)
                .setNegativeButton("Back",(d,w)->showAppProfiles()).create();
        holder[0].show();
        styleDialog(holder[0]);
    }

    private void verifyAndLaunchApp(String pkg,TuningProfile profile) {
        if (isFinishing() || isDestroyed() || selected!=HOME ||
                !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return;
        if (!rootController.verifyProfileForLaunch(profile,success->{
            if (success) {
                ProfileHistory.record(this,profile,ProfileEvidence.Source.LAUNCH,currentSnapshot());
                launchVerifiedApp(pkg,profile);
            }
            else if (!isFinishing() && !isDestroyed())
                showNotice("Profile not fully verified. App not launched.", Toast.LENGTH_LONG);
        })) showNotice("Profile state changed. App not launched.", Toast.LENGTH_LONG);
    }

    private void launchVerifiedApp(String pkg,TuningProfile profile) {
        if (isFinishing() || isDestroyed() || selected!=HOME || !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            return;
        try {
            if (!profile.id.equals(assignments().list().get(pkg))) {
                showNotice("App assignment changed; not launched", Toast.LENGTH_LONG); return;
            }
            boolean unchanged=false;
            for (TuningProfile saved:profiles().list()) if (saved.id.equals(profile.id))
                unchanged=saved.encode().equals(profile.encode());
            if (!unchanged) {
                showNotice("Profile changed; not launched", Toast.LENGTH_LONG); return;
            }
            Intent intent=getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent==null || intent.getComponent()==null || !pkg.equals(intent.getComponent().getPackageName())) {
                showNotice("App is no longer launchable", Toast.LENGTH_LONG); return;
            }
            startActivity(intent);
        } catch(RuntimeException e) {
            showNotice("Could not launch assigned app", Toast.LENGTH_LONG);
        }
    }

    private void reviewProfileCompatibility(TuningProfile profile,boolean boot){
        if(!profile.device.equals(profileDevice())){
            trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Review compatibility")
                    .setMessage("Saved for a different device or kernel. App and boot assignments are unavailable here.")
                    .setPositiveButton("Close",null).show());
            return;
        }
        Map<String,String> excluded=AutoProfilePlan.exclusions(profile,boot);
        Map<String,String> alternative=AutoProfilePlan.exclusions(profile,!boot);
        boolean same=excluded.equals(alternative);
        StringBuilder summary=new StringBuilder();
        int remaining=profile.values.size()-excluded.size();
        if(excluded.isEmpty())summary.append("All settings qualify for ")
                .append(same?"app profiles and boot":boot?"boot":"app profiles").append(".");
        else summary.append(remaining).append(" of ").append(profile.values.size()).append(" settings qualify.");
        summary.append(" HYDRA checks hardware before applying settings.");
        if(!excluded.isEmpty()){
            summary.append("\n\nExcluded settings");
            for(Map.Entry<String,String> entry:excluded.entrySet())
                summary.append("\n• ").append(batchTitle(entry.getKey())).append(" — ").append(entry.getValue());
            summary.append("\n\nYour original profile and assignments stay unchanged.");
        }
        MaterialAlertDialogBuilder builder=new MaterialAlertDialogBuilder(this);
        builder.setTitle(same?"Apps and boot":boot?"Apply on boot":"App profiles").setMessage(summary.toString())
                .setNegativeButton("Close",null);
        if(remaining>0 && !excluded.isEmpty())builder.setPositiveButton("Review copy",(dialog,which)->{
            try{
                String name=profile.name.substring(0,Math.min(38,profile.name.length())).trim()+(boot?" (boot)":" (apps)");
                showImportReview(AutoProfilePlan.compatibleCopy(profile,boot,name),"Save compatible copy");
            }catch(RuntimeException e){profileError(e);}
        });
        if(!same)
            builder.setNeutralButton(boot?"App profiles":"Boot settings",(d,w)->reviewProfileCompatibility(profile,!boot));
        androidx.appcompat.app.AlertDialog dialog=builder.create();
        dialog.show();styleDialog(dialog);
    }

    private void showProfileActions(TuningProfile profile) {
        final TuningProfile[] active={profile};
        boolean compatible=profile.device.equals(profileDevice());
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(6),dp(20),dp(12));
        if (!compatible) body.addView(label("Saved for a different device or kernel.",13,R.color.hydra_muted,false));
        String availability=compatible?(AutoProfilePlan.exclusions(profile,false).isEmpty()?" · Apps":"")
                +(com.hydra.kernelmanager.profiles.BootProfileSettings.eligible(profile)?" · Boot":""):"";
        if(compatible && availability.isEmpty())availability=" · Manual only";
        body.addView(label(profile.values.size()+" saved settings"+availability,14,R.color.hydra_muted,false));
        final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
        MaterialButton edit=choice(body,"Edit",false,()->{
            holder[0].dismiss();beginProfileEditor(active[0]);
        });
        edit.setEnabled(compatible && currentSnapshot()!=null && !rootController.automaticMode());
        if(compatible){
            boolean appsBlocked=!AutoProfilePlan.exclusions(profile,false).isEmpty();
            boolean bootBlocked=!AutoProfilePlan.exclusions(profile,true).isEmpty();
            if(appsBlocked||bootBlocked)choice(body,"Unavailable settings",false,()->{
                holder[0].dismiss();
                reviewProfileCompatibility(active[0],!appsBlocked);
            });
        }
        choice(body,"Review",false,()->{
            holder[0].dismiss();
            showSavedProfileReview(active[0]);
        });
        choice(body,"Compare profiles",false,()->{
            holder[0].dismiss();
            chooseComparison(active[0]);
        });
        choice(body,"Export profile",false,()->{
            holder[0].dismiss();
            exportProfile(active[0]);
        });
        LinearLayout titleRow=new LinearLayout(this);titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(20),dp(10),dp(12),0);
        TextView title=label(profile.name,22,R.color.hydra_on_surface,true);
        title.setMaxLines(2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleRow.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
        android.widget.EditText name=profileNameField(profile.name);
        name.setTextSize(18);name.setPadding(dp(8),dp(6),dp(8),dp(6));
        name.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        name.setVisibility(View.GONE);titleRow.addView(name,new LinearLayout.LayoutParams(0,-2,1f));
        MaterialButton pencil=compactIcon(titleRow,R.drawable.ic_rename,"Rename profile",()->{});
        MaterialButton save=compactIcon(titleRow,R.drawable.ic_apply_tuning,"Save profile name",()->{});
        MaterialButton cancel=compactIcon(titleRow,R.drawable.ic_cancel_rename,"Cancel rename",()->{});
        save.setVisibility(View.GONE);cancel.setVisibility(View.GONE);
        Map<View,Boolean> enabled=new java.util.LinkedHashMap<>();
        for(int i=0;i<body.getChildCount();i++){
            View child=body.getChildAt(i);
            if(child instanceof MaterialButton)enabled.put(child,child.isEnabled());
        }
        Runnable endRename=()->{
            name.clearFocus();name.setError(null);
            android.view.inputmethod.InputMethodManager ime=(android.view.inputmethod.InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);
            if(ime!=null)ime.hideSoftInputFromWindow(name.getWindowToken(),0);
            name.setVisibility(View.GONE);save.setVisibility(View.GONE);cancel.setVisibility(View.GONE);
            title.setText(active[0].name);title.setVisibility(View.VISIBLE);pencil.setVisibility(View.VISIBLE);
            for(Map.Entry<View,Boolean> entry:enabled.entrySet())entry.getKey().setEnabled(entry.getValue());
        };
        Runnable saveName=()->{
            String requested=name.getText().toString().trim();
            if(requested.isEmpty()){name.setError("Enter a name");return;}
            try{
                TuningProfile latest=null;
                for(TuningProfile stored:profiles().list())if(stored.id.equals(active[0].id)){latest=stored;break;}
                if(latest==null || !latest.encode().equals(active[0].encode())){
                    name.setError("Profile changed. Reopen it before renaming.");return;
                }
                if(!requested.equals(latest.name)){
                    TuningProfile renamed=new TuningProfile(latest.id,requested,latest.device,latest.values);
                    if(!profiles().save(renamed)){name.setError("Could not save profile");return;}
                    active[0]=renamed;
                }
                endRename.run();
            }catch(RuntimeException ex){
                name.setError(ex instanceof IllegalArgumentException && ex.getMessage()!=null?ex.getMessage():"Could not save profile");
            }
        };
        pencil.setOnClickListener(v->{
            name.setText(active[0].name);name.setError(null);
            title.setVisibility(View.GONE);pencil.setVisibility(View.GONE);
            name.setVisibility(View.VISIBLE);save.setVisibility(View.VISIBLE);cancel.setVisibility(View.VISIBLE);
            for(View child:enabled.keySet())child.setEnabled(false);
            name.requestFocus();name.setSelection(name.length());
            name.post(()->{
                android.view.Window window=holder[0].getWindow();
                if(window!=null && name.isShown() && name.hasFocus())
                    WindowCompat.getInsetsController(window,name).show(WindowInsetsCompat.Type.ime());
            });
        });
        save.setOnClickListener(v->saveName.run());cancel.setOnClickListener(v->endRename.run());
        name.setOnEditorActionListener((v,action,event)->{
            if(action==android.view.inputmethod.EditorInfo.IME_ACTION_DONE){saveName.run();return true;}
            return false;
        });
        ScrollView actionScroll=new ScrollView(this);
        actionScroll.addView(body);
        holder[0]=new MaterialAlertDialogBuilder(this).setCustomTitle(titleRow).setView(actionScroll)
                .setNegativeButton("Back",null).create();
        holder[0].show();
        styleDialog(holder[0]);
        // AlertDialog only inspects its content for editors. The rename field lives in the custom title.
        android.view.Window renameWindow=holder[0].getWindow();
        if(renameWindow!=null){
            renameWindow.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            renameWindow.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        holder[0].getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setOnClickListener(v->{
            if(name.getVisibility()==View.VISIBLE){endRename.run();return;}
            holder[0].dismiss();showProfiles();
        });
    }

    private void beginProfileEditor(TuningProfile profile){
        if(blockCoreNavigation())return;
        if(!profile.device.equals(profileDevice()) || currentSnapshot()==null || rootController.automaticMode()){
            showNotice("Connect root and stop automatic profiles before editing.", Toast.LENGTH_LONG);return;
        }
        if(!rootController.stagedItems().isEmpty()){
            trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Pending manual edits")
                    .setMessage("Apply or discard the existing manual edits before entering profile editor.")
                    .setPositiveButton("OK",null).show());return;
        }
        editingProfile=profile;profileDraft=new ProfileDraft(profile.values);
        cachedTabs.clear();previousCards=java.util.Collections.emptyMap();cardBindings.clear();
        cpuPage=0;renderedPage=-1;selectNavigation(CPU);
        if(selected==CPU && renderedPage!=pageKey())openPage();
    }
    private void endProfileEditor(){
        governorPolicyPath=null;governorName=null;ioQueuePath=null;ioSchedulerName=null;
        editingProfile=null;profileDraft=null;cachedTabs.clear();previousCards=java.util.Collections.emptyMap();
        cardBindings.clear();renderedPage=-1;render();
    }
    private void confirmExitProfileEditorButton(){
        if(editingProfile==null)return;
        final TuningProfile original=editingProfile;
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle("Exit profile editor?")
                .setMessage("Any unsaved changes will be discarded. Your saved profile and current kernel settings stay unchanged.")
                .setNegativeButton("Cancel",null).setPositiveButton("Exit",(d,w)->{
                    if(editingProfile!=original)return;
                    endProfileEditor();selectNavigation(HOME);showProfiles();
                }).create();
        dialog.show();styleDialog(dialog);
    }
    private void confirmExitProfileEditor(Runnable after){
        if(editingProfile==null){after.run();return;}
        if(profileDraft.values().equals(editingProfile.values)){endProfileEditor();after.run();return;}
        trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Discard profile draft?")
                .setMessage("Saved profile and live kernel values will remain unchanged.")
                .setNegativeButton("Cancel",null).setPositiveButton("Discard",(d,w)->{endProfileEditor();after.run();}).show());
    }
    private void chooseProfileSaveTarget(Map<String,String> changes){
        try{
            LinearLayout body=vertical();body.setPadding(dp(20),dp(8),dp(20),dp(8));
            body.addView(label("Save selected edits without writing to the kernel. Manual edits remain pending.",13,R.color.hydra_muted,false));
            final androidx.appcompat.app.AlertDialog[] holder=new androidx.appcompat.app.AlertDialog[1];
            choice(body,"New profile",false,()->{holder[0].dismiss();showProfileEditor(null,changes,true);});
            // Measure actual button heights and margins, including wrapped profile names.
            ScrollView scroll=new ScrollView(this){
                @Override protected void onMeasure(int widthSpec,int heightSpec){
                    int limit=dp(280);
                    if(MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED)
                        limit=Math.min(limit,MeasureSpec.getSize(heightSpec));
                    super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
                }
            };
            LinearLayout list=vertical();
            list.setPadding(0,0,0,dp(4));
            scroll.addView(list);
            List<TuningProfile> saved=profiles().list();
            for(TuningProfile profile:saved){
                if(!profile.device.equals(profileDevice()))continue;
                choice(list,profile.name,false,()->{
                    holder[0].dismiss();showProfileEditor(profile,ProfileDraft.merge(profile.values,changes),true);
                });
            }
            if(list.getChildCount()>0)body.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
            holder[0]=new MaterialAlertDialogBuilder(this).setTitle("Save to profile").setView(body).setNegativeButton("Cancel",null).create();
            holder[0].show();styleDialog(holder[0]);
        }catch(RuntimeException ex){profileError(ex);}
    }

    private void createFromCurrent(TuningProfile existing) {
        HardwareSnapshot snapshot=currentSnapshot();
        if (snapshot==null) {
            showNotice("Root is not ready.", Toast.LENGTH_SHORT);
            return;
        }
        if (!rootController.stagedItems().isEmpty()) {
            trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Pending changes")
                    .setMessage("Save pending edits as a profile, or apply them before capturing current settings.")
                    .setNegativeButton("Back",(d,w)->showProfiles())
                    .setPositiveButton("Save pending",(d,w)->createFromPending(existing)).show());
            return;
        }
        HardwareSnapshot.Page[] pages={
                HardwareSnapshot.Page.CPU,HardwareSnapshot.Page.GPU,HardwareSnapshot.Page.CPUSET,
                HardwareSnapshot.Page.UCLAMP,HardwareSnapshot.Page.GOVERNOR,
                HardwareSnapshot.Page.MEMORY,HardwareSnapshot.Page.STORAGE,HardwareSnapshot.Page.EXTRAS};
        String[] names={"CPU policies","GPU","Cpuset","Uclamp","Governor settings","Memory","Storage","Extras"};
        boolean[] checked=new boolean[pages.length];
        boolean any=false;
        for (int i=0;i<pages.length;i++) {
            checked[i]=pages[i]!=HardwareSnapshot.Page.EXTRAS&&snapshot.loaded(pages[i]);
            any|=checked[i];
        }
        if (!any) checked[0]=true;
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this)
                .setTitle("Choose profile categories")
                .setMultiChoiceItems(names,checked,(d,i,enabled)->checked[i]=enabled)
                .setNegativeButton("Cancel",(d,w)->showProfiles())
                .setPositiveButton("Continue",null).create();
        dialog.show();
        styleDialog(dialog);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            java.util.EnumSet<HardwareSnapshot.Page> requested=java.util.EnumSet.noneOf(HardwareSnapshot.Page.class);
            for (int i=0;i<pages.length;i++) if (checked[i]) requested.add(pages[i]);
            if (requested.isEmpty()) {
                showNotice("Select at least one category.", Toast.LENGTH_SHORT);
                return;
            }
            if (!rootController.prepareProfilePages(requested,fresh->{
                if (isFinishing() || isDestroyed()) return;
                if (fresh==null || currentSnapshot()!=fresh) {
                    showNotice("Could not load settings. Try again.", Toast.LENGTH_LONG);
                    showProfiles();
                    return;
                }
                Map<String,String> values=ProfilePlanner.capture(fresh,requested);
                if (values.isEmpty()) {
                    showNotice("No editable settings in selected categories.", Toast.LENGTH_LONG);
                    showProfiles();
                    return;
                }
                showProfileEditor(existing,values,false);
            })) {
                showNotice("Root is busy or pending edits exist.", Toast.LENGTH_SHORT);
                return;
            }
            dialog.dismiss();
        });
    }

    private void createFromPending(TuningProfile existing) {
        if (currentSnapshot()==null) return;
        Map<String,String> values=new java.util.LinkedHashMap<>();
        if (existing!=null) {
            if (!existing.device.equals(profileDevice())) return;
            values.putAll(existing.values);
        }
        for (RootController.BatchItem item:rootController.stagedItems())
            if (TuningProfile.valid(item.key,item.requested)) values.put(item.key,item.requested);
        if (values.isEmpty()) {
            showNotice("No pending profile settings", Toast.LENGTH_SHORT);
            return;
        }
        showProfileEditor(existing,values,true);
    }

    private android.widget.EditText profileNameField(String value) {
        return ProfileDialogStyle.nameField(this,value);
    }

    private void showProfileEditor(TuningProfile existing,Map<String,String> candidates,boolean selectInitially) {
        showProfileEditor(existing,candidates,selectInitially,null);
    }
    private void showProfileEditor(TuningProfile existing,Map<String,String> candidates,boolean selectInitially,Runnable onSaved) {
        showProfileEditor(existing,candidates,selectInitially?candidates.keySet():java.util.Collections.emptySet(),false,onSaved);
    }
    private void showProfileEditor(TuningProfile existing,Map<String,String> candidates,java.util.Set<String> initiallySelected,
            boolean reviewOnly,Runnable onSaved) {
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(8),dp(20),0);
        android.widget.EditText name=profileNameField(existing==null?"":existing.name);
        if(!reviewOnly){
            LinearLayout.LayoutParams nameParams=new LinearLayout.LayoutParams(-1,-2);
            nameParams.bottomMargin=dp(12);body.addView(name,nameParams);
        }
        body.addView(label(reviewOnly?"Uncheck settings to remove them from this profile.":
                "Uncheck any setting to exclude it from the saved profile. No live kernel writes.",12,R.color.hydra_muted,false));
        TextView count=label("",13,R.color.hydra_muted,false);
        count.setPadding(0,dp(8),0,dp(4));
        body.addView(count);
        ScrollView reviewScroll=new ScrollView(this);
        LinearLayout list=vertical(); reviewScroll.addView(list);
        body.addView(reviewScroll,new LinearLayout.LayoutParams(-1,Math.min(
                Math.min(dp(360),getResources().getDisplayMetrics().heightPixels/3),dp(Math.max(1,candidates.size())*72))));
        List<String> keys=new java.util.ArrayList<>(candidates.keySet());
        List<com.google.android.material.checkbox.MaterialCheckBox> checks=new java.util.ArrayList<>();
        int initialCount=0;
        for (int i=0;i<keys.size();i++) {
            String key=keys.get(i);
            com.google.android.material.checkbox.MaterialCheckBox check=new com.google.android.material.checkbox.MaterialCheckBox(this);
            String previous=existing==null?null:existing.values.get(key);
            String value=formatBatchValue(key,candidates.get(key));
            if(previous!=null && !previous.equals(candidates.get(key)))value=formatBatchValue(key,previous)+" → "+value;
            // The selection state already communicates inclusion; avoid redundant New labels.
            check.setText(batchTitle(key)+"\n"+value);
            check.setTextColor(color(R.color.hydra_on_surface));
            styleCheck(check);
            check.setPadding(0,dp(6),0,dp(6));
            boolean checked=initiallySelected.contains(key)&&initialCount<TuningProfile.MAX_SETTINGS;
            check.setChecked(checked);
            if(checked)initialCount++;
            check.setBackground(selectionBackground(check.isChecked()));
            LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(-1,-2);
            rowParams.bottomMargin=dp(5);list.addView(check,rowParams);checks.add(check);
        }
        MaterialAlertDialogBuilder builder=new MaterialAlertDialogBuilder(this)
                .setView(body).setNeutralButton("Select all",null)
                .setPositiveButton(reviewOnly?"Save changes":"Save",null);
        final MaterialButton closeReview;
        if(reviewOnly){
            LinearLayout titleRow=new LinearLayout(this);titleRow.setGravity(Gravity.CENTER_VERTICAL);
            titleRow.setPadding(dp(20),dp(10),dp(12),0);
            TextView title=label(existing.name,22,R.color.hydra_on_surface,true);
            title.setMaxLines(2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleRow.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
            closeReview=compactIcon(titleRow,R.drawable.ic_cancel_rename,"Close review",()->{});
            builder.setCustomTitle(titleRow);
        }else{
            closeReview=null;
            builder.setTitle(existing==null?"New profile":"Update profile").setNegativeButton("Cancel",null);
        }
        androidx.appcompat.app.AlertDialog dialog=builder.create();
        dialog.show();
        if(closeReview!=null)closeReview.setOnClickListener(v->dialog.dismiss());
        styleDialog(dialog);
        Runnable update=()->{
            int n=0;
            for (com.google.android.material.checkbox.MaterialCheckBox c:checks) { if (c.isChecked()) n++; c.setBackground(selectionBackground(c.isChecked())); }
            count.setText(n+" selected / "+TuningProfile.MAX_SETTINGS+" max");
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setText(n>=Math.min(keys.size(),TuningProfile.MAX_SETTINGS)?"Clear all":"Select all");
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(n>0 && n<=TuningProfile.MAX_SETTINGS
                    && (!reviewOnly||n!=keys.size()));
        };
        final boolean[] bulk={false};
        for (com.google.android.material.checkbox.MaterialCheckBox c:checks)
            c.setOnCheckedChangeListener((v,checked)->{if(!bulk[0])update.run();});
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v->{
            int checkedCount=0;
            for (com.google.android.material.checkbox.MaterialCheckBox c:checks) if(c.isChecked())checkedCount++;
            boolean clear=checkedCount>=Math.min(checks.size(),TuningProfile.MAX_SETTINGS);
            bulk[0]=true;
            for (int i=0;i<checks.size();i++) checks.get(i).setChecked(!clear && i<TuningProfile.MAX_SETTINGS);
            bulk[0]=false;
            update.run();
        });
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            Map<String,String> selectedValues=new java.util.LinkedHashMap<>();
            for (int i=0;i<keys.size();i++) if (checks.get(i).isChecked()) selectedValues.put(keys.get(i),candidates.get(keys.get(i)));
            String title=reviewOnly?existing.name:name.getText()==null?"":name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Enter a name"); return; }
            try {
                ProfileDraft.validatePairs(selectedValues);
                if(existing!=null){
                    boolean current=false;
                    for(TuningProfile stored:profiles().list())
                        if(stored.id.equals(existing.id) && stored.encode().equals(existing.encode()))current=true;
                    if(!current){showNotice("Profile changed. Reopen it before saving.", Toast.LENGTH_LONG);return;}
                }
                TuningProfile profile=existing==null?TuningProfile.create(title,profileDevice(),selectedValues):
                        new TuningProfile(existing.id,title,existing.device,selectedValues);
                if (!profiles().save(profile)) { showNotice("Could not save profile", Toast.LENGTH_LONG); return; }
                dialog.dismiss();
                showNotice("Profile saved", Toast.LENGTH_SHORT);
                if(onSaved!=null)onSaved.run();
                else if (selected==HOME) showProfiles();
            } catch(RuntimeException e) { profileError(e); }
        });
        update.run();
    }

    /** Review and remove saved settings without requiring root or writing settings. */
    private void showSavedProfileReview(TuningProfile profile) {
        showProfileEditor(profile,profile.values,profile.values.keySet(),true,this::showProfiles);
    }

    private boolean applyWithHistory(TuningProfile profile,HardwareSnapshot snapshot,List<RootController.BatchItem> items){
        return rootController.runManualProfileBatch(snapshot,items,success->
                ProfileHistory.record(this,profile,success?ProfileEvidence.Source.MANUAL:ProfileEvidence.Source.FAILED,currentSnapshot()));
    }
    /** Apply all saved values after a fresh preflight. */
    private void applyProfileDirect(TuningProfile profile) {
        if(rootController.automaticMode()){
            showNotice("Stop automatic switching before applying a manual profile.", Toast.LENGTH_SHORT);return;
        }
        if(profile==null||!profile.device.equals(profileDevice()))return;
        if(!rootController.stagedItems().isEmpty()){
            showNotice("Apply or discard pending edits first.", Toast.LENGTH_LONG);return;
        }
        if(!rootController.prepareProfile(profile,snapshot->{
            if(isFinishing()||isDestroyed()||!getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))return;
            if(snapshot==null||currentSnapshot()!=snapshot||rootController.automaticMode()||!rootController.stagedItems().isEmpty()){
                showNotice("Profile state changed. Try again.", Toast.LENGTH_LONG);return;
            }
            try{
                boolean same=false;
                for(TuningProfile saved:profiles().list())if(saved.id.equals(profile.id)&&saved.encode().equals(profile.encode())){same=true;break;}
                if(!same){showNotice("Profile changed. Reopen it before applying.", Toast.LENGTH_LONG);return;}
                ProfilePlanner.Review review=ProfilePlanner.review(snapshot,profile);
                if(!review.blocked.isEmpty()){
                    showNotice(review.blocked.size()+" incompatible settings. Open Review to inspect them. Nothing applied.", Toast.LENGTH_LONG);return;
                }
                if(review.changes.isEmpty()){
                    ProfileHistory.record(this,profile,ProfileEvidence.Source.CHECK,snapshot);
                    showNotice("Profile already applied", Toast.LENGTH_SHORT);return;
                }
                for(RootController.BatchItem item:review.changes){
                    if(item.key.startsWith(GpuLimitTransaction.PATH+"/")&&
                            (item.key.endsWith("/min_freq")||item.key.endsWith("/max_freq"))&&
                            RootController.batchGpuWarningRequired(snapshot,Long.parseLong(item.requested))){
                        showPreparedProfile(profile,snapshot,review,null);return;
                    }
                }
                if(!applyWithHistory(profile,snapshot,review.changes))
                    showNotice("Profile state changed. Try again.", Toast.LENGTH_SHORT);
            }catch(RuntimeException e){profileError(e);}
        }))showNotice("Root is not ready.", Toast.LENGTH_SHORT);
    }

    private void reviewProfile(TuningProfile profile,String launchPackage) {
        if (rootController.automaticMode()) {
            showNotice("Stop automatic switching before applying a manual profile.", Toast.LENGTH_SHORT); return;
        }
        if (profile==null || !profile.device.equals(profileDevice())) return;
        if (launchPackage!=null && !profile.id.equals(assignments().list().get(launchPackage))) return;
        if (!rootController.stagedItems().isEmpty()) {
            showNotice("Apply or discard pending edits first.", Toast.LENGTH_LONG);
            return;
        }
        if (!rootController.prepareProfile(profile,snapshot->{
            if (isFinishing() || isDestroyed()) return;
            if (snapshot==null || currentSnapshot()!=snapshot) {
                showNotice("Could not check profile. Try again.", Toast.LENGTH_LONG);
                return;
            }
            ProfilePlanner.Review review=ProfilePlanner.review(snapshot,profile);
            showPreparedProfile(profile,snapshot,review,launchPackage);
        })) showNotice("Root is not ready.", Toast.LENGTH_SHORT);
    }

    private void showPreparedProfile(TuningProfile profile,HardwareSnapshot snapshot,ProfilePlanner.Review review,String launchPackage) {
        LinearLayout body=vertical();
        body.setPadding(dp(20),dp(8),dp(20),0);
        String info=review.changes.size()+" changes • "+review.unchanged.size()+" already set";
        if (!review.blocked.isEmpty()) info+=" • "+review.blocked.size()+" unavailable";
        body.addView(label(info,14,R.color.hydra_muted,false));
        ScrollView reviewScroll=new ScrollView(this);
        LinearLayout list=vertical(); reviewScroll.addView(list);
        int rows=review.changes.size()+review.blocked.size();
        body.addView(reviewScroll,new LinearLayout.LayoutParams(-1,Math.min(
                Math.min(dp(360),getResources().getDisplayMetrics().heightPixels/3),dp(Math.max(1,rows)*80))));
        List<com.google.android.material.checkbox.MaterialCheckBox> checks=new java.util.ArrayList<>();
        for (RootController.BatchItem item:review.changes) {
            com.google.android.material.checkbox.MaterialCheckBox check=new com.google.android.material.checkbox.MaterialCheckBox(this);
            String display=batchTitle(item.key)+"\n"+formatBatchValue(item.key,RootController.batchValue(snapshot,item.key))
                    +" → "+formatBatchValue(item.key,item.requested);
            if (item.key.startsWith(GpuLimitTransaction.PATH+"/") &&
                    (item.key.endsWith("/min_freq") || item.key.endsWith("/max_freq")) &&
                    RootController.batchGpuWarningRequired(snapshot,Long.parseLong(item.requested)))
                display+="\nAbove reported KGSL limit";
            check.setText(display);
            check.setTextColor(color(R.color.hydra_on_surface));
            styleCheck(check);
            check.setPadding(dp(6),dp(8),dp(6),dp(8));check.setChecked(true);
            check.setBackground(selectionBackground(true));
            LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(-1,-2);
            rowParams.bottomMargin=dp(5);list.addView(check,rowParams);checks.add(check);
        }
        for (String key:review.blocked) {
            TextView blocked=label(batchTitle(key)+"\nUnavailable or incompatible with current limits",13,R.color.hydra_muted,false);
            blocked.setPadding(0,dp(8),0,dp(8)); list.addView(blocked);
        }
        String guidance=launchPackage==null?
                "Only selected settings are written. If a write fails, earlier changes remain.":
                "All settings must be compatible and verified before launch. Earlier changes remain if a write fails. Restore manually when finished.";
        TextView feedback=label(guidance,12,R.color.hydra_muted,false);
        body.addView(feedback);
        if (launchPackage!=null)
            for (com.google.android.material.checkbox.MaterialCheckBox check:checks) check.setEnabled(false);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle("Apply "+profile.name+"?")
                .setView(body).setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create();
        dialog.show();
        styleDialog(dialog);
        java.util.function.Supplier<List<RootController.BatchItem>> checkedItems=()->{
            List<RootController.BatchItem> selected=new ArrayList<>();
            for(int i=0;i<checks.size();i++)if(checks.get(i).isChecked())selected.add(review.changes.get(i));
            return selected;
        };
        Runnable update=()->{
            List<RootController.BatchItem> items=checkedItems.get();
            int n=items.size();
            String problem=ProfilePlanner.selectionProblem(snapshot,items);
            feedback.setText(problem==null?guidance:problem);
            for (com.google.android.material.checkbox.MaterialCheckBox c:checks)
                c.setBackground(selectionBackground(c.isChecked()));
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(problem==null &&
                    (launchPackage==null?n>0:review.blocked.isEmpty() && n==review.changes.size()));
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setText(launchPackage==null?"Apply ("+n+")":
                    n==0?"Launch":"Apply & launch ("+n+")");
        };
        for (com.google.android.material.checkbox.MaterialCheckBox c:checks) c.setOnCheckedChangeListener((v,checked)->update.run());
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            List<RootController.BatchItem> items=checkedItems.get();
            if (currentSnapshot()!=snapshot || !rootController.stagedItems().isEmpty()) {
                showNotice("State changed. Review profile again.", Toast.LENGTH_SHORT); return;
            }
            if (launchPackage!=null) {
                if (!review.blocked.isEmpty() || items.size()!=review.changes.size() ||
                        !profile.id.equals(assignments().list().get(launchPackage))) return;
                if (items.isEmpty()) {
                    dialog.dismiss(); verifyAndLaunchApp(launchPackage,profile); return;
                }
                if (rootController.runBatch(snapshot,items,success->{
                    if (success) verifyAndLaunchApp(launchPackage,profile);
                    else if (!isFinishing() && !isDestroyed())
                        showNotice("Profile not fully verified. App not launched.", Toast.LENGTH_LONG);
                })) dialog.dismiss();
                else showNotice("State changed. Review profile again.", Toast.LENGTH_SHORT);
            } else if (!items.isEmpty() && applyWithHistory(profile,snapshot,items)) dialog.dismiss();
            else showNotice("State changed. Review profile again.", Toast.LENGTH_SHORT);
        });
        update.run();
    }

    private void renderRoot() {
        RootController.State state = rootController.state().getValue();
        if (state == null) return;
        LinearLayout body = panel("Root access");
        TextView status = label(state.title, 21, R.color.hydra_on_surface, true);
        if(Appearance.signatureTheme(this) && state.connected && !state.busy)
            status.setTextColor(android.graphics.Color.WHITE);
        status.setPadding(0, dp(8), 0, dp(5));
        body.addView(status);
        if (!state.busy && (!state.connected || state.snapshot==null) && !isWriteDetail(state.detail)) {
            TextView detail=label(state.detail,14,R.color.hydra_muted,false);
            detail.setPadding(0,0,0,dp(8));
            body.addView(detail);
        }
        if (!state.connected) {
            choice(body, "Connect to root", false, rootController::connect)
                    .setEnabled(!state.busy);
        } else {
            if (state.snapshot==null && !state.busy)
                choice(body,"Retry",false,this::scanWithPendingWarning);

        }
    }

    private MaterialButton actionRow(LinearLayout parent,String name,int icon,Runnable action){
        if(!Appearance.signatureTheme(this))return choice(parent,name,false,action);
        if(parent.getChildCount()>1)addChromeDivider(parent);
        MaterialButton item=menuChoice(parent,name,false,action);
        item.setPadding(dp(4),dp(10),dp(4),dp(10));
        item.setIconResource(icon);
        item.setIconSize(dp(18));
        item.setIconPadding(dp(10));
        item.setIconTint(ColorStateList.valueOf(color(R.color.hydra_muted)));
        ((LinearLayout.LayoutParams)item.getLayoutParams()).topMargin=0;
        return item;
    }

    private void renderSettings() {
        heading("Settings", "");
        boolean signature=Appearance.signatureTheme(this);
        LinearLayout appearance=panel("Theme");
        LinearLayout modes=SignatureStyle.themePicker(this,Appearance.currentTheme(this),theme->{
            if(Appearance.selectTheme(this,theme))recreate();
        });
        LinearLayout.LayoutParams pickerParams=new LinearLayout.LayoutParams(-1,-2);
        pickerParams.setMargins(0,dp(10),0,dp(6));
        appearance.addView(modes,pickerParams);
        if(signature){
            androidx.appcompat.widget.SwitchCompat motion=new androidx.appcompat.widget.SwitchCompat(this);
            motion.setText("Animate logo");
            motion.setTextSize(14);
            motion.setTextColor(color(R.color.hydra_on_surface));
            motion.setPadding(dp(12),0,dp(12),0);
            motion.setMinHeight(dp(48));
            motion.setThumbTintList(SignatureStyle.choiceTint(this));
            motion.setTrackTintList(ColorStateList.valueOf(color(R.color.hydra_outline)));
            motion.setChecked(Appearance.animateLogo(this));
            motion.setOnCheckedChangeListener((button,enabled)->{
                Appearance.setAnimateLogo(this,enabled);
                ((HydraLogoView)wordmark).setMotionEnabled(enabled);
            });
            appearance.addView(motion,new LinearLayout.LayoutParams(-1,-2));
        }
        renderBootProfileSettings();
        LinearLayout backup=panel("Backup & restore");
        settingsInfo(backup,"Profiles, app assignments, priority, restoration and appearance.");
        if(new BackupStore(this).recoveryPending())
            backup.addView(label("Interrupted restore detected. Restart HYDRA to recover saved settings.",13,R.color.hydra_muted,true));
        actionRow(backup,"Export backup",R.drawable.ic_upload,()->openBackupDocument(false));
        actionRow(backup,"Import backup",R.drawable.ic_download,()->openBackupDocument(true));
        RootController.State rootState=rootController.state().getValue();
        LinearLayout advanced=panel("Root & troubleshooting");
        boolean ready=rootState!=null && rootState.connected && !rootState.busy;
        actionRow(advanced,"Refresh hardware",R.drawable.ic_refresh,this::scanWithPendingWarning).setEnabled(ready);
        actionRow(advanced,"Disconnect root",R.drawable.ic_power,this::disconnectWithPendingWarning).setEnabled(ready);
        LinearLayout about=panel("About");
        actionRow(about,"About HYDRA",R.drawable.ic_nav_about,this::openAbout);
    }

    private AboutPage createAbout(){
        return new AboutPage(this,()->selectNavigation(SETTINGS),
                message->showNotice(message,Toast.LENGTH_LONG));
    }

    private void openAbout(){
        if(aboutPage!=null)return;
        rememberPage();
        aboutPage=createAbout();
        pageScrollPositions.remove(pageKey());
        openPage();
        aboutPage.setResumed(resumed);
    }

    private void renderBootProfileSettings(){
        com.hydra.kernelmanager.profiles.BootProfileSettings boot=new com.hydra.kernelmanager.profiles.BootProfileSettings(this);
        TuningProfile selected=boot.preferred();
        boolean enabled=boot.enabled();
        boolean ready=!rootController.automaticMode()&&!AutoProfileService.isActive()&&!pendingAutomaticStart;
        LinearLayout body=panel("Apply on boot");
        settingsInfo(body,"Runs once after a 60-second countdown following unlock. Cancel in the notification or switch this off to disarm the profile. ZRAM is separate. Select the profile again after editing. To include an online CPU mask, first apply it on the CPU page and use a profile without CPU or scheduling settings.");
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundedSurface(color(R.color.hydra_card),color(R.color.hydra_outline),6));
        row.setClipToOutline(true);
        TextView profile=bootSegment(selected==null?"Select profile":selected.name,false,
                ()->chooseBootProfile(boot,boot.enabled()));
        profile.setMaxLines(2);profile.setEllipsize(android.text.TextUtils.TruncateAt.END);
        profile.setContentDescription("Change boot profile, "+(selected==null?"none selected":selected.name));
        row.addView(profile,new LinearLayout.LayoutParams(0,-2,1f));
        View separator=new View(this);separator.setBackgroundColor(color(R.color.hydra_outline));
        row.addView(separator,new LinearLayout.LayoutParams(dp(1),dp(24)));
        TextView toggle=bootSegment(enabled?"On":"Off",true,()->{
            if(boot.enabled()){
                if(!boot.disable())showNotice("Could not disable boot profile.", Toast.LENGTH_LONG);
                renderPreservingPosition();
            }else{
                TuningProfile preferred=boot.preferred();
                if(preferred==null||!profileDevice().equals(preferred.device))chooseBootProfile(boot,true);
                else confirmBootProfile(boot,preferred);
            }
        });
        toggle.setContentDescription("Apply on boot, "+(enabled?"On, tap to turn off":"Off, tap to turn on"));
        row.addView(toggle,new LinearLayout.LayoutParams(dp(88),-2));
        for(TextView segment:new TextView[]{profile,toggle}){
            segment.setEnabled(ready);segment.setAlpha(ready?1f:.45f);
        }
        LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(-1,-2);
        rowParams.topMargin=dp(5);body.addView(row,rowParams);
        if(enabled&&!boot.coreMask().isEmpty())metric(body,"Online CPUs",boot.coreMask().substring(boot.coreMask().indexOf('|')+1));
        metric(body,"Last status",boot.status());
        addZramBootToggle(body,ready);
    }

    private TextView bootSegment(String value,boolean toggle,Runnable action){
        return splitActionSegment(value,toggle,()->{
            if(!rootController.automaticMode()&&!AutoProfileService.isActive()&&!pendingAutomaticStart)action.run();
        });
    }

    private TextView splitActionSegment(String value,boolean toggle,Runnable action){
        TextView view=label(value,14,R.color.hydra_on_surface,toggle);
        view.setGravity(Gravity.CENTER_VERTICAL|(toggle?Gravity.CENTER_HORIZONTAL:Gravity.START));
        view.setMinHeight(dp(52));view.setPadding(dp(12),dp(10),dp(12),dp(10));
        view.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(SignatureStyle.accent(this),24)),
                null,roundedSurface(android.graphics.Color.WHITE,0,6)));
        view.setFocusable(true);
        view.setOnClickListener(v->action.run());
        return view;
    }

    private void chooseBootProfile(com.hydra.kernelmanager.profiles.BootProfileSettings boot,boolean arm){
        List<TuningProfile> eligible=new java.util.ArrayList<>();
        try{
            for(TuningProfile profile:profiles().list())
                if(profileDevice().equals(profile.device)&&com.hydra.kernelmanager.profiles.BootProfileSettings.eligible(profile))eligible.add(profile);
        }catch(RuntimeException ex){profileError(ex);return;}
        if(eligible.isEmpty()){
            androidx.appcompat.app.AlertDialog unavailable=new MaterialAlertDialogBuilder(this).setTitle("Apply on boot")
                    .setMessage("No eligible profile for this device. Open Manage profiles and tap a profile name to review unavailable settings.")
                    .setPositiveButton("OK",null).create();
            unavailable.show();styleDialog(unavailable);return;
        }
        String[] names=new String[eligible.size()];
        TuningProfile preferred=boot.preferred();
        int initial=-1;
        for(int i=0;i<names.length;i++){
            names[i]=eligible.get(i).name;
            if(preferred!=null&&preferred.id.equals(eligible.get(i).id))initial=i;
        }
        final int[] chosen={initial};
        androidx.appcompat.app.AlertDialog picker=new MaterialAlertDialogBuilder(this).setTitle("Select boot profile")
                .setSingleChoiceItems(names,initial,(dialog,index)->{
                    chosen[0]=index;
                    ((androidx.appcompat.app.AlertDialog)dialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(true);
                }).setNegativeButton("Cancel",null).setPositiveButton("Done",null).create();
        picker.show();styleValuePicker(picker,initial);
        picker.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(initial>=0);
        picker.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            if(chosen[0]<0||rootController.automaticMode()||AutoProfileService.isActive()||pendingAutomaticStart)return;
            TuningProfile profile=eligible.get(chosen[0]);picker.dismiss();
            if(arm||boot.enabled())confirmBootProfile(boot,profile);
            else{
                if(!boot.remember(profile))showNotice("Could not select boot profile.", Toast.LENGTH_LONG);
                renderPreservingPosition();
            }
        });
    }

    private void confirmBootProfile(com.hydra.kernelmanager.profiles.BootProfileSettings boot,TuningProfile profile){
        HardwareSnapshot reviewed=currentSnapshot();
        String mask=com.hydra.kernelmanager.profiles.BootProfileSettings.availableMask(profile,reviewed,rootController.coreEdits());
        com.google.android.material.checkbox.MaterialCheckBox cores=new com.google.android.material.checkbox.MaterialCheckBox(this);
        cores.setChecked(false);
        if(!mask.isEmpty()){
            cores.setText("Also use online CPUs "+mask.substring(mask.indexOf('|')+1)+" after unlock");
            styleCheck(cores);
            cores.setPadding(dp(20),dp(8),dp(20),dp(8));
        }
        MaterialAlertDialogBuilder builder=new MaterialAlertDialogBuilder(this).setTitle("Apply "+profile.name+" on boot?")
                .setMessage("Applies "+profile.values.size()+" saved settings after a 60-second delay following unlock. Allow notifications to see the countdown and Cancel button. Root must already be granted. A bad setting can destabilize the device. Safe mode, a ROM change or a failed preflight skips the run. Disable this option before experimenting with new settings."+
                        (profile.values.keySet().stream().anyMatch(TuningProfile::standardGpuKey)?
                        "\n\nExperimental GPU settings depend on live driver support. Test them manually first.":""))
                .setNegativeButton("Cancel",null).setPositiveButton("Enable",(dialog,which)->{
                    if(rootController.automaticMode()||AutoProfileService.isActive()||pendingAutomaticStart)return;
                    if(cores.isChecked() && (reviewed!=currentSnapshot()||rootController.hasPendingCoreEdits())){
                        showNotice("CPU settings changed. Review the current cores first.",Toast.LENGTH_LONG);return;
                    }
                    if(!boot.enable(profile,cores.isChecked()?reviewed:null,rootController.coreEdits()))showNotice("Could not save boot authorization.", Toast.LENGTH_LONG);
                    else if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                            !=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},BOOT_NOTIFICATION_PERMISSION);
                    renderPreservingPosition();
                });
        if(!mask.isEmpty())builder.setView(cores);
        androidx.appcompat.app.AlertDialog confirm=builder.create();
        confirm.show();styleDialog(confirm);
    }

    private androidx.appcompat.app.AlertDialog restoreProgress;
    private void showRestoreProgress(boolean running){
        if(isFinishing()||isDestroyed())return;
        if(running && restoreProgress==null){
            restoreProgress=new MaterialAlertDialogBuilder(this).setTitle("Restoring backup")
                    .setMessage("Saving and verifying settings…").setCancelable(false).create();
            restoreProgress.show();
            styleDialog(restoreProgress);
        }else if(!running && restoreProgress!=null){
            restoreProgress.dismiss();
            restoreProgress=null;
            cachedTabs.clear();
            if(Appearance.signatureTheme(this)!=Appearance.signatureSelected(this)){recreate();return;}
            getDelegate().setLocalNightMode(Appearance.effectiveNightMode(this));
            render();
        }
        // A restored appearance can recreate this screen before the result is displayed.
        if(!running){
            String message=BackupStore.takeRestoreNotice();
            if(message!=null)showNotice(message,Toast.LENGTH_LONG);
        }
    }

    private boolean backupRestoreReady(){
        RootController.State state=rootController.state().getValue();
        if(RestoreGate.busy() || rootController.hasPendingCoreEdits() || AutoProfileService.isActive()
                || rootController.automaticMode() || pendingAutomaticStart || (state!=null && state.busy)
                || !rootController.stagedItems().isEmpty() || editingProfile!=null){
            showNotice("Stop automatic profiles and finish pending edits before restoring.", Toast.LENGTH_LONG);return false;
        }
        return true;
    }

    private void openBackupDocument(boolean importing){
        if(new BackupStore(this).recoveryPending()){
            showNotice("Backup recovery pending. Restart HYDRA first.", Toast.LENGTH_LONG);return;
        }
        if(importing && !backupRestoreReady())return;
        if(!importing){
            try{new BackupStore(this).capture();}
            catch(RuntimeException ex){profileError(ex);return;}
        }
        Intent intent=new Intent(importing?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(importing?"*/*":"application/octet-stream");
        if(!importing)intent.putExtra(Intent.EXTRA_TITLE,"HYDRA-backup-"+new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US)
                .format(new java.util.Date())+".hydrabackup");
        try{startActivityForResult(intent,importing?IMPORT_BACKUP:EXPORT_BACKUP);}
        catch(android.content.ActivityNotFoundException e){showNotice("No document picker available", Toast.LENGTH_SHORT);}
    }

    private void handleBackupDocument(int request,int result,Intent data){
        if(result!=RESULT_OK || data==null || data.getData()==null)return;
        Uri uri=data.getData();
        if(!"content".equals(uri.getScheme())){showNotice("Unsupported document URI", Toast.LENGTH_SHORT);return;}
        boolean importing=request==IMPORT_BACKUP;
        final BackupArchive captured;
        try{captured=importing?null:new BackupStore(this).capture();}
        catch(RuntimeException ex){profileError(ex);return;}
        android.content.ContentResolver resolver=getContentResolver();
        new Thread(()->{
            try{
                if(importing){
                    BackupArchive archive;
                    try(java.io.InputStream in=resolver.openInputStream(uri)){archive=BackupArchive.read(in);}
                    runOnUiThread(()->{if(!isFinishing()&&!isDestroyed())showBackupReview(archive);});
                }else{
                    byte[] bytes=captured.encode();
                    try(OutputStream out=resolver.openOutputStream(uri,"wt")){
                        if(out==null)throw new java.io.IOException("Cannot open backup");
                        out.write(bytes);out.flush();
                    }
                    runOnUiThread(()->showNotice("Backup exported", Toast.LENGTH_SHORT));
                }
            }catch(Exception e){
                android.util.Log.w("HydraBackup","Backup document failed: "+e.getClass().getSimpleName());
                runOnUiThread(()->showNotice(importing?"Invalid, damaged or unsupported backup":"Could not export backup", Toast.LENGTH_LONG));
            }
        },"HydraBackupDocument").start();
    }

    private static String backupCounts(BackupArchive data){
        int profiles=data.profiles.size(),apps=data.assignments.size();
        return profiles+(profiles==1?" profile":" profiles")+" · "+apps+(apps==1?" app assignment":" app assignments");
    }

    private void showBackupReview(BackupArchive incoming){
        if(!backupRestoreReady())return;
        final BackupArchive local;
        try{local=new BackupStore(this).capture();}
        catch(RuntimeException ex){profileError(ex);return;}
        LinearLayout body=vertical();body.setPadding(dp(20),dp(8),dp(20),dp(8));
        body.addView(label(backupCounts(incoming),15,R.color.hydra_on_surface,true));
        android.widget.RadioGroup modes=new android.widget.RadioGroup(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        modes.setPadding(0,dp(8),0,0);
        android.widget.RadioButton merge=new android.widget.RadioButton(this),replace=new android.widget.RadioButton(this);
        merge.setId(View.generateViewId());replace.setId(View.generateViewId());
        merge.setText("Merge");replace.setText("Replace");
        ColorStateList radioTint=SignatureStyle.choiceTint(this);
        for(android.widget.RadioButton radio:new android.widget.RadioButton[]{merge,replace}){
            radio.setTextColor(color(R.color.hydra_on_surface));radio.setButtonTintList(radioTint);
            radio.setMinHeight(dp(48));
            modes.addView(radio,new android.widget.RadioGroup.LayoutParams(0,-2,1f));
        }
        body.addView(modes);modes.check(merge.getId());
        TextView summary=label("",13,R.color.hydra_on_surface,false);
        summary.setPadding(0,0,0,dp(8));body.addView(summary);
        body.addView(label("Replaces theme and automation preferences. Automatic profiles stay off. Live settings stay unchanged.",13,R.color.hydra_muted,false));
        TextView more=label("Show details",14,R.color.hydra_on_surface,true);
        more.setMinHeight(dp(48));more.setGravity(Gravity.CENTER_VERTICAL);body.addView(more);
        TextView details=label("",13,R.color.hydra_muted,false);
        details.setVisibility(View.GONE);body.addView(details);
        more.setOnClickListener(v->{
            boolean expand=details.getVisibility()!=View.VISIBLE;
            details.setVisibility(expand?View.VISIBLE:View.GONE);
            more.setText(expand?"Hide details":"Show details");
        });
        ScrollView scroll=new ScrollView(this);scroll.addView(body);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle("Import backup")
                .setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Restore",null).create();
        dialog.show();styleDialog(dialog);
        final BackupArchive.Review[] reviewed={null};
        Runnable update=()->{
            boolean replacing=modes.getCheckedRadioButtonId()==replace.getId();
            try{
                BackupArchive.Review review=BackupArchive.plan(local,incoming,replacing,profileDevice(),getPackageName());
                reviewed[0]=review;
                String notice=replacing?"Replaces all saved profiles and app assignments.":"Keeps existing profiles and app assignments.";
                if(review.skippedAssignments>0)notice+="\nAssignments skipped · "+review.skippedAssignments;
                if(review.incompatibleProfiles>0)notice+="\nSaved only (different device or kernel) · "+review.incompatibleProfiles;
                summary.setText(notice);
                details.setText("After restore · "+backupCounts(review.result)
                        +"\n"+review.added+" added · "+review.reused+" reused · "+review.renamed+" renamed"
                        +"\nRestore delay · "+(incoming.delayEnabled?incoming.delaySeconds+" s":"Immediate")
                        +"\nPriority · "+(incoming.priority.enabled?"On":"Off"));
                more.setVisibility(View.VISIBLE);
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(true);
            }catch(RuntimeException ex){
                details.setVisibility(View.GONE);more.setVisibility(View.GONE);more.setText("Show details");
                reviewed[0]=null;summary.setText(ex.getMessage());dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
            }
        };
        modes.setOnCheckedChangeListener((group,id)->update.run());update.run();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            if(reviewed[0]==null || !backupRestoreReady())return;
            try{
                if(new BackupStore(this).restoreAsync(local,reviewed[0].result))dialog.dismiss();
                else summary.setText("Restore unavailable. Finish the current operation first.");
            }catch(Exception ex){
                android.util.Log.w("HydraBackup","Restore failed",ex);
                summary.setText(ex.getMessage()==null?"Restore failed":ex.getMessage());
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
            }
        });
    }

    private MaterialButton choice(LinearLayout parent, String text, boolean checked, Runnable action) {
        MaterialButton button=new ControlButton();
        button.setText(text);
        button.setSelected(checked);
        button.setContentDescription(checked?text+", selected":text);
        button.setAllCaps(false);
        button.setTextSize(14);button.setTypeface(Typeface.DEFAULT,Typeface.NORMAL);button.setLetterSpacing(0f);
        button.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        outlineButton(button,checked);
        button.setCornerRadius(dp(SignatureStyle.corner(this,6,10)));
        button.setMinHeight(dp(48));
        button.setPadding(dp(12),dp(9),dp(12),dp(9));
        button.setInsetTop(0);button.setInsetBottom(0);
        button.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(5);parent.addView(button,params);
        return button;
    }

    // ONYX Minimal distinguishes a selection menu from an actionable kernel control.
    private MaterialButton menuChoice(LinearLayout parent,String text,boolean checked,Runnable action){
        MaterialButton button=choice(parent,text,checked,action);
        if(!checked){
            button.setStrokeWidth(0);
            button.setBackgroundTintList(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT));
        }
        return button;
    }

    private void outlineButton(MaterialButton button,boolean checked) {
        int ink=color(R.color.hydra_on_surface),surface=SignatureStyle.control(this);
        int disabled=androidx.core.graphics.ColorUtils.setAlphaComponent(ink,100);
        int accent=SignatureStyle.accent(this);
        button.setBackgroundTintList(ColorStateList.valueOf(checked?
                androidx.core.graphics.ColorUtils.blendARGB(color(R.color.hydra_surface),accent,.10f):surface));
        int stroke=color(R.color.hydra_outline);
        if(checked)stroke=Appearance.signatureTheme(this)
                ?androidx.core.graphics.ColorUtils.blendARGB(stroke,accent,.35f):accent;
        button.setStrokeColor(ColorStateList.valueOf(stroke));
        button.setStrokeWidth(dp(1));
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{disabled,checked?accent:ink}));
        button.setRippleColor(ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(accent,24)));
        button.setElevation(0);
        button.setStateListAnimator(null);
    }

    private void heading(String title, String subtitle) {
        boolean signature=Appearance.signatureTheme(this);
        TextView heading=label(title,signature?20:24,R.color.hydra_on_surface,true);
        if(signature){
            int icon=selected==SETTINGS?R.drawable.ic_nav_settings:selected==GPU?R.drawable.ic_nav_gpu:R.drawable.ic_activity;
            heading.setAllCaps(true);
            heading.setCompoundDrawablesRelative(SignatureStyle.icon(this,icon,21,color(R.color.hydra_muted)),null,null,null);
            heading.setCompoundDrawablePadding(dp(10));
        }
        content.addView(heading);
        if (!subtitle.isEmpty()) {
            TextView description=label(subtitle,14,R.color.hydra_muted,false);
            description.setPadding(0,dp(4),0,dp(12));
            content.addView(description);
        } else heading.setPadding(0,signature?dp(8):0,0,signature?dp(18):dp(12));
    }

    private LinearLayout panel(String title) {
        MaterialCardView card = new MaterialCardView(this);
        int radius=SignatureStyle.corner(this,6,14);
        card.setRadius(dp(radius));
        card.setCardElevation(0);
        card.setCardBackgroundColor(Appearance.signatureTheme(this)?android.graphics.Color.TRANSPARENT:color(R.color.hydra_card));
        card.setStrokeWidth(dp(classic && !Appearance.signatureTheme(this) ? 1 : 0));
        card.setStrokeColor(color(R.color.hydra_outline));
        LinearLayout body = vertical();
        String anchor=nextAnchor(title);
        body.setTag(anchor);
        groupAnchors.put(anchor,card);
        if(Appearance.signatureTheme(this))body.setBackground(SignatureStyle.card(this));
        body.setPadding(dp(12), dp(12), dp(12), dp(12));
        TextView sectionTitle=label(title,14,R.color.hydra_on_surface,true);
        SignatureStyle.section(sectionTitle);
        body.addView(sectionTitle);
        card.addView(body);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        content.addView(card, lp);
        return body;
    }

    private void card(String title, String value, String description) {
        LinearLayout body = panel(title);
        TextView metric = label(value, 21, R.color.hydra_on_surface, true);
        metric.setPadding(0, dp(8), 0, dp(5));
        body.addView(metric);
        if (!description.isEmpty()) body.addView(label(description, 14, R.color.hydra_muted, false));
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

    private int color(int res) { return Appearance.color(this,res); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
