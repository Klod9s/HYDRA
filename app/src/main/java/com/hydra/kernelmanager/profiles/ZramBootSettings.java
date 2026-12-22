// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import com.hydra.kernelmanager.root.ZramSwap;

/** Separate local consent. No ZRAM commands or targets in transferable tuning profiles. */
public final class ZramBootSettings {
    // BootProfileService and manual controls share the app process. A marker
    // from another process lifetime can never refer to an active operation.
    private static final String PROCESS=java.util.UUID.randomUUID().toString();
    private final SharedPreferences prefs;
    private final BootProfileSettings boots;
    private String claimed;
    private int attempt=-1;

    public ZramBootSettings(Context context) {
        prefs=context.getSharedPreferences("zram_boot_v1",Context.MODE_PRIVATE);
        boots=new BootProfileSettings(context);
        if(changing() && !PROCESS.equals(prefs.getString("writer_process","")))
            disarm("Off · Previous ZRAM change was not verified");
    }
    public ZramSwap.Target selected() {
        String raw=prefs.getString("target","");
        String[] fields=raw.split(":",-1);
        if (fields.length!=3) return null;
        try { return new ZramSwap.Target(fields[0],Long.parseLong(fields[1]),fields[2]); }
        catch (IllegalArgumentException e) { return null; }
    }
    // Older installations armed a target by saving it, without a separate flag.
    public boolean restoreOnSave(){return prefs.getBoolean("enabled",true);}
    public boolean enabled(){return selected()!=null && restoreOnSave();}
    public boolean changing(){return prefs.contains("writing");}

    public boolean setEnabled(boolean enabled){
        if(selected()==null || changing())return false;
        SharedPreferences.Editor edit=prefs.edit().putBoolean("enabled",enabled).remove("attempt");
        if(enabled){
            int boot=boots.bootCount();
            if(boot<0 || !sameDevice())return false;
            edit.putInt("configured",boot);
        }
        return edit.putString("status",enabled?"Saved for next boot":"Off").commit();
    }
    private boolean sameDevice(){
        return Build.FINGERPRINT.equals(prefs.getString("rom","")) &&
                boots.device().equals(prefs.getString("device",""));
    }
    public String status() { return prefs.getString("status","Off"); }
    void status(String message) {
        prefs.edit().putString("status",message).apply();
        android.util.Log.i("HydraBoot","ZRAM · "+message);
    }
    /** Suspend an older target before a manual change, including a delayed boot claim.
     * The existing unfinished-write guard also covers process death during the change. */
    public boolean beginManual() {
        if (selected()==null) return true;
        if (changing()) return false;
        int boot=boots.bootCount();
        return boot>=0 && prefs.edit().putInt("configured",boot).putInt("writing",boot)
                .putString("writer_process",PROCESS).commit();
    }

    /** A rejected preflight leaves the last verified choice intact. */
    public boolean finishManual(ZramSwap.Target target,ZramSwap.Result result) {
        if (result!=null && result.success) {
            if (save(target)) return true;
            return disarm("Off · Could not save ZRAM for startup");
        }
        if (result!=null && result.attempted) return disarm("Off · "+result.detail);
        if (prefs.contains("writing") && !prefs.edit().remove("writing").remove("writer_process").commit())
            return disarm("Off · Could not restore the previous ZRAM setting");
        return true;
    }

    private boolean save(ZramSwap.Target target) {
        int boot=boots.bootCount();
        if (boot<0 || target==null) return false;
        boolean restore=restoreOnSave();
        return prefs.edit().clear().putBoolean("enabled",restore).putString("target",target.path+":"+target.mib+":"+target.algorithm)
                .putString("rom",Build.FINGERPRINT).putString("device",boots.device())
                .putInt("configured",boot).putString("status",restore?"Saved for next boot":"Off").commit();
    }
    private boolean disarm(String reason) {
        prefs.edit().clear().putBoolean("enabled",false).putString("status",reason).commit();
        android.util.Log.i("HydraBoot","ZRAM · "+reason);
        return false;
    }
    boolean pending() {
        int boot=boots.bootCount();
        if (selected()==null || boot<0) return false;
        if (BootProfileSettings.unfinished(prefs.getInt("writing",-1),boot))
            return disarm("Off · Previous ZRAM change was not verified");
        if (!sameDevice())
            return disarm("Off · Device or ROM changed");
        return enabled() && !changing() && BootProfileSettings.mayClaim(prefs.getInt("configured",-1),prefs.getInt("attempt",-1),boot);
    }
    ZramSwap.Target claim() {
        if (!pending()) return null;
        attempt=boots.bootCount();
        claimed=prefs.getString("target",null);
        if (attempt<0 || claimed==null || !prefs.edit().putInt("attempt",attempt)
                .putString("status","Waiting for startup").commit()) return null;
        return selected();
    }
    boolean authorized() {
        return enabled() && claimed!=null && claimed.equals(prefs.getString("target",null)) &&
                prefs.getInt("attempt",-1)==attempt && prefs.getInt("configured",-1)<attempt;
    }
    boolean begin() {
        return authorized() && prefs.edit().putInt("writing",attempt)
                .putString("writer_process",PROCESS).commit();
    }
    void complete(ZramSwap.Result result) {
        if (!authorized()) return;
        if (!result.success && result.attempted) {
            disarm("Off · "+result.detail);
            return;
        }
        if (!prefs.edit().remove("writing").remove("writer_process").commit()) {
            disarm("Off · Could not save verification");
            return;
        }
        status(result.detail);
    }
    void skipped(String reason) {
        if (authorized()) {
            prefs.edit().remove("writing").remove("writer_process").commit();
            status(reason);
        }
    }
}
