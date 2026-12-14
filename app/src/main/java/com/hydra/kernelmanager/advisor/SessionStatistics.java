// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;

/** Offline session statistics. Coverage is explicit; missing data is never zero-filled. */
public final class SessionStatistics {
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
            measuredEnergyWh,fpsPerWatt,averageFrameMs,frameDeviationMs,onePercentLow,pointOnePercentLow;
    public final boolean mixedApps,mixedFpsSources,frameLimitReached;
    /** Single recorded measurement identity; empty means unavailable or mixed. */
    public final String fpsSource,accessMode;
    public final double positivePowerSeconds,longestPositivePowerRun;
    public final boolean sustainedPositivePower;
    public final List<String> warnings;
    public final SessionFindings findings;

    private SessionStatistics(OnyxCsv.Summary session,Collector c){
        this.session=session;
        metrics=freeze(c.metrics,session.samples);
        cpuUsage=freeze(c.cpu,session.samples);cpuFrequency=freeze(c.freq,session.samples);
        preciseSamples=c.precise;chargingSamples=c.charging;frameSamples=c.frameRows;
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
        averageFrameMs=frameCount>0?c.frames.mean:Double.NaN;
        frameDeviationMs=frameCount>0?Math.sqrt(Math.max(0,c.frames.m2/frameCount)):Double.NaN;
        frameLimitReached=c.frames.count>MAX_FRAME_VALUES;
        double low=Double.NaN,pointLow=Double.NaN;
        if(!frameLimitReached && !c.frameIdentityUnknown && c.frameApps.size()==1 && c.frameSources.size()==1
                && c.frames.count>=100){
            Arrays.sort(c.frameValues,0,c.frames.count);
            low=slowTail(c.frameValues,c.frames.count,.01);
            if(c.frames.count>=1000)pointLow=slowTail(c.frameValues,c.frames.count,.001);
        }
        onePercentLow=low;pointOnePercentLow=pointLow;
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
        else if(!Double.isFinite(onePercentLow))notes.add("Frame-based lows need enough intervals from one identified app and FPS source.");
        if(gapRows>0 || longIntervals>0 || invalidIntervals>0)notes.add("Frame capture gaps or invalid intervals detected; frame statistics describe captured frames only.");
        if(frameLimitReached)notes.add("Frame percentile memory limit reached; exact lows withheld.");
        if(metrics.get("GPU Load (%)").coverage<.80)notes.add("GPU utilization coverage is limited.");
        boolean cpuAvailable=false;
        for(Metric m:cpuUsage.values())if(m.coverage>=.80){cpuAvailable=true;break;}
        if(!cpuAvailable)notes.add("Per-core CPU utilization coverage is limited.");
        warnings=Collections.unmodifiableList(notes);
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
    private static double slowTail(double[] sorted,int count,double fraction){
        int n=Math.max(1,(int)Math.ceil(count*fraction));
        double sum=0;for(int i=count-n;i<count;i++)sum+=sorted[i];
        return sum>0?1000*n/sum:Double.NaN;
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
        final Map<String,Accumulator> cpuColumns=new LinkedHashMap<>(),freqColumns=new LinkedHashMap<>();
        final Map<String,Integer> apps=new HashMap<>();
        final Set<String> sources=new HashSet<>(),frameApps=new HashSet<>(),frameSources=new HashSet<>();
        final Accumulator frames=new Accumulator();
        final SessionFindings.Collector evidence=new SessionFindings.Collector();
        double[] frameValues=new double[1024];
        boolean frameIdentityUnknown,initialized;
        int precise,charging,frameRows,invalidFrames,gapRows,longFrames,skippedSteps,knownApps,appFps;
        double powerTime,pairTime,joules,pairJoules,estimatedFrames,positiveTime,positiveRun,longestPositive;
        OnyxCsv.Row previous;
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
                for(int i=0;i<128;i++){
                    String usage="cpu "+i+" (%)",clock="cpu "+i+" frequency (mhz)";
                    if(r.hasColumn(usage)){Accumulator a=new Accumulator();cpu.put(i,a);cpuColumns.put(usage,a);}
                    if(r.hasColumn(clock)){Accumulator a=new Accumulator();freq.put(i,a);freqColumns.put(clock,a);}
                }
                initialized=true;
            }
            String app=r.text("App"),source=r.text("FPS Source").toLowerCase(Locale.ROOT);
            if(knownApp(app)){
                knownApps++;
                if(apps.containsKey(app)||apps.size()<1024)apps.put(app,apps.getOrDefault(app,0)+1);
            }
            double fps=range(r.number("FPS"),0,10000),power=range(r.power(),-1000,1000);
            if(Double.isFinite(fps)){
                if(!source.isEmpty() && (sources.contains(source)||sources.size()<1024))sources.add(source);
                if(knownApp(app)&&appSource(source))appFps++;
            }
            add("FPS",fps);
            add("GPU Load (%)",r.percent("GPU Load (%)"));
            add("GPU Frequency (MHz)",range(r.number("GPU Frequency (MHz)"),0,100000));
            add("RAM Usage (%)",r.percent("RAM Usage (%)"));add("Battery (%)",r.percent("Battery (%)"));
            for(String t:new String[]{"Temperature (°C)","CPU Temperature (°C)","GPU Temperature (°C)"})
                add(t,range(r.number(t),.001,150));
            String soc=r.text("SoC Temperature Source");
            if("sensor".equalsIgnoreCase(soc))add("SoC sensor (°C)",range(r.number("SoC Temperature (°C)"),.001,150));
            if("estimated".equalsIgnoreCase(soc))add("SoC estimate (°C)",range(r.number("SoC Temperature (°C)"),.001,150));
            add("Thermal Status",range(r.number("Thermal Status"),0,6));
            add("Cooling Device Active",range(r.number("Cooling Device Active"),0,1));
            add("Average Frame Time (ms)",range(r.number("Average Frame Time (ms)"),.001,10000));
            add("Frame Time Std Dev (ms)",range(r.number("Frame Time Std Dev (ms)"),0,10000));
            if(power<0)add("Discharge (W)",-power);else if(power>0)charging++;
            for(Map.Entry<String,Accumulator> e:cpuColumns.entrySet())e.getValue().add(r.percent(e.getKey()));
            for(Map.Entry<String,Accumulator> e:freqColumns.entrySet())e.getValue().add(range(r.number(e.getKey()),0,100000));
            if(r.preciseTime)precise++;
            boolean gap=r.number("Frame Capture Gaps")>0;
            if(gap)gapRows++;
            int before=frames.count;
            String encoded=r.text("Frame Intervals (ms)");
            for(int start=0;start<encoded.length();){
                int end=encoded.indexOf(';',start);if(end<0)end=encoded.length();
                try{
                    double ms=Double.parseDouble(encoded.substring(start,end));
                    if(!Double.isFinite(ms)||ms<=0)invalidFrames++;
                    else if(ms>10000)longFrames++;
                    else{
                        frames.add(ms);
                        if(frames.count<=MAX_FRAME_VALUES){
                            if(frames.count>frameValues.length)
                                frameValues=Arrays.copyOf(frameValues,Math.min(MAX_FRAME_VALUES,frameValues.length*2));
                            frameValues[frames.count-1]=ms;
                        }
                    }
                }catch(NumberFormatException ex){invalidFrames++;}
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
                    double priorPower=range(previous.power(),-1000,1000);
                    if(priorPower>0&&power>0){
                        positiveTime+=dt;positiveRun+=dt;longestPositive=Math.max(longestPositive,positiveRun);
                    }else positiveRun=0;
                    if(priorPower<0&&power<0){
                        double energy=-(priorPower+power)*.5*dt;
                        joules+=energy;powerTime+=dt;
                        double priorFps=range(previous.number("FPS"),0,10000);
                        if(Double.isFinite(fps)&&Double.isFinite(priorFps)&&knownApp(app)&&app.equals(previous.text("App"))
                                && appSource(source)&&source.equalsIgnoreCase(previous.text("FPS Source"))
                                && !gap&&!(previous.number("Frame Capture Gaps")>0)){
                            pairTime+=dt;pairJoules+=energy;estimatedFrames+=(fps+priorFps)*.5*dt;
                        }
                    }
                }
            }
            evidence.accept(r);
            previous=r;
        }
    }
}
