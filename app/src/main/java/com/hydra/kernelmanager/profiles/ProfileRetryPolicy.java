// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

/** A finite conflict budget, not periodic enforcement. Used only after a
 * CPU transaction returned a known unchanged result with intact read-back. */
final class ProfileRetryPolicy {
    private static final long[] DELAYS_MS={150,500,1200};
    private ProfileRetryPolicy(){}
    static long unchangedDelay(int alreadyRetried){
        return alreadyRetried>=0 && alreadyRetried<DELAYS_MS.length?DELAYS_MS[alreadyRetried]:-1;
    }
}
