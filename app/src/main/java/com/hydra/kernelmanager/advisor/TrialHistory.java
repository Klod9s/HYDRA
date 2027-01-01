// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.ToDoubleFunction;

/** Private, bounded observations. No raw traces, shell commands or writable profiles. */
final class TrialHistory {
    private static final int LIMIT=96, VERSION=2, MAX_BYTES=4*1024*1024;
    private static final long LIFETIME=90L*24*60*60*1000;
    private final Map<String,Run> runs=new LinkedHashMap<>();

    // Keep sensors distinct. Estimated SoC temperatures are not measurements.
    static final List<String> SENSORS=Collections.unmodifiableList(Arrays.asList(
            "CPU Temperature","GPU Temperature","SoC sensor","Temperature"));
    static final class Run {
        final String id,device,app,source;
        final long date;
        final boolean severe;
        final double duration,reference,fps,low,worst,watts,energy,hot;
        final double[] temperatures=new double[SENSORS.size()];
        final Map<String,String> settings;

        Run(SessionStatistics s,KernelRecord record,long now){
            Map<String,String> meta=s.session.metadata;
            id=meta.get("Meta HYDRA recording");
            device=meta.get("Device")+"\n"+meta.get("Meta Build fingerprint")+"\n"+meta.get("Meta Kernel");
            app=s.session.mainApp;source=s.fpsSource+"\n"+s.accessMode+"\n"+s.sustainedPositivePower;
            severe=s.thermal.peak>=3;
            date=now;duration=s.session.durationSeconds;reference=s.findings.referenceFps;
            fps=s.session.averageFps;
            boolean frames=s.frameSamples>=s.session.samples*.80&&s.gapRows==0&&s.invalidIntervals==0&&s.longIntervals==0;
            low=frames?s.onePercentLow:Double.NaN;
            worst=frames?s.worstOnePercentLow:Double.NaN;
            // Keep medians aligned with SessionComparison: watts alone cannot
            // establish savings when the workload and discharge barely overlap.
            watts=SessionRecommendations.canEvaluateDischarge(s)&&Double.isFinite(s.fpsPerWatt)
                    &&s.fpsPerWatt>0?s.averageDischargeWatts:Double.NaN;
            energy=watts>0&&s.fpsPerWatt>0?1000/s.fpsPerWatt:Double.NaN;
            hot=s.thermal.reliable(s)?100*s.thermal.hot/duration:Double.NaN;
            for(int i=0;i<temperatures.length;i++){
                SessionStatistics.Metric m=s.metrics.get(SENSORS.get(i)+" (°C)");
                temperatures[i]=m!=null&&m.coverage>=.80?m.average:Double.NaN;
            }
            settings=Collections.unmodifiableMap(KernelRecord.settings(record.start));
        }
        boolean comparable(Run other){
            return reference>0&&other.reference>0&&Double.isFinite(reference)&&Double.isFinite(other.reference)
                    &&device.equals(other.device)&&source.equals(other.source)&&app.equals(other.app)
                    &&SessionComparison.durationMatch(duration,other.duration)==SessionComparison.DurationMatch.HIGH
                    &&Math.min(reference,other.reference)>=.90*Math.max(reference,other.reference);
        }
        private Run(DataInputStream in)throws IOException{
            id=in.readUTF();device=in.readUTF();app=in.readUTF();source=in.readUTF();date=in.readLong();severe=in.readBoolean();
            duration=in.readDouble();reference=in.readDouble();fps=in.readDouble();
            low=in.readDouble();worst=in.readDouble();watts=in.readDouble();energy=in.readDouble();hot=in.readDouble();
            for(int i=0;i<temperatures.length;i++)temperatures[i]=in.readDouble();
            int count=in.readInt();
            if(count<1||count>2048||!KernelRecord.validId(id)||!(duration>=120&&reference>0&&fps>0))
                throw new IOException("Invalid observation");
            Map<String,String> values=new TreeMap<>();
            for(int i=0;i<count;i++)values.put(in.readUTF(),in.readUTF());
            settings=Collections.unmodifiableMap(values);
        }
        void write(DataOutputStream out)throws IOException{
            out.writeUTF(id);out.writeUTF(device);out.writeUTF(app);out.writeUTF(source);out.writeLong(date);out.writeBoolean(severe);
            for(double x:new double[]{duration,reference,fps,low,worst,watts,energy,hot})out.writeDouble(x);
            for(double temperature:temperatures)out.writeDouble(temperature);
            out.writeInt(settings.size());
            for(Map.Entry<String,String> e:settings.entrySet()){out.writeUTF(e.getKey());out.writeUTF(e.getValue());}
        }
    }

