// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

/** Private same-boot restart record. No boot receiver or independent root daemon. */
final class AutoProfileResume {
    private final SharedPreferences prefs;
    private final int boot;
    AutoProfileResume(Context context){
        prefs=context.getSharedPreferences("automatic_profile_resume_v1",Context.MODE_PRIVATE);
        boot=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
    }
    static final class Saved {
        final TuningProfile baseline;
        final int pid;
        final long ticks;
        Saved(TuningProfile baseline,int pid,long ticks){
            if(baseline==null || !"Normal".equals(baseline.name) || pid<=0 || ticks<0)
                throw new IllegalArgumentException("Invalid resume record");
            this.baseline=baseline;this.pid=pid;this.ticks=ticks;
        }
    }
    static boolean recoverOnTaskRemoved(boolean owned,boolean stopping,boolean closing){
        return !owned && !stopping && !closing;
    }
    String recoveryDiagnostic(String device){
        try{
            int savedBoot=prefs.getInt("boot",-1);
            if(boot<0)return "boot counter unavailable";
            if(!prefs.getBoolean("enabled",false))return "restart not authorized";
            if(savedBoot!=boot)return "boot counter changed";
            return load(device)!=null?"same-boot resume authorized":"invalid baseline or device mismatch";
        }catch(RuntimeException invalid){return "invalid restart record";}
    }
    static boolean authorized(boolean enabled,int savedBoot,int currentBoot){
        return enabled && currentBoot>=0 && currentBoot==savedBoot;
    }
    /** Saved paths and values cannot prove the identity of a scoped adapter across helpers. */
    static void requireRecoverable(TuningProfile baseline,AutoProfileConfig config){
        if(!compatible(baseline,config))
            throw new IllegalArgumentException("Recovery baseline does not match current settings");
        if(baseline.values.keySet().stream().anyMatch(TuningProfile::scopedKey))
            throw new IllegalArgumentException("Hardware identity cannot be recovered. Review current settings manually.");
    }
    static boolean compatible(TuningProfile baseline,AutoProfileConfig config){
        return baseline!=null && config!=null && !config.assignments.isEmpty() &&
                "Normal".equals(baseline.name) && baseline.device.equals(config.device) &&
                baseline.values.keySet().equals(AutoProfilePlan.assignedKeys(config.profiles,config.assignments,config.device));
    }
    Saved load(String device){
        if(!authorized(prefs.getBoolean("enabled",false),prefs.getInt("boot",-1),boot))return null;
        try{
            Saved record=new Saved(TuningProfile.decodeStored(prefs.getString("baseline",null)),
                    prefs.getInt("pid",-1),prefs.getLong("ticks",-1));
            return record.baseline.device.equals(device)?record:null;
        }catch(RuntimeException invalid){return null;}
    }
    boolean save(Saved record){
        // Unsupported boot counters must not authorize restarts across reboot.
        return prefs.edit().putInt("boot",boot).putBoolean("enabled",boot>=0)
                .putString("baseline",record.baseline.encodeStored())
                .putInt("pid",record.pid).putLong("ticks",record.ticks).commit();
    }
    boolean disable(){return prefs.edit().putBoolean("enabled",false).commit();}
}
