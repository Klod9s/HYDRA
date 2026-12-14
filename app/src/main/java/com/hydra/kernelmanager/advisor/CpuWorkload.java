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
        final String[] usageKeys,frequencyKeys;
        double seconds;
        Collector(int[] ids){
            this.ids=ids.clone();
            usageKeys=new String[ids.length];frequencyKeys=new String[ids.length];
            for(int i=0;i<ids.length;i++){
                usageKeys[i]="cpu "+ids[i]+" (%)";
                frequencyKeys[i]="cpu "+ids[i]+" frequency (mhz)";
            }
            busy=new double[ids.length];clockBusy=new double[ids.length];
            clockIntegral=new double[ids.length];clockTime=new double[ids.length];
        }
        void accept(OnyxCsv.Row a,OnyxCsv.Row b,double dt){
            if(ids.length==0||!(dt>0&&dt<=2))return;
            // All recorded cores must be observed on the same intervals. Missing
            // values are never treated as idle or given a separate denominator.
            for(String name:usageKeys){
                if(!Double.isFinite(a.percent(name))||!Double.isFinite(b.percent(name)))return;
            }
            seconds+=dt;
            for(int i=0;i<ids.length;i++){
                String name=usageKeys[i],freq=frequencyKeys[i];
                double u0=a.percent(name)/100,u1=b.percent(name)/100;
                double weight=(u0+u1)*.5*dt;
                busy[i]+=weight;
                double f0=a.number(freq),f1=b.number(freq);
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
