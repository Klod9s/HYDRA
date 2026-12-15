// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

/** System-wide recorded CPU activity, not per-thread migration or measured CPU energy. */
final class CpuWorkload {
    static final class Core {
        final double utilization,share,busyClockMhz;
        Core(double utilization,double share,double busyClockMhz){
            this.utilization=utilization;this.share=share;this.busyClockMhz=busyClockMhz;
        }
    }
    final Map<Integer,Core> cores;
    final double coverage,busyCores;
    CpuWorkload(Map<Integer,Core> cores,double coverage,double busyCores){
        this.cores=Collections.unmodifiableMap(new TreeMap<>(cores));
        this.coverage=coverage;this.busyCores=busyCores;
    }
    static CpuWorkload empty(){return new CpuWorkload(Collections.emptyMap(),0,Double.NaN);}

    static final class Collector {
        final int[] ids;
        final double[] busy,clockBusy,clockIntegral,clockTime;
        double seconds;
        Collector(int[] ids){
            this.ids=ids.clone();
            busy=new double[ids.length];clockBusy=new double[ids.length];
            clockIntegral=new double[ids.length];clockTime=new double[ids.length];
        }
        void accept(double[] previous,double[] current,double[] previousClock,double[] currentClock,double dt){
            if(ids.length==0||!(dt>0&&dt<=2))return;
            // All recorded cores must be observed on the same intervals. Missing
            // values are never treated as idle or given a separate denominator.
            for(int i=0;i<ids.length;i++){
                if(!Double.isFinite(previous[i])||!Double.isFinite(current[i]))return;
            }
            seconds+=dt;
            for(int i=0;i<ids.length;i++){
                double u0=previous[i]/100,u1=current[i]/100;
                double weight=(u0+u1)*.5*dt;
                busy[i]+=weight;
                double f0=previousClock[i],f1=currentClock[i];
                if(f0>0&&f0<=10000&&f1>0&&f1<=10000){
                    clockTime[i]+=dt;clockBusy[i]+=weight;
                    clockIntegral[i]+=(u0*f0+u1*f1)*.5*dt;
                }
            }
        }
        CpuWorkload finish(double duration){
            if(seconds<=0)return empty();
            double total=0;for(double b:busy)total+=b;
            Map<Integer,Core> cores=new TreeMap<>();
            for(int i=0;i<ids.length;i++){
                double clock=clockTime[i]/seconds>=.90&&busy[i]>0&&clockBusy[i]/busy[i]>=.90
                        &&clockBusy[i]>0?clockIntegral[i]/clockBusy[i]:Double.NaN;
                cores.put(ids[i],new Core(100*busy[i]/seconds,total>0?100*busy[i]/total:Double.NaN,clock));
            }
            return new CpuWorkload(cores,SessionStatistics.coverage(seconds,duration),total/seconds);
        }
    }
}
