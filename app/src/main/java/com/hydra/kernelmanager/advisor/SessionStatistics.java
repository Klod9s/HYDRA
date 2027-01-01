// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;

/** Offline session statistics. Coverage is explicit; missing data is never zero-filled. */
public final class SessionStatistics {
    final ThermalEvidence thermal;
    private static final double MAX_STEP=2.0, MIN_PAIRED_COVERAGE=.80;
    private static final int MAX_FRAME_VALUES=1000000;
    public static final class Metric {
        public final int count;
        public final double average,min,max,coverage;
        Metric(Accumulator a,int total){
            count=a.count;average=count==0?Double.NaN:a.mean;
            min=count==0?Double.NaN:a.min;max=count==0?Double.NaN:a.max;
            coverage=total==0?0:count/(double)total;
        }
    }
    private static final class Accumulator {
        int count;
        double mean,m2,min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY;
        void add(double x){
            if(!Double.isFinite(x))return;
            count++;double delta=x-mean;mean+=delta/count;m2+=delta*(x-mean);
            min=Math.min(min,x);max=Math.max(max,x);
        }
    }
    public final OnyxCsv.Summary session;
    public final Map<String,Metric> metrics;
    public final Map<Integer,Metric> cpuUsage,cpuFrequency;
    public final int preciseSamples,chargingSamples,frameSamples,frameCount,invalidIntervals,
            gapRows,longIntervals,unpairedSteps,knownAppSamples,appFpsSamples;
    public final double dominantAppCoverage,dischargeSeconds,pairedSeconds,averageDischargeWatts,
            measuredEnergyWh,fpsPerWatt,averageFrameMs,frameDeviationMs,onePercentLow,worstOnePercentLow;
    public final boolean mixedApps,mixedFpsSources,frameLimitReached;
    /** Single recorded measurement identity; empty means unavailable or mixed. */
    public final String fpsSource,accessMode;
    final boolean pacingWarning;
    final double longestFrameMs,longestFrameSampleSeconds;
    final int stallCount;
    final boolean isolatedHitch,pacingRecovered,persistentPacing,severeLatePacing,lateGapStall;
    public final double positivePowerSeconds,longestPositivePowerRun;
    public final boolean sustainedPositivePower;
    public final List<String> warnings;
    public final SessionFindings findings;

