// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

/** Paired observations, not a calibrated model of CPU/GPU throughput. */
final class WorkloadDemand {
    private static final int MAX_MHZ=10000;
    private final double[] seconds=new double[MAX_MHZ+1];
    private int minBin=MAX_MHZ+1,maxBin=-1;
    private static final double CPU_BUSY_SECONDS=3;
    private final java.util.TreeMap<Integer,Double> busySeconds=new java.util.TreeMap<>();
    private double observed, busyClock;
    void add(double u0,double f0,double u1,double f1,double dt){
        if(!(dt>0&&dt<=2&&valid(u0,f0)&&valid(u1,f1)))return;
        // Use the more demanding endpoint, rather than averaging away a burst.
        int bin=(int)Math.ceil(Math.max(u0*f0,u1*f1)/100);
        seconds[bin]+=dt;observed+=dt;
        if(bin<minBin)minBin=bin;
        if(bin>maxBin)maxBin=bin;
        // Only the CPU cap guard splits time between endpoints. The demand
        // percentile and joint exposure still count the full higher endpoint.
        if(u0>=90)recordBusy(f0,dt*.5);
        if(u1>=90)recordBusy(f1,dt*.5);
    }
    private void recordBusy(double mhz,double duration){
        busyClock=Math.max(busyClock,mhz);
        busySeconds.merge((int)Math.ceil(mhz),duration,Double::sum);
    }
    private static boolean valid(double u,double f){
        return u>=0&&u<=100&&f>0&&f<=MAX_MHZ;
    }
    double coverage(double duration){return SessionStatistics.coverage(observed,duration);}
    double shareAbove(double thresholdMhz){
        if(observed<=0||!Double.isFinite(thresholdMhz)||thresholdMhz<0)return 1;
        if(thresholdMhz>=MAX_MHZ)return 0;
        double total=0;
        for(int i=Math.max(minBin,(int)Math.floor(thresholdMhz)+1);i<=maxBin;i++)total+=seconds[i];
        return total/observed;
    }
    double required(double percentile,double utilization){
        return required(percentile,utilization,busyClock);
    }
    double requiredCpuCap(double percentile,double utilization){
        // Protect the highest MHz reached or exceeded for three cumulative
        // busy seconds. A single high clock cannot inherit time at lower clocks.
        double total=0;
        for(java.util.Map.Entry<Integer,Double> bin:busySeconds.descendingMap().entrySet()){
            total+=bin.getValue();
            if(total>=CPU_BUSY_SECONDS-1e-9)
                return required(percentile,utilization,bin.getKey());
        }
        return required(percentile,utilization,0);
    }
    private double required(double percentile,double utilization,double floorMhz){
        if(observed<=0||!(percentile>0&&percentile<=1&&utilization>0&&utilization<=1))return Double.NaN;
        double threshold=observed*percentile,total=0;
        for(int i=minBin;i<=maxBin;i++){
            total+=seconds[i];
            if(seconds[i]>0&&total>=threshold-1e-9)
                return Math.max(i/utilization,floorMhz);
        }
        return Double.NaN;
    }
    // Union bound: protect a shared policy even when different cores spike at different times.
    static double corePercentile(double policyPercentile,int cores){
        return 1-(1-policyPercentile)/Math.max(1,cores);
    }
}
