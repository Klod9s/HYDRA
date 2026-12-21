// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;
import android.content.*;

/** Normal BOOT_COMPLETED only: credential-encrypted settings are never read at locked boot. */
public final class BootProfileReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent){
        if(intent==null||!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()))return;
        BootProfileSettings settings=new BootProfileSettings(context);
        ZramBootSettings zram=new ZramBootSettings(context);
        boolean applyProfile=settings.pending(), applyZram=zram.pending();
        if(!applyProfile&&!applyZram)return;
        if(context.getPackageManager().isSafeMode()){
            if(applyProfile)settings.status("Skipped: Android safe mode");
            if(applyZram)zram.status("Skipped: Android safe mode");
            return;
        }
        try{
            androidx.core.content.ContextCompat.startForegroundService(context,
                    new Intent(context,BootProfileService.class));
        }catch(RuntimeException ex){
            String reason="Skipped: boot service unavailable ("+ex.getClass().getSimpleName()+")";
            if(applyProfile)settings.status(reason);
            if(applyZram)zram.status(reason);
        }
    }
}
