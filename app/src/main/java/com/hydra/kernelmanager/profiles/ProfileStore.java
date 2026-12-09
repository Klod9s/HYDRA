// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;

/** App-private storage. Failed commits are surfaced; corrupt records are never applied. */
public final class ProfileStore {
    private final SharedPreferences prefs;
    public ProfileStore(Context context) {
        prefs=context.getApplicationContext().getSharedPreferences("tuning_profiles_v1",Context.MODE_PRIVATE);
    }
    public List<TuningProfile> list() {
        List<TuningProfile> out=new ArrayList<>();
        for (Map.Entry<String,?> e:prefs.getAll().entrySet()) {
            if (!(e.getValue() instanceof String)) throw new IllegalStateException("Invalid profile storage");
            TuningProfile p=TuningProfile.decode((String)e.getValue());
            if (!p.id.equals(e.getKey())) throw new IllegalStateException("Invalid profile ID");
            out.add(p);
        }
        if (out.size()>TuningProfile.MAX_PROFILES) throw new IllegalStateException("Too many profiles");
        out.sort(Comparator.comparing((TuningProfile p)->p.name,String.CASE_INSENSITIVE_ORDER).thenComparing(p->p.id));
        return Collections.unmodifiableList(out);
    }
    public boolean save(TuningProfile profile) {
        List<TuningProfile> all=list();
        boolean found=false;
        for (TuningProfile p:all) {
            if (p.id.equals(profile.id)) found=true;
            else if (p.name.equalsIgnoreCase(profile.name)) throw new IllegalArgumentException("Profile name already exists");
        }
        if (!found && all.size()>=TuningProfile.MAX_PROFILES) throw new IllegalArgumentException("Profile limit reached");
        return prefs.edit().putString(profile.id,profile.encode()).commit();
    }
    public boolean delete(TuningProfile profile) {
        if (profile==null || !prefs.contains(profile.id)) return false;
        return prefs.edit().remove(profile.id).commit();
    }
}
