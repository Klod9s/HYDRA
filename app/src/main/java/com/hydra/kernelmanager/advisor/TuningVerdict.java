// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

/** Descriptive trial outcome, never a causal claim or an automatic tuning decision. */
final class TuningVerdict {
    enum Status {
        EFFICIENCY_IMPROVED, PERFORMANCE_IMPROVED, TRADE_OFF, REGRESSION, NO_CLEAR_CHANGE, INCONCLUSIVE
    }
    // Initial practical review thresholds, not calibrated error bars.
    static final double FPS_THRESHOLD=3, LOW_THRESHOLD=5, WORST_LOW_THRESHOLD=10, ENERGY_THRESHOLD=5;
    final Status status;
    final String title,detail;
    final List<String> notes;
    private TuningVerdict(Status status,String title,String detail,List<String> notes){
        this.status=status;this.title=title;this.detail=detail;
        this.notes=Collections.unmodifiableList(new ArrayList<>(notes));
    }
    static TuningVerdict assess(SessionComparison c,SessionStatistics baseline,SessionStatistics tuned){
        List<String> notes=new ArrayList<>();
        if(!c.performanceComparable)
            return new TuningVerdict(Status.INCONCLUSIVE,"Inconclusive","Session comparability checks did not pass.",notes);
        if(!SessionComparison.matchingFps(baseline.findings.referenceFps,tuned.findings.referenceFps))
            return new TuningVerdict(Status.INCONCLUSIVE,"Inconclusive",
                    "Upper FPS ranges do not match. Repeat the same scene with the same FPS cap before choosing a winner.",notes);
        double fps=c.fpsChange,low=c.lowChange,worst=c.worstLowChange;
        boolean pacing=hasPacing(c,baseline,tuned);
        boolean thermal=thermalAvailable(baseline)&&thermalAvailable(tuned);
        boolean hotBaseline=thermalConcern(baseline),hotTuned=thermalConcern(tuned);
        boolean fpsDown=down(fps,FPS_THRESHOLD),fpsUp=up(fps,FPS_THRESHOLD);
        boolean lowDown=pacing&&(down(low,LOW_THRESHOLD)||down(worst,WORST_LOW_THRESHOLD));
        boolean lowUp=pacing&&(up(low,LOW_THRESHOLD)||up(worst,WORST_LOW_THRESHOLD));
        boolean perfDown=fpsDown||lowDown,perfUp=fpsUp||lowUp;
        boolean power=c.powerComparable&&Double.isFinite(c.powerChange)&&Double.isFinite(c.energyPerFrameChange);
        boolean wattsDown=power&&down(c.powerChange,ENERGY_THRESHOLD),wattsUp=power&&up(c.powerChange,ENERGY_THRESHOLD);
        boolean energyDown=power&&down(c.energyPerFrameChange,ENERGY_THRESHOLD),energyUp=power&&up(c.energyPerFrameChange,ENERGY_THRESHOLD);
        if(fpsDown)notes.add("Average FPS decreased by at least 3%.");
        else if(fpsUp)notes.add("Average FPS increased by at least 3%.");
        if(pacing){
            if(down(low,LOW_THRESHOLD))notes.add("1% low fell by at least 5%.");
            if(up(low,LOW_THRESHOLD))notes.add("1% low rose by at least 5%.");
            if(down(worst,WORST_LOW_THRESHOLD))notes.add("Worst 1% fell by at least 10%.");
            if(up(worst,WORST_LOW_THRESHOLD))notes.add("Worst 1% rose by at least 10%.");
        }
        if(wattsDown)notes.add("Average discharge decreased by at least 5%.");
        else if(wattsUp)notes.add("Average discharge increased by at least 5%.");
        if(energyDown)notes.add("Estimated energy per frame decreased by at least 5%.");
        else if(energyUp)notes.add("Estimated energy per frame increased by at least 5%.");
        if(c.cpuWorkload.status==CpuWorkloadComparison.Status.ACTIVITY_REDISTRIBUTION)
            notes.add("CPU activity shifted between recorded cores; this does not identify the cause or CPU energy cost.");
        if(hotTuned)notes.add("Tuned recording shows thermal pressure or possible thermal degradation.");
        if(hotBaseline)notes.add("Baseline recording shows thermal pressure or possible thermal degradation.");
        if(!power||!pacing||!thermal||hotBaseline||hotTuned||!Double.isFinite(fps)){
            if(!power)notes.add("Comparable unplugged power and FPS/W evidence is missing.");
            if(!pacing)notes.add("Need comparable 1% Low and Worst 1% readings with frame intervals in at least 80% of samples.");
            if(!thermal)notes.add("Need valid thermal status in at least 80% of samples in both recordings.");
            return new TuningVerdict(Status.INCONCLUSIVE,"Inconclusive",
                    "Some results may be useful, but a complete tuning verdict needs comparable performance, power, pacing and thermal evidence without detected thermal pressure.",notes);
        }
        boolean gain=perfUp||energyDown||wattsDown,loss=perfDown||energyUp||wattsUp;
        if(gain&&loss)return new TuningVerdict(Status.TRADE_OFF,"Trade-off",
                "Some measured outcomes improved while others worsened. Review the metrics against your tuning goal before keeping the profile.",notes);
        if(loss)return new TuningVerdict(Status.REGRESSION,"Observed regression",
                "At least one measured outcome worsened without a clear gain. Consider restoring the previous settings and repeating the test.",notes);
        if(energyDown||wattsDown)return new TuningVerdict(Status.EFFICIENCY_IMPROVED,"Observed efficiency improvement",
                energyDown?"Estimated energy per frame decreased without a detected FPS, frame-low or discharge regression."
                        :"Average discharge decreased without a detected FPS, frame-low or energy-per-frame regression.",notes);
        if(perfUp)return new TuningVerdict(Status.PERFORMANCE_IMPROVED,"Observed performance improvement",
                "FPS or captured frame lows improved without a detected power or energy-per-frame regression.",notes);
        return new TuningVerdict(Status.NO_CLEAR_CHANGE,"No clear change",
                "Measured differences stayed below the practical review thresholds. Repeat the workload before drawing a conclusion.",notes);
    }
    private static boolean down(double value,double threshold){return Double.isFinite(value)&&value<=-threshold;}
    private static boolean up(double value,double threshold){return Double.isFinite(value)&&value>=threshold;}
    static boolean hasPacing(SessionComparison c,SessionStatistics baseline,SessionStatistics tuned){
        return c.frameLowsComparable&&Double.isFinite(c.lowChange)&&Double.isFinite(c.worstLowChange)
                &&frameRows(baseline)&&frameRows(tuned);
    }
    private static boolean frameRows(SessionStatistics s){
        return s.session.samples>0&&s.frameSamples/(double)s.session.samples>=.80;
    }
    static boolean thermalAvailable(SessionStatistics s){
        SessionStatistics.Metric m=s.metrics.get("Thermal Status");
        return m!=null&&m.coverage>=.80;
    }
    static boolean thermalConcern(SessionStatistics s){
        // Also withhold a positive verdict if any severe status was recorded,
        // even when the sustained-pressure finding did not reach its duration gate.
        SessionStatistics.Metric m=s.metrics.get("Thermal Status");
        if(m!=null&&m.count>0&&m.max>=3)return true;
        for(SessionFindings.Finding f:s.findings.findings)
            if(f.kind==SessionFindings.Kind.THERMAL_PRESSURE||f.kind==SessionFindings.Kind.THERMAL_DEGRADATION)return true;
        return false;
    }
}
