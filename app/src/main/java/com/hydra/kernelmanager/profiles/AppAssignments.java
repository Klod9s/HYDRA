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
        if(RestoreGate.busy())return false;
        if (!validPackage(pkg) || !validId(id)) throw new IllegalArgumentException("Invalid app assignment");
        if (!prefs.contains(pkg) && prefs.getAll().size()>=MAX_ASSIGNMENTS)
            throw new IllegalArgumentException("App assignment limit reached");
        return prefs.edit().putString(pkg,id).commit();
    }
    /** Replace only the selected profile's membership, preserving other assignments. */
    public static Map<String,String> membership(Map<String,String> current,String id,Set<String> selected) {
        if (current==null || !validId(id) || selected==null || selected.size()>MAX_ASSIGNMENTS)
            throw new IllegalArgumentException("Invalid app selection");
        Map<String,String> next=new TreeMap<>(current);
        for (Map.Entry<String,String> entry:current.entrySet())
            if (id.equals(entry.getValue()) && !selected.contains(entry.getKey()))
                next.remove(entry.getKey());
        for (String pkg:selected) {
            if (!validPackage(pkg)) throw new IllegalArgumentException("Invalid app package");
            next.put(pkg,id);
        }
        if (next.size()>MAX_ASSIGNMENTS) throw new IllegalArgumentException("App assignment limit reached");
        return Collections.unmodifiableMap(next);
    }

    /** Single preferences commit; stale picker results cannot overwrite newer assignments. */
    public synchronized boolean replaceMembership(String id,Map<String,String> reviewed,Set<String> selected) {
        if(RestoreGate.busy())return false;
        Map<String,String> current=list();
        if (!current.equals(reviewed)) return false;
        Map<String,String> next=membership(current,id,selected);
        SharedPreferences.Editor editor=prefs.edit();
        for (String pkg:current.keySet()) if (!next.containsKey(pkg)) editor.remove(pkg);
        for (Map.Entry<String,String> entry:next.entrySet())
            if (!Objects.equals(current.get(entry.getKey()),entry.getValue()))
                editor.putString(entry.getKey(),entry.getValue());
        return editor.commit();
    }

    public boolean remove(String pkg) {
        if(RestoreGate.busy())return false;
        if (!validPackage(pkg)) return false;
        return prefs.edit().remove(pkg).commit();
    }
    public boolean removeProfile(String id) {
        if(RestoreGate.busy())return false;
        if (!validId(id)) return false;
        SharedPreferences.Editor editor=prefs.edit();
        for (Map.Entry<String,String> entry:list().entrySet())
            if (id.equals(entry.getValue())) editor.remove(entry.getKey());
        return editor.commit();
    }
}
