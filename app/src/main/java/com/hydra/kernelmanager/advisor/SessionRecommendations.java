// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import java.util.*;

/** Read-only trial suggestions. A candidate is not a profile, approval or kernel write.
 * Frequency comparisons convert ONYX MHz to the supported KGSL devfreq Hz.
 */
public final class SessionRecommendations {
    public enum Status { NOT_ELIGIBLE, CHECK_HARDWARE, NO_SUPPORTED_TRIAL, TRIAL_AVAILABLE }
    public enum Direction { LOWER, RAISE }
    public static final class Identity {
        public final String device,deviceWithSoc,fingerprint,kernel;
        public Identity(String device,String deviceWithSoc,String fingerprint,String kernel){
            this.device=device;this.deviceWithSoc=deviceWithSoc;this.fingerprint=fingerprint;this.kernel=kernel;
        }
        public boolean matches(Map<String,String> metadata){
            String recorded=metadata.get("Device");
            return present(recorded)&&(recorded.equals(device)||recorded.equals(deviceWithSoc))
                    &&present(fingerprint)&&fingerprint.equals(metadata.get("Meta Build fingerprint"))
                    &&present(kernel)&&kernel.equals(metadata.get("Meta Kernel"));
        }
        private static boolean present(String s){
            return s!=null&&!s.trim().isEmpty()&&!"unknown".equalsIgnoreCase(s)&&!"unavailable".equalsIgnoreCase(s);
        }
    }
    public static final class Trial {
        public final Direction direction;
        public final String key;
        /** Native kernel Hz; old value is a reviewed local snapshot, not recorded session settings. */
        public final long expected,requested;
        public final String reason,risk;
        private Trial(Direction direction,long expected,long requested,String reason,String risk){
            this.direction=direction;this.expected=expected;this.requested=requested;
            key=GpuLimitTransaction.PATH+"/max_freq";
            if(!TuningProfile.valid(key,Long.toString(requested)))throw new IllegalArgumentException("Unsupported trial");
            this.reason=reason;this.risk=risk;
        }
    }
    public final Status status;
    public final String message;
    public final Trial trial;
    private SessionRecommendations(Status status,String message,Trial trial){
        this.status=status;this.message=message;this.trial=trial;
    }
    private static SessionRecommendations result(Status status,String message){
        return new SessionRecommendations(status,message,null);
    }
    private static boolean has(SessionStatistics stats,SessionFindings.Kind kind){
        for(SessionFindings.Finding finding:stats.findings.findings)if(finding.kind==kind)return true;
        return false;
    }
    private static boolean covered(SessionStatistics.Metric m){return m!=null&&m.coverage>=.80;}
    public static SessionRecommendations assess(SessionStatistics stats,Identity local,HardwareSnapshot hardware){
        if(stats==null)return result(Status.NOT_ELIGIBLE,"Open a recorded session first.");
        if(has(stats,SessionFindings.Kind.INSUFFICIENT_DATA)||stats.session.durationSeconds<120)
            return result(Status.NOT_ELIGIBLE,"Record at least two minutes of comparable gameplay before trying kernel changes.");
        if(has(stats,SessionFindings.Kind.THERMAL_PRESSURE)||has(stats,SessionFindings.Kind.THERMAL_DEGRADATION))
            return result(Status.NOT_ELIGIBLE,"Thermal pressure detected. Improve cooling or reduce the game's graphics settings before tuning. Keep thermal protection enabled.");
        if(has(stats,SessionFindings.Kind.CPU_PRESSURE))
            return result(Status.NOT_ELIGIBLE,"Possible CPU pressure. A busy core alone does not identify the responsible game thread or a safe CPU policy change. No frequency change suggested yet.");
        boolean lower=has(stats,SessionFindings.Kind.GPU_HEADROOM)
                &&!has(stats,SessionFindings.Kind.FPS_VARIATION)&&!has(stats,SessionFindings.Kind.FRAME_PACING);
        boolean raise=has(stats,SessionFindings.Kind.GPU_PRESSURE)&&!lower;
        if(!lower&&!raise)return result(Status.NOT_ELIGIBLE,"No sufficiently supported frequency trial. Keep your current settings and collect another representative recording if needed.");
        if(local==null||!local.matches(stats.session.metadata))
            return result(Status.NOT_ELIGIBLE,"Recording device, build fingerprint or kernel does not match this device, or metadata is missing. General findings remain available; record a fresh local session for tuning.");
        SessionStatistics.Metric frequency=stats.metrics.get("GPU Frequency (MHz)");
        SessionStatistics.Metric thermal=stats.metrics.get("Thermal Status");
        if(!covered(frequency)||!Double.isFinite(frequency.max)||frequency.max<=0)
            return result(Status.NOT_ELIGIBLE,"GPU clock readings are missing or incomplete. Record with GPU utilization and GPU frequency enabled, using Root if needed.");
        if(!covered(thermal)||thermal.min<0||thermal.max>(raise?1:2))
            return result(Status.NOT_ELIGIBLE,"Reliable low thermal-status readings are needed for a frequency trial. No change suggested.");
        if(stats.chargingSamples>0)return result(Status.NOT_ELIGIBLE,"Charging was detected. Record unplugged for a comparable tuning trial.");
        if(lower&&SessionStatistics.coverage(stats.dischargeSeconds,stats.session.durationSeconds)<.80)
            return result(Status.NOT_ELIGIBLE,"Record with valid battery discharge readings to evaluate an efficiency trial.");
        SessionFindings evidence=stats.findings;
        if(lower&&(evidence.stableLowGpuFrequencyCoverage<.80||!Double.isFinite(evidence.stableLowGpuMeanMhz)))
            return result(Status.NOT_ELIGIBLE,"GPU clocks were not consistently measured during low-load, stable gameplay.");
        if(raise&&(evidence.slowBusyGpuFrequencyCoverage<.60||!Double.isFinite(evidence.slowBusyGpuMeanMhz)))
            return result(Status.NOT_ELIGIBLE,"GPU clocks were not consistently measured during saturated, slower gameplay.");
        if(hardware==null||!hardware.loaded(HardwareSnapshot.Page.GPU))
            return result(Status.CHECK_HARDWARE,"A possible "+(lower?"efficiency":"performance")+" trial was found. Check the current local GPU frequency table.");
        HardwareSnapshot.Device devfreq=null,kgsl=null;
        for(HardwareSnapshot.Device d:hardware.gpu){
            if(GpuLimitTransaction.PATH.equals(d.path))devfreq=d;
            if("/sys/class/kgsl/kgsl-3d0".equals(d.path))kgsl=d;
        }
        GpuLimitTransaction.Capabilities caps=GpuLimitTransaction.inspect(devfreq);
        if(!caps.canEdit(GpuLimitTransaction.Limit.MAX))
            return result(Status.NO_SUPPORTED_TRIAL,"This device does not expose a supported writable GPU maximum frequency table.");
        long current=caps.max;
        double peakHz=frequency.max*1000000.0;
        // Recording does not carry configured limits: require observed clocks to be
        // consistent with today's maximum, never assert the same historical cap.
        if(peakHz>current*1.02||peakHz<current*.95)
            return result(Status.NO_SUPPORTED_TRIAL,"Recorded peak GPU clock does not closely match the current maximum. Re-record with your current settings before tuning.");
        long vendorCeiling=GpuLimitTransaction.warningCeiling(caps,GpuLimitTransaction.reportedCeiling(kgsl,caps));
        if(vendorCeiling>0&&vendorCeiling<current)
            return result(Status.NO_SUPPORTED_TRIAL,"A separate reported GPU ceiling is below the configured maximum. Resolve the constraint before testing.");
        List<Long> steps=caps.choices(GpuLimitTransaction.Limit.MAX);
        int index=steps.indexOf(current),nextIndex=index+(lower?-1:1);
        if(index<0||nextIndex<0||nextIndex>=steps.size())
            return result(Status.NO_SUPPORTED_TRIAL,"No adjacent supported GPU frequency step is available in the suggested direction.");
        long next=steps.get(nextIndex);
        if(Math.abs(next-current)/(double)current>.15||(vendorCeiling>0&&next>vendorCeiling)
                ||!TuningProfile.valid(GpuLimitTransaction.PATH+"/max_freq",Long.toString(next)))
            return result(Status.NO_SUPPORTED_TRIAL,"The adjacent frequency step exceeds the conservative 15% trial limit or another supported bound.");
        if(lower&&evidence.stableLowGpuMeanMhz*1000000.0>next*.95)
            return result(Status.NO_SUPPORTED_TRIAL,"The usual GPU clock is too close to or above the lower step. Avoid reducing the maximum on this evidence.");
        if(raise&&evidence.slowBusyGpuMeanMhz*1000000.0<current*.95)
            return result(Status.NO_SUPPORTED_TRIAL,"The GPU was not consistently close to the current cap during slower gameplay. Raising it is not supported by the evidence.");
        Trial trial=new Trial(lower?Direction.LOWER:Direction.RAISE,current,next,
                lower?"Low GPU usage during stable gameplay, with typical GPU clocks below the candidate. Test one lower supported maximum."
                     :"GPU saturation during slower gameplay, with recorded clocks near the current maximum. Test one higher supported maximum.",
                lower?"May reduce boost power but can lower FPS or worsen frame pacing. Compare the same workload and restore the original limit if performance falls."
                     :"May increase FPS but can increase heat and battery drain. Stop if thermal pressure rises; never bypass thermal protections.");
        return new SessionRecommendations(Status.TRIAL_AVAILABLE,
                "Experimental, one-step trial. Hardware values are from this check; recorded configuration is not known. Metadata matching is not proof that the recording came from this physical device.",trial);
    }
}
