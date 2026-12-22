// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import com.hydra.kernelmanager.profiles.AppAssignments;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

/** Per-activity package lookups. Workers only receive the application context. */
final class AppPickerLoader {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final LruCache<String,Drawable.ConstantState> icons=new LruCache<>(64);
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,15,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),r->new Thread(r,"HydraAppPicker"));

    AppPickerLoader(){worker.allowCoreThreadTimeOut(true);}
    void close(){worker.shutdownNow();}

    Future<?> apps(Context context,BiConsumer<Map<String,String>,RuntimeException> result){
        return worker.submit(()->{
            Map<String,String> apps=new TreeMap<>();
            try{
                PackageManager pm=context.getPackageManager();
                Intent launcher=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                for(ResolveInfo entry:pm.queryIntentActivities(launcher,0)){
                    if(Thread.currentThread().isInterrupted())return;
                    if(entry.activityInfo==null)continue;
                    String pkg=entry.activityInfo.packageName;
                    if(context.getPackageName().equals(pkg) || !AppAssignments.validPackage(pkg))continue;
                    CharSequence title=entry.loadLabel(pm);
                    apps.put(pkg,title==null?pkg:title.toString());
                }
            }catch(RuntimeException error){
                main.post(()->{if(!worker.isShutdown())result.accept(null,error);});
                return;
            }
            main.post(()->{if(!worker.isShutdown())result.accept(apps,null);});
        });
    }

    Future<?> icon(Context context,String pkg,ImageView view){
        view.setTag(pkg);
        Drawable.ConstantState cached=icons.get(pkg);
        view.setImageDrawable(cached==null?null:cached.newDrawable(view.getResources()));
        if(cached!=null || worker.isShutdown())return null;
        WeakReference<ImageView> target=new WeakReference<>(view);
        worker.purge();
        return worker.submit(()->{
            PackageManager pm=context.getPackageManager();
            Drawable loaded;
            try{loaded=pm.getApplicationIcon(pkg);}
            catch(PackageManager.NameNotFoundException | SecurityException missing){
                loaded=pm.getDefaultActivityIcon();
            }
            if(loaded==null || worker.isShutdown())return;
            Drawable.ConstantState state=loaded.getConstantState();
            if(state!=null)icons.put(pkg,state);
            Drawable icon=loaded;
            main.post(()->{
                ImageView current=target.get();
                if(!worker.isShutdown() && current!=null && pkg.equals(current.getTag()))
                    current.setImageDrawable(icon);
            });
        });
    }
}
