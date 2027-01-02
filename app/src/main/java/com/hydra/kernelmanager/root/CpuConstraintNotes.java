// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;

/** Short-lived display evidence only. Never consulted by planning or write validation. */
final class CpuConstraintNotes {
    static final long WINDOW_MS=TimeUnit.MINUTES.toMillis(30);
    private final LinkedHashMap<String,Note> notes=new LinkedHashMap<>();

    private static final class Note {
        final long requested,observed,time;
        final String identity;
        Note(long requested,long observed,long time,String identity){
            this.requested=requested;this.observed=observed;this.time=time;this.identity=identity;
        }
    }

    private static String identity(HardwareSnapshot snapshot,String key){
        if(snapshot==null)return null;
        String path=key.substring(0,key.lastIndexOf('/'));
        for(HardwareSnapshot.Device d:snapshot.cpu)if(path.equals(d.path)){
            String driver=d.value("scaling_driver"),cores=d.value("related_cpus");
            if(driver.isEmpty() || cores.isEmpty() || "Unavailable".equals(driver) || "Unavailable".equals(cores))return null;
            return driver+"|"+cores+"|"+d.value("cpuinfo_min_freq")+"|"+d.value("cpuinfo_max_freq");
        }
        return null;
    }

    static String mhz(long khz){
        return java.math.BigDecimal.valueOf(khz,3).stripTrailingZeros().toPlainString()+" MHz";
    }

    synchronized String record(HardwareSnapshot fresh,String key,CpuLimitTransaction.Result result,long now){
        boolean min=key.endsWith("/scaling_min_freq");
        String other=key.substring(0,key.lastIndexOf('/')+1)+(min?"scaling_max_freq":"scaling_min_freq");
        String actual=RootController.batchValue(fresh,key);
        if(!RootController.verifiedUnchangedCpuConstraint(result,actual,RootController.batchValue(fresh,other))){
            Note previous=notes.get(key);
            if(previous!=null && Long.toString(previous.requested).equals(actual))notes.remove(key);
            return null;
        }
        String id=identity(fresh,key);
        if(id!=null){
            notes.remove(key);
            if(notes.size()>=32)notes.remove(notes.keySet().iterator().next());
            notes.put(key,new Note(result.requested,result.observed,now,id));
        }
        return "Device constraint detected. Requested "+mhz(result.requested)+", but the "
                +(min?"minimum":"maximum")+" stayed at "+mhz(result.observed)+". This may be temporary.";
    }

    synchronized String warning(HardwareSnapshot live,String key,String target,long now){
        Note note=notes.get(key);
        if(note==null)return null;
        if(now<note.time || now-note.time>=WINDOW_MS || !note.identity.equals(identity(live,key))
                || Long.toString(note.requested).equals(RootController.batchValue(live,key))){
            notes.remove(key);
            return null;
        }
        if(!Long.toString(note.requested).equals(target))return null;
        return "Stayed at "+mhz(note.observed)+" on a recent try. This may be temporary.";
    }
}
