// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.advisor.ComparisonDisplay.Metric;
import com.hydra.kernelmanager.advisor.ComparisonDisplay.Tone;
import com.hydra.kernelmanager.advisor.SessionHistory.Filter;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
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
import com.hydra.kernelmanager.ui.SignatureStyle;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Offline analysis, on-demand capability checks and explicitly reviewed profile creation. */
public final class AdvisorActivity extends AppCompatActivity {
    private static final int IMPORT=941;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    // Interrupting a root-shell command would desynchronize and close the
    // shared transport. Cancel ordinary CSV work, but let a bounded root read finish.
    private final Object rootReadLifecycle=new Object();
    private boolean destroying,rootReadInProgress;
    private OnyxSessionSource onyx;
    private ImportedSessionStore imports;
    private SessionNames names;
    private boolean resumedOnce,hasTrialHistory,refreshHistoryOnReturn;
    private final AdvisorPins pins=new AdvisorPins();
    private LinearLayout historyControls,historyActions;
    private FrameLayout historyHost;
    private LinearLayout content;
    private ScrollView scroll;
    private RecyclerView history;
    private ImportJob importJob;
    private HistoryJob historyJob;
    private View refreshButton;
    private boolean busy;
    private boolean detail;
    private SessionHistory sessions=new SessionHistory(Collections.emptyList());
    private Filter selected=Filter.ALL;
    private boolean importedExpanded=true;
    private final Set<String> expanded=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private List<ImportedSessionStore.Entry> local=Collections.emptyList();
    private OnyxSessionSource.Availability availability;
    private String error="",localError="";
    private Uri pendingImport;
    private final Set<androidx.appcompat.app.AlertDialog> activeDialogs=Collections.newSetFromMap(new WeakHashMap<>());
    private void trackAlert(androidx.appcompat.app.AlertDialog dialog){
        activeDialogs.add(dialog);
        if(Appearance.signatureTheme(this))ProfileDialogStyle.decorate(dialog);
    }
    private void showDialog(androidx.appcompat.app.AlertDialog dialog){
        activeDialogs.add(dialog);
        dialog.show();
        ProfileDialogStyle.decorate(dialog);
    }
    private SessionRecommendations.Objective advisorObjective=SessionRecommendations.Objective.BALANCED;

    private void showNotice(CharSequence message, int duration) {
        SignatureStyle.notice(this, activeDialogs, message, duration);
    }

    @Override protected void attachBaseContext(android.content.Context base) {
        // AppCompat creates the activity's configuration context during attachment.
        // Apply the same palette to the initial chrome and later asynchronous renders.
        getDelegate().setLocalNightMode(Appearance.effectiveNightMode(base));
        super.attachBaseContext(base);
    }

