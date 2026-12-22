// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Ordered selection: A is the baseline, B is the tuned session. */
final class AdvisorPins {
    private final List<String> keys=new ArrayList<>();
    boolean toggle(String key){
        if(keys.remove(key))return true;
        if(keys.size()==2)return false;
        keys.add(key);return true;
    }
    boolean contains(String key){return keys.contains(key);}
    int size(){return keys.size();}
    boolean canCompare(){return keys.size()==2;}
    void clear(){keys.clear();}
    void retain(Collection<String> available){keys.retainAll(available);}
    List<String> snapshot(){return new ArrayList<>(keys);}
    String badge(String key){
        int index=keys.indexOf(key);
        return index<0?null:index==0?"A":"B";
    }
}
