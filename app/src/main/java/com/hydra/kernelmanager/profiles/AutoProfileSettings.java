// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;

/** App-private restoration preferences; separate from profile and assignment records. */
public final class AutoProfileSettings {
    public static final int MAX_SECONDS=RestorationGrace.MAX_SECONDS;
    static final String APPLIED_TOAST="applied_toast";
    private AutoProfileSettings(){}
    public static boolean appliedToast(Context context){
        return false; // Legacy archive field; feature retired.
    }
    public static boolean saveAppliedToast(Context context,boolean enabled){
        if(RestoreGate.busy())return false;
        return preferences(context).edit().remove(APPLIED_TOAST).commit();
    }
    static SharedPreferences preferences(Context context){
        return context.getApplicationContext().getSharedPreferences("automatic_profile_settings_v1",Context.MODE_PRIVATE);
    }
    public static boolean enabled(Context context){
        try{return preferences(context).getBoolean("delay_enabled",true);}
        catch(ClassCastException e){return true;}
    }
    public static int seconds(Context context){
        try{
            int n=preferences(context).getInt("delay_seconds",RestorationGrace.DEFAULT_SECONDS);
            return n>=1 && n<=MAX_SECONDS?n:RestorationGrace.DEFAULT_SECONDS;
        }catch(ClassCastException e){return RestorationGrace.DEFAULT_SECONDS;}
    }
    public static int effectiveSeconds(Context context){return enabled(context)?seconds(context):0;}
    public static ProfilePriority priority(Context context,java.util.List<TuningProfile> profiles){
        boolean enabled=false;
        java.util.List<String> ids=java.util.Collections.emptyList();
        try{
            enabled=preferences(context).getBoolean("priority_enabled",false);
            ids=java.util.Arrays.asList(preferences(context).getString("priority_order","").split(","));
        }catch(ClassCastException ignored){}
        return new ProfilePriority(enabled,ProfilePriority.normalize(ids,profiles));
    }
    public static boolean savePriority(Context context,boolean enabled,java.util.List<String> order){
        if(RestoreGate.busy())return false;
        ProfilePriority p=new ProfilePriority(enabled,order);
        return preferences(context).edit().putBoolean("priority_enabled",p.enabled)
                .putString("priority_order",String.join(",",p.order)).commit();
    }
    /** Commit the priority and its activation delay as one coherent configuration. */
    public static boolean savePriorityAndDelay(Context context,boolean priorityEnabled,java.util.List<String> order,
            boolean delayEnabled,int seconds){
        if(RestoreGate.busy())return false;
        if(seconds<1||seconds>MAX_SECONDS)return false;
        ProfilePriority p=new ProfilePriority(priorityEnabled,order);
        return preferences(context).edit().putBoolean("priority_enabled",p.enabled)
                .putString("priority_order",String.join(",",p.order))
                .putBoolean("delay_enabled",delayEnabled).putInt("delay_seconds",seconds).commit();
    }
    public static boolean save(Context context,boolean enabled,int seconds){
        if(RestoreGate.busy())return false;
        if(seconds<1 || seconds>MAX_SECONDS)return false;
        return preferences(context).edit().putBoolean("delay_enabled",enabled).putInt("delay_seconds",seconds).commit();
    }
}
