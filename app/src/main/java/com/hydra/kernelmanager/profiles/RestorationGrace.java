// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.io.IOException;

/** One deadline per excursion into unassigned apps. Main-looper confined. */
final class RestorationGrace {
    static final int DEFAULT_SECONDS=5,MAX_SECONDS=60;
    private long departedAt=-1;
    static boolean validSeconds(int seconds){return seconds>=0 && seconds<=MAX_SECONDS;}
    static String command(int seconds){
        if(!validSeconds(seconds))throw new IllegalArgumentException("Invalid restoration delay");
        return "DELAY "+seconds+"\n";
    }
    static int parseCommand(String line)throws IOException{
        if(line==null || !line.matches("DELAY (0|[1-9][0-9]?)"))throw new IOException("Invalid restoration delay");
        int seconds=Integer.parseInt(line.substring(6));
        if(!validSeconds(seconds))throw new IOException("Invalid restoration delay");
        return seconds;
    }
    boolean pending(){return departedAt>=0;}
    void cancel(){departedAt=-1;}
    long remaining(long now,int seconds,boolean retain){
        if(!retain || seconds==0){cancel();return 0;}
        if(!validSeconds(seconds))throw new IllegalArgumentException("Invalid restoration delay");
        if(!pending())departedAt=now;
        long remaining=seconds*1000L-Math.max(0,now-departedAt);
        if(remaining<=0){cancel();return 0;}
        return remaining;
    }
}
