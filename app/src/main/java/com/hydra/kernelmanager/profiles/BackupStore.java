// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import com.hydra.kernelmanager.settings.Appearance;
import java.io.IOException;
import java.util.*;

/** App-private persistence. Only startup recovery runs before the UI is available. */
public final class BackupStore {
    private final Context app;
    private final SharedPreferences profiles,assignments,automatic,appearance;
    private final android.util.AtomicFile journal;
    public BackupStore(Context context){
        app=context.getApplicationContext();
        profiles=app.getSharedPreferences("tuning_profiles_v1",Context.MODE_PRIVATE);
        assignments=app.getSharedPreferences("app_profiles_v1",Context.MODE_PRIVATE);
        automatic=AutoProfileSettings.preferences(app);
        appearance=app.getSharedPreferences("hydra_appearance",Context.MODE_PRIVATE);
        journal=new android.util.AtomicFile(new java.io.File(app.getFilesDir(),"backup_restore_journal.v1"));
    }
    public boolean recoveryPending(){
        java.io.File file=journal.getBaseFile();
        return file.exists() || new java.io.File(file.getPath()+".bak").exists();
    }
    private void clearJournal()throws IOException{
        journal.delete();
        if(recoveryPending())throw new IOException("Could not clear restore journal");
    }
    private void beginJournal(BackupArchive previous)throws IOException{
        byte[] data=previous.encode();
        java.io.FileOutputStream out=journal.startWrite();
        try{
            out.write(data);out.flush();out.getFD().sync();
            journal.finishWrite(out);
        }catch(IOException|RuntimeException ex){journal.failWrite(out);throw ex;}
        // Verify the durable record before modifying any preference file.
        try(java.io.InputStream in=journal.openRead()){
            if(!Arrays.equals(data,BackupArchive.read(in).encode()))throw new IOException("Restore journal verification failed");
        }
    }
    /** On process restart, recover the old saved settings before automatic switching can start. */
    public void recoverInterruptedRestore()throws IOException{
        if(!recoveryPending())return;
        BackupArchive previous;
        try(java.io.InputStream in=journal.openRead()){previous=BackupArchive.read(in);}
        writeSettings(previous);
        clearJournal();
    }
    public BackupArchive capture(){
        ProfileStore.ReadResult read=new ProfileStore(app).read();
        if(read.unreadable!=0)throw new IllegalArgumentException("Unreadable profiles must be resolved before backup or restore");
        Map<String,String> links=new AppAssignments(app).list();
        if(links.size()!=assignments.getAll().size())throw new IllegalArgumentException("Invalid stored app assignments");
        return new BackupArchive(read.profiles,links,AutoProfileSettings.priority(app,read.profiles),
                AutoProfileSettings.enabled(app),AutoProfileSettings.seconds(app),Appearance.nightMode(app),Appearance.style(app),AutoProfileSettings.appliedToast(app));
    }
    // Lifecycle observers can reconnect after rotation. Never retain the reviewing Activity.
    private static final androidx.lifecycle.MutableLiveData<Boolean> restoring=
            new androidx.lifecycle.MutableLiveData<>(false);
    public static androidx.lifecycle.LiveData<Boolean> restoring(){return restoring;}

    // Main thread only. A style change may replace the observing Activity during delivery.
    private static String restoreNotice;
    public static String takeRestoreNotice(){
        String message=restoreNotice;
        restoreNotice=null;
        return message;
    }

    /** Called on the main thread. The journal, disk commits, rollback and read-back
     * stay in a single worker task. Other writers are gated until main-thread delivery. */
    public boolean restoreAsync(BackupArchive reviewedLocal,BackupArchive target){
        if(AutoProfileService.isActive())return false;
        android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
        boolean started=RestoreGate.start(task->new Thread(task,"HydraBackupRestore").start(),main::post,
                ()->restore(reviewedLocal,target),failure->{
                    if(failure!=null)android.util.Log.w("HydraBackup","Restore failed",failure);
                    String message=failure==null?"Backup restored. Automatic profiles remain off.":
                            failure.getMessage()==null?"Restore failed. Review the backup again.":failure.getMessage();
                    boolean inApp=restoring.hasActiveObservers() && Appearance.signatureSelected(app);
                    restoreNotice=inApp?message:null;
                    restoring.setValue(false);
                    if(!inApp)android.widget.Toast.makeText(app,message,android.widget.Toast.LENGTH_LONG).show();
                });
        if(started)restoring.setValue(true);
        return started;
    }

