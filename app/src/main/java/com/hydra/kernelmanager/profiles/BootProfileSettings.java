// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.model.DeviceInfo;

/** Local-only explicit consent, bound to a reviewed immutable profile and ROM. */
public final class BootProfileSettings {
    private static final String PREFS="boot_profile_v1";
    private final Context app;
    private final SharedPreferences prefs;
    public BootProfileSettings(Context context){
        app=context.getApplicationContext();
        prefs=app.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
    }
    public static boolean eligible(TuningProfile profile){
        if(profile==null)return false;
        for(String key:profile.values.keySet()){
            HardwareSnapshot.Page page=TuningProfile.page(key);
            // Avoid early-boot process masks, advanced tunables, vendor adapters
            // and anything not accepted by the existing typed profile planner.
            if(TuningProfile.manualOnlyKey(key)||!(page==HardwareSnapshot.Page.CPU
                    ||page==HardwareSnapshot.Page.GPU||page==HardwareSnapshot.Page.MEMORY
                    ||page==HardwareSnapshot.Page.STORAGE))return false;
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
    public boolean enable(TuningProfile profile){
        int boot=bootCount();
        if(boot<0||!eligible(profile)||!device().equals(profile.device))return false;
        return prefs.edit().putString("profile",profile.encodeStored())
                .putString("preferred_profile",profile.encodeStored())
                .putString("fingerprint",Build.FINGERPRINT).putInt("configured_boot",boot)
                .putString("status","Armed for the next reboot").commit();
    }
    public boolean disable(){
        TuningProfile armed=selected();
        SharedPreferences.Editor edit=prefs.edit().remove("profile").remove("fingerprint").remove("configured_boot")
                .putString("status","Off");
        if(armed!=null)edit.putString("preferred_profile",armed.encodeStored());
        return edit.commit();
    }
    public String status(){return prefs.getString("status","Off");}
    void status(String text){prefs.edit().putString("status",text).apply();android.util.Log.i("HydraBoot",text);}
    public boolean authorized(TuningProfile profile,int boot){
        TuningProfile saved=selected();
        return saved!=null&&profile!=null&&saved.encode().equals(profile.encode())
                &&compatible(profile)&&boot>=0&&boot==bootCount();
    }
    synchronized TuningProfile claim(){
        int boot=bootCount();TuningProfile profile=selected();
        if(!mayClaim(prefs.getInt("configured_boot",-1),prefs.getInt("attempt",-1),boot)||profile==null)return null;
        // Commit before any root operation, including interrupted or failed runs.
        if(!prefs.edit().putInt("attempt",boot).putString("status","Boot attempt started").commit())return null;
        if(!compatible(profile)){status("Skipped: device or ROM changed. Select profile again.");return null;}
        return profile;
    }
    boolean pending(){
        return enabled()&&mayClaim(prefs.getInt("configured_boot",-1),prefs.getInt("attempt",-1),bootCount());
    }
}
