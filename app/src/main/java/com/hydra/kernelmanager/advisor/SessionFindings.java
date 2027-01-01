// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

/** Conservative, time-aligned evidence rules. No device tuning or inferred FPS target. */
public final class SessionFindings {
    public enum Kind {
        INSUFFICIENT_DATA, STABLE_RELATIVE_FPS, FPS_VARIATION, GPU_PRESSURE, CPU_PRESSURE,
        GPU_HEADROOM, CPU_HEADROOM, CPU_EVIDENCE_LIMITED, THERMAL_PRESSURE, THERMAL_DEGRADATION, FRAME_PACING, ISOLATED_HITCH, PACING_RECOVERED, LIMITATION_UNCLEAR
    }
    public static final class Finding {
        public final Kind kind;
        public final String title, detail;
        Finding(Kind kind,String title,String detail){
            this.kind=kind;this.title=title;this.detail=detail;
        }
    }
    public final List<Finding> findings;
    public final double referenceFps,alignedCoverage;
    public final int usableWindows;
    public final Map<Integer,CoreEvidence> cores;
    public final double stableSeconds,slowSeconds;
    final Map<Integer,WorkloadDemand> cpuDemand;
    final WorkloadDemand gpuDemand;
    final CpuWorkload cpuWorkload;
    public static final class CoreEvidence {
        public final double stableLowCoverage,stableLowMeanMhz,slowBusyCoverage,slowBusyMeanMhz;
        CoreEvidence(double low,double lowMean,double busy,double busyMean){
            stableLowCoverage=low;stableLowMeanMhz=lowMean;slowBusyCoverage=busy;slowBusyMeanMhz=busyMean;
        }
    }
    public final double stableLowGpuFrequencyCoverage,stableLowGpuMeanMhz,slowBusyGpuFrequencyCoverage,slowBusyGpuMeanMhz;
    private SessionFindings(List<Finding> findings,double referenceFps,double alignedCoverage,int usableWindows){
        this(findings,referenceFps,alignedCoverage,usableWindows,0,Double.NaN,0,Double.NaN,Collections.emptyMap(),0,0,Collections.emptyMap(),new WorkloadDemand(),CpuWorkload.empty());
    }
    private SessionFindings(List<Finding> findings,double referenceFps,double alignedCoverage,int usableWindows,
            double stableCoverage,double stableMean,double slowCoverage,double slowMean,Map<Integer,CoreEvidence> cores,double stableSeconds,double slowSeconds,Map<Integer,WorkloadDemand> cpuDemand,WorkloadDemand gpuDemand,CpuWorkload cpuWorkload){
        this.findings=Collections.unmodifiableList(new ArrayList<>(findings));
        this.referenceFps=referenceFps;this.alignedCoverage=alignedCoverage;this.usableWindows=usableWindows;
        stableLowGpuFrequencyCoverage=stableCoverage;stableLowGpuMeanMhz=stableMean;
        slowBusyGpuFrequencyCoverage=slowCoverage;slowBusyGpuMeanMhz=slowMean;
        this.cores=Collections.unmodifiableMap(new TreeMap<>(cores));this.stableSeconds=stableSeconds;this.slowSeconds=slowSeconds;
        this.cpuDemand=Collections.unmodifiableMap(new TreeMap<>(cpuDemand));this.gpuDemand=gpuDemand;this.cpuWorkload=cpuWorkload;
    }
    private static final double WINDOW=10,MAX_STEP=2,MIN_WINDOW=8;
    private static final int MAX_WINDOWS=10000;
    private static final String[] SENSORS={"SoC Temperature (°C)","CPU Temperature (°C)","GPU Temperature (°C)"};

