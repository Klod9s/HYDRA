// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.PowerManager;

/** Incremental usage events, read off the main thread; no accessibility service or root dumps. */
final class ForegroundProbe {
    static final class Observation {
        final boolean available,locked;
        final String pkg;
        Observation(boolean available,boolean locked,String pkg) {
            this.available=available; this.locked=locked; this.pkg=pkg;
        }
    }
    private final Context context;
    private long cursor,lastEvent,started;
    private String foreground;

    ForegroundProbe(Context context,long requestedAt) {
        this.context=context.getApplicationContext();
        long now=System.currentTimeMillis();
        started=Math.min(now,Math.max(now-60000,requestedAt));
        cursor=started;
        lastEvent=started-1;
        // Automatic mode can only be enabled from HYDRA's visible activity.
        foreground=context.getPackageName();
    }

    static boolean hasAccess(Context context) {
        AppOpsManager ops=context.getSystemService(AppOpsManager.class);
        if (ops==null) return false;
        try {
            return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),context.getPackageName())==AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException e) { return false; }
    }

    Observation read() {
        if (!hasAccess(context)) return new Observation(false,false,null);
        PowerManager power=context.getSystemService(PowerManager.class);
        KeyguardManager keyguard=context.getSystemService(KeyguardManager.class);
        if (power==null || keyguard==null) return new Observation(false,false,null);
        if (!power.isInteractive() || keyguard.isKeyguardLocked())
            return new Observation(true,true,null);
        UsageStatsManager stats=context.getSystemService(UsageStatsManager.class);
        if (stats==null) return new Observation(false,false,null);
        long now=System.currentTimeMillis();
        if (now<cursor) {
            started=now; cursor=now; lastEvent=now-1; foreground=null;
        }
        // Two-second overlap tolerates events delivered slightly after their timestamp.
        long begin=Math.max(started,Math.max(now-60000,cursor-2000));
        try {
            UsageEvents events=stats.queryEvents(begin,now+1);
            if (events==null) return new Observation(false,false,null);
            UsageEvents.Event event=new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                String pkg=event.getPackageName();
                long time=event.getTimeStamp();
                int type=event.getEventType();
                if (pkg==null || time<lastEvent || (type!=1 && type!=2)) continue;
                // 1/2 are ACTIVITY_RESUMED/PAUSED (MOVE_TO_FOREGROUND/BACKGROUND on API 26-28).
                if (type==1) foreground=pkg;
                else if (pkg.equals(foreground)) foreground=null;
                lastEvent=time;
            }
            cursor=now;
            return new Observation(true,false,foreground);
        } catch (RuntimeException e) { return new Observation(false,false,null); }
    }
}
