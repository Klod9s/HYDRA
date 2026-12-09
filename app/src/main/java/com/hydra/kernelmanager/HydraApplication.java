// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager;

import android.app.Application;
import com.hydra.kernelmanager.root.RootController;

/** One root owner for the UI and optional automatic switching service. */
public final class HydraApplication extends Application {
    private final RootController rootController=new RootController();
    public RootController rootController() { return rootController; }
}
