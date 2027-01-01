// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

/** Main looper only. Count changes of effective settings, never duplicate events. */
final class SwitchBurst {
    private long last=-1, lastNormal=-1, normalWindow=-1, until;
    void reset(){last=lastNormal=normalWindow=-1;until=0;}
    void changed(long now,boolean normal){
        if(normal){
            // First exit is immediate. Merge repeated launcher bounces only.
            // Anchor the deadline so continuous toggling cannot keep sliding it.
            if(lastNormal<0 || now-lastNormal>=500 || now-normalWindow>=750){
                normalWindow=now;
                until=0;
            }else until=Math.min(now+200,normalWindow+750);
            lastNormal=now;
        }else until=last>=0 && now-last<500 ? now+250 : 0;
        last=now;
    }
    long remaining(long now){return Math.max(0,until-now);}
}
