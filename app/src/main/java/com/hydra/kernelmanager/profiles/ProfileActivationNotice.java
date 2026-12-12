// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
final class ProfileActivationNotice {
    private TuningProfile previous;
    private boolean previousNormal;
    String verified(TuningProfile profile,boolean normal){
        boolean initial=previous==null;
        boolean same=!initial && normal==previousNormal &&
                (normal || previous.id.equals(profile.id)) &&
                AutoProfilePlan.sameValues(previous,profile);
        previous=profile;previousNormal=normal;
        return same || (initial&&normal)?null:profile.name;
    }
}
