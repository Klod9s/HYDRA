// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

/** Main-thread manual reservation. No external kernel ownership is implied. */
final class ExclusiveManualControl {
    private boolean active;
    boolean active(){return active;}
    boolean set(boolean enabled,boolean connected,boolean busy,boolean automatic,boolean pending){
        if(busy)return false;
        if(enabled&&(!connected||automatic||pending))return false;
        active=enabled;
        return true;
    }
}
