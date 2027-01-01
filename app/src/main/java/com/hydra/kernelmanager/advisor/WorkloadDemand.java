// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

/** Paired observations, not a calibrated model of CPU/GPU throughput. */
final class WorkloadDemand {
    private static final int MAX_MHZ=10000;
    // Grow only to observed demand. Keep exact per-MHz bins and double precision.
    private double[] seconds=new double[0];
    private int minBin=MAX_MHZ+1,maxBin=-1;
    private static final double MIN_BUSY_SECONDS=3;
    private final java.util.TreeMap<Integer,Double> busySeconds=new java.util.TreeMap<>();
    private double observed, busyClock;
    private static final class BusyInterval {
        final double end,clock;
        BusyInterval(double end,double clock){this.end=end;this.clock=clock;}
    }
    private final java.util.ArrayDeque<BusyInterval> minima=new java.util.ArrayDeque<>();
    private double busyStart,lastBusyEnd=Double.NaN,sustainedClock;

    /** Freeze demand at the first elevated sample without collecting every
     * interval twice. The sliding window is only needed for future writes. */
    WorkloadDemand snapshot(){
        WorkloadDemand copy=new WorkloadDemand();
        copy.seconds=java.util.Arrays.copyOf(seconds,maxBin+1);
        copy.minBin=minBin;copy.maxBin=maxBin;
        copy.observed=observed;copy.busyClock=busyClock;
        copy.busySeconds.putAll(busySeconds);
        copy.sustainedClock=sustainedClock;
        return copy;
    }

    // Only the regular GPU maximum may use this alternate histogram. Keep
    // the original upper-bound histogram for thermal trials and GPU floors.
    private WorkloadDemand burstDemand;
    private boolean consecutiveHigh;
    private double burstTime,slowestFps=Double.POSITIVE_INFINITY,longestFrame;
    void addGpu(double u0,double f0,double u1,double f1,double start,double end,double fps,double peakMs){
        double dt=end-start;
        if(!(dt>0&&dt<=2&&valid(u0,f0)&&valid(u1,f1)))return;
        // Use the Balanced utilization target for time weighting. Waiting
        // until 90% would count a 75% spike twice but a 95% spike once.
        boolean high0=u0>65,high1=u1>65;
        if(high0||high1){
            if(burstTime==0)burstDemand=snapshot();
            consecutiveHigh|=high0&&high1;
            burstTime+=high0&&high1?dt:dt*.5;
            slowestFps=Math.min(slowestFps,fps);
            longestFrame=Math.max(longestFrame,peakMs);
        }
        if(burstDemand!=null){
            // One isolated high sample contributes one period instead of two.
            if(high0!=high1){
                burstDemand.bin(u0*f0,dt*.5);
                burstDemand.bin(u1*f1,dt*.5);
            }else burstDemand.bin(Math.max(u0*f0,u1*f1),dt);
        }
        addTimed(u0,f0,u1,f1,start,end);
        if(sustainedClock>0)burstDemand=null;
    }
    WorkloadDemand gpuCapDemand(SessionStatistics stats,boolean battery){
        double reference=stats.findings.referenceFps;
        if(burstDemand==null||burstTime>=observed*(battery?.03:.01)-1e-9
                ||stats.gapRows>0||stats.unpairedSteps>0||stats.invalidIntervals>0||stats.longIntervals>0
                ||stats.frameLimitReached)return this;
        if(stats.frameCount==0){
            // FPS can hide individual hitches. Only isolated samples with a complete,
            // long, steady trace may qualify. Never rescue partial frame captures.
            SessionStatistics.Metric fps=stats.metrics.get("FPS");
            if(consecutiveHigh||busyClock<=0||observed<300||burstTime>=observed*(battery?.005:.0035)-1e-9
                    ||stats.session.invalidRows!=0||stats.preciseSamples!=stats.session.samples
                    ||stats.appFpsSamples!=stats.session.samples||stats.mixedApps||stats.mixedFpsSources
                    ||stats.pacingWarning||coverage(stats.session.durationSeconds)<.99
                    ||!(fps.coverage==1&&fps.min>=reference*.95&&fps.max<=reference*1.05
                    &&slowestFps>=reference*.98))return this;
        }else if(!Double.isFinite(stats.onePercentLow)
                ||!(slowestFps>=reference*.90&&longestFrame>0&&longestFrame*reference<=1500))return this;
        return burstDemand;
    }
    double percentileMhz(double fraction){return required(fraction,1,0);}
    double busyClockMhz(){return busyClock;}

    void addCpu(double u0,double f0,double u1,double f1,double start,double end){
        addTimed(u0,f0,u1,f1,start,end);
    }
    private void addTimed(double u0,double f0,double u1,double f1,double start,double end){
        double dt=end-start;
        add(u0,f0,u1,f1,dt);
        if(!(dt>0&&dt<=2&&valid(u0,f0)&&valid(u1,f1)&&u0>=90&&u1>=90)){
            lastBusyEnd=Double.NaN;
            minima.clear();
            return;
        }
        if(start!=lastBusyEnd){
            minima.clear();
            busyStart=start;
        }
        lastBusyEnd=end;
        // Sliding minimum over contiguous busy intervals. Protect only clocks
        // maintained throughout a full window, including when clocks ramp up.
        double clock=Math.min(f0,f1);
        while(!minima.isEmpty()&&minima.peekFirst().end<=end-MIN_BUSY_SECONDS+1e-9)minima.removeFirst();
        while(!minima.isEmpty()&&minima.peekLast().clock>=clock)minima.removeLast();
        minima.addLast(new BusyInterval(end,clock));
        if(end-busyStart>=MIN_BUSY_SECONDS-1e-9)
            sustainedClock=Math.max(sustainedClock,minima.peekFirst().clock);
    }

    void add(double u0,double f0,double u1,double f1,double dt){
        if(!(dt>0&&dt<=2&&valid(u0,f0)&&valid(u1,f1)))return;
        // Use the more demanding endpoint, rather than averaging away a burst.
        bin(Math.max(u0*f0,u1*f1),dt);
        if(u0>=90)recordBusy(f0,dt*.5);
        if(u1>=90)recordBusy(f1,dt*.5);
    }
    private void bin(double percentMhz,double dt){
        int bin=(int)Math.ceil(percentMhz/100);
        if(bin>=seconds.length){
            int size=Math.max(bin+1,Math.max(64,seconds.length*2));
            seconds=java.util.Arrays.copyOf(seconds,Math.min(size,MAX_MHZ+1));
        }
        seconds[bin]+=dt;observed+=dt;
        if(bin<minBin)minBin=bin;
        if(bin>maxBin)maxBin=bin;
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
    double requiredCpuCap(double percentile,double utilization,double busyShare){
        // Only valid paired time earns a burst allowance. Gaps cannot dilute it.
        double threshold=Math.max(MIN_BUSY_SECONDS,observed*busyShare);
        double total=0;
        for(java.util.Map.Entry<Integer,Double> bin:busySeconds.descendingMap().entrySet()){
            total+=bin.getValue();
            if(total>=threshold-1e-9)
                return required(percentile,utilization,Math.max(sustainedClock,bin.getKey()));
        }
        return required(percentile,utilization,sustainedClock);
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
