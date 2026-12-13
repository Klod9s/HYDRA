// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import android.content.*;

/** Normal BOOT_COMPLETED only: credential-encrypted settings are never read at locked boot. */
public final class BootProfileReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent){
        if(intent==null||!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()))return;
        BootProfileSettings settings=new BootProfileSettings(context);
        if(!settings.pending())return;
        if(context.getPackageManager().isSafeMode()){settings.status("Skipped: Android safe mode");return;}
        try{
            androidx.core.content.ContextCompat.startForegroundService(context,
                    new Intent(context,BootProfileService.class));
        }catch(RuntimeException ex){settings.status("Skipped: boot service unavailable ("+ex.getClass().getSimpleName()+")");}
    }
}
