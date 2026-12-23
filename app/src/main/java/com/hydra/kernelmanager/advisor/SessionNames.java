// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;
import android.content.Context;
import android.content.SharedPreferences;

/** Local labels never modify recording contents or the companion provider. */
final class SessionNames {
    private final SharedPreferences prefs;
    SessionNames(Context context){prefs=context.getSharedPreferences("advisor_names_v1",Context.MODE_PRIVATE);}
    private static final java.util.regex.Pattern BREAKS=java.util.regex.Pattern.compile("[\\p{Cntrl}\\p{Zl}\\p{Zp}]");
    static String clean(String value){
        if(value==null || value.isEmpty())return "";
        String s=BREAKS.matcher(value).replaceAll(" ").trim();
        return s.length()>80?s.substring(0,80):s;
    }
    String title(String key,String source,String fallback){
        source=clean(source);
        try{
            String alias=clean(prefs.getString(key+".alias",""));
            String base=prefs.getString(key+".source","");
            if(!alias.isEmpty()&&source.equals(base))return alias;
            if(!alias.isEmpty()&&!source.equals(base))clear(key);
        }catch(ClassCastException ignored){}
        return source.isEmpty()?fallback:source;
    }
    boolean save(String key,String source,String name){
        String label=clean(name);
        if(label.isEmpty())return clear(key);
        return prefs.edit().putString(key+".alias",label).putString(key+".source",clean(source)).commit();
    }
    boolean clear(String key){return prefs.edit().remove(key+".alias").remove(key+".source").commit();}
}
