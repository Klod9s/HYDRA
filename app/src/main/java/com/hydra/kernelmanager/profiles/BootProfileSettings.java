// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.model.DeviceInfo;
import com.hydra.kernelmanager.root.CoreEditState;

/** Local-only explicit consent, bound to a reviewed immutable profile and ROM. */
public final class BootProfileSettings {
    static final long PROFILE_DELAY_MS=60_000L;
    private static final long ZRAM_DELAY_MS=20_000L;
    static long remainingDelay(long start,long now,boolean zram){
        return Math.max(0,(zram?ZRAM_DELAY_MS:PROFILE_DELAY_MS)-(now-start));
    }
    void observe(SharedPreferences.OnSharedPreferenceChangeListener listener){
        prefs.registerOnSharedPreferenceChangeListener(listener);
    }
    void unobserve(SharedPreferences.OnSharedPreferenceChangeListener listener){
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
    }
    private static final String PREFS="boot_profile_v1";
    private static final String APPLYING="applying_boot";
    private final Context app;
    private volatile String claimedProfile;
    private volatile String claimedMask;
    public String coreMask(){return prefs.getString("core_mask","");}
    static boolean supportsMask(TuningProfile profile){
        for(HardwareSnapshot.Page page:profile.pages()){
            if(page==HardwareSnapshot.Page.CPU||page==HardwareSnapshot.Page.GOVERNOR
                    ||page==HardwareSnapshot.Page.CPUSET||page==HardwareSnapshot.Page.UCLAMP)return false;
        }
        return true;
    }
    public static String availableMask(TuningProfile profile,HardwareSnapshot snapshot,CoreEditState edits){
        if(snapshot==null || edits==null || !supportsMask(profile))return "";
        return edits.verifiedBootMask(snapshot);
    }
    private final SharedPreferences prefs;
    public BootProfileSettings(Context context){
        app=context.getApplicationContext();
        prefs=app.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
    }
    public static boolean eligible(TuningProfile profile){
        if(profile==null || !AutoProfilePlan.exclusions(profile,true).isEmpty())return false;
        for(String key:profile.values.keySet()){
            HardwareSnapshot.Page page=TuningProfile.page(key);
            // The automatic planner checks the live groups and policies after unlock.
            if(TuningProfile.manualOnlyKey(key)||!(page==HardwareSnapshot.Page.CPU
                    ||page==HardwareSnapshot.Page.GPU||page==HardwareSnapshot.Page.MEMORY
                    ||page==HardwareSnapshot.Page.STORAGE||page==HardwareSnapshot.Page.CPUSET
                    ||page==HardwareSnapshot.Page.EXTRAS||page==HardwareSnapshot.Page.UCLAMP||page==HardwareSnapshot.Page.GOVERNOR))return false;
        }
        try{ProfileDraft.validatePairs(profile.values);return true;}
        catch(IllegalArgumentException ex){return false;}
    }
    public static boolean mayClaim(int configuredBoot,int lastAttempt,int currentBoot){
        return configuredBoot>=0&&currentBoot>configuredBoot&&currentBoot>lastAttempt;
    }
    public int bootCount(){return Settings.Global.getInt(app.getContentResolver(),Settings.Global.BOOT_COUNT,-1);}
    public String device(){return Build.DEVICE+" | "+DeviceInfo.read().kernel;}
    public TuningProfile selected(){
        try{
            String raw=prefs.getString("profile",null);
            if(raw==null)return null;
            TuningProfile profile=TuningProfile.decodeStored(raw);
            return eligible(profile)?profile:null;
        }catch(RuntimeException ex){return null;}
    }
    /** Remember the UI choice independently of authorization to run at boot. */
    public TuningProfile preferred(){
        TuningProfile armed=selected();
        if(armed!=null)return armed;
        try{
            String raw=prefs.getString("preferred_profile",null);
            if(raw==null)return null;
            TuningProfile profile=TuningProfile.decodeStored(raw);
            return eligible(profile)&&device().equals(profile.device)?profile:null;
        }catch(RuntimeException ex){return null;}
    }
    public boolean remember(TuningProfile profile){
        if(enabled()||!eligible(profile)||!device().equals(profile.device))return false;
        return prefs.edit().putString("preferred_profile",profile.encodeStored()).commit();
    }
    public boolean enabled(){return selected()!=null;}
    public boolean compatible(TuningProfile profile){
        return eligible(profile)&&device().equals(profile.device)
                &&Build.FINGERPRINT.equals(prefs.getString("fingerprint",""));
    }
    public boolean enable(TuningProfile profile){return enable(profile,null,null);}
    public boolean enable(TuningProfile profile,HardwareSnapshot reviewed,CoreEditState edits){
        String mask=reviewed==null?"":availableMask(profile,reviewed,edits);
        if(reviewed!=null && mask.isEmpty())return false;
        int boot=bootCount();
        if(boot<0||!eligible(profile)||!device().equals(profile.device))return false;
        return prefs.edit().putString("core_mask",mask).putString("profile",profile.encodeStored())
                .putString("preferred_profile",profile.encodeStored())
                .putString("fingerprint",Build.FINGERPRINT).putInt("configured_boot",boot)
                .remove(APPLYING).putString("status","Armed for the next reboot").commit();
    }
    public boolean disable(){return disarm("Off");}
    private boolean disarm(String reason){
        TuningProfile armed=selected();
        SharedPreferences.Editor edit=prefs.edit().remove("core_mask").remove("profile").remove("fingerprint").remove("configured_boot")
                .remove(APPLYING).putString("status",reason);
        if(armed!=null)edit.putString("preferred_profile",armed.encodeStored());
        return edit.commit();
    }
    public String status(){return prefs.getString("status","Off");}
    void status(String text){prefs.edit().putString("status",text).apply();android.util.Log.i("HydraBoot",text);}
    // A service cannot survive a reboot. Check the exact stored consent on every
    // worker step, including revocation or re-arming the same profile this boot.
    boolean authorized(int boot){
        int configured=prefs.getInt("configured_boot",-1);
        return claimedProfile!=null && coreMask().equals(claimedMask) && configured>=0 && configured<boot
                && prefs.getInt("attempt",-1)==boot
                && claimedProfile.equals(prefs.getString("profile",null))
                && Build.FINGERPRINT.equals(prefs.getString("fingerprint",""));
    }
    boolean beginWrites(int boot){
        return authorized(boot) && prefs.edit().putInt(APPLYING,boot).commit();
    }
    boolean verified(int boot){
        if(!authorized(boot))return false;
        int applying=prefs.getInt(APPLYING,-1);
        return applying==-1 || (applying==boot && prefs.edit().remove(APPLYING).commit());
    }
    static boolean unfinished(int applying,int boot){
        return applying>=0 && boot>applying;
    }
    private boolean canStart(int boot){
        int applying=prefs.getInt(APPLYING,-1);
        if(unfinished(applying,boot)){
            disarm("Off · Previous boot write was not verified. Review the profile before enabling again.");
            return false;
        }
        return applying<0 && mayClaim(prefs.getInt("configured_boot",-1),prefs.getInt("attempt",-1),boot);
    }
    synchronized TuningProfile claim(){
        int boot=bootCount();
        if(!canStart(boot))return null;
        TuningProfile profile=selected();
        if(profile==null)return null;
        // Commit before any root operation, including interrupted or failed runs.
        if(!prefs.edit().putInt("attempt",boot).putString("status","Boot attempt started").commit())return null;
        if(!compatible(profile)){status("Skipped: device or ROM changed. Select profile again.");return null;}
        claimedMask=coreMask();
        if(!claimedMask.isEmpty()&&!supportsMask(profile)){status("Skipped: CPU mask conflicts with profile");return null;}
        claimedProfile=prefs.getString("profile",null);
        return profile;
    }
    boolean pending(){
        return enabled()&&canStart(bootCount());
    }
}
