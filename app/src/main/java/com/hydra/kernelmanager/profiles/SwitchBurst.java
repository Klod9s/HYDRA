// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

/** Main looper only. Count changes of effective settings, never duplicate events. */
final class SwitchBurst {
    private long last=-1, until;
    void reset(){last=-1;until=0;}
    void changed(long now,boolean normal){
        // Normal restoration is never held up, even after a partial apply.
        until=!normal && last>=0 && now-last<500 ? now+250 : 0;
        last=now;
    }
    long remaining(long now){return Math.max(0,until-now);}
}
