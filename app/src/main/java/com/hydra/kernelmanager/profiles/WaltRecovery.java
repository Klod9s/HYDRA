// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

/** Main-looper state. Suppress a failed assignment only until the next app transition. */
final class WaltRecovery {
    private String failedPackage;
    static long retryDelay(int attempts){
        return attempts<2?ProfileRetryPolicy.unchangedDelay(attempts):-1;
    }
    boolean fallback(String pkg,TuningProfile failed,TuningProfile normal){
        if(pkg==null || failed.id.equals(normal.id) || AutoProfilePlan.sameValues(failed,normal))return false;
        failedPackage=pkg;
        return true;
    }
    TuningProfile resolve(String pkg,TuningProfile assigned,TuningProfile normal){
        if(failedPackage!=null && failedPackage.equals(pkg))return normal;
        reset();
        return assigned;
    }
    void reset(){failedPackage=null;}
}
