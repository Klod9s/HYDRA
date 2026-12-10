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
import android.os.Build;
import com.hydra.kernelmanager.settings.Appearance;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Offline analysis and explicitly requested, read-only local capability checks. */
public final class AdvisorActivity extends AppCompatActivity {
    private static final int IMPORT=941;
    private static final int PAGE=25;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private OnyxSessionSource onyx;
    private ImportedSessionStore imports;
    private LinearLayout content;
    private ScrollView scroll;
    private ImageButton importButton;
    private MaterialButton refreshButton;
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
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        boolean light=(getResources().getConfiguration().uiMode &
                android.content.res.Configuration.UI_MODE_NIGHT_MASK)!=android.content.res.Configuration.UI_MODE_NIGHT_YES;
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightStatusBars(light);
        WindowCompat.getInsetsController(getWindow(),getWindow().getDecorView()).setAppearanceLightNavigationBars(light);
        LinearLayout root=column();root.setBackgroundColor(color(R.color.hydra_surface));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8),dp(4),dp(12),dp(4));
        MaterialButton back=button("Back",()->{if(detail)renderHistory();else finish();});
        header.addView(back,new LinearLayout.LayoutParams(-2,-2));
        TextView title=text("Advisor",20,R.color.hydra_on_surface,true);
        title.setGravity(Gravity.CENTER);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        refreshButton=button("Refresh",()->load(true));header.addView(refreshButton);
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
    private MaterialButton button(String label,Runnable action){
        MaterialButton b=new MaterialButton(this,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setText(label);b.setAllCaps(false);b.setTextSize(13);b.setCornerRadius(dp(6));
        b.setTextColor(color(R.color.hydra_on_surface));b.setStrokeColor(ColorStateList.valueOf(color(R.color.hydra_outline)));
        b.setOnClickListener(v->{if(!busy)action.run();});return b;
    }
    private LinearLayout panel(String title){
        LinearLayout p=column();p.setPadding(dp(12),dp(12),dp(12),dp(12));
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(color(R.color.hydra_card));bg.setCornerRadius(dp(6));bg.setStroke(dp(1),color(R.color.hydra_outline));p.setBackground(bg);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(10);content.addView(p,lp);
        p.addView(text(title,16,R.color.hydra_on_surface,true));return p;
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
            case SIGNATURE_MISMATCH:return "ONYX and HYDRA use different signing keys";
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
        if(reset){offset=0;remote.clear();more=false;}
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
        detail=false;content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout intro=panel("Performance Advisor");
        description(intro,"Open an ONYX recording or import a session directly. Session analysis and recommendations will use the same data source.");
        LinearLayout shared=panel("ONYX history");description(shared,status());
        if(!error.isEmpty())description(shared,error);
        if(remote.isEmpty() && availability==OnyxSessionSource.Availability.AVAILABLE && error.isEmpty())description(shared,"No saved sessions.");
        for(OnyxSessionSource.Entry e:remote){
            sessionRow(shared,e.id,date(e.modifiedMs)+" · "+size(e.sizeBytes)+" · Read-only",()->openRemote(e));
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
            sessionRow(imported,e.label,date(e.file.lastModified())+" · "+size(e.file.length())+" · Imported",()->openLocal(e));
        }
    }
    private void sessionRow(LinearLayout parent,String title,String sub,Runnable open){
        line(parent);
        LinearLayout row=column();row.setPadding(dp(2),dp(10),dp(2),dp(10));
        TextView name=text(title,14,R.color.hydra_on_surface,true);name.setMaxLines(2);row.addView(name);
        row.addView(text(sub,12,R.color.hydra_muted,false));
        android.util.TypedValue selectable=new android.util.TypedValue();
        if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground,selectable,true))row.setBackgroundResource(selectable.resourceId);
        row.setFocusable(true);row.setOnClickListener(v->{if(!busy)open.run();});parent.addView(row);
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
    private void openRemote(OnyxSessionSource.Entry e){preview(e.id,"ONYX · Read-only",()->onyx.open(e),null);}
    private void openLocal(ImportedSessionStore.Entry e){preview(e.label,"Imported · HYDRA",()->imports.open(e),e);}
    private void preview(String name,String source,Opener opener,ImportedSessionStore.Entry localEntry){
        begin("Reading session…");
        worker.execute(()->{
            try(InputStream in=opener.open()){
                SessionStatistics stats=SessionStatistics.read(in);
                post(()->renderPreview(name,source,stats,localEntry));
            }catch(Exception e){post(()->{renderHistory();showError(message(e));});}
        });
    }
    private void renderPreview(String name,String source,SessionStatistics stats,ImportedSessionStore.Entry localEntry){
        OnyxCsv.Summary s=stats.session;
        detail=true;content.removeAllViews();scroll.scrollTo(0,0);
        LinearLayout p=panel("Session overview");description(p,source);description(p,name);
        for(String key:new String[]{"Device","Android","Mode","Meta SoC","Meta Kernel","Meta Build fingerprint"}){
            String value=s.metadata.get(key);if(value!=null && !value.isEmpty())description(p,key.replace("Meta ","")+": "+value);
        }
        if(!s.mainApp.isEmpty())description(p,"Most sampled app: "+s.mainApp);
        LinearLayout findings=panel("Findings");
        for(int i=0;i<stats.findings.findings.size();i++){
            SessionFindings.Finding finding=stats.findings.findings.get(i);
            if(i>0)line(findings);
            TextView title=text(finding.title,15,R.color.hydra_on_surface,true);
            title.setPadding(0,dp(8),0,0);findings.addView(title);
            description(findings,finding.detail);
        }
        description(findings,"Based on "+stats.findings.usableWindows+" usable analysis windows · "+
                percent(stats.findings.alignedCoverage)+" aligned gameplay coverage");
        renderRecommendationPanel(panel("Recommendations"),stats);
        LinearLayout readings=panel("Recorded data");
        description(readings,String.format(Locale.US,"Duration: %.1f min",s.durationSeconds/60));
        description(readings,"Samples: "+s.samples);
        description(readings,"Sample average FPS: "+(Double.isFinite(s.averageFps)?String.format(Locale.US,"%.1f (%d samples)",s.averageFps,s.fpsSamples):"Unavailable"));
        if(s.invalidRows>0)description(readings,"Skipped invalid rows: "+s.invalidRows);
        LinearLayout performance=panel("Performance");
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

        LinearLayout power=panel("Battery and efficiency");
        stat(power,"Average discharge (time-weighted)",stats.averageDischargeWatts," W");
        stat(power,"Measured discharge energy",stats.measuredEnergyWh," Wh");
        stat(power,"FPS per watt (matched intervals)",stats.fpsPerWatt," FPS/W");
        description(power,"Discharge coverage: "+percent(SessionStatistics.coverage(stats.dischargeSeconds,s.durationSeconds))+
                " · matched FPS and power: "+percent(SessionStatistics.coverage(stats.pairedSeconds,s.durationSeconds)));
        metric(power,"Battery level",stats.metrics.get("Battery (%)"),"%");

        LinearLayout hardware=panel("Hardware utilization");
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
        LinearLayout thermal=panel("Temperature");
        metric(thermal,"Battery",stats.metrics.get("Temperature (°C)")," °C");
        metric(thermal,"CPU",stats.metrics.get("CPU Temperature (°C)")," °C");
        metric(thermal,"GPU",stats.metrics.get("GPU Temperature (°C)")," °C");
        metric(thermal,"SoC sensor",stats.metrics.get("SoC sensor (°C)")," °C");
        metric(thermal,"SoC estimate",stats.metrics.get("SoC estimate (°C)")," °C");

        LinearLayout quality=panel("Data quality");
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
    private void renderRecommendationPanel(LinearLayout panel,SessionStatistics stats){
        SessionRecommendations.Identity identity=localIdentity();
        LinearLayout objectives=new LinearLayout(this);
        objectives.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(objectives,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout result=column();
        panel.addView(result);
        final SessionRecommendations.Objective[] selected={advisorObjective};
        final MaterialButton[] choices=new MaterialButton[SessionRecommendations.Objective.values().length];
        final MaterialButton check=button("Check local hardware",()->{});
        panel.addView(check);
        final boolean[] checking={false};
        Runnable update=()->{
            for(int i=0;i<choices.length;i++){
                boolean active=SessionRecommendations.Objective.values()[i]==selected[0];
                choices[i].setSelected(active);
                choices[i].setStrokeColor(ColorStateList.valueOf(color(active?R.color.hydra_on_surface:R.color.hydra_outline)));
                choices[i].setStrokeWidth(active?dp(2):dp(1));
                choices[i].setEnabled(!checking[0]);
            }
            result.removeAllViews();
            switch(selected[0]){
                case BATTERY:description(result,"Favor lower power use when the recording supports an efficiency trial.");break;
                case PERFORMANCE:description(result,"Favor higher FPS only when a measured limitation supports a trial.");break;
                default:description(result,"Consider either direction based on the recorded workload.");break;
            }
            SessionRecommendations initial=SessionRecommendations.assess(stats,identity,null,selected[0]);
            description(result,initial.message);
            check.setVisibility(initial.status==SessionRecommendations.Status.CHECK_HARDWARE?View.VISIBLE:View.GONE);
            check.setEnabled(!checking[0]);
        };
        String[] labels={"Battery","Balanced","Performance"};
        for(int i=0;i<choices.length;i++){
            final SessionRecommendations.Objective objective=SessionRecommendations.Objective.values()[i];
            MaterialButton choice=button(labels[i],()->{});
            choice.setTextSize(11);
            choice.setMinimumWidth(0);choice.setMinWidth(0);
            choice.setPadding(dp(2),0,dp(2),0);
            choice.setOnClickListener(v->{
                if(checking[0]||busy)return;
                selected[0]=objective;advisorObjective=objective;update.run();
            });
            choices[i]=choice;
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1f);
            if(i>0)lp.leftMargin=dp(4);
            objectives.addView(choice,lp);
        }
        update.run();
        check.setOnClickListener(v->{
            if(busy||checking[0])return;
            RootController controller=((HydraApplication)getApplication()).rootController();
            RootController.State current=controller.state().getValue();
            result.removeAllViews();
            if(controller.automaticMode()){
                description(result,"Stop automatic app profiles before checking current frequency limits.");
                return;
            }
            if(current==null||!current.connected){
                description(result,"Connect to root from HYDRA Home, then check again.");
                return;
            }
            if(current.busy){
                description(result,"HYDRA is performing a root operation. Try again once it finishes.");
                return;
            }
            final SessionRecommendations.Objective requested=selected[0];
            EnumSet<HardwareSnapshot.Page> pages=SessionRecommendations.pages(stats,identity,requested);
            if(pages.isEmpty()){update.run();return;}
            description(result,"Reading current supported frequency policies…");
            checking[0]=true;check.setEnabled(false);
            for(MaterialButton choice:choices)choice.setEnabled(false);
            boolean accepted=controller.prepareProfilePages(pages,snapshot->{
                if(isFinishing()||isDestroyed()||!detail||!panel.isAttachedToWindow())return;
                checking[0]=false;check.setEnabled(true);
                for(MaterialButton choice:choices)choice.setEnabled(true);
                result.removeAllViews();
                RootController.State latest=controller.state().getValue();
                if(snapshot==null||latest==null||!latest.connected||latest.busy
                        ||latest.snapshot!=snapshot||controller.automaticMode()){
                    description(result,"Fresh hardware data unavailable or settings changed. Check again.");
                    return;
                }
                for(HardwareSnapshot.Page page:pages)if(!snapshot.loaded(page)){
                    description(result,"Required hardware data unavailable. Check again.");return;
                }
                SessionRecommendations recommendation=SessionRecommendations.assess(stats,identity,snapshot,requested);
                description(result,recommendation.message);
                if(recommendation.trial!=null){
                    SessionRecommendations.Trial trial=recommendation.trial;
                    TextView title=text((trial.direction==SessionRecommendations.Direction.LOWER?
                            "Try a lower maximum · ":"Try a higher maximum · ")+trial.targetLabel,15,R.color.hydra_on_surface,true);
                    title.setPadding(0,dp(8),0,0);result.addView(title);
                    stat(result,"Current maximum",trial.mhz(trial.expected)," MHz");
                    stat(result,"Suggested maximum",trial.mhz(trial.requested)," MHz");
                    description(result,trial.confidence==SessionRecommendations.Confidence.STRONG_EVIDENCE?
                            "Evidence: strong measured headroom":"Evidence: moderate; controlled test required");
                    description(result,trial.reason);
                    description(result,trial.risk);
                    description(result,"Evidence strength is not a prediction of improvement. No kernel setting or profile has been changed.");
                }
            });
            if(!accepted){
                checking[0]=false;check.setEnabled(true);
                for(MaterialButton choice:choices)choice.setEnabled(true);
                result.removeAllViews();
                description(result,"Hardware check unavailable. Finish pending kernel edits or root operations first.");
            }
        });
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
                        try{imports.delete(entry);post(()->load(true));}
                        catch(Exception e){post(()->{renderHistory();showError(message(e));});}
                    });
                }).show();
    }
    private void showError(String error){new MaterialAlertDialogBuilder(this).setTitle("Session unavailable").setMessage(error).setPositiveButton("OK",null).show();}
}
