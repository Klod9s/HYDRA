// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.HydraApplication;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.root.RootController;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.profiles.ProfileStore;
import com.hydra.kernelmanager.ui.ProfileDialogStyle;
import com.hydra.kernelmanager.model.DeviceInfo;
import android.os.Build;
import com.hydra.kernelmanager.settings.Appearance;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Offline analysis, on-demand capability checks and explicitly reviewed profile creation. */
public final class AdvisorActivity extends AppCompatActivity {
    private static final int IMPORT=941;
    private static final int PAGE=25;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private OnyxSessionSource onyx;
    private ImportedSessionStore imports;
    private SessionNames names;
    private boolean comparing,resumedOnce;
    private SessionChoice baseline,tuned;
    private LinearLayout content;
    private ScrollView scroll;
    private ImageButton importButton;
    private ImageButton refreshButton;
    private boolean busy;
    private boolean detail;
    private int offset;
    private final List<OnyxSessionSource.Entry> remote=new ArrayList<>();
    private List<ImportedSessionStore.Entry> local=Collections.emptyList();
    private OnyxSessionSource.Availability availability;
    private String error="",localError="";
    private boolean more;
    private Uri pendingImport;
    private SessionRecommendations.Objective advisorObjective=SessionRecommendations.Objective.BALANCED;

