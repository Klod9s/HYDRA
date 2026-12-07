// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.model;

import android.os.Build;

/** Non-privileged snapshot; no shell, polling or kernel writes. */
public final class DeviceInfo {
    public final String device;
    public final String android;
    public final String kernel;
    public final String architecture;

    private DeviceInfo(String device, String android, String kernel, String architecture) {
        this.device = device;
        this.android = android;
        this.kernel = kernel;
        this.architecture = architecture;
    }

    public static DeviceInfo read() {
        String[] abis = Build.SUPPORTED_ABIS;
        return new DeviceInfo(Build.MANUFACTURER + " " + Build.MODEL,
                Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
                System.getProperty("os.version", "Unavailable"),
                abis.length > 0 ? abis[0] : "Unavailable");
    }
}
