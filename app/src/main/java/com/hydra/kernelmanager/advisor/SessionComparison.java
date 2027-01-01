// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

/** Offline comparison of recordings, not proof of an identical workload or causality. */
public final class SessionComparison {
    public final List<String> blockers, powerBlockers;
    public final boolean performanceComparable, powerComparable, frameLowsComparable;
    public final double fpsChange, lowChange, worstLowChange, powerChange, efficiencyChange, energyPerFrameChange;
    enum DurationMatch { HIGH, MODERATE, LOW }
    static DurationMatch durationMatch(double first,double second){
        double ratio=Math.min(first,second)/Math.max(first,second);
        return ratio>=.80?DurationMatch.HIGH:ratio>=.50?DurationMatch.MODERATE:DurationMatch.LOW;
    }
    static boolean matchingFps(double a,double b){
        return a>0&&b>0&&Double.isFinite(a)&&Double.isFinite(b)&&Math.min(a,b)>=.90*Math.max(a,b);
    }
    final DurationMatch durationMatch;
    final TuningVerdict verdict;
    final CpuWorkloadComparison cpuWorkload;
    private SessionComparison(List<String> blockers,List<String> powerBlockers,boolean frames,
            SessionStatistics a,SessionStatistics b){
        this.blockers=Collections.unmodifiableList(new ArrayList<>(blockers));
        this.powerBlockers=Collections.unmodifiableList(new ArrayList<>(powerBlockers));
        durationMatch=durationMatch(a.session.durationSeconds,b.session.durationSeconds);
        performanceComparable=blockers.isEmpty();
        powerComparable=performanceComparable&&powerBlockers.isEmpty();
        frameLowsComparable=performanceComparable&&frames;
        cpuWorkload=CpuWorkloadComparison.assess(a.findings.cpuWorkload,b.findings.cpuWorkload,performanceComparable);
        fpsChange=performanceComparable?change(a.session.averageFps,b.session.averageFps):Double.NaN;
        lowChange=frameLowsComparable?change(a.onePercentLow,b.onePercentLow):Double.NaN;
        worstLowChange=frameLowsComparable?change(a.worstOnePercentLow,b.worstOnePercentLow):Double.NaN;
        powerChange=powerComparable?change(a.averageDischargeWatts,b.averageDischargeWatts):Double.NaN;
        efficiencyChange=powerComparable?change(a.fpsPerWatt,b.fpsPerWatt):Double.NaN;
        energyPerFrameChange=powerComparable?change(1/a.fpsPerWatt,1/b.fpsPerWatt):Double.NaN;
        verdict=TuningVerdict.assess(this,a,b);
    }
    public static SessionComparison assess(SessionStatistics a,SessionStatistics b){
        Objects.requireNonNull(a);Objects.requireNonNull(b);
        List<String> blockers=new ArrayList<>(),power=new ArrayList<>();
        for(String key:new String[]{"Device","Meta Build fingerprint","Meta Kernel"}){
            if(!sameKnown(a.session.metadata.get(key),b.session.metadata.get(key)))
                blockers.add("Different or missing "+key.replace("Meta ","").toLowerCase(Locale.ROOT)+".");
        }
        if(a.mixedApps||b.mixedApps||!sameKnown(a.session.mainApp,b.session.mainApp)
                ||a.dominantAppCoverage<.90||b.dominantAppCoverage<.90)
            blockers.add("Record one matching app in both sessions.");
        if(a.mixedFpsSources||b.mixedFpsSources||!sameKnown(a.fpsSource,b.fpsSource))
            blockers.add("Use the same app FPS measurement source.");
        if(!sameKnown(a.accessMode,b.accessMode))
            blockers.add("Use the same recorded access mode.");
        double first=a.session.durationSeconds,second=b.session.durationSeconds;
        if(!Double.isFinite(first)||!Double.isFinite(second)||first<120||second<120)
            blockers.add("Record at least two minutes in each session.");
        if(!usable(a)||!usable(b))blockers.add("Insufficient aligned gameplay evidence.");
        if(!positive(a.session.averageFps)||!positive(b.session.averageFps))
            blockers.add("Valid average FPS is required.");
        if(!SessionRecommendations.canEvaluateDischarge(a)||!SessionRecommendations.canEvaluateDischarge(b))
            power.add("Record unplugged with at least 80% valid discharge coverage.");
        if(!positive(a.fpsPerWatt)||!positive(b.fpsPerWatt)
                ||!positive(a.averageDischargeWatts)||!positive(b.averageDischargeWatts))
            power.add("Matched FPS and discharge data are incomplete.");
        boolean frames=positive(a.onePercentLow)&&positive(b.onePercentLow)
                &&positive(a.worstOnePercentLow)&&positive(b.worstOnePercentLow)
                &&a.frameCount>=1000&&b.frameCount>=1000&&a.gapRows==0&&b.gapRows==0
                &&a.invalidIntervals==0&&b.invalidIntervals==0&&a.longIntervals==0&&b.longIntervals==0;
        return new SessionComparison(blockers,power,frames,a,b);
    }
    private static boolean usable(SessionStatistics s){
        for(SessionFindings.Finding f:s.findings.findings)
            if(f.kind==SessionFindings.Kind.INSUFFICIENT_DATA)return false;
        return s.findings.alignedCoverage>=.80&&s.appFpsSamples>=s.session.samples*.80;
    }
    private static boolean positive(double v){return Double.isFinite(v)&&v>0;}
    private static boolean sameKnown(String a,String b){
        return a!=null&&b!=null&&!a.trim().isEmpty()&&a.equals(b)
                &&!Arrays.asList("unknown","unavailable","n/a","-").contains(a.trim().toLowerCase(Locale.ROOT));
    }
    static double change(double baseline,double tuned){
        return positive(baseline)&&Double.isFinite(tuned)&&tuned>=0?100*(tuned-baseline)/baseline:Double.NaN;
    }
}
