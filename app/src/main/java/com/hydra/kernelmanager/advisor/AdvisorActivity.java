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
    // Interrupting a root-shell command would desynchronize and close the
    // shared transport. Cancel ordinary CSV work, but let a bounded root read finish.
    private final Object rootReadLifecycle=new Object();
    private boolean destroying,rootReadInProgress;
    private OnyxSessionSource onyx;
    private ImportedSessionStore imports;
    private SessionNames names;
    private boolean comparing,resumedOnce,batchMode;
    private final Map<String,SessionChoice> batchSelected=new LinkedHashMap<>();
    private final Map<String,CheckBox> batchBoxes=new HashMap<>();
    private TextView batchCount;
    private MaterialButton batchAnalyze;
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
    private final Set<androidx.appcompat.app.AlertDialog> activeDialogs=Collections.newSetFromMap(new WeakHashMap<>());
    private androidx.appcompat.app.AlertDialog trackDialog(androidx.appcompat.app.AlertDialog d){if(d!=null)activeDialogs.add(d);return d;}
    private SessionRecommendations.Objective advisorObjective=SessionRecommendations.Objective.BALANCED;

    @Override protected void onCreate(Bundle state){
        setTheme(Appearance.activityTheme(this));
        getDelegate().setLocalNightMode(Appearance.effectiveNightMode(this));
        super.onCreate(state);
        onyx=new OnyxSessionSource(this);
        imports=new ImportedSessionStore(this);
        names=new SessionNames(this);
        // Discard obsolete tracking from the experimental guided-trial build.
        getSharedPreferences("advisor_guided_trial",MODE_PRIVATE).edit().remove("active").apply();
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        boolean light=(getResources().getConfiguration().uiMode &
                android.content.res.Configuration.UI_MODE_NIGHT_MASK)!=android.content.res.Configuration.UI_MODE_NIGHT_YES;
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightStatusBars(light);
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightNavigationBars(light);
        LinearLayout root=column();
        if(Appearance.signatureTheme(this))root.setBackground(com.hydra.kernelmanager.ui.SignatureStyle.page(this));
        else root.setBackgroundColor(color(R.color.hydra_surface));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8),dp(4),dp(12),dp(4));
        ImageButton back=headerIcon(R.drawable.ic_back,"Back",this::backToHistory);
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
            @Override public void handleOnBackPressed(){if(!busy)backToHistory();}
        });
        ViewCompat.requestApplyInsets(root);
        load(true);
    }
    @Override protected void onResume(){
        super.onResume();
        if(resumedOnce&&!busy&&!detail&&!comparing&&!batchMode)load(true);
        resumedOnce=true;
    }
    @Override protected void onDestroy(){
        for(androidx.appcompat.app.AlertDialog d:new ArrayList<>(activeDialogs)){
            if(d!=null&&d.isShowing()){try{d.dismiss();}catch(RuntimeException ignored){}}
        }
        activeDialogs.clear();
        synchronized(rootReadLifecycle){
            destroying=true;
            if(rootReadInProgress)worker.shutdown();else worker.shutdownNow();
        }
        super.onDestroy();
    }
    private <T> T guardedRootRead(java.util.function.Supplier<T> read,T unavailable){
        synchronized(rootReadLifecycle){
            if(destroying||Thread.currentThread().isInterrupted())return unavailable;
            rootReadInProgress=true;
        }
        try{return read.get();}
        finally{synchronized(rootReadLifecycle){rootReadInProgress=false;}}
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private int color(int id){return Appearance.color(this,id);}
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
        b.setText(label);b.setAllCaps(false);b.setTextSize(14);b.setCornerRadius(dp(com.hydra.kernelmanager.ui.SignatureStyle.corner(this,6,10)));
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
        int radius=com.hydra.kernelmanager.ui.SignatureStyle.corner(this,6,14);
        p.setBackground(com.hydra.kernelmanager.ui.SignatureStyle.surface(this,color(R.color.hydra_card),color(R.color.hydra_outline),radius));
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
        if(reset){offset=0;remote.clear();more=false;baseline=null;tuned=null;batchSelected.clear();}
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
                if(a!=OnyxSessionSource.Availability.AVAILABLE){remote.clear();offset=0;more=false;batchSelected.clear();}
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
    private void backToHistory(){
        if(detail){renderHistory();return;}
        if(batchMode){batchMode=false;batchSelected.clear();renderHistory();return;}
        finish();
    }

    private void renderHistory(){
        detail=false;
        batchBoxes.clear();batchCount=null;batchAnalyze=null;importButton=null;
        // Returning from a comparison (or a failed read) retains the baseline and
        // lets the next distinct session launch a new comparison immediately.
        if(comparing)tuned=null;
        content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout intro=panel("Performance Advisor");
        description(intro,batchMode?"Select 2–6 comparable ONYX recordings made with the same kernel configuration.":comparing?"Select a baseline recording, then a tuned recording.":"Open a session for analysis, compare two recordings or analyze a batch.");
        if(batchMode){
            batchCount=text("",13,R.color.hydra_muted,false);
            batchCount.setPadding(0,dp(5),0,dp(5));intro.addView(batchCount);
            batchAnalyze=button("Analyze selected",this::analyzeBatch);
            intro.addView(batchAnalyze);
            updateBatchSelection();
            LinearLayout actions=new LinearLayout(this);actions.setGravity(Gravity.END);
            actions.addView(textAction("Clear",()->{batchSelected.clear();renderHistory();}));
            actions.addView(textAction("Cancel",()->{batchMode=false;batchSelected.clear();renderHistory();}));
            intro.addView(actions);
        }else if(comparing){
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
            intro.addView(button("Batch analyze",()->{batchMode=true;comparing=false;baseline=null;tuned=null;batchSelected.clear();renderHistory();}));
        }
        LinearLayout shared=panel("ONYX history");description(shared,status());
        if(!error.isEmpty())description(shared,error);
        if(remote.isEmpty() && availability==OnyxSessionSource.Availability.AVAILABLE && error.isEmpty())description(shared,"No saved sessions.");
        for(OnyxSessionSource.Entry e:remote){
            if(batchMode&&e.id.startsWith("session_imported_"))continue;
            SessionChoice choice=remoteChoice(e);
            sessionRow(shared,choice,date(e.modifiedMs)+" · "+size(e.sizeBytes)+" · Read-only",()->openRemote(e));
        }
        if(more)shared.addView(button("Load more",()->load(false)));
        if(batchMode)return; // Imported files cannot establish trusted local boundaries.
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
        if(batchMode){
            CheckBox box=new CheckBox(this);
            box.setButtonTintList(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
            box.setChecked(batchSelected.containsKey(choice.key));
            batchBoxes.put(choice.key,box);
            box.setContentDescription("Select "+choice.title());
            box.setOnClickListener(v->toggleBatch(choice));
            row.addView(box,new LinearLayout.LayoutParams(dp(44),dp(48)));
            info.setFocusable(true);info.setOnClickListener(v->toggleBatch(choice));
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1f));
            parent.addView(row);
            return;
        }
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
        trackDialog(dialog).show();ProfileDialogStyle.surface(dialog);ProfileDialogStyle.actions(dialog);
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!names.save(choice.key,choice.sourceName,input.getText().toString())){input.setError("Could not save name");return;}
            dialog.dismiss();renderHistory();
        });
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v->{
            if(!names.clear(choice.key)){input.setError("Could not reset name");return;}
            dialog.dismiss();renderHistory();
        });
    }
    private void toggleBatch(SessionChoice choice){
        if(busy||!batchMode||!choice.key.startsWith("onyx:")||choice.key.startsWith("onyx:session_imported_"))return;
        if(batchSelected.containsKey(choice.key))batchSelected.remove(choice.key);
        else if(batchSelected.size()<BatchAnalysis.MAX)batchSelected.put(choice.key,choice);
        else Toast.makeText(this,"Select at most "+BatchAnalysis.MAX+" recordings.",Toast.LENGTH_SHORT).show();
        updateBatchSelection();
    }
    private void updateBatchSelection(){
        if(batchCount!=null)batchCount.setText(batchSelected.size()+" of "+BatchAnalysis.MAX+" selected · Every recording must support the same combined plan.");
        if(batchAnalyze!=null)batchAnalyze.setEnabled(batchSelected.size()>=BatchAnalysis.MIN);
        for(Map.Entry<String,CheckBox> entry:batchBoxes.entrySet())
            entry.getValue().setChecked(batchSelected.containsKey(entry.getKey()));
    }

    private void analyzeBatch(){
        if(busy||batchSelected.size()<BatchAnalysis.MIN||batchSelected.size()>BatchAnalysis.MAX)return;
        final List<SessionChoice> selected=new ArrayList<>(batchSelected.values());
        begin("Reading selected recordings…");
        batchBoxes.clear();batchCount=null;batchAnalyze=null;
        worker.execute(()->{
            try{
                List<SessionStatistics> statistics=new ArrayList<>();
                List<String> titles=new ArrayList<>();
                // Each parser is released before the next recording is read.
                for(SessionChoice choice:selected){
                    if(Thread.currentThread().isInterrupted())throw new IOException("Analysis cancelled");
                    try(InputStream in=choice.opener.open()){statistics.add(SessionStatistics.read(in));}
                    titles.add(choice.title());
                }
                List<KernelRecord> records=guardedRootRead(()->RecordingProvider.loadBatch(getApplicationContext(),statistics),Collections.emptyList());
                if(records.size()!=statistics.size())throw new IOException("Kernel readings unavailable. Retry with HYDRA connected to root.");
                BatchAnalysis batch=new BatchAnalysis(statistics,records,titles);
                post(()->renderBatch(batch));
            }catch(Exception failure){post(()->{renderHistory();showError(message(failure));});}
        });
    }
    private static double averageMetric(SessionStatistics stats,String key){
        SessionStatistics.Metric m=stats.metrics.get(key);
        return m!=null&&m.coverage>=.8?m.average:Double.NaN;
    }
    private void batchRange(LinearLayout p,String label,BatchAnalysis batch,java.util.function.ToDoubleFunction<SessionStatistics> metric,String unit){
        double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY;int valid=0;
        for(SessionStatistics s:batch.sessions){
            double v=metric.applyAsDouble(s);if(!Double.isFinite(v))continue;
            min=Math.min(min,v);max=Math.max(max,v);valid++;
        }
        String value=valid==0?"Unavailable":format(min,unit)+(min==max?"":" – "+format(max,unit));
        description(p,label+": "+value+" ("+valid+"/"+batch.sessions.size()+" recordings)");
    }
    private void renderBatch(BatchAnalysis batch){
        detail=true;content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout p=panel("Batch analysis");
        description(p,batch.sessions.size()+" recordings · Ranges across separate sessions, not pooled samples.");
        description(p,"Match the game scene, graphics, FPS cap, brightness and starting temperature manually. A trial is not measured savings.");
        batchRange(p,"Average FPS",batch,s->s.session.averageFps," FPS");
        batchRange(p,"1% low",batch,s->s.onePercentLow," FPS");
        batchRange(p,"0.1% low",batch,s->s.pointOnePercentLow," FPS");
        batchRange(p,"Frame time deviation",batch,s->s.frameDeviationMs," ms");
        batchRange(p,"Discharge",batch,s->SessionRecommendations.canEvaluateDischarge(s)?s.averageDischargeWatts:Double.NaN," W");
        batchRange(p,"FPS/W",batch,s->SessionRecommendations.canEvaluateDischarge(s)?s.fpsPerWatt:Double.NaN,"");
        batchRange(p,"Battery temperature",batch,s->averageMetric(s,"Temperature (°C)"),"°C");
        batchRange(p,"GPU load",batch,s->averageMetric(s,"GPU Load (%)"),"%");
        batchRange(p,"GPU frequency",batch,s->averageMetric(s,"GPU Frequency (MHz)")," MHz");
        batchRange(p,"CPU temperature",batch,s->averageMetric(s,"CPU Temperature (°C)"),"°C");
        batchRange(p,"GPU temperature",batch,s->averageMetric(s,"GPU Temperature (°C)"),"°C");
        batchRange(p,"RAM usage",batch,s->averageMetric(s,"RAM Usage (%)"),"%");
        batchRange(p,"Peak thermal status",batch,s->{SessionStatistics.Metric m=s.metrics.get("Thermal Status");return m!=null&&m.coverage>=.8?m.max:Double.NaN;},"");
        new RecommendationView(panel("Combined recommendations"),batch.sessions.get(0),batch.records.get(0),batch).start();
        LinearLayout details=column();
        for(int i=0;i<batch.sessions.size();i++){
            SessionStatistics s=batch.sessions.get(i);
            KernelRecord r=batch.records.get(i);
            LinearLayout item=panel(details,(i+1)+". "+batch.names.get(i));
            description(item,String.format(Locale.US,"%.1f min · %.1f FPS · %.0f%% aligned coverage",s.session.durationSeconds/60,s.session.averageFps,100*s.findings.alignedCoverage));
            for(Map.Entry<Integer,SessionStatistics.Metric> core:s.cpuUsage.entrySet()){
                SessionStatistics.Metric usage=core.getValue(),clock=s.cpuFrequency.get(core.getKey());
                description(item,"CPU "+core.getKey()+" · "+(usage.coverage>=.8?format(usage.average,"%"):"Unavailable")
                        +" · "+(clock!=null&&clock.coverage>=.8?format(clock.average," MHz"):"Clock unavailable"));
            }
            for(SessionFindings.Finding f:s.findings.findings)description(item,f.title+": "+f.detail);
            for(String observation:r.diagnostics())description(item,observation);
            for(String warning:s.warnings)description(item,warning);
        }
        foldDetails("Recording evidence",details);
        content.addView(button("Back to selection",this::renderHistory));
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
                        int nameIdx=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        int sizeIdx=c.getColumnIndex(OpenableColumns.SIZE);
                        if(nameIdx>=0 && !c.isNull(nameIdx))name=c.getString(nameIdx);
                        if(sizeIdx>=0 && !c.isNull(sizeIdx) && c.getLong(sizeIdx)>OnyxCsv.MAX_BYTES)throw new IOException("Session exceeds 20 MB");
                    }
                }
                try(InputStream in=getContentResolver().openInputStream(uri)){imports.save(in,name);}
                post(()->{Toast.makeText(this,"Session imported",Toast.LENGTH_SHORT).show();load(true);});
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private interface Opener {InputStream open()throws IOException;}
    private void openRemote(OnyxSessionSource.Entry e){preview(remoteChoice(e).title(),"ONYX · Read-only",()->onyx.open(e),null,!e.id.startsWith("session_imported_"));}
    private void openLocal(ImportedSessionStore.Entry e){preview(localChoice(e).title(),"Imported · HYDRA",()->imports.open(e),e,false);}
    private void preview(String name,String source,Opener opener,ImportedSessionStore.Entry localEntry,boolean allowLocalSnapshots){
        begin("Reading session…");
        worker.execute(()->{
            try(InputStream in=opener.open()){
                SessionStatistics stats=SessionStatistics.read(in);
                KernelRecord record=allowLocalSnapshots&&localEntry==null&&localIdentity().matches(stats.session.metadata)
                        ?guardedRootRead(()->RecordingProvider.load(getApplicationContext(),stats),KernelRecord.EMPTY):KernelRecord.EMPTY;
                post(()->renderPreview(name,source,stats,localEntry,record));
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private void foldDetails(String title,LinearLayout body){
        body.setVisibility(View.GONE);
        MaterialButton toggle=button(title,()->{});
        toggle.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        toggle.setIconResource(R.drawable.ic_dropdown);
        toggle.setOnClickListener(v->{
            boolean open=body.getVisibility()!=View.VISIBLE;
            body.setVisibility(open?View.VISIBLE:View.GONE);
            toggle.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
        });
        content.addView(toggle);
        body.setPadding(dp(12),0,dp(12),dp(10));content.addView(body);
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
        new RecommendationView(panel("Recommendations"),stats,record).start();
        LinearLayout findings=column();
        for(int i=0;i<stats.findings.findings.size();i++){
            SessionFindings.Finding finding=stats.findings.findings.get(i);
            if(i>0)line(findings);
            TextView title=text(finding.title,15,R.color.hydra_on_surface,true);
            title.setPadding(0,dp(8),0,0);findings.addView(title);
            description(findings,finding.detail);
        }
        foldDetails("Findings",findings);
        LinearLayout kernel=column();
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
        foldDetails("Kernel configuration",kernel);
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
        KernelRecord record;
        BatchAnalysis batch;
        RecommendationView(LinearLayout panel,SessionStatistics stats,KernelRecord record){
            this(panel,stats,record,null);
        }
        RecommendationView(LinearLayout panel,SessionStatistics stats,KernelRecord record,BatchAnalysis batch){
            this.record=record;this.batch=batch;
            this.panel=panel;this.stats=stats;
            objectives=new LinearLayout(AdvisorActivity.this);objectives.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(objectives,new LinearLayout.LayoutParams(-1,-2));
            result=column();panel.addView(result);
            String[] labels={"Battery","Balanced","Performance"};
            for(int i=0;i<choices.length;i++){
                final SessionRecommendations.Objective objective=SessionRecommendations.Objective.values()[i];
                if(batch==null){
                    pages.addAll(SessionRecommendations.pages(stats,identity,objective));
                    pages.addAll(KernelTrials.pages(stats,identity,record,objective));
                }else pages.addAll(batch.pages(identity,objective));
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
            if(controller.automaticMode())return "Stop automatic app profiles before changing settings.";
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
            if(batch!=null){
                List<String> blockers=batch.blockers(identity);
                if(!blockers.isEmpty()){
                    description(result,"No combined tuning plan. Use matching recordings with complete evidence.");
                    showSection("Incompatible recordings",blockers);return;
                }
                if(pages.isEmpty()){
                    unavailableResults("No supported combined trial for these recordings.");return;
                }
            }
            SessionRecommendations preliminary=SessionRecommendations.assess(stats,identity,null,advisorObjective);
            if(batch==null&&record.present()&&!record.comparable()){
                unavailableResults(record.summary());return;
            }
            if(batch==null&&preliminary.status!=SessionRecommendations.Status.CHECK_HARDWARE
                    &&KernelTrials.pages(stats,identity,record,advisorObjective).isEmpty()){
                if(stats.session.durationSeconds<120){
                    unavailableResults("Record at least two minutes for recommendations.");return;
                }
                // All objectives share one discovery. Opening Performance first should
                // explain retained settings even when there is no reason to raise clocks.
                if(!record.comparable()||pages.isEmpty()){
                    unavailableResults(preliminary.message);return;
                }
            }
            if(batch==null)SchedulingAdvice.addPages(pages,stats);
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
            if(batch!=null){
                BatchAnalysis.Plan plan=batch.assess(identity,advisorObjective,checked);
                if(plan.items.isEmpty())description(result,"Keep current settings. No compatible combined plan passed every recording.");
                else{
                    description(result,"One plan validated against all "+batch.sessions.size()+" recordings. No majority voting or averaged-away demand.");
                    checklist(plan.items,plan);
                }
                showSection("Evidence and withheld changes",plan.notes);
                return;
            }
            AdvisorPlan plan=new AdvisorPlan(stats,identity,record,advisorObjective,checked);
            if(plan.items.isEmpty())description(result,plan.retained.isEmpty()?plan.frequencies.message:
                    "Keep current settings. No combined change met the workload checks.");
            else checklist(plan.items);
            KernelReview review=new KernelReview(record,advisorObjective,plan.frequencies,plan.extra,plan.scheduling.clamp,checked);
            review.keep.addAll(plan.retained);
            showSection("Keep current",review.keep);
            showSection("Insufficient evidence",review.missing);
            List<String> notes=new ArrayList<>(plan.extra.notes);
            notes.addAll(plan.scheduling.checks);
            if(!SessionRecommendations.canEvaluateDischarge(stats))notes.add(SessionRecommendations.powerCaveat(stats));
            showSection("Session notes",notes);
        }
        void unavailableResults(String message){
            description(result,message);
        }
        void checklist(List<AdvisorPlan.Item> items){checklist(items,null);}
        void checklist(List<AdvisorPlan.Item> items,BatchAnalysis.Plan combined){
            List<AdvisorPlan.Item> selected=new ArrayList<>();
            List<CheckBox> boxes=new ArrayList<>();
            LinearLayout header=new LinearLayout(AdvisorActivity.this);
            header.setGravity(Gravity.CENTER_VERTICAL);
            TextView count=text("",14,R.color.hydra_on_surface,true);
            header.addView(count,new LinearLayout.LayoutParams(0,-2,1f));
            MaterialButton toggle=textAction("",()->{});
            header.addView(toggle);result.addView(header);
            for(AdvisorPlan.Item item:items){
                line(result);
                LinearLayout row=new LinearLayout(AdvisorActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                CheckBox box=new CheckBox(AdvisorActivity.this);
                box.setButtonTintList(ColorStateList.valueOf(color(R.color.hydra_on_surface)));
                box.setContentDescription(item.label+", "+item.transition());
                box.setChecked(true);boxes.add(box);
                row.addView(box,new LinearLayout.LayoutParams(dp(44),dp(52)));
                LinearLayout label=column();
                label.setPadding(0,dp(8),0,dp(8));
                label.addView(text(item.label,14,R.color.hydra_on_surface,true));
                label.addView(text(item.transition(),13,R.color.hydra_muted,false));
                label.setOnClickListener(v->box.toggle());
                row.addView(label,new LinearLayout.LayoutParams(0,-2,1f));
                LinearLayout detail=column();detail.setVisibility(View.GONE);
                ImageButton info=headerIcon(R.drawable.ic_dropdown,"Details for "+item.label,()->{});
                info.setOnClickListener(v->{
                    boolean open=detail.getVisibility()!=View.VISIBLE;
                    if(open&&detail.getChildCount()==0)description(detail,combined==null?item.details():combined.details(item));
                    detail.setVisibility(open?View.VISIBLE:View.GONE);
                    info.setImageResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
                });
                row.addView(info,new LinearLayout.LayoutParams(dp(48),dp(48)));
                result.addView(row);result.addView(detail);
            }
            MaterialButton apply=button("Apply selected",()->review(selected,advisorObjective,null,true));
            MaterialButton create=button("Save new profile",()->review(selected,advisorObjective,null,false));
            MaterialButton edit=button("Update existing profile",()->chooseExisting(new ArrayList<>(selected),advisorObjective));
            result.addView(apply);result.addView(create);result.addView(edit);
            boolean[] editing={false};
            Runnable update=()->{
                if(editing[0])return;
                selected.clear();
                for(int i=0;i<boxes.size();i++)if(boxes.get(i).isChecked())selected.add(items.get(i));
                count.setText(selected.size()+" of "+items.size()+" selected");
                toggle.setText(selected.size()==items.size()?"Clear":"Select all");
                for(MaterialButton action:new MaterialButton[]{apply,create,edit})action.setEnabled(!selected.isEmpty());
            };
            toggle.setOnClickListener(v->{
                boolean clear=selected.size()==items.size();
                editing[0]=true;
                for(CheckBox box:boxes)box.setChecked(!clear);
                editing[0]=false;update.run();
            });
            for(CheckBox box:boxes)box.setOnCheckedChangeListener((b,on)->update.run());
            update.run();
        }
        void showSection(String title,List<String> entries){
            if(entries.isEmpty())return;
            line(result);
            LinearLayout details=column();details.setVisibility(View.GONE);
            MaterialButton toggle=button(title+" ("+entries.size()+")",()->{});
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
        void chooseExisting(List<AdvisorPlan.Item> trials,SessionRecommendations.Objective objective){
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
                    .setTitle("Choose existing profile").setItems(labels,(dialog,index)->review(trials,objective,compatible.get(index),false))
                    .setNegativeButton("Cancel",null).create();
            trackDialog(chooser).show();ProfileDialogStyle.surface(chooser);ProfileDialogStyle.actions(chooser);
        }
        void review(List<AdvisorPlan.Item> trials,SessionRecommendations.Objective objective,TuningProfile existing,boolean applyNow){
            if(checking||!alive()||trials.isEmpty()||trials.size()>TuningProfile.MAX_SETTINGS)return;
            final List<AdvisorPlan.Item> reviewed=Collections.unmodifiableList(new ArrayList<>(trials));
            LinearLayout body=column();body.setPadding(dp(20),dp(6),dp(20),dp(8));
            EditText name=ProfileDialogStyle.nameField(AdvisorActivity.this,"");
            String issue=AdvisorPlan.conflict(reviewed,existing);
            if(issue!=null){trackDialog(new MaterialAlertDialogBuilder(AdvisorActivity.this).setTitle("Profile conflict").setMessage(issue).setPositiveButton("OK",null).show());return;}
            String targetName=reviewed.size()==1?reviewed.get(0).label:"Combined";
            String base="Advisor "+(objective==SessionRecommendations.Objective.BATTERY?"Battery":objective==SessionRecommendations.Objective.PERFORMANCE?"Performance":"Balanced")+" "+targetName;
            if(applyNow){
                description(body,"Changes take effect immediately. No profile will be saved.");
            }else if(existing==null){
                name.setText(availableProfileName(base.substring(0,Math.min(48,base.length())).trim()));body.addView(name);
            }else{
                body.addView(text(existing.name,17,R.color.hydra_on_surface,true));
                description(body,"Only selected settings will be replaced or added. Other settings and app assignments are preserved.");
            }
            TextView heading=text("Selected settings · "+reviewed.size(),13,R.color.hydra_muted,true);
            heading.setPadding(0,dp(16),0,dp(6));body.addView(heading);
            for(AdvisorPlan.Item item:reviewed){
                line(body);
                TextView label=text(item.label,14,R.color.hydra_on_surface,true);
                label.setPadding(0,dp(8),0,0);body.addView(label);
                String saved=existing==null?null:existing.values.get(item.key);
                description(body,saved==null?item.transition():item.format(saved)+" → "+item.format(item.after));
            }
            if(!applyNow)description(body,"Saving leaves current settings unchanged.");
            TextView saveStatus=text("",13,R.color.hydra_muted,false);
            body.addView(saveStatus);
            body.setFocusableInTouchMode(true);
            ScrollView reviewScroll=new ScrollView(AdvisorActivity.this);reviewScroll.addView(body);
            TextView dialogTitle=text(applyNow?"Apply changes?":existing==null?"Save new profile":"Update profile",22,R.color.hydra_on_surface,true);
            dialogTitle.setPadding(dp(20),dp(18),dp(20),dp(10));
            MaterialAlertDialogBuilder builder=new MaterialAlertDialogBuilder(AdvisorActivity.this);
            builder.setCustomTitle(dialogTitle).setView(reviewScroll).setNegativeButton("Cancel",null)
                    .setPositiveButton(applyNow?"Apply":existing==null?"Save":"Update",null);
            androidx.appcompat.app.AlertDialog dialog=trackDialog(builder.create());
            dialog.show();
            ProfileDialogStyle.surface(dialog);
            ProfileDialogStyle.actions(dialog);
            body.requestFocus();
            if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    |android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
                String title=applyNow?"Advisor":existing==null?name.getText().toString().trim():existing.name;
                if(title.isEmpty()){name.setError("Enter a profile name");return;}
                submit(reviewed,objective,title,existing,dialog,saveStatus,applyNow);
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
        void actionError(androidx.appcompat.app.AlertDialog dialog,TextView status,String reason,boolean stale){
            setChecking(false);
            if(!alive()||!dialog.isShowing())return;
            android.util.Log.w("HydraAdvisor","Advisor action blocked: "+reason);
            status.setText(reason);
            dialog.setCancelable(true);
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(true);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(!stale);
            Toast.makeText(AdvisorActivity.this,reason,Toast.LENGTH_LONG).show();
        }
        void submit(List<AdvisorPlan.Item> reviewed,SessionRecommendations.Objective objective,String title,
                TuningProfile existing,androidx.appcompat.app.AlertDialog dialog,TextView status,boolean applyNow){
            if(!alive()||checking)return;
            String unavailable=blocker();
            if(unavailable!=null){actionError(dialog,status,unavailable,false);return;}
            EnumSet<HardwareSnapshot.Page> selectedPages=AdvisorPlan.pages(reviewed,existing);
            selectedPages.addAll(pages); // Regenerate the entire plan, including competing controls.
            setChecking(true);
            dialog.setCancelable(false);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(false);
            status.setText("Checking settings…");
            if(batch!=null){
                final BatchAnalysis previous=batch;
                worker.execute(()->{
                    try{
                        List<KernelRecord> readings=guardedRootRead(()->RecordingProvider.loadBatch(getApplicationContext(),previous.sessions),Collections.emptyList());
                        BatchAnalysis updated=previous.refreshed(readings);
                        runOnUiThread(()->{
                            if(!alive())return;
                            if(!dialog.isShowing()){setChecking(false);return;}
                            batch=updated;
                            prepareSubmit(reviewed,objective,title,existing,dialog,status,applyNow,selectedPages);
                        });
                    }catch(RuntimeException failure){
                        runOnUiThread(()->actionError(dialog,status,message(failure),true));
                    }
                });
                return;
            }
            if(record.present()){
                final KernelRecord previous=record;
                // Fresh local settings and original boundaries must still support
                // the reviewed trial. Never perform shell reads on the UI thread.
                worker.execute(()->{
                    KernelRecord updated;
                    try{updated=guardedRootRead(()->RecordingProvider.load(getApplicationContext(),stats),KernelRecord.EMPTY);}
                    catch(RuntimeException failure){updated=KernelRecord.EMPTY;}
                    final KernelRecord verified=updated;
                    runOnUiThread(()->{
                        if(!alive())return;
                        if(!dialog.isShowing()){setChecking(false);return;}
                        if(!verified.comparable()||!previous.start.equals(verified.start)||!previous.stop.equals(verified.stop)){
                            actionError(dialog,status,"Recording boundaries or current kernel settings are unavailable. Close and reopen the session.",true);return;
                        }
                        record=verified;
                        prepareSubmit(reviewed,objective,title,existing,dialog,status,applyNow,selectedPages);
                    });
                });
                return;
            }
            prepareSubmit(reviewed,objective,title,existing,dialog,status,applyNow,selectedPages);
        }

        void prepareSubmit(List<AdvisorPlan.Item> reviewed,SessionRecommendations.Objective objective,String title,
                TuningProfile existing,androidx.appcompat.app.AlertDialog dialog,TextView status,boolean applyNow,
                EnumSet<HardwareSnapshot.Page> selectedPages){
            if(!alive())return;
            if(!dialog.isShowing()){setChecking(false);return;}
            String unavailable=blocker();
            if(unavailable!=null){actionError(dialog,status,unavailable,false);return;}
            // Include retained profile settings when checking interactions.
            boolean accepted=controller.prepareProfilePages(selectedPages,snapshot->{
                if(!alive())return;
                if(!dialog.isShowing()){setChecking(false);return;}
                if(!current(snapshot)){
                    actionError(dialog,status,"Hardware revalidation failed. Retry when root is ready.",false);return;
                }
                for(HardwareSnapshot.Page page:selectedPages)if(!snapshot.loaded(page)){
                    actionError(dialog,status,"Selected hardware data unavailable: "+page,false);return;
                }
                checked=snapshot;
                final TuningProfile profile;
                try{
                    String device=Build.DEVICE+" | "+DeviceInfo.read().kernel;
                    AdvisorPlan fresh=batch==null?new AdvisorPlan(stats,identity,record,objective,snapshot):null;
                    BatchAnalysis.Plan combined=batch==null?null:batch.assess(identity,objective,snapshot);
                    if(applyNow){
                        List<RootController.BatchItem> changes=combined==null?fresh.applyChanges(reviewed,device,snapshot):combined.applyChanges(reviewed,device,snapshot);
                        if(!getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)){
                            actionError(dialog,status,"Return to Advisor and try again.",false);return;
                        }
                        status.setText("Applying changes…");
                        if(!controller.runBatch(snapshot,changes,success->{
                            setChecking(false);
                            if(!alive())return;
                            dialog.dismiss();
                            renderHistory();
                            if(success)Toast.makeText(AdvisorActivity.this,"Applied and verified",Toast.LENGTH_SHORT).show();
                            else trackDialog(new MaterialAlertDialogBuilder(AdvisorActivity.this)
                                    .setTitle("Could not verify all changes")
                                    .setMessage("Some settings may have changed. Check Home and restore them if needed.")
                                    .setPositiveButton("OK",null).show());
                        }))actionError(dialog,status,"Settings changed. Refresh and try again.",true);
                        return;
                    }
                    profile=combined==null?fresh.profile(reviewed,existing,title,device,snapshot):combined.profile(reviewed,existing,title,device,snapshot);
                }catch(RuntimeException e){
                    // Never silently change a reviewed target. Leave the reason
                    // visible in the dialog; closing it permits a fresh selection.
                    showResult();
                    String reason=message(e);
                    actionError(dialog,status,reason+" · Close and review again.",true);return;
                }
                try{
                    ProfileStore store=new ProfileStore(AdvisorActivity.this);
                    if(existing!=null&&!AdvisorTrialProfile.stillCurrent(existing,store.list())){
                        actionError(dialog,status,"Profile changed or was deleted. Close and choose it again.",true);return;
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
                    actionError(dialog,status,message(e),false);
                }
            });
            if(!accepted)actionError(dialog,status,"Hardware revalidation unavailable. Finish pending root operations first.",false);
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
        trackDialog(new MaterialAlertDialogBuilder(this).setTitle("Delete imported session?")
                .setMessage("Only this HYDRA copy will be deleted. ONYX and the original CSV remain untouched.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete",(d,w)->{
                    begin("Deleting imported session…");
                    worker.execute(()->{
                        try{imports.delete(entry);names.clear("import:"+entry.file.getName());post(()->load(true));}
                        catch(Exception e){post(()->{renderHistory();showError(message(e));});}
                    });
                }).show());
    }
    private void showError(String error){trackDialog(new MaterialAlertDialogBuilder(this).setTitle("Session unavailable").setMessage(error).setPositiveButton("OK",null).show());}
}
