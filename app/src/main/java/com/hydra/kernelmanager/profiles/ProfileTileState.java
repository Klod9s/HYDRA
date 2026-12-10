// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

/** A pending request is not a running session. Errors remain retryable. */
enum ProfileTileState {
    OFF("Off"), STARTING("Starting…"), ON("On"), STOPPING("Stopping…"), ERROR("Error");
    final String label;
    ProfileTileState(String label){this.label=label;}
    static ProfileTileState resolve(boolean active,boolean startPending,boolean stopPending,String status){
        if(active && (stopPending || status.startsWith("Stopping")))return STOPPING;
        if(active)return ON;
        if(startPending)return STARTING;
        return status.startsWith("Error")?ERROR:OFF;
    }
}
