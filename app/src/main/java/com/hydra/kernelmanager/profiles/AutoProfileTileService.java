// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.widget.Toast;
import com.hydra.kernelmanager.R;
import java.lang.ref.WeakReference;

/** Like ONYX, reflect actual service ownership, not a persisted enabled bit.
 * The tile has no root session, foreground observer, or background polling.
 * All callbacks and service status changes run on the application main thread.
 */
public final class AutoProfileTileService extends TileService {
    private static WeakReference<AutoProfileTileService> listening=new WeakReference<>(null);
    private static boolean startPending,stopPending;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final Runnable START_TIMEOUT=()->{startPending=false;requestSync();};
    private static final Runnable STOP_TIMEOUT=()->{stopPending=false;requestSync();};
    private ProfileTileState lastState;
    static void startDelivered(){
        startPending=false;MAIN.removeCallbacks(START_TIMEOUT);
    }
    static void requestSync(){
        if(Looper.myLooper()!=Looper.getMainLooper()){MAIN.post(AutoProfileTileService::requestSync);return;}
        if(!AutoProfileService.isActive() || AutoProfileService.status().startsWith("Stopping")){
            stopPending=false;MAIN.removeCallbacks(STOP_TIMEOUT);
        }
        AutoProfileTileService tile=listening.get();
        if(tile!=null)tile.refresh(false);
    }
    @Override public void onTileAdded(){super.onTileAdded();refresh(true);}
    @Override public void onStartListening(){
        super.onStartListening();listening=new WeakReference<>(this);refresh(true);
    }
    @Override public void onStopListening(){clear();super.onStopListening();}
    @Override public void onDestroy(){clear();super.onDestroy();}
    private void clear(){if(listening.get()==this)listening.clear();}
    @Override public void onClick(){
        super.onClick();
        listening=new WeakReference<>(this);
        if(isLocked()){unlockAndRun(this::toggle);return;}
        toggle();
    }
    private void toggle(){
        if(startPending || stopPending || (AutoProfileService.isActive() &&
                AutoProfileService.status().startsWith("Stopping")))return;
        try{
            if(AutoProfileService.isActive()){
                stopPending=true;
                MAIN.postDelayed(STOP_TIMEOUT,8000);
                AutoProfileService.stop(this);
            }else{
                if(((com.hydra.kernelmanager.HydraApplication)getApplication()).rootController().exclusiveManualMode()){
                    Log.i("HydraExclusive","Quick Settings profile start blocked");
                    Toast.makeText(this,"HYDRA: release Exclusive manual control in Settings first",Toast.LENGTH_LONG).show();
                    return;
                }
                startPending=true;
                MAIN.postDelayed(START_TIMEOUT,8000);
                AutoProfileService.startFromTile(this);
            }
        }catch(RuntimeException e){
            startDelivered();stopPending=false;MAIN.removeCallbacks(STOP_TIMEOUT);
            Log.w("HydraProfiles","Quick Settings request failed",e);
            Toast.makeText(this,"HYDRA: could not toggle app profiles",Toast.LENGTH_SHORT).show();
        }
        refresh(false);
    }
    private void refresh(boolean force){
        ProfileTileState state=ProfileTileState.resolve(AutoProfileService.isActive(),
                startPending,stopPending,AutoProfileService.status());
        if(!force && state==lastState)return;
        try{
            Tile tile=getQsTile();
            if(tile==null)return;
            tile.setIcon(Icon.createWithResource(this,R.drawable.ic_hydra_tile));
            tile.setLabel(getString(R.string.hydra_profiles_tile));
            tile.setState(state==ProfileTileState.ON?Tile.STATE_ACTIVE:
                    state==ProfileTileState.OFF || state==ProfileTileState.ERROR?Tile.STATE_INACTIVE:Tile.STATE_UNAVAILABLE);
            if(Build.VERSION.SDK_INT>=29)tile.setSubtitle(state.label);
            tile.updateTile();lastState=state;
        }catch(RuntimeException ignored){lastState=null;}
    }
}
