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
    public static final class ReadResult {
        public final List<TuningProfile> profiles;
        public final int unreadable;
        private ReadResult(List<TuningProfile> profiles,int unreadable) {
            this.profiles=Collections.unmodifiableList(profiles);
            this.unreadable=unreadable;
        }
    }
    public ReadResult read() {
        List<TuningProfile> out=new ArrayList<>();
        int unreadable=0;
        for (Map.Entry<String,?> e:prefs.getAll().entrySet()) {
            try {
                if (!(e.getValue() instanceof String)) throw new IllegalArgumentException("Invalid stored profile type");
                TuningProfile p=TuningProfile.decodeStored((String)e.getValue());
                if (!p.id.equals(e.getKey())) throw new IllegalArgumentException("Stored profile ID mismatch");
                out.add(p);
            } catch (IllegalArgumentException ex) {
                unreadable++;
                // No saved names, values or raw records in logcat.
                android.util.Log.w("HydraProfiles","Unreadable profile: "+ex.getClass().getSimpleName()+": "+ex.getMessage());
            }
        }
        out.sort(Comparator.comparing((TuningProfile p)->p.name,String.CASE_INSENSITIVE_ORDER).thenComparing(p->p.id));
        return new ReadResult(out,unreadable);
    }
    public List<TuningProfile> list() { return read().profiles; }

    public boolean save(TuningProfile profile) {
        if(RestoreGate.busy())return false;
        ProfileDraft.validatePairs(profile.values);
        List<TuningProfile> all=list();
        boolean found=false;
        for (TuningProfile p:all) {
            if (p.id.equals(profile.id)) found=true;
            else if (p.name.equalsIgnoreCase(profile.name)) throw new IllegalArgumentException("Profile name already exists");
        }
        if (!found && prefs.contains(profile.id)) throw new IllegalArgumentException("Unreadable profile already has this ID");
        if (!found && prefs.getAll().size()>=TuningProfile.MAX_PROFILES) throw new IllegalArgumentException("Profile limit reached");
        String encoded=profile.encodeStored();
        TuningProfile checked=TuningProfile.decodeStored(encoded);
        if (!profile.encode().equals(checked.encode())) throw new IllegalStateException("Profile encoding verification failed");
        if (!prefs.edit().putString(profile.id,encoded).commit()) return false;
        TuningProfile persisted=TuningProfile.decodeStored(prefs.getString(profile.id,null));
        if (!profile.encode().equals(persisted.encode())) throw new IllegalStateException("Profile save verification failed");
        return true;
    }
    public boolean delete(TuningProfile profile) {
        if(RestoreGate.busy())return false;
        if (profile==null || !prefs.contains(profile.id)) return false;
        return prefs.edit().remove(profile.id).commit();
    }
}
