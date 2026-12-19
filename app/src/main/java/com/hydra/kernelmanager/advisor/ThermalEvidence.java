// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;
import static com.hydra.kernelmanager.advisor.SessionFindings.Kind.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.has;

/** Durations use the same aligned gameplay intervals as workload demand.
 * A critical sample vetoes tuning even if it falls next to a gap. */
final class ThermalEvidence {
    static final String COOL="Critical thermal status or higher. Let the device cool and record again before tuning.";
    static final String SEVERE="Thermal throttling risk. Higher clocks may worsen sustained performance. Improve cooling or check Balanced or Battery for thermal optimization.";
    static final String FALLBACK="Keep current limits. Try lowering graphics settings or the in-game FPS cap.";
    final Map<Integer,WorkloadDemand> earlyCpu=new HashMap<>();
    WorkloadDemand earlyGpu;
    int peak=-1;
    double valid,hot,earlyDuration;
    private double earlyFps,earlyTime,hotFps;
    boolean temperatureDecline;

    void observe(double status,double priorDuration,Map<Integer,WorkloadDemand> cpu,WorkloadDemand gpu){
        if(!Double.isFinite(status))return;
        if(peak<2&&status>=2&&status<4&&priorDuration>0){
            earlyDuration=priorDuration;
            earlyGpu=gpu.snapshot();
            cpu.forEach((core,demand)->earlyCpu.put(core,demand.snapshot()));
        }
        peak=Math.max(peak,(int)status);
    }

    void interval(double a,double b,double dt,double fps){
        if(!Double.isFinite(a)||!Double.isFinite(b))return;
        valid+=dt;
        // Require confirmation at both ends. Do not infer when a transition occurred.
        if(a>=2&&b>=2){
            hot+=dt;
            hotFps+=fps*dt;
        }
        if(peak>=2)return;
        earlyTime+=dt;
        earlyFps+=fps*dt;
    }

    boolean reliable(SessionStatistics s){
        return s.session.durationSeconds>0&&valid+1e-9>=s.session.durationSeconds*.80
                &&s.metrics.get("Thermal Status").coverage>=.80;
    }

    boolean eligible(SessionStatistics s){
        double duration=s.session.durationSeconds;
        return duration>=300&&peak<4&&reliable(s)&&hot+1e-9>=Math.max(30,duration*.10)
                &&!has(s,INSUFFICIENT_DATA);
    }

    boolean slowdown(SessionStatistics s){
        return temperatureDecline||has(s,THERMAL_DEGRADATION)
                ||(earlyTime>=20&&hot>=20&&earlyFps/earlyTime>=20&&hotFps/hot<=.85*earlyFps/earlyTime);
    }

    String details(SessionStatistics s){
        List<String> values=new ArrayList<>();
        for(String name:new String[]{"CPU Temperature","GPU Temperature","SoC sensor"}){
            SessionStatistics.Metric m=s.metrics.get(name+" (°C)");
            if(m!=null&&m.count>0)values.add(String.format(Locale.US,"%s %.1f°C",name.split(" ")[0],m.max));
        }
        return String.format(Locale.US,"Moderate or Severe for %.1f of %.1f seconds. ",hot,s.session.durationSeconds)
                +(earlyDuration>0?"Demand must fit both before pressure and throughout the recording."
                :"No earlier interval available. Only full-session demand was available.")
                +(values.isEmpty()?"":" Measured peaks · "+String.join(", ",values)+".");
    }
}
