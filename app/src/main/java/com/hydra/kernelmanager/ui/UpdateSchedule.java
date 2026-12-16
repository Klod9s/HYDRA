// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import java.util.concurrent.TimeUnit;

final class UpdateSchedule {
    private UpdateSchedule() {}

    static boolean due(boolean enabled, long now, long success, long attempt) {
        return enabled && elapsed(now, success, TimeUnit.HOURS.toMillis(6))
                && elapsed(now, attempt, TimeUnit.MINUTES.toMillis(15));
    }

    private static boolean elapsed(long now, long then, long interval) {
        return then <= 0 || now < then || now - then >= interval;
    }
}
