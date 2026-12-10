// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.*;

/** Per-target bounded read-only settle window and at most one fresh replan/rewrite. */
final class PendingCpuVerification {
    private static final long[] READ_DELAYS={100,250,750};
    private final Map<String,String> targets=new LinkedHashMap<>();
    static final int MAX_PENDING_BATCHES=8;
    private int checks,acceptedBatches;
    private boolean rewriteUsed;
    boolean accept(Map<String,String> pending){
        if(pending.isEmpty() || acceptedBatches>=MAX_PENDING_BATCHES)return false;
        acceptedBatches++;targets.putAll(pending);checks=0;return true;
    }
    boolean waiting(){return !targets.isEmpty();}
    Set<String> keys(){return Collections.unmodifiableSet(targets.keySet());}
    String requested(String key){return targets.get(key);}
    void observed(String key,String value){if(Objects.equals(targets.get(key),value))targets.remove(key);}
    long nextDelay(){return checks<READ_DELAYS.length?READ_DELAYS[checks++]:-1;}
    boolean allowRewrite(){
        if(rewriteUsed)return false;
        rewriteUsed=true;targets.clear();checks=0;return true;
    }
    void reset(){targets.clear();checks=0;acceptedBatches=0;rewriteUsed=false;}
}