    @Override protected void onCreate(Bundle state){
        setTheme(Appearance.activityTheme(this));
        super.onCreate(state);
        if (android.os.Build.VERSION.SDK_INT >= 29) getWindow().getDecorView().setForceDarkAllowed(false);
        onyx=new OnyxSessionSource(this);
        imports=new ImportedSessionStore(this);
        names=new SessionNames(this);
        if(state!=null){selected=state.getBoolean("imported")?Filter.IMPORTED:Filter.onyx(state.getString("group"));
            ArrayList<String> savedPins=state.getStringArrayList("pins");if(savedPins!=null)for(String key:savedPins)pins.toggle(key);}
        importedExpanded=state==null||state.getBoolean("importedExpanded",true);
        List<String> open=state==null?null:state.getStringArrayList("expanded");
        if(open==null)expanded.add("");else expanded.addAll(open);
        // Discard obsolete tracking from the experimental guided-trial build.
        getSharedPreferences("advisor_guided_trial",MODE_PRIVATE).edit().remove("active").apply();
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        boolean light=(getResources().getConfiguration().uiMode &
                android.content.res.Configuration.UI_MODE_NIGHT_MASK)!=android.content.res.Configuration.UI_MODE_NIGHT_YES;
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightStatusBars(light);
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightNavigationBars(light);
        LinearLayout root=column();
        if(Appearance.signatureTheme(this))root.setBackground(SignatureStyle.page(this));
        else root.setBackgroundColor(color(R.color.hydra_surface));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8),dp(4),dp(12),dp(4));
        ImageButton back=headerIcon(R.drawable.ic_back,"Back",this::backToHistory);
        header.addView(back,new LinearLayout.LayoutParams(dp(48),dp(48)));
        TextView title=text("Advisor",20,R.color.hydra_on_surface,true);
        title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton info=headerIcon(R.drawable.ic_advisor_info,"How Advisor works",this::showAdvisorGuide);
        header.addView(info,new LinearLayout.LayoutParams(dp(48),dp(48)));
        historyActions=new LinearLayout(this);historyActions.setGravity(Gravity.CENTER_VERTICAL);
        if(Appearance.signatureTheme(this) || getResources().getConfiguration().screenWidthDp < 360 || getResources().getConfiguration().fontScale > 1.2f){
            ImageButton importButton=headerIcon(R.drawable.ic_import,"Import",this::pick);
            refreshButton=headerIcon(R.drawable.ic_refresh,"Refresh",this::loadHistory);
            historyActions.addView(importButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
            historyActions.addView(refreshButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        }else{
            historyActions.addView(headerText("Import",this::pick));
            refreshButton=headerText("Refresh",this::loadHistory);
            historyActions.addView(refreshButton);
        }
        header.addView(historyActions);
        historyActions.setVisibility(View.GONE);
        root.addView(header);
        line(root);
        historyControls=column();historyControls.setPadding(dp(16),0,dp(16),0);historyControls.setVisibility(View.GONE);root.addView(historyControls);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        content=column();content.setPadding(dp(16),dp(12),dp(16),dp(20));
        scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        history=new RecyclerView(this);
        history.setLayoutManager(new LinearLayoutManager(this));
        history.setPadding(dp(16),dp(12),dp(16),dp(20));
        history.setClipToPadding(false);
        history.setItemAnimator(null);
        historyHost=new FrameLayout(this);historyHost.setVisibility(View.GONE);
        historyHost.addView(history,new FrameLayout.LayoutParams(-1,-1));
        root.addView(historyHost,new LinearLayout.LayoutParams(-1,0,1));
        new androidx.recyclerview.widget.ItemTouchHelper(new androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(0,androidx.recyclerview.widget.ItemTouchHelper.LEFT){
            @Override public int getSwipeDirs(RecyclerView rv,RecyclerView.ViewHolder holder){
                if(busy||!(holder instanceof HistoryRow))return 0;
                SessionChoice item=((HistoryRow)holder).choice;
                return item!=null&&(pins.size()<2||pins.contains(item.key))?super.getSwipeDirs(rv,holder):0;
            }
            @Override public boolean onMove(RecyclerView rv,RecyclerView.ViewHolder a,RecyclerView.ViewHolder b){return false;}
            @Override public float getSwipeThreshold(RecyclerView.ViewHolder h){return .4f;}
            @Override public long getAnimationDuration(RecyclerView rv,int type,float dx,float dy){
                return type==androidx.recyclerview.widget.ItemTouchHelper.ANIMATION_TYPE_SWIPE_SUCCESS?0:super.getAnimationDuration(rv,type,dx,dy);
            }
            @Override public void onSwiped(RecyclerView.ViewHolder holder,int direction){
                if(holder instanceof HistoryRow&&holder.getBindingAdapterPosition()!=RecyclerView.NO_POSITION){
                    HistoryRow row=(HistoryRow)holder;togglePin(row.choice);
                }
            }
            private final android.graphics.Paint swipePaint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override public void onChildDraw(android.graphics.Canvas c,RecyclerView rv,RecyclerView.ViewHolder holder,float dx,float dy,int state,boolean active){
                if(dx<0&&holder instanceof HistoryRow){View card=holder.itemView;HistoryRow row=(HistoryRow)holder;
                    android.graphics.Paint p=swipePaint;
                    boolean unpin=row.choice!=null&&pins.contains(row.choice.key);
                    boolean grayUnpin=unpin&&Appearance.signatureTheme(AdvisorActivity.this);
                    int fill=grayUnpin?0xff555555:unpin?color(R.color.hydra_on_surface):pins.size()==0?SignatureStyle.accent(AdvisorActivity.this):compareColor();
                    int radius=dp(SignatureStyle.corner(AdvisorActivity.this,6,14));
                    p.setColor(fill);c.drawRoundRect(card.getLeft(),card.getTop(),card.getRight(),card.getBottom(),radius,radius,p);
                    c.save();c.clipRect(card.getRight()+dx,card.getTop(),card.getRight(),card.getBottom());p.setColor(grayUnpin?color(R.color.hydra_muted):contrastInk(fill));p.setTextSize(dp(13));p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    String label=unpin?"Unpin":pins.size()==0?"Pin baseline":"Pin tuned";c.drawText(label,card.getRight()-dp(16)-p.measureText(label),(card.getTop()+card.getBottom()-p.ascent()-p.descent())/2f,p);c.restore();
                }
                super.onChildDraw(c,rv,holder,dx,dy,state,active);
            }
        }).attachToRecyclerView(history);
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root,(v,insets)->{
            androidx.core.graphics.Insets bars=insets.getInsets(WindowInsetsCompat.Type.systemBars()|WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsetsCompat.CONSUMED;
        });
        getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){if(!busy)backToHistory();}
        });
        ViewCompat.requestApplyInsets(root);
        loadHistory();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("imported",selected==Filter.IMPORTED);
        state.putString("group",selected.group);
        // Keep saved state bounded even when many sections have been opened.
        ArrayList<String> open=new ArrayList<>(Math.min(128,expanded.size()));
        for(String group:expanded){
            if(open.size()==128)break;
            open.add(group);
        }
        state.putStringArrayList("expanded",open);
        state.putBoolean("importedExpanded",importedExpanded);
        state.putStringArrayList("pins",new ArrayList<>(pins.snapshot()));
        super.onSaveInstanceState(state);
    }
    @Override protected void onResume(){
        super.onResume();
        // Preserve the open recording and any review in progress. ONYX may
        // have saved another recording while the game was in front.
        if(resumedOnce){
            refreshHistoryOnReturn=true;
            if(!busy&&!detail)loadHistory();
        }
        resumedOnce=true;
    }
    @Override protected void onDestroy(){
        for(androidx.appcompat.app.AlertDialog d:new ArrayList<>(activeDialogs)){
            if(d!=null&&d.isShowing()){try{d.dismiss();}catch(RuntimeException ignored){}}
        }
        activeDialogs.clear();
        if(history!=null)history.setAdapter(null);
        if(importJob!=null)importJob.cancel();
        if(historyJob!=null)historyJob.cancel();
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
    private void showAdvisorGuide() {
        android.text.SpannableStringBuilder guide = new android.text.SpannableStringBuilder(
                "Advisor checks what your CPU and GPU were doing when FPS changed. It suggests settings to try and explains why. Analyzing a session never changes your device.");
        guideSection(guide, "Record a typical game",
                "Use ONYX to record at least two minutes of gameplay. Skip menus and loading screens. Record individual frames to catch short stutters. Original ONYX sessions can include kernel settings from the start and end of your run. Imported CSV files lack those snapshots.");
        guideSection(guide, "Choose a goal",
                "Eco looks for ways to save power. Balanced can lower limits or raise them when performance suffers. Performance looks for limits worth raising.");
        guideSection(guide, "When a lower limit makes sense",
                "If a game holds 60 FPS and the GPU usually runs at half load, a lower maximum may be enough. Advisor uses the FPS you recorded, so 30 FPS can be steady too. Brief spikes matter more if frames slow down at the same time.");
        guideSection(guide, "When a higher limit might help",
                "A drop in FPS alone cannot tell you why a game slowed down. Advisor checks whether a busy CPU core or GPU repeatedly ran near its limit during drops. If both look overloaded, it can be hard to tell which one to change.");
        guideSection(guide, "How Advisor picks a value",
                "Advisor checks usage and clock speeds together, including every core that shares a CPU limit. It picks a frequency your device supports and leaves room for bursts. If a busy core already runs near its limit, making its governor raise the clock faster may do little.");
        guideSection(guide, "Why a setting stays unchanged",
                "Heat, missing readings or a locked setting can make a change risky or impossible to verify. Open Evidence and withheld changes for details. A warning about uneven frames can still leave other suggestions available.");
        guideSection(guide, "Try one change",
                "Expand a suggestion to see the evidence. Save to profile keeps it for later. Apply to current settings changes compatible settings after you confirm.");
        guideSection(guide, "Check the result",
                "Repeat the same scene with the same graphics settings and FPS cap. Unplug to compare battery use. In Compare sessions, select the original and tuned runs, then tap Analyze to review FPS, frame lows, heat and power.");
        guideSection(guide, "What history means",
                "Advisor can show how a similar change worked before. It cannot see your in-game graphics settings. History notes do not change the value suggested for a single session.");
        showDialog(new MaterialAlertDialogBuilder(this).setTitle("How Advisor works")
                .setMessage(guide).setPositiveButton("Close", null).create());
    }

    private static void guideSection(android.text.SpannableStringBuilder guide, String title, String body) {
        guide.append("\n\n");
        int start = guide.length();
        guide.append(title);
        guide.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                start, guide.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        guide.append("\n").append(body);
    }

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
        b.setText(label);b.setAllCaps(false);b.setTextSize(14);b.setCornerRadius(dp(SignatureStyle.corner(this,6,10)));
        b.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.NORMAL);b.setLetterSpacing(0f);
        b.setBackgroundTintList(ColorStateList.valueOf(SignatureStyle.control(this)));
        b.setStrokeWidth(dp(1));b.setElevation(0);b.setStateListAnimator(null);
        b.setRippleColor(ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(SignatureStyle.accent(this),24)));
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
        b.setRippleColor(ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(SignatureStyle.accent(this),24)));
        return b;
    }
    private LinearLayout panel(String title){return panel(content,title);}
    private LinearLayout panel(LinearLayout parent,String title){
        LinearLayout p=column();p.setPadding(dp(12),dp(12),dp(12),dp(12));
        p.setBackground(SignatureStyle.card(this));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(10);parent.addView(p,lp);
        TextView section=text(title,14,R.color.hydra_on_surface,true);
        SignatureStyle.section(section);
        p.addView(section);return p;
    }
    private void description(LinearLayout p,String s){
        TextView t=text(s,13,R.color.hydra_muted,false);t.setPadding(0,dp(5),0,dp(5));p.addView(t);
    }
    static TextView markWarning(TextView label){
        android.content.Context context=label.getContext();
        android.graphics.drawable.Drawable icon=androidx.core.content.ContextCompat.getDrawable(
                context,R.drawable.ic_advisor_warning).mutate();
        boolean light=Appearance.currentTheme(context)==Appearance.Theme.LIGHT;
        icon.setTint(light?0xff997000:0xffffd54f);
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,null,null,null);
        label.setCompoundDrawablePadding(Math.round(8*context.getResources().getDisplayMetrics().density));
        return label;
    }
    private void warningLine(LinearLayout parent,String message){
        TextView label=markWarning(text(message,13,R.color.hydra_muted,false));
        label.setPadding(0,dp(5),0,dp(5));
        parent.addView(label);
    }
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
        busy=true;refreshButton.setEnabled(false);
        history.setAdapter(null);
        historyHost.setVisibility(View.GONE);historyControls.setVisibility(View.GONE);
        historyActions.setVisibility(View.GONE);
        scroll.setVisibility(View.VISIBLE);
        content.removeAllViews();content.addView(text(message,15,R.color.hydra_muted,false));
    }
    private void post(Runnable action){
        runOnUiThread(()->{if(isFinishing()||isDestroyed())return;busy=false;refreshButton.setEnabled(true);action.run();});
    }
    private static String message(Exception e){return e.getMessage()==null?"Session operation failed":e.getMessage();}
    private void loadHistory(){
        if(busy)return;
        begin("Loading session history…");
        refreshHistoryOnReturn=false;
        historyJob=new HistoryJob(this);
        worker.execute(historyJob);
    }
    // A blocked remote query must not keep a destroyed activity or its old index alive.
    private static final class HistoryJob implements Runnable {
        private final java.lang.ref.WeakReference<AdvisorActivity> owner;
        private final OnyxSessionSource onyx;
        private final ImportedSessionStore imports;
        private final android.content.Context application;
        private final android.os.CancellationSignal signal=new android.os.CancellationSignal();
        HistoryJob(AdvisorActivity activity){
            owner=new java.lang.ref.WeakReference<>(activity);
            onyx=activity.onyx;imports=activity.imports;application=activity.getApplicationContext();
        }
        void cancel(){
            owner.clear();
            // Cancellation may cross a binder boundary.
            new Thread(()->{try{signal.cancel();}catch(RuntimeException ignored){}},"HydraHistoryCancel").start();
        }
        private boolean cancelled(){
            return owner.get()==null || Thread.currentThread().isInterrupted() || signal.isCanceled();
        }
        @Override public void run(){
            if(cancelled())return;
            OnyxSessionSource.Availability state=null;
            List<OnyxSessionSource.Entry> entries=Collections.emptyList();
            List<ImportedSessionStore.Entry> saved=Collections.emptyList();
            String failure="",importFailure="";
            try{
                state=onyx.availability();
                if(state==OnyxSessionSource.Availability.AVAILABLE)entries=onyx.history(signal);
            }catch(Exception e){failure=message(e);}
            if(cancelled())return;
            try{saved=imports.list();}catch(Exception e){importFailure=message(e);}
            if(cancelled())return;
            final OnyxSessionSource.Availability a=state;
            final SessionHistory index=new SessionHistory(entries);
            final List<ImportedSessionStore.Entry> imported=saved;
            final String problem=failure,localProblem=importFailure;
            boolean stored=TrialHistory.exists(application.getNoBackupFilesDir());
            if(cancelled())return;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{
                AdvisorActivity activity=owner.get();
                if(activity==null || activity.historyJob!=this)return;
                activity.historyJob=null;
                activity.post(()->activity.showHistory(index,imported,a,problem,localProblem,stored));
            });
        }
    }
    private void showHistory(SessionHistory index,List<ImportedSessionStore.Entry> imported,
                             OnyxSessionSource.Availability state,String problem,String localProblem,boolean stored){
        hasTrialHistory=stored;availability=state;error=problem;localError=localProblem;local=imported;
        sessions=index;
        selected=index.resolve(selected);
        expanded.removeIf(name->!index.contains(name));
        List<String> available=pins.snapshot();
        available.removeIf(key->refreshedChoice(key)==null);
        pins.retain(available);
        if(pendingImport!=null){Uri next=pendingImport;pendingImport=null;importSession(next);}
        else renderHistory();
    }
    // Group membership and aliases are independent of the recording identity.
    private SessionChoice refreshedChoice(String key){
        if(key.startsWith("onyx:")){
            int end=key.indexOf(':',5);
            if(end<0)return null;
            String id=key.substring(5,end);
            for(OnyxSessionSource.Entry e:sessions.entries())if(e.id.equals(id)&&remoteKey(e).equals(key))return remoteChoice(e);
        }else{
            for(ImportedSessionStore.Entry e:local)if(("import:"+e.file.getName()).equals(key))return localChoice(e);
        }
        return null;
    }
    private void backToHistory(){
        if(detail){renderHistory();return;}
        if(pins.size()>0){pins.clear();refreshPins();return;}
        finish();
    }

    private void renderHistory(){
        detail=false;
        if(refreshHistoryOnReturn&&!busy){loadHistory();return;}
        content.removeAllViews();scroll.scrollTo(0,0);
        scroll.setVisibility(View.GONE);
        historyControls.removeAllViews();historyControls.addView(historyFilter());historyControls.setVisibility(View.VISIBLE);
        history.setAdapter(new HistoryAdapter());
        history.scrollToPosition(0);
        historyHost.setVisibility(View.VISIBLE);
        refreshPins();
    }

    private TextView headerText(String label,Runnable action){
        TextView t=text(label,12,R.color.hydra_on_surface,true);t.setTextColor(SignatureStyle.accent(this));
        t.setGravity(Gravity.CENTER);t.setMinHeight(dp(44));t.setPadding(dp(10),0,dp(10),0);t.setFocusable(true);
        android.util.TypedValue value=new android.util.TypedValue();
        if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground,value,true))t.setBackgroundResource(value.resourceId);
        t.setOnClickListener(v->{if(!busy)action.run();});return t;
    }
    private int contrastInk(int fill){return androidx.core.graphics.ColorUtils.calculateLuminance(fill)>.35?0xff101010:0xffffffff;}
    private int compareColor(){
        if(!Appearance.signatureTheme(this))return androidx.core.graphics.ColorUtils.calculateLuminance(color(R.color.hydra_surface))>.5?0xff686868:0xffb0b0b0;
        float[] hsv=new float[3];android.graphics.Color.colorToHSV(SignatureStyle.accent(this),hsv);
        hsv[0]=(hsv[0]+240f)%360f;hsv[1]=Math.max(.70f,hsv[1]);hsv[2]=Math.max(.95f,hsv[2]);return android.graphics.Color.HSVToColor(hsv);
    }
    private void togglePin(SessionChoice choice){
        if(busy||choice==null)return;
        if(!pins.toggle(choice.key)){showNotice("Pin exactly two sessions to compare.",Toast.LENGTH_SHORT);return;}
        if(pins.canCompare()){compareSelected();return;}
        refreshPins();
    }
    private void refreshPins(){
        if(busy||detail)return;
        boolean active=pins.size()>0;
        historyActions.setVisibility(active?View.GONE:View.VISIBLE);
        history.setPadding(dp(16),dp(8),dp(16),dp(20));
        if(history.getAdapter()!=null)history.getAdapter().notifyDataSetChanged();
        TextView hint=historyControls.findViewWithTag("history_hint");if(hint!=null)hint.setText(active?"Pin another session to compare":"Tap to open · Swipe left/hold to pin baseline");
    }

    // History occupies the viewport directly. The detail ScrollView must never measure
    // a RecyclerView at its full content height.
    private LinearLayout historyCard(String title){
        LinearLayout card=column();
        card.setPadding(dp(12),dp(10),dp(12),dp(10));
        card.setBackground(SignatureStyle.card(this));
        RecyclerView.LayoutParams lp=new RecyclerView.LayoutParams(-1,-2);
        lp.bottomMargin=dp(8);card.setLayoutParams(lp);
        if(title!=null){
            TextView heading=text(title,14,R.color.hydra_on_surface,true);
            SignatureStyle.section(heading);card.addView(heading);
        }
        return card;
    }
    private String groupLabel(Filter filter){
        return filter.title()+"  ·  "+sessions.count(filter,local.size());
    }
    private void pickerDivider(LinearLayout parent){
        View rule=new View(this);rule.setBackgroundColor(color(R.color.hydra_outline));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(1));
        lp.setMargins(dp(12),dp(6),dp(12),dp(6));parent.addView(rule,lp);
    }
    private void chooseGroup(){
        List<Filter> options=new ArrayList<>(sessions.filters);
        Filter ungrouped=null;for(Filter f:options)if(f.group!=null&&f.group.isEmpty())ungrouped=f;
        if(ungrouped!=null){options.remove(ungrouped);options.add(1,ungrouped);}
        SessionHistory snapshot=sessions;
        Filter current=selected;
        int importedCount=local.size();
        TextView title=text("Session groups",20,R.color.hydra_on_surface,true);
        title.setPadding(dp(24),dp(18),dp(24),dp(14));
        BaseAdapter choices=new BaseAdapter(){
            @Override public int getCount(){return options.size();}
            @Override public Filter getItem(int position){return options.get(position);}
            @Override public long getItemId(int position){return position;}
            @Override public int getViewTypeCount(){return 4;}
            @Override public int getItemViewType(int position){
                Filter f=getItem(position);
                boolean divider=position==1||position==2||f==Filter.IMPORTED;
                return (divider?2:0)+(f==current?1:0);
            }
            @Override public View getView(int position,View recycled,ViewGroup parent){
                Filter filter=getItem(position);
                String count=String.valueOf(snapshot.count(filter,importedCount));
                if(recycled!=null){
                    TextView[] fields=(TextView[])recycled.getTag();
                    fields[0].setText(filter.title());fields[1].setText(count);
                    return recycled;
                }
                LinearLayout body=column();body.setPadding(dp(12),0,dp(12),0);
                if(getItemViewType(position)>=2)pickerDivider(body);
                boolean active=filter==current;
                LinearLayout row=new LinearLayout(AdvisorActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(8),dp(12),dp(8));row.setMinimumHeight(dp(52));
                int ink=SignatureStyle.accent(AdvisorActivity.this);
                row.setBackground(SignatureStyle.surface(AdvisorActivity.this,active?SignatureStyle.control(AdvisorActivity.this):android.graphics.Color.TRANSPARENT,active?ink:0,6));
                TextView label=text(filter.title(),15,R.color.hydra_on_surface,active);
                if(active)label.setTextColor(ink);
                TextView mark=text("✓",17,R.color.hydra_on_surface,true);
                mark.setTextColor(active?ink:android.graphics.Color.TRANSPARENT);mark.setGravity(Gravity.CENTER);
                row.addView(mark,new LinearLayout.LayoutParams(dp(28),-2));
                row.addView(label,new LinearLayout.LayoutParams(0,-2,1));
                TextView total=text(count,13,R.color.hydra_muted,active);
                if(active)total.setTextColor(ink);
                row.addView(total);body.addView(row);
                body.setTag(new TextView[]{label,total});
                return body;
            }
        };
        showDialog(new MaterialAlertDialogBuilder(this).setCustomTitle(title)
                .setAdapter(choices,(dialog,which)->{
                    if(busy || sessions!=snapshot)return;
                    selected=options.get(which);renderHistory();
                }).create());
    }
    private LinearLayout historyFilter(){
        LinearLayout body=column();
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(dp(44));row.setFocusable(true);
        TextView picker=text(groupLabel(selected),14,R.color.hydra_on_surface,true);picker.setTextColor(SignatureStyle.accent(this));picker.setSingleLine(true);picker.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        row.addView(picker,new LinearLayout.LayoutParams(0,-2,1));
        TextView hint=text("Tap to open · Swipe left/hold to pin baseline",11,R.color.hydra_muted,false);hint.setTag("history_hint");hint.setPadding(dp(8),0,0,0);
        hint.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);hint.setMaxLines(2);
        hint.setMaxWidth(Math.min(dp(260),getResources().getDisplayMetrics().widthPixels*3/5));
        row.addView(hint,new LinearLayout.LayoutParams(-2,-2));
        row.setOnClickListener(v->{if(!busy)chooseGroup();});body.addView(row);
        String notice=selected==Filter.IMPORTED?localError:error.isEmpty()&&availability!=OnyxSessionSource.Availability.AVAILABLE?status():error;
        if(!notice.isEmpty())description(body,notice);
        else if(sessions.count(selected,local.size())==0)description(body,selected==Filter.IMPORTED?"No imported sessions. Tap Import to add a CSV.":"No saved sessions in this group.");
        return body;
    }
    private final class HistoryAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder>{
        private static final int SECTION=0,ROW=1,PINNED_ROW=2;
        private List<SessionHistory.Row> rows=sessions.rows(selected,expanded,local.size(),importedExpanded);
        private final DateFormat dates=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT);
        @Override public int getItemCount(){return rows.size();}
        @Override public int getItemViewType(int position){
            SessionHistory.Row item=rows.get(position);
            if(item.section!=null)return SECTION;
            if(pins.size()==0)return ROW;
            String key=item.importedIndex>=0?"import:"+local.get(item.importedIndex).file.getName():remoteKey(item.entry);
            return pins.contains(key)?PINNED_ROW:ROW;
        }
        @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent,int type){return type==SECTION?new SectionHolder():new HistoryRow(historyCard(null));}
        @Override public void onBindViewHolder(RecyclerView.ViewHolder holder,int position){
            if(holder instanceof SectionHolder){((SectionHolder)holder).bind(rows.get(position).section);return;}
            HistoryRow row=(HistoryRow)holder;
            RecyclerView.LayoutParams lp=(RecyclerView.LayoutParams)row.itemView.getLayoutParams();
            boolean nested=selected==Filter.ALL&&!rows.isEmpty()&&rows.get(0).section!=null;
            int inset=nested?dp(16):0;
            if(lp.getMarginStart()!=inset){lp.setMarginStart(inset);row.itemView.setLayoutParams(lp);}
            SessionHistory.Row item=rows.get(position);
            if(item.importedIndex>=0){
                ImportedSessionStore.Entry e=local.get(item.importedIndex);
                row.bind(localChoice(e),dates.format(new Date(e.modifiedMs))+" · "+size(e.sizeBytes)+" · Imported",()->openLocal(e));
            }else{
                OnyxSessionSource.Entry e=item.entry;
                row.bind(remoteChoice(e),dates.format(new Date(e.modifiedMs))+" · "+size(e.sizeBytes)+" · Read-only",()->openRemote(e));
            }
        }
        private final class SectionHolder extends RecyclerView.ViewHolder {
            private final TextView title,count;private final ImageView arrow;
            private Filter section;
            SectionHolder(){
                super(historyCard(null));LinearLayout card=(LinearLayout)itemView;card.setPadding(dp(16),dp(10),dp(12),dp(10));
                LinearLayout row=new LinearLayout(AdvisorActivity.this);row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(dp(36));
                title=text("",14,R.color.hydra_on_surface,true);title.setTextColor(SignatureStyle.accent(AdvisorActivity.this));
                if(Appearance.signatureTheme(AdvisorActivity.this)){title.setCompoundDrawablesRelative(SignatureStyle.icon(AdvisorActivity.this,R.drawable.ic_section_mark,12,SignatureStyle.accent(AdvisorActivity.this)),null,null,null);title.setCompoundDrawablePadding(dp(8));}
                row.addView(title,new LinearLayout.LayoutParams(0,-2,1));
                count=text("",12,R.color.hydra_muted,false);count.setPadding(dp(8),0,dp(8),0);row.addView(count);
                arrow=new ImageView(AdvisorActivity.this);arrow.setImageTintList(ColorStateList.valueOf(color(R.color.hydra_muted)));row.addView(arrow,new LinearLayout.LayoutParams(dp(32),dp(20)));
                card.addView(row);card.setFocusable(true);card.setOnClickListener(v->toggle());
            }
            void bind(Filter filter){
                section=filter;boolean open=filter==Filter.IMPORTED?importedExpanded:expanded.contains(filter.group);title.setText(filter.title());count.setText(String.valueOf(sessions.count(filter,local.size())));
                arrow.setImageResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
                itemView.setContentDescription((open?"Collapse ":"Expand ")+groupLabel(filter));
            }
            private void toggle(){
                int position=getBindingAdapterPosition();
                if(position==RecyclerView.NO_POSITION||history.getAdapter()!=HistoryAdapter.this)return;
                boolean collapse;
                if(section==Filter.IMPORTED){collapse=importedExpanded;importedExpanded=!importedExpanded;}
                else{collapse=expanded.remove(section.group);if(!collapse)expanded.add(section.group);}
                rows=sessions.rows(selected,expanded,local.size(),importedExpanded);int count=sessions.count(section,local.size());bind(section);
                if(collapse)notifyItemRangeRemoved(position+1,count);else notifyItemRangeInserted(position+1,count);
            }
        }
    }
    private final class SessionChoice {
        final String key,sourceName,fallback;
        final Opener opener;
        SessionChoice(String key,String sourceName,String fallback,Opener opener){
            this.key=key;this.sourceName=sourceName;this.fallback=fallback;this.opener=opener;
        }
        String title(){return names.title(key,sourceName,fallback);}
        boolean original(){return key.startsWith("onyx:")&&!key.startsWith("onyx:session_imported_");}
    }
    private String remoteKey(OnyxSessionSource.Entry e){return "onyx:"+e.id+":"+e.modifiedMs+":"+e.sizeBytes;}
    private SessionChoice remoteChoice(OnyxSessionSource.Entry e){
        return new SessionChoice(remoteKey(e),e.displayName,e.id,()->onyx.open(e));
    }
    private SessionChoice localChoice(ImportedSessionStore.Entry e){
        return new SessionChoice("import:"+e.file.getName(),e.label,e.label,()->imports.open(e));
    }
    private final class HistoryRow extends RecyclerView.ViewHolder{
        final TextView name,subtitle,role;
        final ImageButton rename;
        private SessionChoice choice;
        private Runnable open;
        HistoryRow(LinearLayout card){
            super(card);
            LinearLayout row=new LinearLayout(AdvisorActivity.this);row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout info=column();info.setPadding(dp(2),dp(4),dp(2),dp(4));
            info.setMinimumHeight(dp(48));
            name=text("",14,R.color.hydra_on_surface,true);name.setMaxLines(2);info.addView(name);
            subtitle=text("",12,R.color.hydra_muted,false);info.addView(subtitle);
            role=text("",12,R.color.hydra_on_surface,true);role.setGravity(Gravity.CENTER);role.setSingleLine(true);role.setPadding(dp(8),0,dp(8),0);
            android.util.TypedValue selectable=new android.util.TypedValue();
            if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground,selectable,true))
                info.setBackgroundResource(selectable.resourceId);
            info.setFocusable(true);
            info.setOnClickListener(v->{if(busy)return;if(pins.size()==0)open.run();else togglePin(choice);});
            info.setOnLongClickListener(v->{togglePin(choice);return true;});
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1f));
            rename=headerIcon(R.drawable.ic_rename,"Rename session",()->renameSession(choice));
            FrameLayout slot=new FrameLayout(AdvisorActivity.this);slot.addView(rename,new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.CENTER));
            slot.setMinimumWidth(dp(48));
            slot.addView(role,new FrameLayout.LayoutParams(-2,dp(28),Gravity.CENTER));row.addView(slot,new LinearLayout.LayoutParams(-2,dp(48)));
            card.addView(row);card.setOnClickListener(v->{if(!busy){if(pins.size()==0)open.run();else togglePin(choice);}});card.setOnLongClickListener(v->{togglePin(choice);return true;});
        }
        void bind(SessionChoice item,String detail,Runnable action){
            choice=item;open=action;
            String title=item.title();
            name.setText(title);subtitle.setText(detail);
            String badge=pins.badge(item.key);
            boolean selected=badge!=null;
            boolean signature=selected&&Appearance.signatureTheme(AdvisorActivity.this);
            int pinColor=!selected?0:"A".equals(badge)?SignatureStyle.accent(AdvisorActivity.this):compareColor();
            int ink=selected&&!signature?contrastInk(pinColor):color(R.color.hydra_on_surface);
            name.setTextColor(ink);subtitle.setTextColor(selected&&!signature?ink:color(R.color.hydra_muted));
            itemView.setBackground(selected?SignatureStyle.pinnedSession(AdvisorActivity.this,pinColor):SignatureStyle.card(AdvisorActivity.this));
            role.setText(!selected?"":"A".equals(badge)?"Baseline":"Tuned");role.setVisibility(selected?View.VISIBLE:View.GONE);
            if(selected){
                role.setBackground(SignatureStyle.surface(AdvisorActivity.this,signature?pinColor:ink,0,8));
                role.setTextColor(signature?contrastInk(pinColor):pinColor);
            }
            rename.setVisibility(pins.size()==0?View.VISIBLE:View.GONE);
            rename.setContentDescription("Rename "+title);
        }
    }
    private void renameSession(SessionChoice choice){
        LinearLayout body=column();body.setPadding(dp(20),dp(8),dp(20),dp(8));
        EditText input=ProfileDialogStyle.nameField(this,choice.title());
        input.setHint("Session name");input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        input.setSelectAllOnFocus(true);body.addView(input);
        description(body,"Only HYDRA's display name changes. Reset to use the source name.");
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle("Rename session").setView(body)
                .setNegativeButton("Cancel",null).setNeutralButton("Reset",null).setPositiveButton("Save",null).create();
        showDialog(dialog);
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
        if(busy||!pins.canCompare())return;
        List<String> pair=pins.snapshot();final SessionChoice a=refreshedChoice(pair.get(0)),b=refreshedChoice(pair.get(1));
        if(a==null||b==null){pins.clear();loadHistory();return;}
        pins.toggle(pair.get(1));
        begin("Reading baseline and tuned sessions…");
        worker.execute(()->{
            try{
                SessionStatistics first,second;
                try(InputStream in=a.opener.open()){first=SessionStatistics.read(in);}
                try(InputStream in=b.opener.open()){second=SessionStatistics.read(in);}
                post(()->{pins.clear();renderComparison(a,b,first,second);});
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private void renderComparison(SessionChoice a,SessionChoice b,SessionStatistics first,SessionStatistics second){
        detail=true;content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout sessions=comparisonCard("Session comparison",R.drawable.ic_compare_sessions,()->{
            renderComparison(b,a,second,first);
        });
        sessionLabel(sessions,"Baseline",a);
        sessionLabel(sessions,"Tuned",b);

        SessionComparison c=SessionComparison.assess(first,second);
        showTuningVerdict(c,first,second,a.original()&&b.original());
        LinearLayout metrics=comparisonCard("Performance & efficiency",R.drawable.ic_activity,null);
        tableRow(metrics,"Metric","Baseline","Tuned","Change",null);
        boolean pacing=TuningVerdict.hasPacing(c,first,second);
        boolean left=SessionRecommendations.canEvaluateDischarge(first);
        boolean right=SessionRecommendations.canEvaluateDischarge(second);
        metric(metrics,Metric.FPS,first.session.averageFps,second.session.averageFps,c.fpsChange,pacing);
        metric(metrics,Metric.LOW,first.onePercentLow,second.onePercentLow,c.lowChange,pacing);
        metric(metrics,Metric.WORST_LOW,first.worstOnePercentLow,second.worstOnePercentLow,c.worstLowChange,pacing);
        metric(metrics,Metric.POWER,left?first.averageDischargeWatts:Double.NaN,
                right?second.averageDischargeWatts:Double.NaN,c.powerChange,pacing);
        metric(metrics,Metric.EFFICIENCY,left?first.fpsPerWatt:Double.NaN,
                right?second.fpsPerWatt:Double.NaN,c.efficiencyChange,pacing);
        metric(metrics,Metric.ENERGY,c.powerComparable?1000/first.fpsPerWatt:Double.NaN,
                c.powerComparable?1000/second.fpsPerWatt:Double.NaN,c.energyPerFrameChange,pacing);
        showCpuWorkload(c.cpuWorkload);
    }

    private LinearLayout comparisonCard(String title,int icon,Runnable swap){
        LinearLayout card=column();
        card.setBackground(SignatureStyle.card(this));
        card.setPadding(dp(12),dp(swap==null?10:4),dp(12),dp(8));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin=dp(10);
        content.addView(card,lp);
        LinearLayout heading=new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView label=text(title,14,R.color.hydra_on_surface,true);
        SignatureStyle.section(label);
        label.setCompoundDrawablesRelative(SignatureStyle.icon(this,icon,17,SignatureStyle.accent(this)),null,null,null);
        label.setCompoundDrawablePadding(dp(7));
        ViewCompat.setAccessibilityHeading(label,true);
        heading.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        if(swap!=null)heading.addView(headerIcon(R.drawable.ic_swap_sessions,"Swap baseline and tuned",swap),
                new LinearLayout.LayoutParams(dp(48),dp(48)));
        card.addView(heading);
        return card;
    }

    private void sessionLabel(LinearLayout card,String role,SessionChoice choice){
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(3),0,dp(3));
        row.addView(text(role,13,R.color.hydra_muted,false),new LinearLayout.LayoutParams(0,-2,1));
        String title=choice.title();
        TextView name=text(ComparisonDisplay.sessionTitle(title),13,R.color.hydra_on_surface,true);
        name.setGravity(Gravity.END);
        name.setTooltipText(title);
        row.addView(name,new LinearLayout.LayoutParams(0,-2,2.7f));
        card.addView(row);
    }

    private int comparisonInk(Tone tone){
        boolean dark=androidx.core.graphics.ColorUtils.calculateLuminance(color(R.color.hydra_surface))<0.5;
        switch(tone){
            case BETTER:return dark?0xff78dd92:0xff146632;
            case WORSE:return dark?0xffff9292:0xffb3261e;
            case UNCERTAIN:return dark?0xffffca66:0xff865600;
            default:return color(R.color.hydra_muted);
        }
    }

    private void showTuningVerdict(SessionComparison c,SessionStatistics first,SessionStatistics second,boolean originals){
        LinearLayout card=comparisonCard("Verdict",R.drawable.ic_nav_advisor,null);
        TuningVerdict verdict=c.verdict;
        Tone tone;
        switch(verdict.status){
            case EFFICIENCY_IMPROVED:case PERFORMANCE_IMPROVED:tone=Tone.BETTER;break;
            case REGRESSION:tone=Tone.WORSE;break;
            case TRADE_OFF:case INCONCLUSIVE:tone=Tone.UNCERTAIN;break;
            default:tone=Tone.NEUTRAL;
        }
        TextView title=text(verdict.title,17,R.color.hydra_on_surface,true);
        title.setTextColor(comparisonInk(tone));
        title.setPadding(0,dp(6),0,0);
        card.addView(title);
        String warning=ComparisonDisplay.durationWarning(c,first,second);
        if(!warning.isEmpty()){
            TextView notice=text(warning,13,R.color.hydra_on_surface,true);
            notice.setTextColor(comparisonInk(Tone.UNCERTAIN));
            notice.setPadding(0,dp(4),0,0);
            card.addView(markWarning(notice));
        }
        String summary=ComparisonDisplay.summary(c,first,second);
        description(card,summary);
        LinearLayout analysis=column();
        MaterialButton analyze=button("Analyze",()->{});
        analyze.setOnClickListener(v->{
            if(busy)return;
            analysis.removeAllViews();
            analyze.setEnabled(false);
            analyze.setText("Analyzing…");
            analyzeComparison(c,first,second,originals,analyze,analysis);
        });
        card.addView(analyze,new LinearLayout.LayoutParams(-1,-2));
        card.addView(analysis);
        LinearLayout details=comparisonDetails(card,"Verdict details");
        if(!summary.equals(verdict.detail))description(details,verdict.detail);
        for(String note:verdict.notes)description(details,note);
        if(c.performanceComparable){
            if(warning.isEmpty())description(details,"Recording lengths are similar.");
            else description(details,"Longer runs may include more heat buildup or rare stutters. Repeat with similar lengths to confirm.");
            description(details,"Check that the game settings, scene, FPS cap and starting temperature match.");
        }
        for(String reason:c.blockers)if(!summary.equals(reason))description(details,reason);
        for(String reason:c.powerBlockers)description(details,reason);
        if(!c.frameLowsComparable)
            description(details,"Captured lows alone cannot establish equivalent frame pacing.");
        line(details);
        description(details,"Green means better and red means worse for that metric. Lower power and estimated energy per frame are better. Gray changes are below the review threshold. Amber means insufficient evidence. A dash means no reliable value or comparison.");
        description(details,"1% low uses the slowest 1% of captured frame times. Worst 1% is the lowest such reading across overlapping 1,000-frame windows. Windows never cross capture gaps.");
        description(details,"Review thresholds · Average FPS 3% · 1% low 5% · Worst 1% (10%) · power, FPS/W and energy per frame 5%.");
        description(details,"Repeat matched runs to confirm. These observations cannot prove that tuning caused the changes.");
    }

    private void analyzeComparison(SessionComparison comparison,SessionStatistics first,SessionStatistics second,
                                   boolean originals,MaterialButton button,LinearLayout output){
        SessionRecommendations.Identity identity=localIdentity();
        worker.execute(()->{
            try{
                List<KernelRecord> records=Collections.emptyList();
                if(originals&&comparison.performanceComparable&&identity.matches(first.session.metadata)
                        &&identity.matches(second.session.metadata)&&first.thermal.peak<4&&second.thermal.peak<4){
                    records=guardedRootRead(()->RecordingProvider.loadComparison(getApplicationContext(),first,second),
                            Collections.emptyList());
                }
                String problem=ComparisonAnalysis.blocker(first,second,comparison,identity,originals,records);
                ComparisonAnalysis learned=problem==null?ComparisonAnalysis.learn(getNoBackupFilesDir(),first,second,records):null;
                KernelRecord current=learned==null?KernelRecord.EMPTY:records.get(1);
                runOnUiThread(()->{
                    if(isFinishing()||isDestroyed()||!output.isAttachedToWindow())return;
                    output.removeAllViews();
                    if(learned==null){
                        description(output,problem);
                        if(originals&&comparison.performanceComparable&&first.thermal.peak<4&&second.thermal.peak<4){
                            button.setText("Retry analysis");button.setEnabled(true);
                        }else button.setVisibility(View.GONE);
                        return;
                    }
                    hasTrialHistory|=learned.saved;
                    button.setVisibility(View.GONE);
                    new RecommendationView(output,second,current,learned,appLabel(second.session.mainApp)).start();
                });
            }catch(RuntimeException failure){
                runOnUiThread(()->{
                    if(!output.isAttachedToWindow())return;
                    button.setText("Retry analysis");button.setEnabled(true);
                    output.removeAllViews();description(output,"Unable to read local trial evidence.");
                });
            }
        });
    }

    private void clearLearning(){
        showDialog(new MaterialAlertDialogBuilder(this).setTitle("Clear Advisor history?")
                .setMessage("Remove learned results for all apps? Recordings and profiles stay on this device.")
                .setNegativeButton("Cancel",null).setPositiveButton("Clear",(dialog,which)->{
                    begin("Clearing trial history…");
                    worker.execute(()->{
                        try{
                            TrialHistory.clear(getNoBackupFilesDir());
                            post(()->{hasTrialHistory=false;renderHistory();});
                        }catch(IOException|SecurityException e){
                            post(()->{renderHistory();showNotice("Could not clear history",Toast.LENGTH_SHORT);});
                        }
                    });
                }).create());
    }

    private LinearLayout comparisonDetails(LinearLayout card,String label){
        LinearLayout details=column();
        details.setVisibility(View.GONE);
        MaterialButton toggle=textAction(label,()->{});
        toggle.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        toggle.setPaddingRelative(0,0,0,0);
        toggle.setIconTint(ColorStateList.valueOf(color(R.color.hydra_muted)));
        toggle.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        toggle.setIconResource(R.drawable.ic_dropdown);
        toggle.setOnClickListener(v->{
            boolean open=details.getVisibility()!=View.VISIBLE;
            details.setVisibility(open?View.VISIBLE:View.GONE);
            toggle.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
            ViewCompat.setStateDescription(toggle,open?"Expanded":"Collapsed");
        });
        ViewCompat.setStateDescription(toggle,"Collapsed");
        card.addView(toggle,new LinearLayout.LayoutParams(-1,-2));
        card.addView(details);
        return details;
    }

    private void metric(LinearLayout card,Metric metric,double left,double right,double change,boolean pacing){
        tableRow(card,metric.label,ComparisonDisplay.value(left,metric.unit),ComparisonDisplay.value(right,metric.unit),
                ComparisonDisplay.change(change),metric.tone(change,pacing));
    }

    // All columns share weights. On small windows or with large text, move the label above the numbers.
    private void tableRow(LinearLayout card,String label,String left,String right,String change,Tone tone){
        boolean header=tone==null;
        if(!header)line(card);
        boolean four=change!=null;
        android.content.res.Configuration config=getResources().getConfiguration();
        boolean stack=config.screenWidthDp-56<(four?304:260)*config.fontScale;
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(8),0,dp(8));
        TextView key=text(label,header?12:13,header?R.color.hydra_muted:R.color.hydra_on_surface,!header);
        if(stack){
            row.setOrientation(LinearLayout.VERTICAL);
            if(!header)row.addView(key);
        }else row.addView(key,new LinearLayout.LayoutParams(0,-2,four?34:44));
        LinearLayout numbers=new LinearLayout(this);
        numbers.setGravity(Gravity.CENTER_VERTICAL);
        String[] cells=four?new String[]{left,right,change}:new String[]{left,right};
        for(int i=0;i<cells.length;i++){
            TextView value=text(cells[i],header?12:13,header?R.color.hydra_muted:R.color.hydra_on_surface,!header);
            value.setGravity(Gravity.END);
            value.setFontFeatureSettings("tnum");
            if(i==2&&!header)value.setTextColor(comparisonInk(tone));
            numbers.addView(value,new LinearLayout.LayoutParams(0,-2,1));
        }
        row.addView(numbers,stack?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,four?66:56));
        if(!header){
            String meaning=tone==Tone.BETTER?"better":tone==Tone.WORSE?"worse":
                    tone==Tone.UNCERTAIN?"insufficient evidence":"below threshold";
            row.setContentDescription(label+", baseline "+left+", tuned "+right+
                    (four?", change "+change+", "+meaning:""));
            ViewCompat.setScreenReaderFocusable(row,true);
        }
        card.addView(row);
    }

    private void showCpuWorkload(CpuWorkloadComparison c){
        LinearLayout card=comparisonCard("CPU workload",R.drawable.ic_nav_cpu,null);
        boolean incomplete=c.status==CpuWorkloadComparison.Status.INCONCLUSIVE;
        String label=incomplete?"Inconclusive":c.status==CpuWorkloadComparison.Status.ACTIVITY_REDISTRIBUTION
                ?"Possible workload shift":"No clear shift";
        TextView status=text(label,16,R.color.hydra_on_surface,true);
        status.setPadding(0,dp(6),0,0);
        if(incomplete)status.setTextColor(comparisonInk(Tone.UNCERTAIN));
        card.addView(status);
        if(incomplete)description(card,c.message);
        tableRow(card,"Metric","Baseline","Tuned",null,null);
        if(!incomplete)tableRow(card,"Core equivalents",ComparisonDisplay.value(c.baselineBusyCores,""),
                ComparisonDisplay.value(c.tunedBusyCores,""),null,Tone.NEUTRAL);
        tableRow(card,"Core coverage",percent(c.baselineCoverage),percent(c.tunedCoverage),null,Tone.NEUTRAL);
        if(incomplete)return;
        if(c.status==CpuWorkloadComparison.Status.ACTIVITY_REDISTRIBUTION)
            description(card,"Less active · "+coreLabels(c.lessActive)+"    More active · "+coreLabels(c.moreActive));
        LinearLayout details=comparisonDetails(card,"Per-core details");
        description(details,c.message);
        description(details,"Core equivalents show how many fully busy cores would match the total activity. Coverage counts intervals with readings for all cores. Activity share is each core’s portion of total CPU busy time.");
        for(CpuWorkloadComparison.CoreDelta core:c.cores){
            line(details);
            TextView heading=text(String.format(Locale.US,"CPU %d   ·   %+.1f pp share",core.id,core.shareDelta),
                    14,R.color.hydra_on_surface,true);
            heading.setPadding(0,dp(10),0,dp(4));
            details.addView(heading);
            TextView utilization=text("Utilization",12,R.color.hydra_muted,false);
            details.addView(utilization);
            utilizationBar(details,"Baseline",core.baseline.utilization,color(R.color.hydra_muted));
            utilizationBar(details,"Tuned",core.tuned.utilization,SignatureStyle.accent(this));
            workloadMetric(details,"Activity share",core.baseline.share,core.tuned.share,"%");
            workloadMetric(details,"Busy-weighted clock",core.baseline.busyClockMhz,core.tuned.busyClockMhz," MHz");
        }
        description(details,"System-wide CPU readings cannot identify migrated threads, core efficiency or CPU energy. Compare the same scene and settings.");
    }

    private void utilizationBar(LinearLayout parent,String label,double utilization,int ink){
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(3),0,dp(3));
        row.addView(text(label,12,R.color.hydra_muted,false),new LinearLayout.LayoutParams(0,-2,3));
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(false);
        bar.setMax(1000);
        bar.setProgress((int)Math.round(utilization*10));
        bar.setProgressTintList(ColorStateList.valueOf(ink));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(color(R.color.hydra_outline)));
        bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(bar,new LinearLayout.LayoutParams(0,dp(10),5));
        TextView value=text(format(utilization,"%"),12,R.color.hydra_on_surface,true);
        value.setGravity(Gravity.END);
        row.addView(value,new LinearLayout.LayoutParams(0,-2,3));
        row.setContentDescription(label+" utilization "+value.getText());
        parent.addView(row);
    }
    private String coreLabels(List<Integer> ids){
        List<String> names=new ArrayList<>();for(int id:ids)names.add("C"+id);
        return String.join(", ",names);
    }
    private void workloadMetric(LinearLayout panel,String label,double first,double second,String unit){
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(5),0,dp(5));
        android.content.res.Configuration config=getResources().getConfiguration();
        boolean stack=config.screenWidthDp-56<310*config.fontScale;
        if(stack)row.setOrientation(LinearLayout.VERTICAL);
        TextView key=text(label,12,R.color.hydra_muted,false);
        row.addView(key,stack?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1f));
        TextView value=text(format(first,unit)+" → "+format(second,unit),12,R.color.hydra_on_surface,true);
        value.setGravity(stack?Gravity.START:Gravity.END);
        row.addView(value,new LinearLayout.LayoutParams(-2,-2));
        panel.addView(row);
    }
    private void pick(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(intent,IMPORT);}catch(android.content.ActivityNotFoundException e){showNotice("No document picker available", Toast.LENGTH_LONG);}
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
        importJob=new ImportJob(this,uri);
        worker.execute(importJob);
    }
    // A provider may outlive the screen even after interruption. Only retain
    // application resources while copying and cancel provider calls on teardown.
    private static final class ImportJob implements Runnable{
        final java.lang.ref.WeakReference<AdvisorActivity> owner;
        final android.content.ContentResolver resolver;
        final ImportedSessionStore store;
        final Uri uri;
        final android.os.CancellationSignal signal=new android.os.CancellationSignal();
        volatile boolean cancelled;
        volatile InputStream active;
        ImportJob(AdvisorActivity activity,Uri uri){
            owner=new java.lang.ref.WeakReference<>(activity);
            resolver=activity.getApplicationContext().getContentResolver();
            store=activity.imports;this.uri=uri;
        }
        void cancel(){
            cancelled=true;
            owner.clear();
            new Thread(()->{
                try{signal.cancel();}catch(RuntimeException ignored){}
                InputStream in=active;
                if(in!=null)try{in.close();}catch(IOException|RuntimeException ignored){}
            },"HydraImportClose").start();
        }
        @Override public void run(){
            try{
                if(cancelled)return;
                String name="session.csv";
                try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null,signal)){
                    if(c!=null && c.moveToFirst()){
                        int nameIdx=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        int sizeIdx=c.getColumnIndex(OpenableColumns.SIZE);
                        if(nameIdx>=0 && !c.isNull(nameIdx))name=c.getString(nameIdx);
                        if(sizeIdx>=0 && !c.isNull(sizeIdx) && c.getLong(sizeIdx)>OnyxCsv.MAX_BYTES)throw new IOException("Session exceeds 20 MB");
                    }
                }
                if(cancelled)return;
                try(android.content.res.AssetFileDescriptor fd=resolver.openAssetFileDescriptor(uri,"r",signal)){
                    if(fd==null)throw new IOException("Unable to open selected file");
                    try(InputStream in=fd.createInputStream()){
                        active=in;
                        store.save(in,name,()->cancelled);
                    }finally{active=null;}
                }
                finish(null);
            }catch(Exception e){finish(message(e));}
        }
        private void finish(String error){
            AdvisorActivity activity=owner.get();
            if(activity==null||cancelled)return;
            activity.post(()->{
                if(cancelled||activity.importJob!=this)return;
                activity.importJob=null;
                if(error==null){
                    activity.selected=Filter.IMPORTED;
                    activity.showNotice("Session imported",Toast.LENGTH_SHORT);
                    activity.loadHistory();
                }else{
                    activity.renderHistory();activity.showError(error);
                }
            });
        }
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
                TrialContext context=TrialContext.read(getNoBackupFilesDir(),stats,record);
                post(()->renderPreview(name,source,stats,localEntry,record,context));
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private void foldDetails(String title,LinearLayout body){
        foldDetails(content,title,body,null);
    }
    private void foldDetails(LinearLayout parent,String title,LinearLayout body,Runnable fill){
        body.setVisibility(View.GONE);
        MaterialButton toggle=button(title,()->{});
        toggle.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        toggle.setIconResource(R.drawable.ic_dropdown);
        toggle.setOnClickListener(v->{
            boolean open=body.getVisibility()!=View.VISIBLE;
            if(open&&fill!=null&&body.getChildCount()==0)fill.run();
            body.setVisibility(open?View.VISIBLE:View.GONE);
            toggle.setIconResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
        });
        parent.addView(toggle);
        body.setPadding(dp(12),0,dp(12),dp(10));parent.addView(body);
    }
    private String appLabel(String packageName){
        if(packageName==null||packageName.isEmpty())return "";
        android.content.pm.PackageManager pm=getPackageManager();
        try{
            CharSequence label=pm.getApplicationLabel(pm.getApplicationInfo(packageName,0));
            if(label!=null&&!label.toString().trim().isEmpty())return label.toString().trim();
        }catch(android.content.pm.PackageManager.NameNotFoundException|SecurityException ignored){}
        return packageName;
    }
    private void renderPreview(String name,String source,SessionStatistics stats,ImportedSessionStore.Entry localEntry,KernelRecord record,TrialContext context){
        OnyxCsv.Summary s=stats.session;
        detail=true;content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout p=panel("Session overview");
        String appName=appLabel(s.mainApp);
        if(appName.isEmpty())description(p,"Recorded session");
        else p.addView(text(appName,20,R.color.hydra_on_surface,true));
        description(p,name+" · "+source+" · "+String.format(Locale.US,"%.1f min",s.durationSeconds/60));
        LinearLayout summary=new LinearLayout(this);summary.setGravity(Gravity.CENTER_VERTICAL);
        summaryMetric(summary,"Average FPS",s.averageFps,"");
        summaryMetric(summary,"Discharge",SessionRecommendations.canEvaluateDischarge(stats)?stats.averageDischargeWatts:Double.NaN," W");
        SessionStatistics.Metric batteryTemp=stats.metrics.get("Temperature (°C)");
        summaryMetric(summary,"Battery temp",batteryTemp==null?Double.NaN:batteryTemp.average,"°C");
        p.addView(summary);
        RecommendationView recommendations=new RecommendationView(panel("Recommendations"),stats,record,null,appName);
        recommendations.context=context;
        recommendations.start();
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
        stat(performance,"Worst 1% / 1,000 frames",stats.worstOnePercentLow," FPS");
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
        else for(String warning:stats.warnings)warningLine(quality,warning);
        description(quality,"Advisor suggestions are experimental. No kernel settings are changed.");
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
        final LinearLayout panel,result,objectives,thermalHeader,evidenceHost;
        final ComparisonAnalysis learning;
        TrialContext context=TrialContext.EMPTY;
        final String appName;
        final LinearLayout learnedResult;
        final int peakStatus;
        boolean optimize;
        RecordedCpuPlan recordedPlan;
        MaterialButton thermalToggle;
        final SessionStatistics stats;
        final SessionRecommendations.Identity identity=localIdentity();
        final RootController controller=((HydraApplication)getApplication()).rootController();
        final EnumSet<HardwareSnapshot.Page> pages=EnumSet.noneOf(HardwareSnapshot.Page.class);
        final MaterialButton[] choices=new MaterialButton[3];
        HardwareSnapshot checked;
        boolean checking;
        KernelRecord record;
        RecommendationView(LinearLayout panel,SessionStatistics stats,KernelRecord record,ComparisonAnalysis learning,String appName){
            this.learning=learning;this.appName=appName;
            this.record=record;
            this.panel=panel;this.stats=stats;
            objectives=new LinearLayout(AdvisorActivity.this);objectives.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(objectives,new LinearLayout.LayoutParams(-1,-2));
            peakStatus=stats.thermal.peak;
            thermalHeader=column();panel.addView(thermalHeader);
            learnedResult=learning==null?null:column();
            if(learnedResult!=null)panel.addView(learnedResult);
            result=column();panel.addView(result);
            // Reserve the position above Findings before asynchronous discovery.
            evidenceHost=column();
            (learning==null?content:panel).addView(evidenceHost);
            for(int i=0;i<choices.length;i++){
                final SessionRecommendations.Objective objective=SessionRecommendations.Objective.values()[i];
                pages.addAll(SessionRecommendations.pages(stats,identity,objective));
                pages.addAll(KernelTrials.pages(stats,identity,record,objective));
                MaterialButton choice=button(objective.label,()->{
                    if(checking)return;
                    optimize=false;advisorObjective=objective;update();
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
            if(thermalToggle!=null)thermalToggle.setEnabled(!value);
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
        void clearResults(){
            result.removeAllViews();
            evidenceHost.removeAllViews();
            recordedPlan=null;
        }
        void failure(String message){
            setChecking(false);checked=null;clearResults();
            unavailableResults(message);
            result.addView(button("Retry",this::update));
        }
        void thermalControls(){
            thermalHeader.removeAllViews();
            thermalToggle=null;
            if(advisorObjective==SessionRecommendations.Objective.PERFORMANCE
                    ||!stats.thermal.eligible(stats))return;
            thermalHeader.addView(text(optimize?"Thermal optimization":"High thermal pressure detected",14,R.color.hydra_on_surface,true));
            if(optimize){
                thermalToggle=textAction("Back to standard",this::toggleThermal);
            }else{
                double percent=100*stats.thermal.hot/stats.session.durationSeconds;
                description(thermalHeader,String.format(Locale.US,
                        "Moderate or Severe for %.0f%% of gameplay. A lower cap may reduce heat.",Math.floor(percent*10)/10));
                thermalToggle=button("Optimize for thermals",this::toggleThermal);
            }
            thermalHeader.addView(thermalToggle);
        }
        void toggleThermal(){
            if(checking)return;
            optimize=!optimize;
            update();
        }
        void update(){
            if(!alive()||checking)return;
            for(int i=0;i<choices.length;i++){
                boolean active=SessionRecommendations.Objective.values()[i]==advisorObjective;
                choices[i].setSelected(active);
                choices[i].setStrokeColor(ColorStateList.valueOf(active?SignatureStyle.accent(AdvisorActivity.this):color(R.color.hydra_outline)));
                choices[i].setStrokeWidth(active?dp(2):dp(1));
            }
            clearResults();
            thermalControls();
            if(learning!=null){
                learnedResult.removeAllViews();
                ComparisonAnalysis.Decision decision=learning.decide(advisorObjective,optimize);
                description(learnedResult,decision.summary);
                description(learnedResult,TrialContext.NOTICE);
                LinearLayout evidence=comparisonDetails(learnedResult,"Trial history");
                for(String note:decision.notes)description(evidence,note);
                description(evidence,"Only analyzed runs are stored locally. Compare the same scene and settings to verify the result.");
                if(hasTrialHistory)evidence.addView(textAction("Clear trial history",AdvisorActivity.this::clearLearning));
                if(peakStatus==3&&advisorObjective==SessionRecommendations.Objective.PERFORMANCE){
                    unavailableResults(ThermalEvidence.SEVERE);return;
                }
                if(!decision.proceed)return;
            }
            if(peakStatus>=4){unavailableResults(ThermalEvidence.COOL);return;}
            if(peakStatus==3&&!optimize){
                if(advisorObjective==SessionRecommendations.Objective.PERFORMANCE)unavailableResults(ThermalEvidence.SEVERE);
                else if(thermalToggle==null)unavailableResults("Severe thermal status. Improve cooling and record again.");
                return;
            }
            SessionRecommendations preliminary=SessionRecommendations.assess(stats,identity,null,advisorObjective,optimize);
            if(!optimize&&record.comparable()&&(record.pressure("memory")>=1||record.pressure("io")>=1)
                    &&(SessionRecommendations.has(stats,SessionFindings.Kind.FPS_VARIATION)
                    ||SessionRecommendations.has(stats,SessionFindings.Kind.FRAME_PACING)))
                warningLine(result,"Device-wide memory or storage stalls were recorded. Their timing is unknown. Keep swap and storage settings unchanged.");
            if(record.present()&&!record.comparable()){
                unavailableResults(record.summary());return;
            }
            if(stats.session.durationSeconds>=120){
                for(SessionFindings.Finding finding:stats.findings.findings){
                    if(finding.kind==SessionFindings.Kind.INSUFFICIENT_DATA){
                        unavailableResults(finding.detail);return;
                    }
                }
            }
            if(optimize){
                if(preliminary.status!=SessionRecommendations.Status.CHECK_HARDWARE){
                    unavailableResults(ThermalEvidence.FALLBACK);
                    showSection("Evidence and withheld changes",Arrays.asList(stats.thermal.details(stats),preliminary.message));
                    return;
                }
                if(pages.addAll(SessionRecommendations.pages(stats,identity,advisorObjective,true)))checked=null;
            }
            if(preliminary.status!=SessionRecommendations.Status.CHECK_HARDWARE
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
            if(!optimize)SchedulingAdvice.addPages(pages,stats);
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
            clearResults();
            recordedPlan=RecordedCpuPlan.assess(stats,identity,record,advisorObjective,checked,optimize,learning);
            if(recordedPlan!=null){
                if(recordedPlan.items.isEmpty()){
                    unavailableResults(optimize?ThermalEvidence.FALLBACK:"No further change passed the checks for this recording.");
                }else checklist(recordedPlan.items);
                showSection("Evidence and withheld changes",recordedPlan.notes);
                return;
            }
            if(learning!=null&&!learning.matchesLive(record)){
                unavailableResults("Restore the tuned configuration and reopen Compare before testing another step.");
                return;
            }
            AdvisorPlan plan=new AdvisorPlan(stats,identity,record,advisorObjective,checked,optimize,learning!=null);
            if(learning!=null){
                AdvisorPlan.Item next=learning.next(plan.items);
                if(next==null){
                    unavailableResults(optimize?ThermalEvidence.FALLBACK:"Keep the current settings. No further supported step stands out.");
                    List<String> reasons=new ArrayList<>(plan.retained);
                    reasons.addAll(plan.frequencies.skipped);
                    if(!plan.items.isEmpty())reasons.add("Remaining changes were tested already or lack matching recorded settings.");
                    else if(plan.frequencies.trials.isEmpty())reasons.add(plan.frequencies.message);
                    showSection("Withheld changes",reasons);
                }else{
                    description(result,"Test one change, then compare the new recording with this tuned run.");
                    checklist(Collections.singletonList(next));
                }
                return;
            }
            if(optimize){
                if(plan.items.isEmpty())unavailableResults(ThermalEvidence.FALLBACK);
                else checklist(plan.items);
                List<String> evidence=new ArrayList<>();
                evidence.add(stats.thermal.details(stats));
                if(plan.frequencies.trials.isEmpty())evidence.add(plan.frequencies.message);
                evidence.addAll(plan.frequencies.skipped);
                evidence.addAll(plan.retained);
                showSection("Evidence and withheld changes",evidence);
                return;
            }
            if(plan.items.isEmpty())unavailableResults(plan.retained.isEmpty()?plan.frequencies.message:
                    "Keep current settings. No combined change met the workload checks.");
            else checklist(plan.items);
            KernelReview review=new KernelReview(record,advisorObjective,plan.frequencies,plan.extra,plan.scheduling.clamp,checked);
            review.keep.addAll(plan.retained);
            List<String> notes=new ArrayList<>(plan.extra.notes);
            notes.addAll(plan.scheduling.checks);
            if(!SessionRecommendations.canEvaluateDischarge(stats))notes.add(SessionRecommendations.powerCaveat(stats));
            if(!review.keep.isEmpty()||!review.missing.isEmpty()||!notes.isEmpty()){
                LinearLayout details=column();
                foldDetails(evidenceHost,"Evidence and withheld changes",details,()->{
                    group(details,"Keep current",review.keep);
                    group(details,"Insufficient evidence",review.missing);
                    group(details,"Session notes",notes);
                });
            }
        }
        void unavailableResults(String message){
            android.util.Log.i("HydraAdvisor","No recommendation ("+advisorObjective.label+"): "+message);
            description(result,message);
        }
        void checklist(List<AdvisorPlan.Item> items){
            if(SessionRecommendations.has(stats,SessionFindings.Kind.FRAME_PACING))
                warningLine(result,"Uneven frame pacing. Retest after changes.");
            else if(SessionRecommendations.has(stats,SessionFindings.Kind.ISOLATED_HITCH))
                warningLine(result,"Brief stutters detected. Retest after changes.");
            if(optimize)description(result,"One step lower may reduce heat. Retest under the same conditions and restore limits if FPS or pacing worsens.");
            else if(peakStatus==2&&items.stream().anyMatch(i->i.limit!=null&&i.limit.direction==SessionRecommendations.Direction.RAISE)){
                result.addView(markWarning(text("Limited thermal headroom",14,R.color.hydra_on_surface,true)));
                description(result,"Higher clocks may increase heat and trigger earlier throttling, reducing sustained performance.");
            }
            List<AdvisorPlan.Item> selected=new ArrayList<>();
            List<CheckBox> boxes=new ArrayList<>();
            boolean hasHistoryNote=false;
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
                box.setButtonTintList(SignatureStyle.choiceTint(AdvisorActivity.this));
                String title=item.limited()?item.label+" · FPS only":item.optionalGpuCap()?item.label+" · Optional":item.label;
                box.setContentDescription(title+", "+item.transition());
                box.setChecked(!item.optionalGpuCap()&&!item.limited());boxes.add(box);
                row.addView(box,new LinearLayout.LayoutParams(dp(44),dp(52)));
                LinearLayout label=column();
                label.setPadding(0,dp(8),0,dp(8));
                label.addView(text(title,14,R.color.hydra_on_surface,true));
                label.addView(text(item.transition(),13,R.color.hydra_muted,false));
                String note=optimize?null:context.note(item.key,item.before,item.after,advisorObjective);
                if(note!=null){
                    hasHistoryNote=true;
                    label.addView(text(note,12,R.color.hydra_muted,false));
                    box.setContentDescription(title+", "+item.transition()+", "+note);
                }
                String constraint=controller.cpuConstraintWarning(checked,item.key,item.after);
                if(constraint!=null){
                    label.addView(markWarning(text(constraint,12,R.color.hydra_muted,false)));
                    box.setContentDescription(box.getContentDescription()+", "+constraint);
                }
                label.setOnClickListener(v->box.toggle());
                row.addView(label,new LinearLayout.LayoutParams(0,-2,1f));
                LinearLayout detail=column();detail.setVisibility(View.GONE);
                ImageButton info=headerIcon(R.drawable.ic_dropdown,"Details for "+item.label,()->{});
                info.setOnClickListener(v->{
                    boolean open=detail.getVisibility()!=View.VISIBLE;
                    if(open&&detail.getChildCount()==0)description(detail,item.details());
                    detail.setVisibility(open?View.VISIBLE:View.GONE);
                    info.setImageResource(open?R.drawable.ic_dropdown_up:R.drawable.ic_dropdown);
                });
                row.addView(info,new LinearLayout.LayoutParams(dp(48),dp(48)));
                result.addView(row);result.addView(detail);
            }
            if(items.size()==1)header.setVisibility(View.GONE);
            if(hasHistoryNote)description(result,TrialContext.NOTICE);
            MaterialButton save=button("Save to profile",()->chooseProfile(new ArrayList<>(selected),advisorObjective));
            MaterialButton apply=button("Apply to current settings",()->review(selected,advisorObjective,null,true,""));
            TextView hint=text("CPU limits changed. Restore the recorded limits to apply directly.",13,R.color.hydra_muted,false);
            hint.setPadding(0,dp(5),0,dp(5));
            result.addView(hint);result.addView(save);result.addView(apply);
            boolean[] editing={false};
            Runnable update=()->{
                if(editing[0])return;
                selected.clear();
                for(int i=0;i<boxes.size();i++)if(boxes.get(i).isChecked())selected.add(items.get(i));
                count.setText(selected.size()+" of "+items.size()+" selected");
                toggle.setText(selected.isEmpty()?"Select all":"Clear");
                boolean profileOnly=needsRecordedSettings(selected);
                hint.setVisibility(profileOnly?View.VISIBLE:View.GONE);
                save.setEnabled(!selected.isEmpty());
                apply.setVisibility(profileOnly?View.GONE:View.VISIBLE);
                apply.setEnabled(!selected.isEmpty()&&!profileOnly);
            };
            toggle.setOnClickListener(v->{
                boolean clear=!selected.isEmpty();
                editing[0]=true;
                for(CheckBox box:boxes)box.setChecked(!clear);
                editing[0]=false;update.run();
            });
            for(CheckBox box:boxes)box.setOnCheckedChangeListener((b,on)->update.run());
            update.run();
        }
        boolean needsRecordedSettings(List<AdvisorPlan.Item> selected){
            return recordedPlan!=null&&!selected.isEmpty()&&(learning!=null||recordedPlan.needsRecordedSettings(selected));
        }
        void showSection(String title,List<String> entries){
            if(entries.isEmpty())return;
            LinearLayout details=column();
            foldDetails(evidenceHost,title,details,()->fillSection(details,entries));
        }
        void group(LinearLayout details,String title,List<String> entries){
            if(entries.isEmpty())return;
            if(details.getChildCount()>0)line(details);
            details.addView(text(title,14,R.color.hydra_on_surface,true));
            fillSection(details,entries);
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
        void chooseProfile(List<AdvisorPlan.Item> trials,SessionRecommendations.Objective objective){
            if(checking||!alive()||trials.isEmpty())return;
            String device=Build.DEVICE+" | "+DeviceInfo.read().kernel;
            boolean profileOnly=needsRecordedSettings(trials);
            List<TuningProfile> compatible=new ArrayList<>();
            List<TuningProfile> saved;
            try{
                saved=new ProfileStore(AdvisorActivity.this).list();
                for(TuningProfile profile:saved)
                    if(device.equals(profile.device)&&(!profileOnly||recordedPlan.matches(profile)))compatible.add(profile);
            }catch(RuntimeException e){
                showNotice(message(e), Toast.LENGTH_LONG);return;
            }
            String suggested=AdvisorTrialProfile.suggestName(appName,saved);
            if(compatible.isEmpty()){
                review(trials,objective,null,false,suggested);
                return;
            }
            String[] labels=new String[compatible.size()+1];
            labels[0]="Create new profile";
            for(int i=0;i<compatible.size();i++)labels[i+1]="Update "+compatible.get(i).name;
            androidx.appcompat.app.AlertDialog chooser=new MaterialAlertDialogBuilder(AdvisorActivity.this)
                    .setTitle("Save to profile").setItems(labels,(dialog,index)->
                            review(trials,objective,index==0?null:compatible.get(index-1),false,suggested))
                    .setNegativeButton("Cancel",null).create();
            showDialog(chooser);
        }
        void review(List<AdvisorPlan.Item> trials,SessionRecommendations.Objective objective,TuningProfile existing,boolean applyNow,String suggested){
            if(checking||!alive()||trials.isEmpty()||trials.size()>TuningProfile.MAX_SETTINGS)return;
            final List<AdvisorPlan.Item> reviewed=Collections.unmodifiableList(new ArrayList<>(trials));
            LinearLayout body=column();body.setPadding(dp(20),dp(6),dp(20),dp(8));
            EditText name=ProfileDialogStyle.nameField(AdvisorActivity.this,"");
            String issue=AdvisorPlan.conflict(reviewed,existing);
            if(issue!=null){trackAlert(new MaterialAlertDialogBuilder(AdvisorActivity.this).setTitle("Profile conflict").setMessage(issue).setPositiveButton("OK",null).show());return;}
            if(learning!=null&&!applyNow&&recordedPlan==null)description(body,"This trial saves one change. Keep the other tuned settings in place when retesting.");
            if(applyNow){
                description(body,"Changes take effect immediately. No profile will be saved.");
            }else if(existing==null){
                name.setText(suggested);body.addView(name);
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
            if(existing==null&&needsRecordedSettings(reviewed)){
                List<String> retained=recordedPlan.retainedSettings(reviewed);
                if(!retained.isEmpty()){
                    line(body);
                    body.addView(text("Also included from the recording",13,R.color.hydra_on_surface,true));
                    description(body,String.join("\n",retained));
                }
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
            androidx.appcompat.app.AlertDialog dialog=builder.create();
            showDialog(dialog);
            body.requestFocus();
            if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    |android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
                String title=applyNow?"Advisor":existing==null?name.getText().toString().trim():existing.name;
                if(title.isEmpty()){name.setError("Enter a profile name");return;}
                submit(reviewed,objective,title,existing,dialog,saveStatus,applyNow);
            });
        }
        void actionError(androidx.appcompat.app.AlertDialog dialog,TextView status,String reason,boolean stale){
            setChecking(false);
            if(!alive()||!dialog.isShowing())return;
            android.util.Log.w("HydraAdvisor","Advisor action blocked: "+reason);
            status.setText(reason);
            dialog.setCancelable(true);
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(true);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(!stale);
            showNotice(reason, Toast.LENGTH_LONG);
        }
        void submit(List<AdvisorPlan.Item> reviewed,SessionRecommendations.Objective objective,String title,
                TuningProfile existing,androidx.appcompat.app.AlertDialog dialog,TextView status,boolean applyNow){
            if(!alive()||checking)return;
            String unavailable=blocker();
            if(unavailable!=null){actionError(dialog,status,unavailable,false);return;}
            EnumSet<HardwareSnapshot.Page> selectedPages=AdvisorPlan.pages(reviewed,existing);
            if(needsRecordedSettings(reviewed))
                for(String key:recordedPlan.recorded.keySet())selectedPages.add(TuningProfile.page(key));
            selectedPages.addAll(pages); // Regenerate the entire plan, including competing controls.
            setChecking(true);
            dialog.setCancelable(false);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setEnabled(false);
            status.setText("Checking settings…");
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
                    // An independent GPU change can also update the game profile
                    // when the phone has already restored different CPU limits.
                    if(needsRecordedSettings(reviewed)||(recordedPlan!=null&&recordedPlan.matches(existing))){
                        if(applyNow)throw new IllegalArgumentException("Restore recorded limits before applying directly.");
                        RecordedCpuPlan fresh=RecordedCpuPlan.assess(stats,identity,record,objective,snapshot,optimize,learning);
                        if(fresh==null)throw new IllegalArgumentException("Recorded CPU limits no longer match.");
                        TuningProfile base=existing==null?recordedPlan.baseline(title,device):existing;
                        profile=fresh.update(recordedPlan,reviewed,base,device,snapshot);
                    }else{
                        AdvisorPlan fresh=new AdvisorPlan(stats,identity,record,objective,snapshot,optimize,learning!=null);
                        if(learning!=null){
                            learning.validate(record,fresh,reviewed,objective,optimize);
                            if(existing!=null)for(Map.Entry<String,String> entry:existing.values.entrySet()){
                                if(!entry.getKey().equals(reviewed.get(0).key)
                                        &&!entry.getValue().equals(RootController.batchValue(snapshot,entry.getKey())))
                                    throw new IllegalArgumentException("This profile changes other settings. Save a separate trial instead.");
                            }
                        }
                        if(applyNow){
                            List<RootController.BatchItem> changes=fresh.applyChanges(reviewed,device,snapshot);
                            if(!getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)){
                                actionError(dialog,status,"Return to Advisor and try again.",false);return;
                            }
                            status.setText("Applying changes…");
                            if(!controller.runBatch(snapshot,changes,success->{
                                setChecking(false);
                                if(!alive())return;
                                dialog.dismiss();
                                renderHistory();
                                if(success)showNotice("Applied and verified", Toast.LENGTH_SHORT);
                                else {
                                    RootController.State outcome=controller.state().getValue();
                                    String reason=outcome==null?null:outcome.cpuNotice;
                                    trackAlert(new MaterialAlertDialogBuilder(AdvisorActivity.this)
                                            .setTitle("Could not verify all changes")
                                            .setMessage((reason==null?"":reason+"\n\n")+
                                                    "Some settings may have changed. Check Home and restore them if needed.")
                                            .setPositiveButton("OK",null).show());
                                }
                            }))actionError(dialog,status,"Settings changed. Refresh and try again.",true);
                            return;
                        }
                        profile=fresh.profile(reviewed,existing,title,device,snapshot);
                    }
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
                    showNotice((existing==null?"Profile saved":"Profile updated")+" · "+profile.values.size()+" settings", Toast.LENGTH_SHORT);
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
        trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Delete imported session?")
                .setMessage("Only this HYDRA copy will be deleted. ONYX and the original CSV remain untouched.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete",(d,w)->{
                    begin("Deleting imported session…");
                    worker.execute(()->{
                        try{imports.delete(entry);names.clear("import:"+entry.file.getName());post(()->loadHistory());}
                        catch(Exception e){post(()->{renderHistory();showError(message(e));});}
                    });
                }).show());
    }
    private void showError(String error){trackAlert(new MaterialAlertDialogBuilder(this).setTitle("Session unavailable").setMessage(error).setPositiveButton("OK",null).show());}
}
