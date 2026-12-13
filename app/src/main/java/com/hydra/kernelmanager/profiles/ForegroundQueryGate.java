// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

/** Single-flight foreground query scheduling. All calls under the helper's monitor.
 * Leading read is immediate after idle; trailing reads cover late task publication.
 * Continuous events cannot extend the trailing deadline indefinitely.
 */
final class ForegroundQueryGate {
    static final long QUIET_MS=60,MAX_BURST_MS=120,MIN_GAP_MS=50;
    private long first=-1,last=-1,finishedAt=-1;
    private boolean leading,running,safety;
    static final class Read {
        final boolean event,safety,leading;
        final long eventWaitMs;
        Read(boolean event,boolean safety,boolean leading,long eventWaitMs){
            this.event=event;this.safety=safety;this.leading=leading;this.eventWaitMs=eventWaitMs;
        }
    }
    // Access under the same monitor as event(). A new task event invalidates
    // queued packages, but a confirmed screen lock always restores normal.
    private String queuedPackage,lastDelivered;
    private long revision;

    long revision(){return revision;}

    boolean offer(String pkg,long observedRevision){
        if(!pkg.isEmpty() && observedRevision!=revision)return false;
        if(pkg.equals(queuedPackage))return false;
        queuedPackage=pkg.equals(lastDelivered)?null:pkg;
        return queuedPackage!=null;
    }

    String take(){
        String pkg=queuedPackage;
        queuedPackage=null;
        if(pkg!=null)lastDelivered=pkg;
        return pkg;
    }

    void event(long now){
        revision++;
        if(queuedPackage!=null && !queuedPackage.isEmpty())queuedPackage=null;
        if(first<0){
            first=now;
            leading=!running && (finishedAt<0 || now-finishedAt>=MIN_GAP_MS);
        }
        last=now;
    }
    void safety(){safety=true;}
    /** -1 means no wake is necessary; otherwise the earliest useful wake. */
    long delay(long now){
        if(running || (first<0&&!safety))return -1;
        long due=now;
        if(first>=0)due=leading?first:Math.min(last+QUIET_MS,first+MAX_BURST_MS);
        if(finishedAt>=0)due=Math.max(due,finishedAt+MIN_GAP_MS);
        return Math.max(0,due-now);
    }
    Read begin(long now){
        if(delay(now)!=0)return null;
        boolean event=first>=0,early=event&&leading;
        Read result=new Read(event,safety,early,event?Math.max(0,now-first):0);
        safety=false;running=true;
        if(early)leading=false;
        else if(event){first=-1;last=-1;leading=false;}
        return result;
    }
    void finish(long now){
        if(!running)throw new IllegalStateException("No foreground query running");
        running=false;finishedAt=now;
    }
}
