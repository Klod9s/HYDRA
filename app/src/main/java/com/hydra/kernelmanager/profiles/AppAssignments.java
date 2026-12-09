// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;

/** One profile per launcher package. Assignments do not perform kernel writes. */
public final class AppAssignments {
    public static final int MAX_ASSIGNMENTS=128;
    private final SharedPreferences prefs;
    public AppAssignments(Context context) {
        prefs=context.getApplicationContext().getSharedPreferences("app_profiles_v1",Context.MODE_PRIVATE);
    }
    public static boolean validPackage(String name) {
        return name!=null && name.length()<=255 && name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    }
    public static boolean validId(String id) {
        return id!=null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
    public Map<String,String> list() {
        Map<String,String> out=new TreeMap<>();
        for (Map.Entry<String,?> entry:prefs.getAll().entrySet()) {
            if (validPackage(entry.getKey()) && entry.getValue() instanceof String
                    && validId((String)entry.getValue()))
                out.put(entry.getKey(),(String)entry.getValue());
        }
        return Collections.unmodifiableMap(out);
    }
    public boolean assign(String pkg,String id) {
        if (!validPackage(pkg) || !validId(id)) throw new IllegalArgumentException("Invalid app assignment");
        if (!prefs.contains(pkg) && prefs.getAll().size()>=MAX_ASSIGNMENTS)
            throw new IllegalArgumentException("App assignment limit reached");
        return prefs.edit().putString(pkg,id).commit();
    }
    public boolean remove(String pkg) {
        if (!validPackage(pkg)) return false;
        return prefs.edit().remove(pkg).commit();
    }
    public boolean removeProfile(String id) {
        if (!validId(id)) return false;
        SharedPreferences.Editor editor=prefs.edit();
        for (Map.Entry<String,String> entry:list().entrySet())
            if (id.equals(entry.getValue())) editor.remove(entry.getKey());
        return editor.commit();
    }
}
