// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** One FIFO across service replacements. Never wait for this queue on the main thread. */
final class ProfileJournal {
    private static final ThreadPoolExecutor IO=new ThreadPoolExecutor(1,1,15,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),r->{
                Thread thread=new Thread(r,"HydraProfileJournal");
                thread.setDaemon(true);
                return thread;
            });
    static {IO.allowCoreThreadTimeOut(true);}

    static <T> Future<T> submit(Callable<T> task){return IO.submit(task);}
    static void execute(Runnable task){IO.execute(task);}

    // Accessed exclusively on IO. A repeated offer cannot override a failed write.
    private String committed;
    private boolean failed;
    boolean commit(String id,BooleanSupplier save){
        if(failed)return false;
        if(id.equals(committed))return true;
        failed=true;
        if(!save.getAsBoolean())return false;
        committed=id;
        failed=false;
        return true;
    }
}
