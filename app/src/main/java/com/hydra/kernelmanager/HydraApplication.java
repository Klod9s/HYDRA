// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager;

import android.app.Application;
import com.hydra.kernelmanager.root.RootController;

/** One root owner for the UI and optional automatic switching service. */
public final class HydraApplication extends Application {
    private final RootController rootController=new RootController();
    @Override public void onCreate(){
        super.onCreate();
        rootController.configureManualDiscovery(getApplicationInfo().sourceDir);
        try{new com.hydra.kernelmanager.profiles.BackupStore(this).recoverInterruptedRestore();}
        catch(java.io.IOException|RuntimeException e){android.util.Log.e("HydraBackup","Interrupted restore recovery failed",e);}
    }
    public RootController rootController() { return rootController; }
}