    private void restore(BackupArchive reviewedLocal,BackupArchive target)throws IOException{
        if(AutoProfileService.isActive())throw new IOException("Stop automatic profiles before restoring");
        target.validateChangesFrom(reviewedLocal);
        if(!Arrays.equals(reviewedLocal.encode(),capture().encode()))throw new IOException("Local settings changed. Review again.");
        List<SharedPreferences> stores=Arrays.asList(profiles,assignments,automatic,appearance);
        List<Map<String,?>> before=new ArrayList<>();
        for(SharedPreferences prefs:stores)before.add(new HashMap<>(prefs.getAll()));
        if(recoveryPending())throw new IOException("Interrupted restore must be recovered first");
        beginJournal(reviewedLocal);
        try{
            writeSettings(target);
            clearJournal();
        }catch(IOException|RuntimeException ex){
            boolean rolledBack=true;
            for(int i=0;i<stores.size();i++){
                try{rolledBack=restoreRaw(stores.get(i),before.get(i))&&rolledBack;}
                catch(RuntimeException failed){rolledBack=false;}
            }
            if(rolledBack){
                try{clearJournal();}catch(IOException failed){rolledBack=false;}
            }
            throw new IOException(rolledBack?"Restore failed; previous settings restored.":"Restore failed; recovery is pending. Restart HYDRA before enabling automatic profiles.",ex);
        }
    }
    private void writeSettings(BackupArchive target)throws IOException{
        SharedPreferences.Editor p=profiles.edit().clear();
        for(TuningProfile item:target.profiles)p.putString(item.id,item.encodeStored());
        require(p.commit());
        SharedPreferences.Editor a=assignments.edit().clear();
        for(Map.Entry<String,String> link:target.assignments.entrySet())a.putString(link.getKey(),link.getValue());
        require(a.commit());
        require(automatic.edit().putBoolean("priority_enabled",target.priority.enabled)
                .putString("priority_order",String.join(",",target.priority.order))
                .putBoolean("delay_enabled",target.delayEnabled).putInt("delay_seconds",target.delaySeconds)
                .remove(AutoProfileSettings.APPLIED_TOAST).commit());
        require(appearance.edit().putInt("night",target.nightMode).putString("style",target.style).commit());
        BackupArchive expected=target.appliedToast
                ? new BackupArchive(target.profiles,target.assignments,target.priority,
                        target.delayEnabled,target.delaySeconds,target.nightMode,target.style,false)
                : target;
        if(!Arrays.equals(expected.encode(),capture().encode()))throw new IOException("Restore verification failed");
    }
    private static void require(boolean ok)throws IOException{if(!ok)throw new IOException("Preference commit failed");}
    @SuppressWarnings("unchecked")
    private static boolean restoreRaw(SharedPreferences prefs,Map<String,?> values){
        SharedPreferences.Editor out=prefs.edit().clear();
        for(Map.Entry<String,?> entry:values.entrySet()){
            String key=entry.getKey();Object value=entry.getValue();
            if(value instanceof String)out.putString(key,(String)value);
            else if(value instanceof Boolean)out.putBoolean(key,(Boolean)value);
            else if(value instanceof Integer)out.putInt(key,(Integer)value);
            else if(value instanceof Long)out.putLong(key,(Long)value);
            else if(value instanceof Float)out.putFloat(key,(Float)value);
            else if(value instanceof Set)out.putStringSet(key,new HashSet<>((Set<String>)value));
            else throw new IllegalStateException("Unknown preference type");
        }
        return out.commit() && prefs.getAll().equals(values);
    }
}