    private static final class Window {
        double gpuBusyFps,cpuBusyFps;
        double seconds,fps,gpuTime,gpuBusy,gpuLow,cpuTime,cpuBusyWithGpuHeadroom;
        double thermalTime,thermalSevere,thermalElevated,lowFreqTime,lowFreqSum,busyFreqTime,busyFreqSum;
        final double[] tempTime=new double[SENSORS.length],tempSum=new double[SENSORS.length];
        // Four primitive accumulators per recorded core, bounded by MAX_WINDOWS and 128 cores.
        double[] coreEvidence;
        double average(){return fps/seconds;}
    }

    /** One bounded accumulator per ten-second interval. No second CSV pass. */
    static final class Collector {
        final ThermalEvidence heat=new ThermalEvidence();
        final TreeMap<Integer,Window> windows=new TreeMap<>();
        OnyxCsv.Row previous;
        final Set<String> modes=new HashSet<>();
        final Map<Integer,WorkloadDemand> cpuDemand=new TreeMap<>();
        final WorkloadDemand gpuDemand=new WorkloadDemand();
        int[] cores;
        int[] usageColumns,frequencyColumns;
        double[] lastUsage,lastFrequency,usage,frequency;
        double[] lowClock,busyClock;
        final double[] temps=new double[SENSORS.length];
        CpuWorkload.Collector workload;
        double start=Double.NaN,aligned;
        boolean overflow;
        // Weight by actual sample duration. Each interval contributes at most
        // once, even across a ten-second boundary. Missing time earns no credit.
        private double[] steadyTime=new double[0],fpsTimeByBin=new double[0];
        private double steadyShare(double reference,double duration){
            double seconds=0;
            for(int i=(int)Math.ceil(reference*9-1e-8);i<steadyTime.length;i++)seconds+=steadyTime[i];
            return SessionStatistics.coverage(seconds,duration);
        }
        double previousPeakMs;
        void accept(OnyxCsv.Row r,double rowPeakMs,int frameCount){
            double priorPeakMs=previousPeakMs;
            previousPeakMs=rowPeakMs;
            if(!Double.isFinite(start)){
                start=r.seconds;
                ArrayList<Integer> ids=new ArrayList<>();
                for(int i=0;i<128;i++)if(r.hasColumn("CPU "+i+" (%)"))ids.add(i);
                cores=new int[ids.size()];for(int i=0;i<cores.length;i++)cores[i]=ids.get(i);
                usageColumns=new int[cores.length];frequencyColumns=new int[cores.length];
                lastUsage=new double[cores.length];lastFrequency=new double[cores.length];
                usage=new double[cores.length];frequency=new double[cores.length];
                lowClock=new double[cores.length];busyClock=new double[cores.length];
                for(int i=0;i<cores.length;i++){
                    usageColumns[i]=r.columnIndex("cpu "+cores[i]+" (%)");
                    frequencyColumns[i]=r.columnIndex("cpu "+cores[i]+" frequency (mhz)");
                }
                workload=new CpuWorkload.Collector(cores);
            }
            // Rotate on every row, including rejected intervals. Never bridge a gap.
            double[] swap=lastUsage;lastUsage=usage;usage=swap;
            swap=lastFrequency;lastFrequency=frequency;frequency=swap;
            for(int i=0;i<cores.length;i++){
                usage[i]=r.percent(usageColumns[i]);
                frequency[i]=r.number(frequencyColumns[i]);
            }
            double t1=thermal(r);
            heat.observe(t1,previous==null?0:previous.seconds-start,cpuDemand,gpuDemand);
            OnyxCsv.Row p=previous;previous=r;
            if(p==null||overflow)return;
            double dt=r.seconds-p.seconds;
            if(!r.preciseTime||!p.preciseTime||r.record!=p.record+1||dt<=0||dt>MAX_STEP
                    ||r.number("Frame Capture Gaps")>0||p.number("Frame Capture Gaps")>0)return;
            String app=r.text("App"),source=r.text("FPS Source");
            if(!knownApp(app)||!app.equals(p.text("App"))||!appSource(source)
                    ||!source.equalsIgnoreCase(p.text("FPS Source")))return;
            String mode=r.text("Access Mode"),previousMode=p.text("Access Mode");
            if(!mode.equalsIgnoreCase(previousMode))return;
            double f0=fps(p),f1=fps(r);
            if(!Double.isFinite(f0)||!Double.isFinite(f1))return;
            if(modes.size()<2)modes.add(mode.toLowerCase(Locale.ROOT));
            double g0=p.percent("GPU Load (%)"),g1=r.percent("GPU Load (%)");
            boolean gpu=Double.isFinite(g0)&&Double.isFinite(g1);
            boolean gpuBusy=gpu&&g0>=90&&g1>=90;
            boolean gpuLow=gpu&&g0<=60&&g1<=60;
            double q0=gpuFrequency(p),q1=gpuFrequency(r);
            boolean gpuFrequency=Double.isFinite(q0)&&Double.isFinite(q1);
            double t0=thermal(p);
            heat.interval(t0,t1,dt,(f0+f1)*.5);
            // An isolated reading spans two adjacent intervals. Check both for slow
            // frames and require enough captured frames for the elapsed time.
            if(frameCount<.8*f1*dt)previousPeakMs=0;
            // Count only well-covered samples free of long frames. FPS-only
            // recordings keep the existing conservative checks.
            int bin=(int)Math.floor(f1*10+1e-8);
            if(bin>=fpsTimeByBin.length){
                int size=Math.max(bin+1,fpsTimeByBin.length*2);
                fpsTimeByBin=Arrays.copyOf(fpsTimeByBin,size);
                steadyTime=Arrays.copyOf(steadyTime,size);
            }
            fpsTimeByBin[bin]+=dt;
            if(rowPeakMs>0 && rowPeakMs<50)steadyTime[bin]+=dt;
            double peak=previousPeakMs>0&&priorPeakMs>0?Math.max(priorPeakMs,rowPeakMs):Double.NaN;
            gpuDemand.addGpu(g0,q0,g1,q1,p.seconds,r.seconds,Math.min(f0,f1),peak);
            workload.accept(lastUsage,usage,lastFrequency,frequency,dt);
            boolean cpuValid=false,cpuBusy=false;
            Arrays.fill(lowClock,Double.NaN);Arrays.fill(busyClock,Double.NaN);
            for(int ci=0;ci<cores.length;ci++){
                int core=cores[ci];
                double c0=lastUsage[ci],c1=usage[ci];
                if(!Double.isFinite(c0)||!Double.isFinite(c1))continue;
                cpuValid=true;
                if(c0>=90&&c1>=90)cpuBusy=true;
                double qCpu0=lastFrequency[ci],qCpu1=frequency[ci];
                if(!(qCpu0>0&&qCpu0<=10000&&qCpu1>0&&qCpu1<=10000))continue;
                cpuDemand.computeIfAbsent(core,k->new WorkloadDemand()).addCpu(c0,qCpu0,c1,qCpu1,p.seconds,r.seconds);
                if(c0<=50&&c1<=50)lowClock[ci]=(qCpu0+qCpu1)*.5;
                if(c0>=90&&c1>=90&&gpu&&g0<=70&&g1<=70)busyClock[ci]=(qCpu0+qCpu1)*.5;
            }
            boolean thermal=Double.isFinite(t0)&&Double.isFinite(t1);
            for(int i=0;i<temps.length;i++){
                double a=temperature(p,i),b=temperature(r,i);
                temps[i]=Double.isFinite(a)&&Double.isFinite(b)?(a+b)*.5:Double.NaN;
            }
            // Split an adjacent observation at the window boundary; never bridge gaps.
            double at=p.seconds-start,end=r.seconds-start;
            if(at<0||end/WINDOW>=MAX_WINDOWS){overflow=true;return;}
            while(at<end){
                int index=(int)(at/WINDOW);
                double next=Math.min(end,(index+1)*WINDOW);
                if(next<=at){overflow=true;return;}
                double part=next-at;
                Window w=windows.computeIfAbsent(index,k->new Window());
                // Interpolate FPS over just the covered subinterval.
                double from=f0+(f1-f0)*(at-(p.seconds-start))/dt;
                double to=f0+(f1-f0)*(next-(p.seconds-start))/dt;
                double fpsTime=(from+to)*.5*part;
                w.seconds+=part;w.fps+=fpsTime;
                if(gpuBusy)w.gpuBusyFps+=fpsTime;
                if(cpuBusy&&gpu&&g0<=70&&g1<=70)w.cpuBusyFps+=fpsTime;
                if(w.coreEvidence==null)w.coreEvidence=new double[cores.length*4];
                for(int i=0;i<cores.length;i++){
                    int k=i*4;
                    if(Double.isFinite(lowClock[i])){w.coreEvidence[k]+=part;w.coreEvidence[k+1]+=lowClock[i]*part;}
                    if(Double.isFinite(busyClock[i])){w.coreEvidence[k+2]+=part;w.coreEvidence[k+3]+=busyClock[i]*part;}
                }
                if(gpu){w.gpuTime+=part;if(gpuBusy)w.gpuBusy+=part;if(gpuLow)w.gpuLow+=part;}
                if(gpuFrequency){
                    if(gpuLow){w.lowFreqTime+=part;w.lowFreqSum+=(q0+q1)*.5*part;}
                    if(gpuBusy){w.busyFreqTime+=part;w.busyFreqSum+=(q0+q1)*.5*part;}
                }
                if(cpuValid&&gpu){w.cpuTime+=part;if(cpuBusy&&g0<=70&&g1<=70)w.cpuBusyWithGpuHeadroom+=part;}
                if(thermal){
                    w.thermalTime+=part;
                    if(t0>=2&&t1>=2)w.thermalElevated+=part;
                    if(t0>=3&&t1>=3)w.thermalSevere+=part;
                }
                for(int i=0;i<temps.length;i++)if(Double.isFinite(temps[i])){
                    w.tempTime[i]+=part;w.tempSum[i]+=temps[i]*part;
                }
                aligned+=part;at=next;
            }
        }
        SessionFindings finish(SessionStatistics stats){
            List<Finding> out=new ArrayList<>();
            double coverage=SessionStatistics.coverage(aligned,stats.session.durationSeconds);
            List<Window> usable=new ArrayList<>();
            double usableSeconds=0;
            for(Window w:windows.values())if(w.seconds>=MIN_WINDOW){usable.add(w);usableSeconds+=w.seconds;}
            if(overflow||SessionStatistics.coverage(usableSeconds,stats.session.durationSeconds)<.70||stats.session.durationSeconds<60||stats.session.samples<30
                    ||stats.mixedApps||stats.mixedFpsSources||modes.size()>1||stats.dominantAppCoverage<.90
                    ||stats.appFpsSamples<stats.session.samples*.80||coverage<.80
                    ||stats.session.invalidRows>(stats.session.samples+stats.session.invalidRows)*.05
                    ||usable.size()<5){
                String reason;
                if(stats.mixedApps)reason="Multiple apps were recorded. Start recording once the game is in front and stop before switching apps.";
                else if(stats.mixedFpsSources)reason="The FPS source changed during recording. Wait for a steady FPS reading before starting another run.";
                else if(modes.size()>1)reason="The access mode changed. Use one ONYX access mode for the entire run.";
                else if(stats.appFpsSamples<stats.session.samples*.80)reason="Too few samples have app-specific FPS. Check the ONYX FPS source during gameplay.";
                else if(stats.session.durationSeconds<120)reason="Record at least two minutes of continuous gameplay for recommendations.";
                else reason="Not enough aligned gameplay data. Check the recording for gaps or missing timestamps.";
                out.add(new Finding(Kind.INSUFFICIENT_DATA,"Not enough comparable gameplay data",reason));
                return new SessionFindings(out,Double.NaN,coverage,usable.size());
            }
            // 90th percentile of usable window means: an observed reference, NOT a desired FPS cap.
            double[] means=new double[usable.size()];
            for(int i=0;i<means.length;i++)means[i]=usable.get(i).average();
            Arrays.sort(means);
            double reference=means[Math.max(0,(int)Math.ceil(means.length*.90)-1)];
            if(!Double.isFinite(reference)||reference<20){
                out.add(new Finding(Kind.INSUFFICIENT_DATA,"No reliable gameplay FPS reference",
                        "The recorded frame rate is too low to establish a useful relative performance reference."));
                return new SessionFindings(out,reference,coverage,usable.size());
            }
            double total=0,stable=0,slow=0,slowGpuTime=0,slowGpuBusy=0,slowCpuTime=0,slowCpuBusy=0,
                    stableGpuTime=0,stableGpuLow=0,severe=0,thermalTime=0,
                    stableFreqTime=0,stableFreqSum=0,slowFreqTime=0,slowFreqSum=0;
            double[] coreTotals=new double[cores.length*4];
            double dipSeconds=0;
            for(int i=0;i<fpsTimeByBin.length && i<=reference*8.5;i++)dipSeconds+=fpsTimeByBin[i];
            for(Window w:usable){
                total+=w.seconds;severe+=w.thermalSevere;thermalTime+=w.thermalTime;
                if(w.average()>=reference*.90){
                    stable+=w.seconds;stableGpuTime+=w.gpuTime;stableGpuLow+=w.gpuLow;
                    stableFreqTime+=w.lowFreqTime;stableFreqSum+=w.lowFreqSum;
                    for(int i=0;i<cores.length;i++){int k=i*4;coreTotals[k]+=w.coreEvidence[k];coreTotals[k+1]+=w.coreEvidence[k+1];}
                }
                if(w.average()<=reference*.85){
                    slow+=w.seconds;slowGpuTime+=w.gpuTime;slowCpuTime+=w.cpuTime;
                    // A fast, busy scene followed by an idle loading stall can share a
                    // ten-second window. Require lower FPS during the busy intervals.
                    if(w.gpuBusy>0&&w.gpuBusyFps<=w.gpuBusy*reference*.90){
                        slowGpuBusy+=w.gpuBusy;
                        slowFreqTime+=w.busyFreqTime;slowFreqSum+=w.busyFreqSum;
                    }
                    if(w.cpuBusyWithGpuHeadroom>0&&w.cpuBusyFps<=w.cpuBusyWithGpuHeadroom*reference*.90){
                        slowCpuBusy+=w.cpuBusyWithGpuHeadroom;
                        for(int i=0;i<cores.length;i++){int k=i*4;coreTotals[k+2]+=w.coreEvidence[k+2];coreTotals[k+3]+=w.coreEvidence[k+3];}
                    }
                }
            }
            if(stable/total>=.80){
                out.add(new Finding(Kind.STABLE_RELATIVE_FPS,"Mostly consistent FPS",
                        pct(stable/total)+" of analyzed time stayed within 10% of the observed upper FPS reference ("
                                +num(reference)+" FPS). This does not establish whether your desired FPS was reached."));
            }else if(slow>=20&&slow/total>=.15){
                out.add(new Finding(Kind.FPS_VARIATION,"Slower gameplay periods",
                        pct(slow/total)+" of analyzed time was at least 15% below the observed "
                                +num(reference)+" FPS reference. Scene changes and FPS limits can also cause this."));
            }
            boolean gpuPressure=slow>=20&&slowGpuTime/slow>=.80&&slowGpuBusy/slow>=.60;
            boolean cpuPressure=slow>=20&&slowCpuTime/slow>=.80&&slowCpuBusy/slow>=.60;
            if(gpuPressure)out.add(new Finding(Kind.GPU_PRESSURE,"Possible GPU limitation",
                    "During slower periods, GPU usage stayed near saturation (90% or higher) for "
                            +pct(slowGpuBusy/slow)+" of the time. This suggests GPU pressure, not proof of the cause."));
            if(cpuPressure)out.add(new Finding(Kind.CPU_PRESSURE,"Possible CPU limitation",
                    "During slower periods, at least one recorded CPU core repeatedly reached 90% usage while GPU usage was at most 70%. "
                            +"This suggests CPU pressure; it does not identify the game thread or rule out other causes."));
            boolean thermalPressure=thermalTime/total>=.80&&severe>=10&&severe/total>=.10;
            if(thermalPressure)out.add(new Finding(Kind.THERMAL_PRESSURE,"Thermal pressure reported",
                    "Android reported severe-or-higher thermal status for "+pct(severe/total)
                            +" of analyzed time. Avoid increasing performance limits without further testing."));
            boolean thermalDecline=thermalDecline(usable,out);
            // A long smooth recording can dilute even a severe stall in its overall 1% low.
            boolean measuredFrames=Double.isFinite(stats.onePercentLow)&&stats.frameCount>=1000
                    &&Double.isFinite(stats.averageFrameMs)&&stats.averageFrameMs>0;
            // Bad intervals weaken aggregate lows, but do not erase a separate measured stall.
            boolean poorLow=measuredFrames&&stats.longIntervals==0&&stats.invalidIntervals==0
                    &&(stats.gapRows==0||stats.persistentPacing)
                    &&stats.onePercentLow<.70*(1000/stats.averageFrameMs);
            boolean recovered=poorLow&&stats.pacingRecovered&&stable/total>=.80;
            double steady=steadyShare(reference,stats.session.durationSeconds);
            // Batches can vary in size. Assess total captured time here, but
            // keep per-interval evidence requirements for GPU burst trials.
            double captured=stats.frameCount*stats.averageFrameMs/1000;
            boolean mostlySmooth=measuredFrames&&captured>=.90*stats.session.durationSeconds&&steady>=.95-1e-9&&stats.session.durationSeconds>=120
                    && !stats.persistentPacing&&!stats.lateGapStall&&!poorLow
                    && stats.invalidIntervals==0&&stats.longIntervals==0
                    && !gpuPressure&&!cpuPressure&&!thermalPressure&&!thermalDecline;
            boolean caution=mostlySmooth&&(stats.severeLatePacing||dipSeconds>0||slow>0);
            boolean lateConcern=measuredFrames&&!mostlySmooth&&(stats.severeLatePacing||stats.lateGapStall);
            // Without corroborating frame intervals, allow brief dips up to
            // one percent of measured time. A whole slow window still matters.
            boolean unexplained=!mostlySmooth&&(slow>0||dipSeconds>aligned*.01+1e-9)&&!gpuPressure&&!cpuPressure&&!thermalPressure&&!thermalDecline;
            if(unexplained&&stable/total>=.80)
                out.add(new Finding(Kind.FPS_VARIATION,"FPS dips despite mostly stable gameplay",
                        "The recording does not show sustained CPU or GPU pressure during the dips. Keep current limits and replay the same scene."));
            boolean pacingBlocked=lateConcern||(poorLow&&!recovered)||unexplained;
            if(!pacingBlocked&&stable/total>=.80&&stableGpuTime/stable>=.80&&stableGpuLow/stable>=.80
                    &&!thermalPressure&&!thermalDecline&&!gpuPressure&&!cpuPressure){
                out.add(new Finding(Kind.GPU_HEADROOM,"Potential GPU efficiency opportunity",
                        "GPU usage stayed at or below 60% for "+pct(stableGpuLow/stable)
                                +" of relatively stable FPS time. A small controlled tuning trial may be worth investigating; "
                                +"power savings and FPS retention are not yet verified."));
            }
            if(caution){
                out.add(new Finding(Kind.ISOLATED_HITCH,"Mostly steady gameplay",
                        String.format(Locale.US,"%.1f%% of the recording had steady FPS and no long frames. The longest frame took %.0f ms. Its cause is unknown. Retest the same scene after any change.",100*steady,stats.longestFrameMs)));
            }else if(lateConcern){
                if(stats.severeLatePacing)
                    out.add(new Finding(Kind.FRAME_PACING,"Uneven frames after the first 10 seconds",
                            "A long frame or cluster of slow frames occurred later in the recording. Lowering CPU or GPU limits could make stutters worse."));
                else out.add(new Finding(Kind.FRAME_PACING,"Frame timing uncertain",
                        "A long interval coincided with a capture gap. Record another run before lowering CPU or GPU limits."));
            }else if(recovered){
                out.add(new Finding(Kind.PACING_RECOVERED,"Frame pacing improved after the start",
                        "The first 10 seconds had uneven frames. Later gameplay was steadier. The reported 1% low includes the full recording."));
            }else if(poorLow){
                out.add(new Finding(Kind.FRAME_PACING,"Uneven captured frame delivery",
                        "The slowest 1% of captured frames correspond to "+num(stats.onePercentLow)
                                +" FPS, well below the captured average rate. The recording does not establish the cause."));
            }
            if(unexplained&&stable/total<.80){
                out.add(new Finding(Kind.LIMITATION_UNCLEAR,"Cause of slower periods unclear",
                        "The recorded signals do not establish a CPU, GPU or thermal explanation. Avoid guessing kernel changes."));
            }
            if(out.isEmpty())out.add(new Finding(Kind.LIMITATION_UNCLEAR,"No clear tuning opportunity found",
                    "The available telemetry does not support a specific tuning conclusion. This does not prove that performance is optimal."));
            Map<Integer,CoreEvidence> evidence=new TreeMap<>();
            for(int i=0;i<cores.length;i++){
                int k=i*4;double low=coreTotals[k],busy=coreTotals[k+2];
                evidence.put(cores[i],new CoreEvidence(stable>0?low/stable:0,low>0?coreTotals[k+1]/low:Double.NaN,
                        slow>0?busy/slow:0,busy>0?coreTotals[k+3]/busy:Double.NaN));
            }
            // Surface CPU efficiency evidence even when no CPU slowdown was detected.
            // Per-core headroom is not yet a safe shared-policy adjustment.
            if(!pacingBlocked && stable/total>=.80 && !cpuPressure && !gpuPressure && !thermalPressure && !thermalDecline){
                List<String> lowCores=new ArrayList<>();
                int observed=0;
                for(Map.Entry<Integer,CoreEvidence> item:evidence.entrySet()){
                    SessionStatistics.Metric usage=stats.cpuUsage.get(item.getKey());
                    SessionStatistics.Metric frequency=stats.cpuFrequency.get(item.getKey());
                    if(usage!=null&&usage.coverage>=.80&&frequency!=null&&frequency.coverage>=.80){
                        observed++;
                        if(item.getValue().stableLowCoverage>=.90)lowCores.add("C"+item.getKey());
                    }
                }
                if(!lowCores.isEmpty()){
                    String names=String.join(", ",lowCores.subList(0,Math.min(8,lowCores.size())));
                    if(lowCores.size()>8)names+=" and "+(lowCores.size()-8)+" more";
                    out.add(new Finding(Kind.CPU_HEADROOM,"Potential CPU efficiency opportunity",
                            names+" stayed at or below 50% usage with valid clocks during at least 90% of stable gameplay. "
                                    +"HYDRA must check every core in the shared frequency policy before suggesting a lower maximum."));
                }else if(observed>0){
                    out.add(new Finding(Kind.CPU_EVIDENCE_LIMITED,"CPU workload needs closer evaluation",
                            "The older low-load indicator was not met. Advisor also evaluates paired utilization and clock demand before suggesting a trial."));
                }else{
                    out.add(new Finding(Kind.CPU_EVIDENCE_LIMITED,"CPU telemetry incomplete",
                            "Record with per-core CPU usage and frequency enabled to evaluate CPU tuning."));
                }
            }
            return new SessionFindings(out,reference,coverage,usable.size(),
                    stable>0?stableFreqTime/stable:0,stableFreqTime>0?stableFreqSum/stableFreqTime:Double.NaN,
                    slow>0?slowFreqTime/slow:0,slowFreqTime>0?slowFreqSum/slowFreqTime:Double.NaN,evidence,stable,slow,cpuDemand,gpuDemand,workload==null?CpuWorkload.empty():workload.finish(stats.session.durationSeconds));
        }
        private boolean thermalDecline(List<Window> windows,List<Finding> out){
            // Compare the first and last thirds, keeping each temperature sensor separate.
            int n=windows.size()/3;if(n<2)return false;
            for(int sensor=0;sensor<SENSORS.length;sensor++){
                double earlyTime=0,lateTime=0,earlyTemp=0,lateTemp=0,earlyTotal=0,lateTotal=0,
                        earlyFps=0,lateFps=0,lateElevated=0,lateSevere=0,lateThermalTime=0;
                for(int i=0;i<n;i++){
                    Window a=windows.get(i),b=windows.get(windows.size()-n+i);
                    earlyTime+=a.tempTime[sensor];lateTime+=b.tempTime[sensor];
                    earlyTemp+=a.tempSum[sensor];lateTemp+=b.tempSum[sensor];
                    earlyTotal+=a.seconds;lateTotal+=b.seconds;earlyFps+=a.fps;lateFps+=b.fps;
                    lateSevere+=b.thermalSevere;lateElevated+=b.thermalElevated;lateThermalTime+=b.thermalTime;
                }
                if(earlyTime/earlyTotal<.80||lateTime/lateTotal<.80||lateThermalTime/lateTotal<.80
                        ||lateElevated<10||lateElevated/lateTotal<.20)continue;
                double rise=lateTemp/lateTime-earlyTemp/earlyTime;
                double early=earlyFps/earlyTotal,late=lateFps/lateTotal;
                if(rise>=5&&early>=20&&late<=early*.85){
                    heat.temperatureDecline=true;
                    // Preserve the original Severe threshold for general findings.
                    if(lateSevere<10||lateSevere/lateTotal<.20)continue;
                    out.add(new Finding(Kind.THERMAL_DEGRADATION,"Possible heat-related slowdown",
                            "Later gameplay averaged "+num(late)+" FPS versus "+num(early)
                                    +" earlier, with "+SENSORS[sensor]+" rising "+num(rise)
                                    +"°C and severe thermal status reported. Changing scenes can also explain the difference."));
                    return true;
                }
            }
            return false;
        }
    }
    private static boolean knownApp(String app){
        return !app.isEmpty()&&!"unknown".equalsIgnoreCase(app)&&!"-".equals(app)&&!"N/A".equalsIgnoreCase(app);
    }
    private static boolean appSource(String s){
        return "BLAST SF latency".equalsIgnoreCase(s)||"SF latency".equalsIgnoreCase(s)
                ||"SF Counter".equalsIgnoreCase(s)||"TimeStats".equalsIgnoreCase(s);
    }
    private static double fps(OnyxCsv.Row r){
        double f=r.nonnegative("FPS");return f<=10000?f:Double.NaN;
    }
    private static double gpuFrequency(OnyxCsv.Row r){
        double f=r.number("GPU Frequency (MHz)");return f>=0&&f<=100000?f:Double.NaN;
    }
    private static double thermal(OnyxCsv.Row r){
        double t=r.number("Thermal Status");return t>=0&&t<=6&&t==Math.floor(t)?t:Double.NaN;
    }
    private static double temperature(OnyxCsv.Row r,int sensor){
        if(sensor==0&&!"sensor".equalsIgnoreCase(r.text("SoC Temperature Source")))return Double.NaN;
        double t=r.number(SENSORS[sensor]);return t>0&&t<=150?t:Double.NaN;
    }
    private static String pct(double fraction){return String.format(Locale.US,"%.0f%%",100*fraction);}
    private static String num(double n){return String.format(Locale.US,"%.1f",n);}
}