    @Override protected void onCreate(Bundle state){
        setTheme(R.style.Theme_Hydra_Classic);
        getDelegate().setLocalNightMode(Appearance.nightMode(this));
        super.onCreate(state);
        onyx=new OnyxSessionSource(this);
        imports=new ImportedSessionStore(this);
        names=new SessionNames(this);
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        boolean light=(getResources().getConfiguration().uiMode &
                android.content.res.Configuration.UI_MODE_NIGHT_MASK)!=android.content.res.Configuration.UI_MODE_NIGHT_YES;
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightStatusBars(light);
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightNavigationBars(light);
        LinearLayout root=column();root.setBackgroundColor(color(R.color.hydra_surface));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8),dp(4),dp(12),dp(4));
        ImageButton back=headerIcon(R.drawable.ic_back,"Back",()->{if(detail)renderHistory();else finish();});
        header.addView(back,new LinearLayout.LayoutParams(dp(48),dp(48)));
        TextView title=text("Advisor",20,R.color.hydra_on_surface,true);
        title.setGravity(Gravity.CENTER);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        refreshButton=headerIcon(R.drawable.ic_refresh,"Refresh",()->load(true));
        header.addView(refreshButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        root.addView(header);
        line(root);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        content=column();content.setPadding(dp(16),dp(12),dp(16),dp(20));
        scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root,(v,insets)->{
            androidx.core.graphics.Insets bars=insets.getInsets(WindowInsetsCompat.Type.systemBars()|WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsetsCompat.CONSUMED;
        });
        getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){if(busy)return;if(detail)renderHistory();else finish();}
        });
        ViewCompat.requestApplyInsets(root);
        load(true);
    }
    @Override protected void onResume(){
        super.onResume();
        if(resumedOnce&&!busy&&!detail)load(true);
        resumedOnce=true;
    }
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private int color(int id){return ContextCompat.getColor(this,id);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private TextView text(String s,int size,int res,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color(res));
        if(bold)t.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        return t;
    }
    private void line(LinearLayout parent){View line=new View(this);line.setBackgroundColor(color(R.color.hydra_outline));parent.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));}
    private ImageButton headerIcon(int icon,String description,Runnable action){
        ImageButton button=new ImageButton(this);
        button.setImageResource(icon);button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setPadding(dp(12),dp(12),dp(12),dp(12));
        button.setImageTintList(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{color(R.color.hydra_muted),color(R.color.hydra_on_surface)}));
        android.util.TypedValue background=new android.util.TypedValue();
        if(getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,background,true))
            button.setBackgroundResource(background.resourceId);
        else button.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        button.setContentDescription(description);button.setTooltipText(description);
        button.setOnClickListener(v->{if(!busy)action.run();});return button;
    }
    private MaterialButton button(String label,Runnable action){
        MaterialButton b=new MaterialButton(this,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setText(label);b.setAllCaps(false);b.setTextSize(14);b.setCornerRadius(dp(6));
        b.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.NORMAL);b.setLetterSpacing(0f);
        b.setBackgroundTintList(ColorStateList.valueOf(color(R.color.hydra_card)));
        b.setStrokeWidth(dp(1));b.setElevation(0);b.setStateListAnimator(null);
        b.setRippleColor(ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(color(R.color.hydra_on_surface),24)));
        b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{color(R.color.hydra_muted),color(R.color.hydra_on_surface)}));
        b.setStrokeColor(ColorStateList.valueOf(color(R.color.hydra_outline)));
        b.setOnClickListener(v->{if(!busy)action.run();});return b;
    }
    private MaterialButton textAction(String label,Runnable action){
        MaterialButton b=button(label,action);
        b.setStrokeWidth(0);b.setBackgroundTintList(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT));
        b.setElevation(0);b.setStateListAnimator(null);b.setLetterSpacing(0f);
        b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(dp(48));b.setGravity(Gravity.CENTER);
        b.setRippleColor(ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(color(R.color.hydra_on_surface),24)));
        return b;
    }
    private LinearLayout panel(String title){return panel(content,title);}
    private LinearLayout panel(LinearLayout parent,String title){
        LinearLayout p=column();p.setPadding(dp(12),dp(12),dp(12),dp(12));
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(color(R.color.hydra_card));bg.setCornerRadius(dp(6));bg.setStroke(dp(1),color(R.color.hydra_outline));p.setBackground(bg);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(10);parent.addView(p,lp);
        p.addView(text(title,14,R.color.hydra_on_surface,true));return p;
    }
    private void description(LinearLayout p,String s){
        TextView t=text(s,13,R.color.hydra_muted,false);t.setPadding(0,dp(5),0,dp(5));p.addView(t);
    }
    private String date(long stamp){return DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(stamp));}
    private String size(long bytes){return String.format(Locale.US,"%.1f KB",bytes/1024.0);}
    private String status(){
        if(availability==null)return "ONYX status unavailable";
        switch(availability){
            case AVAILABLE:return "ONYX connected";
            case ONYX_NOT_INSTALLED:return "ONYX not installed · direct import available";
            case UPDATE_ONYX:return "Update ONYX to access shared sessions";
            case SIGNATURE_MISMATCH:return "ONYX signing certificate is not trusted by this HYDRA build";
            default:return "ONYX session permission unavailable";
        }
    }
    private void begin(String message){
        busy=true;refreshButton.setEnabled(false);if(importButton!=null)importButton.setEnabled(false);
        content.removeAllViews();content.addView(text(message,15,R.color.hydra_muted,false));
    }
    private void post(Runnable action){
        runOnUiThread(()->{if(isFinishing()||isDestroyed())return;busy=false;refreshButton.setEnabled(true);action.run();});
    }
    private static String message(Exception e){return e.getMessage()==null?"Session operation failed":e.getMessage();}
    private void load(boolean reset){
        if(busy)return;
        if(reset){offset=0;remote.clear();more=false;baseline=null;tuned=null;}
        final int start=offset;
        begin("Loading session history…");
        worker.execute(()->{
            OnyxSessionSource.Availability state=null;
            List<OnyxSessionSource.Entry> page=Collections.emptyList();
            List<ImportedSessionStore.Entry> saved=Collections.emptyList();
            String failure="",importFailure="";
            try{state=onyx.availability();if(state==OnyxSessionSource.Availability.AVAILABLE)page=onyx.page(start,PAGE);}
            catch(Exception e){failure=message(e);}
            try{saved=imports.list();}catch(Exception e){importFailure=message(e);}
            final OnyxSessionSource.Availability a=state;
            final List<OnyxSessionSource.Entry> entries=page;
            final List<ImportedSessionStore.Entry> imported=saved;
            final String problem=failure,localProblem=importFailure;
            post(()->{
                availability=a;error=problem;localError=localProblem;local=imported;
                if(a!=OnyxSessionSource.Availability.AVAILABLE){remote.clear();offset=0;more=false;}
                else if(problem.isEmpty()){
                    Set<String> ids=new HashSet<>();for(OnyxSessionSource.Entry e:remote)ids.add(e.id);
                    for(OnyxSessionSource.Entry e:entries)if(ids.add(e.id))remote.add(e);
                    offset=start+entries.size();more=entries.size()==PAGE;
                }
                renderHistory();
                if(pendingImport!=null){Uri next=pendingImport;pendingImport=null;importSession(next);}
            });
        });
    }
    private void renderHistory(){
        detail=false;
        // Returning from a comparison (or a failed read) retains the baseline and
        // lets the next distinct session launch a new comparison immediately.
        if(comparing)tuned=null;
        content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout intro=panel("Performance Advisor");
        description(intro,comparing?"Select a baseline recording, then a tuned recording.":"Open a session for analysis or compare two recordings.");
        if(comparing){
            description(intro,"Baseline: "+(baseline==null?"Choose session":baseline.title()));
            description(intro,"Tuned: "+(tuned==null?"Choose session":tuned.title()));
            LinearLayout actions=new LinearLayout(this);actions.setGravity(Gravity.END);
            MaterialButton clear=textAction("Clear",()->{baseline=null;tuned=null;renderHistory();});
            clear.setEnabled(baseline!=null);
            clear.setTextColor(ColorStateList.valueOf(color(baseline==null?R.color.hydra_muted:R.color.hydra_on_surface)));
            actions.addView(clear,new LinearLayout.LayoutParams(-2,-2));
            actions.addView(textAction("Cancel",()->{comparing=false;baseline=null;tuned=null;renderHistory();}),new LinearLayout.LayoutParams(-2,-2));
            intro.addView(actions);
        }else{
            MaterialButton compare=button("Compare sessions",()->{comparing=true;baseline=null;tuned=null;renderHistory();});
            compare.setIconResource(R.drawable.ic_compare_sessions);
            compare.setIconTint(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
            compare.setIconSize(dp(20));compare.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
            intro.addView(compare);
        }
        LinearLayout shared=panel("ONYX history");description(shared,status());
        if(!error.isEmpty())description(shared,error);
        if(remote.isEmpty() && availability==OnyxSessionSource.Availability.AVAILABLE && error.isEmpty())description(shared,"No saved sessions.");
        for(OnyxSessionSource.Entry e:remote){
            SessionChoice choice=remoteChoice(e);
            sessionRow(shared,choice,date(e.modifiedMs)+" · "+size(e.sizeBytes)+" · Read-only",()->openRemote(e));
        }
        if(more)shared.addView(button("Load more",()->load(false)));
        LinearLayout imported=panel("Imported sessions");
        TextView importedTitle=(TextView)imported.getChildAt(0);
        imported.removeView(importedTitle);
        LinearLayout importedHeader=new LinearLayout(this);
        importedHeader.setGravity(Gravity.CENTER_VERTICAL);
        importedHeader.addView(importedTitle,new LinearLayout.LayoutParams(0,-2,1f));
        importButton=new ImageButton(this);
        importButton.setImageResource(R.drawable.ic_advisor_add);
        importButton.setImageTintList(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
        importButton.setScaleType(ImageView.ScaleType.CENTER);
        importButton.setPadding(0,0,0,0);
        importButton.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        importButton.setContentDescription("Import session");
        importButton.setTooltipText("Import session");
        importButton.setFocusable(true);
        android.util.TypedValue actionBackground=new android.util.TypedValue();
        if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground,actionBackground,true))
            importButton.setBackgroundResource(actionBackground.resourceId);
        importButton.setOnClickListener(v->{if(!busy)pick();});
        importedHeader.addView(importButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        imported.addView(importedHeader,0);
        description(imported,"Stored privately in HYDRA. ONYX history is not changed.");
        if(!localError.isEmpty())description(imported,localError);
        if(local.isEmpty())description(imported,"No imported sessions.");
        for(ImportedSessionStore.Entry e:local){
            SessionChoice choice=localChoice(e);
            sessionRow(imported,choice,date(e.file.lastModified())+" · "+size(e.file.length())+" · Imported",()->openLocal(e));
        }
    }
    private final class SessionChoice {
        final String key,sourceName,fallback;
        final Opener opener;
        SessionChoice(String key,String sourceName,String fallback,Opener opener){
            this.key=key;this.sourceName=sourceName;this.fallback=fallback;this.opener=opener;
        }
        String title(){return names.title(key,sourceName,fallback);}
    }
    private SessionChoice remoteChoice(OnyxSessionSource.Entry e){
        return new SessionChoice("onyx:"+e.id+":"+e.modifiedMs+":"+e.sizeBytes,e.displayName,e.id,()->onyx.open(e));
    }
    private SessionChoice localChoice(ImportedSessionStore.Entry e){
        return new SessionChoice("import:"+e.file.getName(),e.label,e.label,()->imports.open(e));
    }
    private void sessionRow(LinearLayout parent,SessionChoice choice,String sub,Runnable open){
        line(parent);
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout info=column();info.setPadding(dp(2),dp(10),dp(2),dp(10));
        TextView name=text(choice.title(),14,R.color.hydra_on_surface,true);name.setMaxLines(2);info.addView(name);
        info.addView(text(sub,12,R.color.hydra_muted,false));
        String role=baseline!=null&&baseline.key.equals(choice.key)?"Baseline":tuned!=null&&tuned.key.equals(choice.key)?"Tuned":"";
        if(comparing&&!role.isEmpty())info.addView(text(role,12,R.color.hydra_on_surface,true));
        android.util.TypedValue selectable=new android.util.TypedValue();
        if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground,selectable,true))info.setBackgroundResource(selectable.resourceId);
        info.setFocusable(true);info.setOnClickListener(v->{
            if(busy)return;
            if(!comparing){open.run();return;}
            if(baseline==null){baseline=choice;renderHistory();return;}
            if(baseline.key.equals(choice.key)){baseline=null;tuned=null;renderHistory();return;}
            tuned=choice;
            compareSelected();
        });
        row.addView(info,new LinearLayout.LayoutParams(0,-2,1f));
        ImageButton rename=new ImageButton(this);
        rename.setImageResource(R.drawable.ic_rename);
        rename.setImageTintList(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
        rename.setContentDescription("Rename "+choice.title());rename.setTooltipText("Rename session in HYDRA");
        rename.setBackgroundResource(selectable.resourceId);
        rename.setOnClickListener(v->{if(!busy)renameSession(choice);});
        row.addView(rename,new LinearLayout.LayoutParams(dp(44),dp(48)));
        parent.addView(row);
    }
    private void renameSession(SessionChoice choice){
        LinearLayout body=column();body.setPadding(dp(20),dp(8),dp(20),dp(8));
        EditText input=ProfileDialogStyle.nameField(this,choice.title());
        input.setHint("Session name");input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        input.setSelectAllOnFocus(true);body.addView(input);
        description(body,"Only HYDRA's display name changes. Reset to use the source name.");
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle("Rename session").setView(body)
                .setNegativeButton("Cancel",null).setNeutralButton("Reset",null).setPositiveButton("Save",null).create();
        dialog.show();ProfileDialogStyle.surface(dialog);ProfileDialogStyle.actions(dialog);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!names.save(choice.key,choice.sourceName,input.getText().toString())){input.setError("Could not save name");return;}
            dialog.dismiss();renderHistory();
        });
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v->{
            if(!names.clear(choice.key)){input.setError("Could not reset name");return;}
            dialog.dismiss();renderHistory();
        });
    }
    private void compareSelected(){
        final SessionChoice a=baseline,b=tuned;
        if(busy||a==null||b==null||a.key.equals(b.key))return;
        begin("Reading baseline and tuned sessions…");
        worker.execute(()->{
            try{
                SessionStatistics first,second;
                try(InputStream in=a.opener.open()){first=SessionStatistics.read(in);}
                try(InputStream in=b.opener.open()){second=SessionStatistics.read(in);}
                post(()->renderComparison(a,b,first,second));
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private void renderComparison(SessionChoice a,SessionChoice b,SessionStatistics first,SessionStatistics second){
        detail=true;content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout p=panel("Session comparison");
        description(p,"Baseline · "+a.title());description(p,"Tuned · "+b.title());
        SessionComparison comparison=SessionComparison.assess(first,second);
        showTuningVerdict(p,comparison.verdict);
        if(comparison.performanceComparable){
            description(p,"Recording checks passed. Match game settings, scene, FPS cap and starting temperature manually.");
        }else{
            description(p,"Inconclusive · recording checks did not pass.");
            for(String reason:comparison.blockers)description(p,reason);
        }
        if(!comparison.powerComparable)
            for(String reason:comparison.powerBlockers)description(p,reason);
        comparisonRow(p,"Average FPS",first.session.averageFps,second.session.averageFps," FPS",comparison.fpsChange);
        comparisonRow(p,"1% low",first.onePercentLow,second.onePercentLow," FPS",comparison.lowChange);
        comparisonRow(p,"0.1% low",first.pointOnePercentLow,second.pointOnePercentLow," FPS",comparison.pointLowChange);
        comparisonRow(p,"Discharge",SessionRecommendations.canEvaluateDischarge(first)?first.averageDischargeWatts:Double.NaN,
                SessionRecommendations.canEvaluateDischarge(second)?second.averageDischargeWatts:Double.NaN," W",comparison.powerChange);
        comparisonRow(p,"FPS/W",SessionRecommendations.canEvaluateDischarge(first)?first.fpsPerWatt:Double.NaN,
                SessionRecommendations.canEvaluateDischarge(second)?second.fpsPerWatt:Double.NaN,"",comparison.efficiencyChange);
        if(comparison.powerComparable)
            comparisonRow(p,"Energy per estimated frame",1000/first.fpsPerWatt,1000/second.fpsPerWatt," mJ",comparison.energyPerFrameChange);
        if(!comparison.frameLowsComparable)
            description(p,"Frame pacing comparison unavailable or incomplete; captured lows alone cannot establish equivalent pacing.");
        description(p,"Changes are observational, not proof of tuning effectiveness.");
        showCpuWorkload(comparison.cpuWorkload);
        content.addView(button("Swap baseline and tuned",()->{
            baseline=b;tuned=a;renderComparison(b,a,second,first);
        }));
        content.addView(button("Back to sessions",this::renderHistory));
    }
    private void showTuningVerdict(LinearLayout panel,TuningVerdict verdict){
        line(panel);
        LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);
        boolean dark=(getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                ==android.content.res.Configuration.UI_MODE_NIGHT_YES;
        boolean improved=verdict.status==TuningVerdict.Status.EFFICIENCY_IMPROVED
                ||verdict.status==TuningVerdict.Status.PERFORMANCE_IMPROVED;
        int ink=improved?(dark?0xff66bb6a:0xff2e7d32):
                verdict.status==TuningVerdict.Status.REGRESSION?(dark?0xffff8888:0xffb3261e):
                verdict.status==TuningVerdict.Status.TRADE_OFF?(dark?0xffffca58:0xffb77900):
                color(R.color.hydra_muted);
        TextView title=text(verdict.title,16,R.color.hydra_on_surface,true);
        title.setTextColor(ink);heading.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
        panel.addView(heading);
        description(panel,verdict.detail);
        if(!verdict.notes.isEmpty()){
            LinearLayout details=column();details.setVisibility(View.GONE);
            MaterialButton toggle=button("Verdict details",()->{});
            toggle.setIconResource(R.drawable.ic_dropdown);
            toggle.setIconGravity(MaterialButton.ICON_GRAVITY_END);
            toggle.setOnClickListener(v->{
                boolean open=details.getVisibility()!=View.VISIBLE;
                details.setVisibility(open?View.VISIBLE:View.GONE);
                toggle.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
            });
            for(String note:verdict.notes)description(details,note);
            panel.addView(toggle);panel.addView(details);
        }
        description(panel,"Review thresholds: FPS 3% · 1% low 5% · 0.1% low 10% · power and energy/frame 5%. Repeat matched runs to confirm.");
        line(panel);
    }
    private void showCpuWorkload(CpuWorkloadComparison comparison){
        LinearLayout p=panel("CPU workload distribution");
        String label=comparison.status==CpuWorkloadComparison.Status.ACTIVITY_REDISTRIBUTION?"Possible workload shift":
                comparison.status==CpuWorkloadComparison.Status.NO_CLEAR_SHIFT?"No clear shift":"Inconclusive";
        p.addView(text(label,15,R.color.hydra_on_surface,true));
        description(p,comparison.message);
        description(p,"Simultaneous core coverage · "+percent(comparison.baselineCoverage)+" → "+percent(comparison.tunedCoverage));
        if(comparison.status==CpuWorkloadComparison.Status.INCONCLUSIVE)return;
        if(comparison.status==CpuWorkloadComparison.Status.ACTIVITY_REDISTRIBUTION){
            description(p,"Less active: "+coreLabels(comparison.lessActive)+" · More active: "+coreLabels(comparison.moreActive));
        }
        comparisonRow(p,"CPU activity (equivalent fully busy cores)",comparison.baselineBusyCores,
                comparison.tunedBusyCores,"",Double.NaN);
        LinearLayout details=column();details.setVisibility(View.GONE);
        MaterialButton toggle=button("Per-core details",()->{});
        toggle.setIconResource(R.drawable.ic_dropdown);
        toggle.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        toggle.setOnClickListener(v->{
            boolean open=details.getVisibility()!=View.VISIBLE;
            details.setVisibility(open?View.VISIBLE:View.GONE);
            toggle.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
        });
        p.addView(toggle);
        description(details,"Baseline → Tuned · Activity share is each recorded core's fraction of total measured CPU busy time.");
        for(CpuWorkloadComparison.CoreDelta core:comparison.cores){
            line(details);
            LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.addView(text("CPU "+core.id,14,R.color.hydra_on_surface,true),new LinearLayout.LayoutParams(0,-2,1f));
            heading.addView(text(String.format(Locale.US,"%+.1f pp share",core.shareDelta),12,R.color.hydra_on_surface,true));
            details.addView(heading);
            workloadMetric(details,"Utilization",core.baseline.utilization,core.tuned.utilization,"%");
            workloadMetric(details,"Activity share",core.baseline.share,core.tuned.share,"%");
            workloadMetric(details,"Busy-weighted clock",core.baseline.busyClockMhz,core.tuned.busyClockMhz," MHz");
        }
        p.addView(details);
        description(p,"System-wide CPU readings cannot identify migrated threads, core efficiency or CPU energy. Compare the same scene and settings.");
    }
    private String coreLabels(List<Integer> ids){
        List<String> names=new ArrayList<>();for(int id:ids)names.add("C"+id);
        return String.join(", ",names);
    }
    private void workloadMetric(LinearLayout panel,String label,double first,double second,String unit){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(5),0,dp(5));
        row.addView(text(label,12,R.color.hydra_muted,false),new LinearLayout.LayoutParams(0,-2,1f));
        TextView value=text(format(first,unit)+" → "+format(second,unit),12,R.color.hydra_on_surface,true);
        value.setGravity(Gravity.END);row.addView(value,new LinearLayout.LayoutParams(-2,-2));
        panel.addView(row);
    }
    private void comparisonRow(LinearLayout p,String label,double first,double second,String unit,double change){
        line(p);
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text(label,13,R.color.hydra_muted,true),new LinearLayout.LayoutParams(0,-2,1f));
        if(Double.isFinite(change))header.addView(text(String.format(Locale.US,"%+.1f%%",change),13,R.color.hydra_on_surface,true));
        p.addView(header);
        LinearLayout row=new LinearLayout(this);
        summaryMetric(row,"Baseline",first,unit);summaryMetric(row,"Tuned",second,unit);
        p.addView(row);
    }
    private void pick(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(intent,IMPORT);}catch(android.content.ActivityNotFoundException e){Toast.makeText(this,"No document picker available",Toast.LENGTH_LONG).show();}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=IMPORT || result!=RESULT_OK || data==null || data.getData()==null)return;
        Uri uri=data.getData();
        if(busy){pendingImport=uri;return;}
        importSession(uri);
    }
    private void importSession(Uri uri){
        begin("Validating and importing session…");
        worker.execute(()->{
            try{
                String name="session.csv";
                try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
                    if(c!=null && c.moveToFirst()){
                        if(!c.isNull(0))name=c.getString(0);
                        if(!c.isNull(1) && c.getLong(1)>OnyxCsv.MAX_BYTES)throw new IOException("Session exceeds 20 MB");
                    }
                }
                try(InputStream in=getContentResolver().openInputStream(uri)){imports.save(in,name);}
                post(()->{Toast.makeText(this,"Session imported",Toast.LENGTH_SHORT).show();load(true);});
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private interface Opener {InputStream open()throws IOException;}
    private void openRemote(OnyxSessionSource.Entry e){preview(remoteChoice(e).title(),"ONYX · Read-only",()->onyx.open(e),null);}
    private void openLocal(ImportedSessionStore.Entry e){preview(localChoice(e).title(),"Imported · HYDRA",()->imports.open(e),e);}
    private void preview(String name,String source,Opener opener,ImportedSessionStore.Entry localEntry){
        begin("Reading session…");
        worker.execute(()->{
            try(InputStream in=opener.open()){
                SessionStatistics stats=SessionStatistics.read(in);
                KernelRecord record=localEntry==null&&localIdentity().matches(stats.session.metadata)
                        ?RecordingProvider.load(this,stats):KernelRecord.EMPTY;
                post(()->renderPreview(name,source,stats,localEntry,record));
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private void renderPreview(String name,String source,SessionStatistics stats,ImportedSessionStore.Entry localEntry,KernelRecord record){
        OnyxCsv.Summary s=stats.session;
        detail=true;content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout p=panel("Session overview");
        if(!s.mainApp.isEmpty()){
            String appName=s.mainApp;
            try{
                android.content.pm.ApplicationInfo app=getPackageManager().getApplicationInfo(s.mainApp,0);
                appName=getPackageManager().getApplicationLabel(app).toString();
            }catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
            p.addView(text(appName,20,R.color.hydra_on_surface,true));
        }else description(p,"Recorded session");
        description(p,name+" · "+source+" · "+String.format(Locale.US,"%.1f min",s.durationSeconds/60));
        LinearLayout summary=new LinearLayout(this);summary.setGravity(Gravity.CENTER_VERTICAL);
        summaryMetric(summary,"Average FPS",s.averageFps,"");
        summaryMetric(summary,"Discharge",SessionRecommendations.canEvaluateDischarge(stats)?stats.averageDischargeWatts:Double.NaN," W");
        SessionStatistics.Metric batteryTemp=stats.metrics.get("Temperature (°C)");
        summaryMetric(summary,"Battery temp",batteryTemp==null?Double.NaN:batteryTemp.average,"°C");
        p.addView(summary);
        LinearLayout findings=panel("Findings");
        for(int i=0;i<stats.findings.findings.size();i++){
            SessionFindings.Finding finding=stats.findings.findings.get(i);
            if(i>0)line(findings);
            TextView title=text(finding.title,15,R.color.hydra_on_surface,true);
            title.setPadding(0,dp(8),0,0);findings.addView(title);
            description(findings,finding.detail);
        }
        LinearLayout kernel=panel("Kernel configuration");
        description(kernel,localEntry==null?record.summary():"Imported session · Live settings only.");
        if(record.present()){
            if(!record.diagnostics().isEmpty()){
                description(kernel,"System-wide activity during the recording. Other apps can contribute.");
                description(kernel,String.join("\n",record.diagnostics()));
            }
            LinearLayout rows=column();
            rows.setVisibility(View.GONE);
            MaterialButton toggle=button("Show kernel readings",()->{});
            toggle.setOnClickListener(v->{
                boolean open=rows.getVisibility()!=View.VISIBLE;
                if(open&&rows.getChildCount()==0){
                    description(rows,"Start → Stop → Current · Raw kernel units");
                    LinkedHashSet<String> keys=new LinkedHashSet<>(record.changes);
                    keys.addAll(record.keys());
                    for(String key:keys)description(rows,(record.changes.contains(key)?(record.boundaryDiffers(key)?"Start / stop differ · ":"Current differs · "):"")+record.row(key));
                }
                rows.setVisibility(open?View.VISIBLE:View.GONE);
                toggle.setText(open?"Hide kernel readings":"Show kernel readings");
            });
            kernel.addView(toggle);kernel.addView(rows);
        }
        new RecommendationView(panel("Recommendations"),stats,record).start();
        LinearLayout advanced=column();advanced.setVisibility(View.GONE);
        MaterialButton expand=button("Advanced statistics",()->{});
        expand.setIconResource(R.drawable.ic_dropdown);
        expand.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        expand.setOnClickListener(v->{
            boolean open=advanced.getVisibility()!=View.VISIBLE;
            advanced.setVisibility(open?View.VISIBLE:View.GONE);
            expand.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
            expand.setText(open?"Hide advanced statistics":"Advanced statistics");
        });
        content.addView(expand);content.addView(advanced);
        LinearLayout readings=panel(advanced,"Recorded data");
        description(readings,source);description(readings,name);
        for(String key:new String[]{"Device","Android","Mode","Meta SoC","Meta Kernel","Meta Build fingerprint"}){
            String value=s.metadata.get(key);if(value!=null&&!value.isEmpty())description(readings,key.replace("Meta ","")+": "+value);
        }
        description(readings,"Analysis windows: "+stats.findings.usableWindows+" · aligned coverage: "+percent(stats.findings.alignedCoverage));
        description(readings,String.format(Locale.US,"Duration: %.1f min",s.durationSeconds/60));
        description(readings,"Samples: "+s.samples);
        description(readings,"Sample average FPS: "+(Double.isFinite(s.averageFps)?String.format(Locale.US,"%.1f (%d samples)",s.averageFps,s.fpsSamples):"Unavailable"));
        if(s.invalidRows>0)description(readings,"Skipped invalid rows: "+s.invalidRows);
        LinearLayout performance=panel(advanced,"Performance");
        metric(performance,"Average FPS",stats.metrics.get("FPS"),"");
        stat(performance,"1% low (captured frames)",stats.onePercentLow," FPS");
        stat(performance,"0.1% low (captured frames)",stats.pointOnePercentLow," FPS");
        stat(performance,"Average captured frame time",stats.averageFrameMs," ms");
        stat(performance,"Captured frame variation",stats.frameDeviationMs," ms");
        description(performance,stats.frameCount+" valid frame intervals · "+stats.frameSamples+" sample windows");
        if(stats.frameCount==0){
            metric(performance,"Sampled frame time",stats.metrics.get("Average Frame Time (ms)")," ms");
            metric(performance,"Sampled frame variation",stats.metrics.get("Frame Time Std Dev (ms)")," ms");
        }

        LinearLayout power=panel(advanced,"Battery and efficiency");
        stat(power,"Average discharge (time-weighted)",stats.averageDischargeWatts," W");
        stat(power,"Measured discharge energy",stats.measuredEnergyWh," Wh");
        stat(power,"FPS per watt (matched intervals)",stats.fpsPerWatt," FPS/W");
        description(power,"Discharge coverage: "+percent(SessionStatistics.coverage(stats.dischargeSeconds,s.durationSeconds))+
                " · matched FPS and power: "+percent(SessionStatistics.coverage(stats.pairedSeconds,s.durationSeconds)));
        metric(power,"Battery level",stats.metrics.get("Battery (%)"),"%");

        LinearLayout hardware=panel(advanced,"Hardware utilization");
        metric(hardware,"GPU usage",stats.metrics.get("GPU Load (%)"),"%");
        metric(hardware,"GPU frequency",stats.metrics.get("GPU Frequency (MHz)")," MHz");
        metric(hardware,"RAM usage",stats.metrics.get("RAM Usage (%)"),"%");
        TreeSet<Integer> cores=new TreeSet<>(stats.cpuUsage.keySet());cores.addAll(stats.cpuFrequency.keySet());
        if(cores.isEmpty())description(hardware,"Per-core CPU readings unavailable");
        for(int core:cores){
            SessionStatistics.Metric usage=stats.cpuUsage.get(core),freq=stats.cpuFrequency.get(core);
            if((usage==null||usage.count==0)&&(freq==null||freq.count==0))continue;
            line(hardware);
            hardware.addView(text("CPU "+core,14,R.color.hydra_on_surface,true));
            metric(hardware,"Usage",usage,"%");
            metric(hardware,"Frequency",freq," MHz");
        }
        LinearLayout thermal=panel(advanced,"Temperature");
        metric(thermal,"Battery",stats.metrics.get("Temperature (°C)")," °C");
        metric(thermal,"CPU",stats.metrics.get("CPU Temperature (°C)")," °C");
        metric(thermal,"GPU",stats.metrics.get("GPU Temperature (°C)")," °C");
        metric(thermal,"SoC sensor",stats.metrics.get("SoC sensor (°C)")," °C");
        metric(thermal,"SoC estimate",stats.metrics.get("SoC estimate (°C)")," °C");

        LinearLayout quality=panel(advanced,"Data quality");
        description(quality,"Precise timestamps: "+percent(stats.preciseSamples/(double)s.samples));
        description(quality,"Identified dominant app: "+percent(stats.dominantAppCoverage)+" of samples");
        description(quality,"App-specific FPS: "+percent(stats.appFpsSamples/(double)s.samples));
        if(stats.warnings.isEmpty())description(quality,"No basic data-quality warnings detected.");
        else for(String warning:stats.warnings)description(quality,"• "+warning);
        description(quality,"Advisor suggestions are experimental. No kernel settings are changed.");
        content.addView(button("Back to sessions",this::renderHistory));
        if(localEntry!=null)content.addView(button("Delete imported session",()->confirmDelete(localEntry)));
    }
    private SessionRecommendations.Identity localIdentity(){
        String device=Build.MANUFACTURER+" "+Build.MODEL;
        String withSoc=device;
        if(Build.VERSION.SDK_INT>=31 && !"unknown".equalsIgnoreCase(Build.SOC_MODEL))
            withSoc=device+" ("+Build.SOC_MODEL+")";
        return new SessionRecommendations.Identity(device,withSoc,Build.FINGERPRINT,System.getProperty("os.version",""));
    }
    private void summaryMetric(LinearLayout row,String label,double value,String unit){
        LinearLayout cell=column();cell.setPadding(dp(3),dp(8),dp(3),dp(4));
        cell.addView(text(label,11,R.color.hydra_muted,false));
        cell.addView(text(Double.isFinite(value)?String.format(Locale.US,"%.1f",value)+unit:"—",18,R.color.hydra_on_surface,true));
        row.addView(cell,new LinearLayout.LayoutParams(0,-2,1f));
    }

    /** One capability scan per analysis view when eligible. A changed root snapshot
     * invalidates reuse; saving always performs a fresh preflight. */
    private final class RecommendationView {
        final LinearLayout panel,result,objectives;
        final SessionStatistics stats;
        final SessionRecommendations.Identity identity=localIdentity();
        final RootController controller=((HydraApplication)getApplication()).rootController();
        final EnumSet<HardwareSnapshot.Page> pages=EnumSet.noneOf(HardwareSnapshot.Page.class);
        final MaterialButton[] choices=new MaterialButton[3];
        HardwareSnapshot checked;
        boolean checking;
        final KernelRecord record;
        RecommendationView(LinearLayout panel,SessionStatistics stats,KernelRecord record){
            this.record=record;
            this.panel=panel;this.stats=stats;
            objectives=new LinearLayout(AdvisorActivity.this);objectives.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(objectives,new LinearLayout.LayoutParams(-1,-2));
            result=column();panel.addView(result);
            String[] labels={"Battery","Balanced","Performance"};
            for(int i=0;i<choices.length;i++){
                final SessionRecommendations.Objective objective=SessionRecommendations.Objective.values()[i];
                pages.addAll(SessionRecommendations.pages(stats,identity,objective));
                pages.addAll(KernelTrials.pages(stats,identity,record,objective));
                MaterialButton choice=button(labels[i],()->{
                    if(checking)return;
                    advisorObjective=objective;update();
                });
                choice.setTextSize(11);choice.setMinimumWidth(0);choice.setMinWidth(0);choice.setPadding(dp(2),0,dp(2),0);
                choices[i]=choice;
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1f);
                if(i>0)lp.leftMargin=dp(4);objectives.addView(choice,lp);
            }
        }
        boolean alive(){return !isFinishing()&&!isDestroyed()&&detail&&panel.isAttachedToWindow();}
        void start(){panel.post(()->{if(alive())update();});}
        void setChecking(boolean value){
            checking=value;for(MaterialButton choice:choices)choice.setEnabled(!value);
        }
        boolean current(HardwareSnapshot snapshot){
            RootController.State state=controller.state().getValue();
            return snapshot!=null&&state!=null&&state.connected&&!state.busy
                    &&state.snapshot==snapshot&&!controller.automaticMode()&&controller.stagedItems().isEmpty();
        }
        String blocker(){
            RootController.State state=controller.state().getValue();
            if(controller.automaticMode())return "Stop automatic app profiles before preparing a tuning trial.";
            if(state==null||!state.connected)return "Connect to root from HYDRA Home to enable local recommendations.";
            if(state.busy)return "A root operation is in progress. Retry when it finishes.";
            if(!controller.stagedItems().isEmpty())return "Apply or discard pending kernel edits first.";
            return null;
        }
        void failure(String message){
            setChecking(false);checked=null;result.removeAllViews();
            description(result,message);
            result.addView(button("Retry",this::update));
        }
        void update(){
            if(!alive()||checking)return;
            for(int i=0;i<choices.length;i++){
                boolean active=SessionRecommendations.Objective.values()[i]==advisorObjective;
                choices[i].setSelected(active);
                choices[i].setStrokeColor(ColorStateList.valueOf(color(active?R.color.hydra_on_surface:R.color.hydra_outline)));
                choices[i].setStrokeWidth(active?dp(2):dp(1));
            }
            result.removeAllViews();
            SessionRecommendations preliminary=SessionRecommendations.assess(stats,identity,null,advisorObjective);
            if(record.present()&&!record.comparable()){
                unavailableResults(record.summary());return;
            }
            if(preliminary.status!=SessionRecommendations.Status.CHECK_HARDWARE
                    &&KernelTrials.pages(stats,identity,record,advisorObjective).isEmpty()){
                if(stats.session.durationSeconds<120){
                    unavailableResults("Record at least two minutes for tuning trials.");return;
                }
                // All objectives share one discovery. Opening Performance first should
                // explain retained settings even when there is no reason to raise clocks.
                if(!record.comparable()||pages.isEmpty()){
                    unavailableResults(preliminary.message);return;
                }
            }
            SchedulingAdvice.addPages(pages,stats);
            if(current(checked)){showResult();return;}
            String unavailable=blocker();
            if(unavailable!=null){failure(unavailable);return;}
            if(pages.isEmpty()){description(result,preliminary.message);return;}
            setChecking(true);description(result,"Checking supported hardware…");
            boolean accepted=controller.prepareProfilePages(pages,snapshot->{
                if(!alive())return;
                setChecking(false);
                if(!current(snapshot)){failure("Fresh hardware data unavailable. Retry when ready.");return;}
                for(HardwareSnapshot.Page page:pages)if(!snapshot.loaded(page)){
                    failure("Required hardware data unavailable.");return;
                }
                checked=snapshot;showResult();
            });
            if(!accepted)failure("Hardware check unavailable. Finish pending root operations first.");
        }
        void showResult(){
            result.removeAllViews();
            SessionRecommendations recommendation=SessionRecommendations.assess(stats,identity,checked,advisorObjective).forRecord(record);
            KernelTrials extra=KernelTrials.assess(stats,identity,record,advisorObjective,checked);
            SchedulingAdvice advice=SchedulingAdvice.assess(stats,identity,checked,advisorObjective);
            if(advice.clamp!=null&&!record.allows(advice.clamp.key))advice.clamp=null;
            int count=recommendation.trials.size()+extra.options.size()+(advice.clamp==null?0:1);
            result.addView(text("Recommended ("+count+")",16,R.color.hydra_on_surface,true));
            renderTrials(recommendation,extra,advice);
            KernelReview review=new KernelReview(record,advisorObjective,recommendation,extra,advice.clamp,checked);
            showSection("Keep current",review.keep);
            showSection("Insufficient evidence",review.missing);
        }
        void unavailableResults(String message){
            result.addView(text("Recommended (0)",16,R.color.hydra_on_surface,true));
            description(result,message);
            showSection("Keep current",Collections.emptyList());
            showSection("Insufficient evidence",Collections.singletonList("Hardware trials: "+message));
        }
        void renderTrials(SessionRecommendations recommendation,KernelTrials extra,SchedulingAdvice advice){
            for(String note:extra.notes)description(result,note);
            if(!extra.options.isEmpty()){
                description(result,"Experimental · Test one change at a time. Compare the same scene before keeping a profile.");
                for(KernelTrials.Option option:extra.options){
                    line(result);
                    result.addView(text(option.label,15,R.color.hydra_on_surface,true));
                    description(result,option.transition()+"\n"+option.reason);
                    result.addView(button("Review separate trial",()->reviewOption(option)));
                }
                line(result);
            }
            for(String check:advice.checks)if(extra.options.isEmpty()||check.startsWith("Top-app"))description(result,check);
            if(advice.clamp!=null){
                SessionRecommendations.Trial trial=advice.clamp;
                result.addView(text(trial.targetLabel+" · "+trial.display(trial.expected)+" → "+trial.display(trial.requested),
                        15,R.color.hydra_on_surface,true));
                description(result,trial.reason+" "+trial.risk);
                description(result,"Test separately with the same scene and compare FPS, temperature and discharge unplugged.");
                result.addView(button("Review separate trial",()->review(Collections.singletonList(trial),advisorObjective,null)));
                line(result);
            }
            if(!recommendation.trials.isEmpty()&&(advice.clamp!=null||!extra.options.isEmpty()))
                result.addView(text("Frequency limits",15,R.color.hydra_on_surface,true));
            if(recommendation.trials.isEmpty()){
                if(!extra.options.isEmpty()||advice.clamp!=null)return;
                description(result,recommendation.message);
                return;
            }
            final List<SessionRecommendations.Trial> ordered=new ArrayList<>();
            if(!SessionRecommendations.canEvaluateDischarge(stats))
                description(result,stats.sustainedPositivePower?"Possible charging · Battery savings unverified.":"Insufficient discharge data · Battery savings unverified.");
            final List<SessionRecommendations.Trial> selected=new ArrayList<>();
            final List<CheckBox> boxes=new ArrayList<>();
            final MaterialButton selectAll=button("Select all",()->{});
            final MaterialButton create=button("Create new profile",()->{
                if(!selected.isEmpty())review(new ArrayList<>(selected),advisorObjective,null);
            });
            final MaterialButton updateProfile=button("Update existing profile",()->{
                if(!selected.isEmpty())chooseExisting(new ArrayList<>(selected),advisorObjective);
            });
            Runnable updateSelection=()->{
                selected.clear();
                for(int i=0;i<boxes.size();i++)if(boxes.get(i).isChecked())selected.add(ordered.get(i));
                boolean eligible=!selected.isEmpty()&&selected.size()<=TuningProfile.MAX_SETTINGS;
                create.setEnabled(eligible);updateProfile.setEnabled(eligible);
                selectAll.setText(selected.size()==boxes.size()?"Deselect limits":"Select all limits");
            };
            if(recommendation.trials.size()>1){
                result.addView(selectAll);
                selectAll.setOnClickListener(v->{
                    if(checking)return;
                    boolean select=selected.size()!=boxes.size();
                    for(CheckBox box:boxes)box.setChecked(select);
                    updateSelection.run();
                });
            }
            for(List<SessionRecommendations.Trial> group:recommendation.displayGroups()){
                SessionRecommendations.Trial explanation=group.get(0);
                line(result);
                result.addView(recommendationHeader(explanation));
                for(SessionRecommendations.Trial trial:group){
                    LinearLayout row=new LinearLayout(AdvisorActivity.this);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    CheckBox target=new CheckBox(AdvisorActivity.this);
                    target.setText(trial.targetLabel.replace(" (","\n").replace(")",""));
                    target.setTextSize(13);
                    target.setTextColor(color(R.color.hydra_on_surface));
                    target.setButtonTintList(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
                    target.setMinHeight(dp(48));
                    ordered.add(trial);boxes.add(target);
                    row.addView(target,new LinearLayout.LayoutParams(0,-2,1f));
                    target.setOnCheckedChangeListener((view,checkedValue)->updateSelection.run());
                    TextView frequency=text(frequencyLabel(trial.mhz(trial.expected))+" → "+frequencyLabel(trial.mhz(trial.requested))+" MHz",
                            13,R.color.hydra_on_surface,true);
                    frequency.setGravity(Gravity.END);frequency.setPadding(dp(4),0,0,0);
                    frequency.setMaxWidth(dp(144));
                    row.addView(frequency,new LinearLayout.LayoutParams(-2,-2));
                    result.addView(row);
                }
                description(result,explanation.shortReason());
            }
            result.addView(create);result.addView(updateProfile);
            if(boxes.size()==1)boxes.get(0).setChecked(true);
            updateSelection.run();
            boolean lowering=ordered.get(0).direction==SessionRecommendations.Direction.LOWER;
            description(result,lowering?"Retest FPS and frame pacing; restore limits if performance worsens.":
                    "Retest FPS, power and temperatures; restore limits if heat rises. Keep thermal protection enabled.");
        }
        String frequencyLabel(double mhz){
            return new java.text.DecimalFormat("#,##0.##",java.text.DecimalFormatSymbols.getInstance(Locale.US)).format(mhz);
        }
        LinearLayout recommendationHeader(SessionRecommendations.Trial trial){
            boolean strong=trial.confidence==SessionRecommendations.Confidence.STRONG_EVIDENCE;
            boolean cpu=TuningProfile.page(trial.key)==HardwareSnapshot.Page.CPU;
            boolean lowering=trial.direction==SessionRecommendations.Direction.LOWER;
            LinearLayout header=new LinearLayout(AdvisorActivity.this);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(0,dp(12),0,dp(6));
            TextView heading=text(cpu?"CPU":"GPU",16,R.color.hydra_on_surface,true);
            header.addView(heading,new LinearLayout.LayoutParams(-2,-2));
            TextView objective=text(lowering?"Potential efficiency improvement":"Potential performance improvement",11,R.color.hydra_muted,false);
            objective.setPadding(dp(8),0,dp(6),0);
            header.addView(objective,new LinearLayout.LayoutParams(0,-2,1f));
            LinearLayout evidence=new LinearLayout(AdvisorActivity.this);
            evidence.setGravity(Gravity.CENTER_VERTICAL);
            evidence.setMinimumHeight(dp(48));
            evidence.setPadding(dp(4),0,0,0);
            View dot=new View(AdvisorActivity.this);
            boolean dark=(getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    ==android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int dotColor=strong?(dark?0xff66bb6a:0xff2e7d32):(dark?0xffffca58:0xffb77900);
            android.graphics.drawable.GradientDrawable circle=new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);circle.setColor(dotColor);
            dot.setBackground(circle);
            LinearLayout.LayoutParams dotParams=new LinearLayout.LayoutParams(dp(8),dp(8));dotParams.rightMargin=dp(5);
            evidence.addView(dot,dotParams);
            String label=strong?"Strong":"Moderate";
            evidence.addView(text(label,11,R.color.hydra_on_surface,true));
            evidence.setContentDescription(label+" evidence. Show explanation and risk.");
            evidence.setTooltipText(label+" evidence · tap for details");
            evidence.setFocusable(true);
            android.util.TypedValue ripple=new android.util.TypedValue();
            if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true))
                evidence.setBackgroundResource(ripple.resourceId);
            evidence.setOnClickListener(v->{
                if(checking||!alive())return;
                LinearLayout body=column();body.setPadding(dp(20),dp(8),dp(20),dp(12));
                description(body,label+" evidence · "+(cpu?"CPU":"GPU"));
                description(body,trial.reason);description(body,trial.risk);
                String caveat=SessionRecommendations.powerCaveat(stats);
                if(!caveat.isEmpty())description(body,caveat);
                androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(AdvisorActivity.this)
                        .setTitle("Recommendation details").setView(body).setPositiveButton("Close",null).create();
                dialog.show();ProfileDialogStyle.surface(dialog);ProfileDialogStyle.actions(dialog);
            });
            header.addView(evidence,new LinearLayout.LayoutParams(-2,-2));
            return header;
        }
        void showSection(String title,List<String> entries){
            line(result);
            LinearLayout details=column();details.setVisibility(View.GONE);
            MaterialButton toggle=button(title+" ("+entries.size()+")",()->{});
            if(entries.isEmpty()){toggle.setEnabled(false);result.addView(toggle);return;}
            toggle.setIconResource(R.drawable.ic_dropdown);
            toggle.setIconGravity(MaterialButton.ICON_GRAVITY_END);
            toggle.setOnClickListener(v->{
                boolean open=details.getVisibility()!=View.VISIBLE;
                if(open&&details.getChildCount()==0)fillSection(details,entries);
                details.setVisibility(open?View.VISIBLE:View.GONE);
                toggle.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
            });
            result.addView(toggle);
            result.addView(details);
        }
        void fillSection(LinearLayout details,List<String> entries){
            for(String reason:entries){
                int split=reason.indexOf(": ");
                if(split>=0){
                    TextView label=text(reason.substring(0,split),14,R.color.hydra_on_surface,true);
                    label.setPadding(0,dp(8),0,0);details.addView(label);
                    description(details,reason.substring(split+2));
                }else description(details,reason);
            }
        }
        void chooseExisting(List<SessionRecommendations.Trial> trials,SessionRecommendations.Objective objective){
            if(checking||!alive()||trials.isEmpty())return;
            String device=Build.DEVICE+" | "+DeviceInfo.read().kernel;
            List<TuningProfile> compatible=new ArrayList<>();
            try{
                for(TuningProfile profile:new ProfileStore(AdvisorActivity.this).list())
                    if(device.equals(profile.device))compatible.add(profile);
            }catch(RuntimeException e){
                Toast.makeText(AdvisorActivity.this,message(e),Toast.LENGTH_LONG).show();return;
            }
            if(compatible.isEmpty()){
                Toast.makeText(AdvisorActivity.this,"No compatible saved profiles. Create a new profile first.",Toast.LENGTH_LONG).show();return;
            }
            String[] labels=new String[compatible.size()];
            for(int i=0;i<labels.length;i++)labels[i]=compatible.get(i).name;
            androidx.appcompat.app.AlertDialog chooser=new MaterialAlertDialogBuilder(AdvisorActivity.this)
                    .setTitle("Choose existing profile").setItems(labels,(dialog,index)->review(trials,objective,compatible.get(index)))
                    .setNegativeButton("Cancel",null).create();
            chooser.show();ProfileDialogStyle.surface(chooser);ProfileDialogStyle.actions(chooser);
        }
        void review(List<SessionRecommendations.Trial> trials,SessionRecommendations.Objective objective,TuningProfile existing){
            if(checking||!alive()||trials.isEmpty()||trials.size()>TuningProfile.MAX_SETTINGS)return;
            final List<SessionRecommendations.Trial> reviewed=Collections.unmodifiableList(new ArrayList<>(trials));
            LinearLayout body=column();body.setPadding(dp(20),dp(6),dp(20),dp(8));
            EditText name=ProfileDialogStyle.nameField(AdvisorActivity.this,"");
            String targetName=reviewed.size()==1?reviewed.get(0).targetLabel.split(" \\(",2)[0]:"Combined";
            String base="Advisor "+(objective==SessionRecommendations.Objective.BATTERY?"Battery":objective==SessionRecommendations.Objective.PERFORMANCE?"Performance":"Balanced")+" "+targetName;
            if(existing==null){
                name.setText(availableProfileName(base));body.addView(name);
            }else{
                body.addView(text(existing.name,17,R.color.hydra_on_surface,true));
                description(body,"Only selected settings will be replaced or added. Other settings and app assignments are preserved.");
            }
            TextView heading=text("Selected settings · "+reviewed.size(),13,R.color.hydra_muted,true);
            heading.setPadding(0,dp(16),0,dp(6));body.addView(heading);
            for(SessionRecommendations.Trial trial:reviewed){
                line(body);
                LinearLayout row=new LinearLayout(AdvisorActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(12),0,dp(12));
                LinearLayout labels=column();
                String shortLabel=trial.targetLabel.split(" \\(",2)[0];
                labels.addView(text(shortLabel,14,R.color.hydra_on_surface,true));
                if(!shortLabel.equals(trial.targetLabel))
                    labels.addView(text(trial.targetLabel.substring(shortLabel.length()+2,trial.targetLabel.length()-1),12,R.color.hydra_muted,false));
                row.addView(labels,new LinearLayout.LayoutParams(0,-2,1f));
                LinearLayout values=column();values.setGravity(Gravity.END);
                values.addView(text(trial.display(trial.requested),15,R.color.hydra_on_surface,true));
                String previous=existing==null?"from "+trial.display(trial.expected):
                        existing.values.containsKey(trial.key)?"Saved: "+trial.display(Long.parseLong(existing.values.get(trial.key))):
                                "New setting";
                values.addView(text(previous,12,R.color.hydra_muted,false));
                row.addView(values,new LinearLayout.LayoutParams(-2,-2));
                body.addView(row);
            }
            description(body,"Save only. No settings are applied.");
            TextView saveStatus=text("",13,R.color.hydra_muted,false);
            body.addView(saveStatus);
            body.setFocusableInTouchMode(true);
            ScrollView reviewScroll=new ScrollView(AdvisorActivity.this);reviewScroll.addView(body);
            TextView dialogTitle=text(existing==null?"Create profile":"Update profile",22,R.color.hydra_on_surface,true);
            dialogTitle.setPadding(dp(20),dp(18),dp(20),dp(10));
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(AdvisorActivity.this)
                    .setCustomTitle(dialogTitle).setView(reviewScroll).setNegativeButton("Cancel",null)
                    .setPositiveButton(existing==null?"Save":"Save changes",null).create();
            dialog.show();
            ProfileDialogStyle.surface(dialog);
            ProfileDialogStyle.actions(dialog);
            body.requestFocus();
            if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    |android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
                String title=existing==null?name.getText().toString().trim():existing.name;
                if(title.isEmpty()){name.setError("Enter a profile name");return;}
                save(reviewed,objective,title,existing,dialog,saveStatus,null);
            });
        }
        void reviewOption(KernelTrials.Option option){
            if(checking||!alive())return;
            LinearLayout body=column();
            body.setPadding(dp(20),dp(8),dp(20),dp(12));
            EditText name=ProfileDialogStyle.nameField(AdvisorActivity.this,"");
            name.setText(availableProfileName("Advisor "+option.label));
            body.addView(name);
            description(body,option.key+"\n"+option.transition());
            description(body,option.reason+" Save only. No settings are applied.");
            TextView status=text("",13,R.color.hydra_muted,false);
            body.addView(status);
            ScrollView scroll=new ScrollView(AdvisorActivity.this);scroll.addView(body);
            androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(AdvisorActivity.this)
                    .setTitle("Review trial").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
            dialog.show();ProfileDialogStyle.surface(dialog);ProfileDialogStyle.actions(dialog);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
                String title=name.getText().toString().trim();
                if(title.isEmpty()){name.setError("Enter a profile name");return;}
                save(Collections.emptyList(),advisorObjective,title,null,dialog,status,option);
            });
        }
        String availableProfileName(String base){
            try{
                Set<String> used=new HashSet<>();
                for(TuningProfile profile:new ProfileStore(AdvisorActivity.this).list())used.add(profile.name.toLowerCase(Locale.ROOT));
                if(!used.contains(base.toLowerCase(Locale.ROOT)))return base;
                for(int i=2;i<=TuningProfile.MAX_PROFILES+1;i++){
                    String suffix=" "+i;
                    String next=base.substring(0,Math.min(base.length(),48-suffix.length()))+suffix;
                    if(!used.contains(next.toLowerCase(Locale.ROOT)))return next;
                }
            }catch(RuntimeException e){android.util.Log.w("HydraAdvisor","Unable to check existing profile names",e);}
            return base;
        }
        void saveError(androidx.appcompat.app.AlertDialog dialog,TextView status,String reason,boolean stale){
            setChecking(false);
            if(!alive()||!dialog.isShowing())return;
            android.util.Log.w("HydraAdvisor","Profile save blocked: "+reason);
            status.setText(reason);
            dialog.setCancelable(true);
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(true);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(!stale);
            Toast.makeText(AdvisorActivity.this,reason,Toast.LENGTH_LONG).show();
        }
        void save(List<SessionRecommendations.Trial> reviewed,SessionRecommendations.Objective objective,String title,
                TuningProfile existing,androidx.appcompat.app.AlertDialog dialog,TextView status,KernelTrials.Option option){
            if(!alive()||checking)return;
            String unavailable=blocker();
            if(unavailable!=null){saveError(dialog,status,unavailable,false);return;}
            EnumSet<HardwareSnapshot.Page> selectedPages=EnumSet.noneOf(HardwareSnapshot.Page.class);
            for(SessionRecommendations.Trial item:reviewed)selectedPages.add(TuningProfile.page(item.key));
            if(option!=null){
                selectedPages.add(TuningProfile.page(option.key));
                if(selectedPages.contains(HardwareSnapshot.Page.CPUSET))selectedPages.add(HardwareSnapshot.Page.CPU);
            }
            setChecking(true);
            dialog.setCancelable(false);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(false);
            status.setText("Revalidating selected settings…");
            // Refresh selected hardware only. Other cached pages cannot block a
            // valid selected setting merely because an unrelated read failed.
            boolean accepted=controller.prepareProfilePages(selectedPages,snapshot->{
                if(!alive()||!dialog.isShowing())return;
                if(!current(snapshot)){
                    saveError(dialog,status,"Hardware revalidation failed. Retry when root is ready.",false);return;
                }
                for(HardwareSnapshot.Page page:selectedPages)if(!snapshot.loaded(page)){
                    saveError(dialog,status,"Selected hardware data unavailable: "+page,false);return;
                }
                checked=snapshot;
                final TuningProfile profile;
                try{
                    for(SessionRecommendations.Trial item:reviewed){
                        String live=RootController.batchValue(snapshot,item.key);
                        if(!record.allows(item.key)||record.present()&&!item.encoded(item.expected).equals(live))
                            throw new IllegalArgumentException("Live setting changed. Reopen the session before saving.");
                        if(!item.encoded(item.expected).equals(live))
                            android.util.Log.i("HydraAdvisor","Save-time limit drift: "+item.targetLabel
                                    +" reviewed="+item.expected+" live="+live+" target="+item.requested);
                    }
                    String device=Build.DEVICE+" | "+DeviceInfo.read().kernel;
                    if(option!=null){
                        boolean supported=false;
                        for(KernelTrials.Option fresh:KernelTrials.assess(stats,identity,record,objective,snapshot).options)
                            if(fresh.key.equals(option.key)&&fresh.before.equals(option.before)&&fresh.after.equals(option.after))supported=true;
                        if(!supported)throw new IllegalArgumentException("Trial no longer supported. Review the session again.");
                        profile=option.validate(snapshot,title,device);
                    }else profile=existing==null?AdvisorTrialProfile.createSelected(title,device,reviewed,snapshot):
                            AdvisorTrialProfile.updateSelected(existing,device,reviewed,snapshot);
                }catch(RuntimeException e){
                    // Never silently change a reviewed target. Leave the reason
                    // visible in the dialog; closing it permits a fresh selection.
                    showResult();
                    String reason=message(e);
                    saveError(dialog,status,reason+" · Close and review again.",true);return;
                }
                try{
                    ProfileStore store=new ProfileStore(AdvisorActivity.this);
                    if(existing!=null&&!AdvisorTrialProfile.stillCurrent(existing,store.list())){
                        saveError(dialog,status,"Profile changed or was deleted. Close and choose it again.",true);return;
                    }
                    if(!store.save(profile))throw new IllegalStateException("Profile storage commit failed");
                    boolean persisted=false;
                    for(TuningProfile saved:store.list())if(saved.id.equals(profile.id)&&saved.values.equals(profile.values)){
                        persisted=true;break;
                    }
                    if(!persisted)throw new IllegalStateException("Saved profile readback failed");
                    android.util.Log.i("HydraAdvisor",(existing==null?"Profile saved":"Profile updated")+" and verified; settings="+profile.values.size());
                    setChecking(false);dialog.dismiss();
                    showResult();description(result,(existing==null?"Saved: ":"Updated: ")+profile.name+". Open Home → Manage profiles to review and apply it.");
                    Toast.makeText(AdvisorActivity.this,(existing==null?"Profile saved":"Profile updated")+" · "+profile.values.size()+" settings",Toast.LENGTH_SHORT).show();
                }catch(RuntimeException e){
                    saveError(dialog,status,message(e),false);
                }
            });
            if(!accepted)saveError(dialog,status,"Hardware revalidation unavailable. Finish pending root operations first.",false);
        }
    }

    private String percent(double value){return String.format(Locale.US,"%.0f%%",100*value);}
    private String format(double value,String unit){
        return Double.isFinite(value)?String.format(Locale.US,"%.2f",value)+unit:"Unavailable";
    }
    private void stat(LinearLayout panel,String label,double value,String unit){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        TextView key=text(label,13,R.color.hydra_muted,false);
        row.addView(key,new LinearLayout.LayoutParams(0,-2,1f));
        TextView reading=text(format(value,unit),14,R.color.hydra_on_surface,true);
        reading.setGravity(Gravity.END);row.addView(reading,new LinearLayout.LayoutParams(-2,-2));
        row.setPadding(0,dp(7),0,dp(4));panel.addView(row);
    }
    private void metric(LinearLayout panel,String label,SessionStatistics.Metric metric,String unit){
        stat(panel,label,metric==null?Double.NaN:metric.average,unit);
        if(metric!=null && metric.count>0)
            description(panel,"Range "+format(metric.min,unit)+" – "+format(metric.max,unit)+" · "+percent(metric.coverage)+" coverage");
    }

    private void confirmDelete(ImportedSessionStore.Entry entry){
        new MaterialAlertDialogBuilder(this).setTitle("Delete imported session?")
                .setMessage("Only this HYDRA copy will be deleted. ONYX and the original CSV remain untouched.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete",(d,w)->{
                    begin("Deleting imported session…");
                    worker.execute(()->{
                        try{imports.delete(entry);names.clear("import:"+entry.file.getName());post(()->load(true));}
                        catch(Exception e){post(()->{renderHistory();showError(message(e));});}
                    });
                }).show();
    }
    private void showError(String error){new MaterialAlertDialogBuilder(this).setTitle("Session unavailable").setMessage(error).setPositiveButton("OK",null).show();}
}
