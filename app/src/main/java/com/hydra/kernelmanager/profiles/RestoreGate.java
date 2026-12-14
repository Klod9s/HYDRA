// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** All preference edits and service starts enter on the main thread. Reserve
 * ownership there, before handing the immutable reviewed archives to a worker. */
public final class RestoreGate {
    private RestoreGate(){}
    private static final AtomicBoolean active=new AtomicBoolean();
    public static boolean busy(){return active.get();}

    interface Restore { void run() throws Exception; }

    static boolean start(Executor worker,Executor main,Restore restore,Consumer<Exception> done){
        if(!active.compareAndSet(false,true))return false;
        try{
            worker.execute(()->{
                Exception failure=null;
                try{restore.run();}
                catch(Exception ex){failure=ex;}
                final Exception result=failure;
                main.execute(()->{
                    active.set(false);
                    done.accept(result);
                });
            });
            return true;
        }catch(RuntimeException ex){
            active.set(false);
            throw ex;
        }
    }
}
