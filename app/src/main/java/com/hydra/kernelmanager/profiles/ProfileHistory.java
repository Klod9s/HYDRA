// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;

/** Owned by the app process. The helper sends only bounded observation records. */
public final class ProfileHistory {
    private static SharedPreferences prefs(Context context){
        return context.getSharedPreferences("profile_checks_v1",Context.MODE_PRIVATE);
    }
    static synchronized void receive(Context context,String event){
        try{
            SharedPreferences store=prefs(context);
            String before=store.getString("checks","");
            String after=ProfileEvidence.append(before,System.currentTimeMillis(),event);
            if(!before.equals(after))store.edit().putString("checks",after).apply();
        }catch(RuntimeException ignored){/* A history failure must not interrupt restoration. */}
    }
    public static void record(Context context,TuningProfile profile,ProfileEvidence.Source source,
                              com.hydra.kernelmanager.hardware.HardwareSnapshot snapshot){
        try{
            receive(context,ProfileEvidence.event(profile,source,key->
                    com.hydra.kernelmanager.root.RootController.batchValue(snapshot,key)));
        }catch(RuntimeException ignored){}
    }
    public static String report(Context context,java.util.List<TuningProfile> profiles){
        return ProfileEvidence.report(prefs(context).getString("checks",""),profiles);
    }
    public static synchronized void clear(Context context){
        prefs(context).edit().putString("checks","").apply();
    }
}