    /** Median per configuration. Missing evidence never becomes a zero. */
    static final class Estimate {
        final double[] temperatures=new double[SENSORS.size()];
        final Map<String,String> settings;
        final int count;
        final boolean severe;
        final double fps,low,worst,watts,energy,hot;
        Estimate(List<Run> group){
            for(int i=0;i<temperatures.length;i++){
                final int sensor=i;
                temperatures[i]=median(group,r->r.temperatures[sensor]);
            }
            severe=group.stream().anyMatch(r->r.severe);
            count=group.size();settings=group.get(0).settings;
            fps=median(group,r->r.fps);low=median(group,r->r.low);worst=median(group,r->r.worst);
            watts=median(group,r->r.watts);energy=median(group,r->r.energy);hot=median(group,r->r.hot);
        }
        private static double median(List<Run> group,ToDoubleFunction<Run> get){
            double[] values=group.stream().mapToDouble(get).filter(Double::isFinite).sorted().toArray();
            int n=values.length;
            return n==0?Double.NaN:(values[n/2]+values[(n-1)/2])*.5;
        }
    }

    Map<Map<String,String>,Estimate> estimates(Run anchor){
        return estimates(anchor,null);
    }

    // Similarity is not transitive: a third run must match both sides, even after Swap.
    Map<Map<String,String>,Estimate> estimates(Run anchor,Run other){
        Map<Map<String,String>,List<Run>> groups=new LinkedHashMap<>();
        for(Run r:runs.values())if(anchor.comparable(r)&&(other==null||other.comparable(r)))
            groups.computeIfAbsent(r.settings,k->new ArrayList<>()).add(r);
        Map<Map<String,String>,Estimate> result=new LinkedHashMap<>();
        groups.forEach((settings,group)->result.put(settings,new Estimate(group)));
        return result;
    }

    // Compare the same two complete configurations within each other app.
    // Never pool raw FPS or energy across games or assume a profile transfers.
    List<Estimate[]> otherApps(Run anchor,Map<String,String> from,Map<String,String> to){
        List<Estimate[]> pairs=new ArrayList<>();
        if(from.equals(to))return pairs;
        Set<String> counted=new HashSet<>();
        for(Run r:runs.values()){
            if(!r.device.equals(anchor.device)||r.app.equals(anchor.app)||counted.contains(r.app))continue;
            // Anchor on the same observation even when the comparison is reversed.
            boolean baseline=r.settings.equals(from);
            if(!baseline&&!r.settings.equals(to))continue;
            // Only build medians for the two relevant settings and a matched pair.
            Run match=null;
            for(Run trial:runs.values())if(r.comparable(trial)&&trial.settings.equals(baseline?to:from)){
                match=trial;
                break;
            }
            if(match!=null){
                List<Run> left=new ArrayList<>(),right=new ArrayList<>();
                for(Run trial:runs.values())if(r.comparable(trial)&&match.comparable(trial)){
                    if(trial.settings.equals(from))left.add(trial);
                    else if(trial.settings.equals(to))right.add(trial);
                }
                pairs.add(new Estimate[]{new Estimate(left),new Estimate(right)});
                counted.add(r.app);
            }
        }
        return pairs;
    }

    void add(Run r){
        // Refresh recency without giving a repeated Analyze another vote.
        runs.remove(r.id);
        runs.put(r.id,r);
        while(runs.size()>LIMIT)runs.remove(runs.keySet().iterator().next());
    }
    int size(){return runs.size();}
    // V1 stored individual runs without their pairing, so rejected pairs cannot
    // be separated from valid ones. Keep it out of analysis and honor Clear.
    private static File legacy(File dir){return new File(dir,"advisor-trials-v1.bin");}
    private static File path(File dir){return new File(dir,"advisor-trials-v2.bin");}
    static boolean exists(File dir){return path(dir).isFile()||legacy(dir).isFile();}
    static synchronized void clear(File dir)throws IOException{
        Files.deleteIfExists(path(dir).toPath());
        Files.deleteIfExists(legacy(dir).toPath());
    }
    static TrialHistory read(File dir,long now)throws IOException{
        File file=path(dir);
        TrialHistory history=new TrialHistory();
        if(!file.exists())return history;
        if(file.length()>MAX_BYTES)throw new IOException("History too large");
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            int version=in.readInt(),n=in.readInt();
            if(version!=VERSION||n<0||n>LIMIT)throw new IOException("Invalid history");
            for(int i=0;i<n;i++){
                Run r=new Run(in);
                if(r.date<=now&&now-r.date<LIFETIME)history.add(r);
            }
        }
        return history;
    }
    static synchronized TrialHistory remember(File dir,Run a,Run b)throws IOException{
        if(!a.comparable(b)||a.id.equals(b.id))throw new IllegalArgumentException("Unmatched Advisor trial");
        TrialHistory history=read(dir,b.date);
        history.add(a);history.add(b);
        File temp=File.createTempFile("advisor-trials",".tmp",dir);
        try{
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                out.writeInt(VERSION);out.writeInt(history.size());
                for(Run r:history.runs.values())r.write(out);
            }
            if(temp.length()>MAX_BYTES)throw new IOException("History too large");
            Files.move(temp.toPath(),path(dir).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp.toPath());}
        return history;
    }
}
