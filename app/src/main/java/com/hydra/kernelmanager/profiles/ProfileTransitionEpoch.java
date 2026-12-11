// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

/** Single-writer generation, read by the root worker just before a write.
 * Comparing profile values alone misses A -> B -> A while work is in flight. */
final class ProfileTransitionEpoch {
    private volatile long generation;
    long capture(){return generation;}
    void invalidate(){generation++;}
    boolean current(long token){return token==generation;}
}