    private SessionStatistics(OnyxCsv.Summary session,Collector c){
        this.session=session;
        metrics=freeze(c.metrics,session.samples);
        cpuUsage=freeze(c.cpu,session.samples);cpuFrequency=freeze(c.freq,session.samples);
        preciseSamples=c.precise;chargingSamples=c.charging;frameSamples=c.frameRows;
        pacingWarning=c.pacingWarning;
        frameCount=c.frames.count;invalidIntervals=c.invalidFrames;gapRows=c.gapRows;
        longIntervals=c.longFrames;unpairedSteps=c.skippedSteps;knownAppSamples=c.knownApps;appFpsSamples=c.appFps;
        mixedApps=c.apps.size()>1;mixedFpsSources=c.sources.size()>1;
        fpsSource=c.sources.size()==1?c.sources.iterator().next():"";
        accessMode=c.evidence.modes.size()==1?c.evidence.modes.iterator().next():"";
        int dominant=0;for(int n:c.apps.values())dominant=Math.max(n,dominant);
        dominantAppCoverage=dominant/(double)session.samples;
        dischargeSeconds=c.powerTime;pairedSeconds=c.pairTime;
        positivePowerSeconds=c.positiveTime;longestPositivePowerRun=c.longestPositive;
        // A positive signed reading is not an explicit USB/charger state. Ignore isolated
        // sign flips for eligibility; exclude them and adjacent intervals from energy.
        sustainedPositivePower=longestPositivePowerRun>=10 ||
                (positivePowerSeconds>=5 && coverage(positivePowerSeconds,session.durationSeconds)>.05) ||
                (chargingSamples>=5 && chargingSamples/(double)session.samples>.10);
        measuredEnergyWh=dischargeSeconds>0?c.joules/3600:Double.NaN;
        averageDischargeWatts=dischargeSeconds>0?c.joules/dischargeSeconds:Double.NaN;
        // Only compare aligned app FPS and discharge, not charging or mixed sources.
        fpsPerWatt=session.durationSeconds>0 && pairedSeconds/session.durationSeconds>=MIN_PAIRED_COVERAGE
                && !mixedApps && !mixedFpsSources && c.pairJoules>0 && c.estimatedFrames>0
                ?c.estimatedFrames/c.pairJoules:Double.NaN;
        longestFrameMs=frameCount>0?c.frames.max:Double.NaN;
        longestFrameSampleSeconds=c.longestFrameSampleSeconds;
        averageFrameMs=frameCount>0?c.frames.mean:Double.NaN;
        frameDeviationMs=frameCount>0?Math.sqrt(Math.max(0,c.frames.m2/frameCount)):Double.NaN;
        frameLimitReached=c.frames.count>MAX_FRAME_VALUES;
        if(!frameLimitReached && !c.frameIdentityUnknown && c.frameApps.size()==1 && c.frameSources.size()==1
                && frameCount>=FrameLows.WINDOW){
            // Window analysis needs the original recording order before in-place selection.
            c.pacing.finish(c.frameValues,frameCount);
            worstOnePercentLow=FrameLows.worst(c.frameValues,frameCount,c.frameBreaks);
            onePercentLow=FrameLows.overall(c.frameValues,frameCount);
        }else{
            onePercentLow=worstOnePercentLow=Double.NaN;
        }
        stallCount=c.pacing.stallCount();
        isolatedHitch=c.pacing.isolated(session.durationSeconds) && longestFrameMs<500 && unpairedSteps==0
                && session.invalidRows==0 && preciseSamples==session.samples
                && gapRows==0 && invalidIntervals==0 && longIntervals==0
                && onePercentLow>=.90*(1000/averageFrameMs);
        persistentPacing=c.pacing.persistent();
        severeLatePacing=c.pacing.severeLate();
        lateGapStall=c.pacing.lateGapStall();
        pacingRecovered=session.durationSeconds>=120 && session.invalidRows==0 && preciseSamples==session.samples
                && gapRows==0 && invalidIntervals==0 && longIntervals==0 && c.pacing.recovered(session.durationSeconds);
        List<String> notes=new ArrayList<>();
        if(session.samples<30 || session.durationSeconds<30)notes.add("Short recording: use a longer representative workload before tuning.");
        if(session.invalidRows>0)notes.add(session.invalidRows+" invalid or out-of-order rows skipped.");
        if(preciseSamples<session.samples)notes.add("Some timestamps lack millisecond precision; energy estimates use precise adjacent readings only.");
        if(unpairedSteps>0)notes.add(unpairedSteps+" timing gaps or non-adjacent steps excluded from energy calculations.");
        if(mixedApps || dominantAppCoverage<.90)notes.add("Mixed or unidentified applications: isolate one workload for recommendations.");
        if(mixedFpsSources || appFpsSamples<session.samples*.80)notes.add("Mixed, missing or non-app FPS sources: performance evidence is limited.");
        if(chargingSamples>0)notes.add(chargingSamples+" positive power readings excluded from discharge calculations. "
                +(sustainedPositivePower?"Sustained positive power may indicate charging or a device sign issue.":"Brief sign changes do not by themselves establish charging."));
        if(coverage(dischargeSeconds,session.durationSeconds)<.80)notes.add("Limited discharge coverage; do not extrapolate partial energy to the entire recording.");
        if(!Double.isFinite(fpsPerWatt))notes.add("Insufficient comparable FPS and discharge data for FPS/W.");
        if(frameCount==0)notes.add("No raw frame intervals: frame-based lows unavailable.");
        else if(!Double.isFinite(onePercentLow))notes.add("Frame lows require 1,000 valid intervals from one identified app and FPS source.");
        else if(!Double.isFinite(worstOnePercentLow))notes.add("Worst 1% needs 1,000 frames without a capture gap.");
        if(gapRows>0 || longIntervals>0 || invalidIntervals>0)notes.add("Frame capture gaps or invalid intervals detected; frame statistics describe captured frames only.");
        if(frameLimitReached)notes.add("Frame percentile memory limit reached; exact lows withheld.");
        if(metrics.get("GPU Load (%)").coverage<.80)notes.add("GPU utilization coverage is limited.");
        boolean cpuAvailable=false;
        for(Metric m:cpuUsage.values())if(m.coverage>=.80){cpuAvailable=true;break;}
        if(!cpuAvailable)notes.add("Per-core CPU utilization coverage is limited.");
        warnings=Collections.unmodifiableList(notes);
        thermal=c.evidence.heat;
        findings=c.evidence.finish(this);
    }
    public static SessionStatistics read(InputStream in)throws IOException{
        Collector collector=new Collector();
        OnyxCsv.Summary s=OnyxCsv.read(in,collector::accept);
        return new SessionStatistics(s,collector);
    }
    public static double coverage(double seconds,double duration){
        return duration>0?Math.max(0,Math.min(1,seconds/duration)):0;
    }
    private static <K> Map<K,Metric> freeze(Map<K,Accumulator> src,int total){
        Map<K,Metric> out=new LinkedHashMap<>();
        for(Map.Entry<K,Accumulator> entry:src.entrySet())out.put(entry.getKey(),new Metric(entry.getValue(),total));
        return Collections.unmodifiableMap(out);
    }
    private static boolean knownApp(String app){
        return !app.isEmpty() && !"unknown".equalsIgnoreCase(app) && !"-".equals(app) && !"N/A".equalsIgnoreCase(app);
    }
    private static boolean appSource(String s){
        return "BLAST SF latency".equalsIgnoreCase(s)||"SF latency".equalsIgnoreCase(s)
                ||"SF Counter".equalsIgnoreCase(s)||"TimeStats".equalsIgnoreCase(s);
    }
    private static double range(double x,double min,double max){
        return Double.isFinite(x)&&x>=min&&x<=max?x:Double.NaN;
    }
    private static final class Collector {
        final Map<String,Accumulator> metrics=new LinkedHashMap<>();
        final Map<Integer,Accumulator> cpu=new TreeMap<>(),freq=new TreeMap<>();
        int[] cpuIdx=new int[0],freqIdx=new int[0];
        Accumulator[] cpuAcc=new Accumulator[0],freqAcc=new Accumulator[0];
        int cHitches=-1,cApp=-1,cFpsSource=-1,cFps=-1,cPower=-1,cPowerValid=-1,cGpuLoad=-1,cGpuFreq=-1,
                cRam=-1,cBattery=-1,cTemp=-1,cCpuTemp=-1,cGpuTemp=-1,cSocSource=-1,cSocTemp=-1,
                cThermal=-1,cCooling=-1,cAvgFrame=-1,cStdFrame=-1,cGaps=-1,cIntervals=-1;
        final Map<String,Integer> apps=new HashMap<>();
        final Set<String> sources=new HashSet<>(),frameApps=new HashSet<>(),frameSources=new HashSet<>();
        final Accumulator frames=new Accumulator();
        double longestFrameSampleSeconds=Double.NaN;
        final SessionFindings.Collector evidence=new SessionFindings.Collector();
        final BitSet frameBreaks=new BitSet();
        final PacingWindows pacing=new PacingWindows();
        double[] frameValues=new double[1024];
        boolean frameIdentityUnknown,initialized,pacingWarning;
        int precise,charging,frameRows,invalidFrames,gapRows,longFrames,skippedSteps,knownApps,appFps;
        double powerTime,pairTime,joules,pairJoules,estimatedFrames,positiveTime,positiveRun,longestPositive;
        OnyxCsv.Row previous;
        private void frameBreak(){
            if(frames.count>0 && frames.count<MAX_FRAME_VALUES)frameBreaks.set(frames.count);
        }
        Collector(){
            for(String s:new String[]{"FPS","GPU Load (%)","GPU Frequency (MHz)","RAM Usage (%)","Battery (%)",
                    "Temperature (°C)","CPU Temperature (°C)","GPU Temperature (°C)","SoC sensor (°C)",
                    "SoC estimate (°C)","Thermal Status","Cooling Device Active","Average Frame Time (ms)",
                    "Frame Time Std Dev (ms)","Discharge (W)"})metrics.put(s,new Accumulator());
        }
        void add(String name,double value){metrics.get(name).add(value);}
        void accept(OnyxCsv.Row r)throws IOException{
            if(Thread.currentThread().isInterrupted())throw new IOException("Analysis cancelled");
            if(!initialized){
                cApp=r.columnIndex("App");cFpsSource=r.columnIndex("FPS Source");cFps=r.columnIndex("FPS");
                cPower=r.columnIndex("Power (W)");cPowerValid=r.columnIndex("Power Valid");
                cGpuLoad=r.columnIndex("GPU Load (%)");cGpuFreq=r.columnIndex("GPU Frequency (MHz)");
                cRam=r.columnIndex("RAM Usage (%)");cBattery=r.columnIndex("Battery (%)");
                cTemp=r.columnIndex("Temperature (°C)");cCpuTemp=r.columnIndex("CPU Temperature (°C)");
                cGpuTemp=r.columnIndex("GPU Temperature (°C)");cSocSource=r.columnIndex("SoC Temperature Source");
                cSocTemp=r.columnIndex("SoC Temperature (°C)");cThermal=r.columnIndex("Thermal Status");
                cCooling=r.columnIndex("Cooling Device Active");cAvgFrame=r.columnIndex("Average Frame Time (ms)");
                cStdFrame=r.columnIndex("Frame Time Std Dev (ms)");cGaps=r.columnIndex("Frame Capture Gaps");
                cHitches=r.columnIndex("Hitch Count (sampled window)");
                cIntervals=r.columnIndex("Frame Intervals (ms)");
                List<Integer> ci=new ArrayList<>(),fi=new ArrayList<>();
                List<Accumulator> ca=new ArrayList<>(),fa=new ArrayList<>();
                for(int i=0;i<128;i++){
                    int ui=r.columnIndex("cpu "+i+" (%)"),qi=r.columnIndex("cpu "+i+" frequency (mhz)");
                    if(ui>=0){Accumulator a=new Accumulator();cpu.put(i,a);ci.add(ui);ca.add(a);}
                    if(qi>=0){Accumulator a=new Accumulator();freq.put(i,a);fi.add(qi);fa.add(a);}
                }
                cpuIdx=new int[ci.size()];cpuAcc=ca.toArray(new Accumulator[0]);
                for(int i=0;i<ci.size();i++)cpuIdx[i]=ci.get(i);
                freqIdx=new int[fi.size()];freqAcc=fa.toArray(new Accumulator[0]);
                for(int i=0;i<fi.size();i++)freqIdx[i]=fi.get(i);
                initialized=true;
            }
            String app=r.text(cApp),source=r.text(cFpsSource).toLowerCase(Locale.ROOT);
            if(knownApp(app)){
                knownApps++;
                if(apps.containsKey(app)||apps.size()<1024)apps.put(app,apps.getOrDefault(app,0)+1);
            }
            double fps=range(r.number(cFps),0,10000),power=range(r.power(cPower,cPowerValid),-1000,1000);
            if(Double.isFinite(fps)){
                if(!source.isEmpty() && (sources.contains(source)||sources.size()<1024))sources.add(source);
                if(knownApp(app)&&appSource(source))appFps++;
            }
            add("FPS",fps);
            add("GPU Load (%)",r.percent(cGpuLoad));
            add("GPU Frequency (MHz)",range(r.number(cGpuFreq),0,100000));
            add("RAM Usage (%)",r.percent(cRam));add("Battery (%)",r.percent(cBattery));
            add("Temperature (°C)",range(r.number(cTemp),.001,150));
            add("CPU Temperature (°C)",range(r.number(cCpuTemp),.001,150));
            add("GPU Temperature (°C)",range(r.number(cGpuTemp),.001,150));
            String soc=r.text(cSocSource);
            if("sensor".equalsIgnoreCase(soc))add("SoC sensor (°C)",range(r.number(cSocTemp),.001,150));
            if("estimated".equalsIgnoreCase(soc))add("SoC estimate (°C)",range(r.number(cSocTemp),.001,150));
            double status=range(r.number(cThermal),0,6);
            add("Thermal Status",status==Math.floor(status)?status:Double.NaN);
            add("Cooling Device Active",range(r.number(cCooling),0,1));
            add("Average Frame Time (ms)",range(r.number(cAvgFrame),.001,10000));
            add("Frame Time Std Dev (ms)",range(r.number(cStdFrame),0,10000));
            if(power<0)add("Discharge (W)",-power);else if(power>0)charging++;
            for(int i=0;i<cpuIdx.length;i++)cpuAcc[i].add(r.percent(cpuIdx[i]));
            for(int i=0;i<freqIdx.length;i++)freqAcc[i].add(range(r.number(freqIdx[i]),0,100000));
            if(r.preciseTime)precise++;
            boolean gap=r.number(cGaps)>0;
            if(gap){gapRows++;frameBreak();}
            int before=frames.count;
            double rowPeakMs=0;
            String encoded=r.text(cIntervals);
            if(!OnyxCsv.Row.missing(encoded)||r.number(cHitches)>0
                    ||r.number(cStdFrame)*fps>250||r.number(cAvgFrame)*fps>1200)pacingWarning=true;
            if(!OnyxCsv.Row.missing(encoded))for(int start=0;start<encoded.length();){
                int end=encoded.indexOf(';',start);if(end<0)end=encoded.length();
                int limit=end;
                while(start<limit && encoded.charAt(start)<=' ')start++;
                while(limit>start && encoded.charAt(limit-1)<=' ')limit--;
                if(start<limit){
                    double ms=OnyxCsv.Row.parseNumber(encoded,start,limit);
                    if(!Double.isFinite(ms)||ms<0.001)invalidFrames++;
                    else if(ms>10000){longFrames++;frameBreak();}
                    else{
                        if(ms>frames.max)longestFrameSampleSeconds=r.seconds;
                        rowPeakMs=Math.max(rowPeakMs,ms);
                        frames.add(ms);
                        if(frames.count<=MAX_FRAME_VALUES){
                            if(frames.count>frameValues.length)
                                frameValues=Arrays.copyOf(frameValues,Math.min(MAX_FRAME_VALUES,frameValues.length*2));
                            frameValues[frames.count-1]=ms;
                        }
                    }
                }
                start=end+1;
            }
            if(frames.count>before){
                frameRows++;
                if(!knownApp(app)||!appSource(source))frameIdentityUnknown=true;
                else{if(frameApps.size()<2)frameApps.add(app);if(frameSources.size()<2)frameSources.add(source);}
            }
            if(previous!=null){
                double dt=r.seconds-previous.seconds;
                if(!r.preciseTime||!previous.preciseTime||r.record!=previous.record+1||dt<=0||dt>MAX_STEP){skippedSteps++;positiveRun=0;}
                else{
                    double priorPower=range(previous.power(cPower,cPowerValid),-1000,1000);
                    if(priorPower>0&&power>0){
                        positiveTime+=dt;positiveRun+=dt;longestPositive=Math.max(longestPositive,positiveRun);
                    }else positiveRun=0;
                    if(priorPower<0&&power<0){
                        double energy=-(priorPower+power)*.5*dt;
                        joules+=energy;powerTime+=dt;
                        double priorFps=range(previous.number(cFps),0,10000);
                        if(Double.isFinite(fps)&&Double.isFinite(priorFps)&&knownApp(app)&&app.equals(previous.text(cApp))
                                && appSource(source)&&source.equalsIgnoreCase(previous.text(cFpsSource))
                                && !gap&&!(previous.number(cGaps)>0)){
                            pairTime+=dt;pairJoules+=energy;estimatedFrames+=(fps+priorFps)*.5*dt;
                        }
                    }
                }
            }
            if(frames.count<=MAX_FRAME_VALUES)pacing.accept(r.seconds,frameValues,before,frames.count,gap);
            evidence.accept(r,rowPeakMs,frames.count-before);
            previous=r;
        }
    }
}
