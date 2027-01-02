// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Offline general guidance only. Never a kernel write or device-specific Advisor verdict. */
public final class KernelGuide {
    private KernelGuide() {}
    public static final class Entry {
        public final String description, recommendation, tradeoff;
        Entry(String description,String recommendation,String tradeoff) {
            this.description=description;this.recommendation=recommendation;this.tradeoff=tradeoff;
        }
        public String text() { return description+"\n\nRecommended: "+recommendation+"\n\nTrade-offs: "+tradeoff; }
    }
    private static String normalize(String label) {
        return label.trim().toLowerCase(Locale.ROOT);
    }
    private static final Map<String,Entry> ENTRIES=build();
    private static Map<String,Entry> build() {
        Map<String,Entry> m=new LinkedHashMap<>();
        add(m,"Minimum frequency","Sets the lowest requested clock for a CPU or GPU policy.","Use the lowest supported normal step for dynamic scaling, unless latency measurements justify a floor.","Higher floors can increase idle and light-load power.");
        add(m,"Maximum frequency","Limits the highest clock a policy may request; thermal and power limits still apply.","Keep the vendor-configured cap for general use; test lower supported steps for efficiency.","Lower caps can reduce FPS or responsiveness.");
        add(m,"CPU governor","Selects how CPU clocks respond to demand.","Schedutil or the vendor's WALT-based governor is a sensible general-use choice when supported. Performance requests maximum allowed clocks; powersave requests minimum; ondemand reacts to load; conservative changes more gradually; userspace accepts external requests.","Governor availability and behavior vary. Performance and powersave are not universal optimization modes.");
        String scaling="Dynamic voltage and frequency scaling (DVFS) adjusts GPU speed and voltage as demand changes. "
                +"An operating point (OPP) pairs a clock speed with a voltage. ";
        String advice="Use this read-only report for reference. If available, use the separate GPU frequency controls to change limits.";
        String caution="Details may show only part of a table. A row number is not a frequency, and listed speeds may be unavailable under heat or power limits.";
        add(m,"GPU scaling (DVFS)",scaling+"The status dump describes the driver state when scanned. The OPP dump lists possible speed and voltage pairs.",advice,caution);
        add(m,"GPU scaling (DVFS v2)",scaling+"Status shows the driver state when scanned. The signed table is a reference list. The working table shows the points the driver uses on this device.",advice,caution);
        add(m,"Mali frequency hints","Minimum and maximum hints suggest a lower and upper GPU speed to the driver. They do not show the current speed or guarantee a limit.",
                "Treat these read-only values as clues. Check the separate GPU frequency limits when available.",
                "The driver can ignore a hint or use different units. A hint alone cannot tell you why the GPU slowed down.");
        add(m,"GPU governor","Selects how GPU clocks respond to workload.","Keep the vendor dynamic governor (such as msm-adreno-tz or simple_ondemand). Performance requests high clocks; powersave requests low clocks; userspace accepts external requests.","Names and behavior vary by driver; fixed clocks can waste energy or cause stutter.");
        add(m,"Global boost","Enables the kernel's global CPU boost capability; it may expose additional frequency steps.","Leave the vendor setting intact for normal use. Test disabling only when measuring sustained efficiency.","Disabling can reduce peak responsiveness or available clocks.");
        add(m,"Policy boost","Controls boost capability for an individual CPU policy.","Keep the vendor policy unless a controlled workload test justifies changing it.","May change supported frequency steps and performance.");
        add(m,"CPU core control","Takes supported CPU cores online or offline.","Keep all normally available cores online and let the scheduler and idle subsystem manage them.","Offlining cores reduces capacity and can disrupt task placement.");
        add(m,"Allowed CPUs","Restricts a task group's permitted CPU cores; parent cpusets and online cores also constrain it.","Preserve Android's task-group masks. Foreground and top-app groups generally need access to performant cores; background groups may use efficiency cores.","Overly narrow masks can cause stalls or increase work on remaining cores.");
        add(m,"Minimum utilization","Uclamp minimum raises the scheduler's perceived utilization floor; it can influence clocks and CPU placement.","Keep task-group-specific vendor values. A zero floor is appropriate for unrestricted tasks when no boost is required.","Higher values can improve latency but increase power. Not a direct frequency or usage limit.");
        add(m,"Maximum utilization","Uclamp maximum bounds the scheduler's utilization hint; it does not directly cap CPU usage.","Keep vendor group values; 100% (or max) is the unrestricted setting.","Lower values can reduce demand signals but hurt performance; shared policies may still run faster.");
        add(m,"Uclamp min","Same utilization floor used for scheduling and frequency selection.","Keep task-group-specific vendor values; zero means no extra floor.","Higher floors can increase energy use.");
        add(m,"Uclamp max","Limits the utilization hint for scheduling and frequency selection.","Keep vendor group values; max or 100% is unrestricted.","Lower values can reduce responsiveness.");
        add(m,"Rate limit","Minimum time between schedutil frequency updates, in microseconds.","Keep the driver-derived or vendor-tuned interval; change only after measuring frequency response.","Shorter intervals react faster but can increase transition work.");
        add(m,"Up rate limit","Minimum interval for upward frequency updates in governors with separate rates.","Keep the vendor interval; test shorter intervals only for measured ramp-up delays.","Faster ramp-up can increase transient power.");
        add(m,"Down rate limit","Minimum interval for downward frequency updates in governors with separate rates.","Keep the vendor interval; test lower values for unnecessarily prolonged high clocks.","Too-short intervals can cause oscillation or stutter.");
        add(m,"Hispeed frequency","Vendor governor frequency floor triggered under sufficiently high load.","Keep the policy-specific vendor value; use supported frequency steps only.","Higher values can increase heat and power.");
        add(m,"Hispeed load","Load threshold used to trigger the governor's high-speed behavior.","Retain vendor tuning; 90% is an example from some Qualcomm-derived kernels, not a universal target.","Lower thresholds trigger high clocks more often.");
        add(m,"RTG boost frequency","Vendor-specific frequency hint for related-task-group boost.","Keep the policy-specific vendor value.","Increasing it can improve responsiveness but raises energy use.");
        add(m,"Conditional hispeed frequency","Vendor-specific conditional high-speed frequency hint.","Keep the existing vendor configuration; semantics vary by WALT branch.","Unverified changes can alter ramp behavior.");
        add(m,"Adaptive level 1","Vendor-specific adaptive frequency level or threshold.","Keep the vendor value; consult the exact kernel implementation before tuning.","Meaning and constraints differ across WALT versions.");
        add(m,"Adaptive level 2","Vendor-specific second adaptive frequency level or threshold.","Keep the vendor value; consult the exact kernel implementation before tuning.","Changing it can alter frequency response.");
        add(m,"Adaptive low frequency","Vendor-specific lower adaptive frequency hint.","Keep the policy-specific vendor setting.","Changes can affect responsiveness and idle consumption.");
        add(m,"Adaptive high frequency","Vendor-specific upper adaptive frequency hint.","Keep the policy-specific vendor setting.","Changes can affect sustained power and latency.");
        add(m,"Predictive load","Allows supported WALT governors to consider predicted workload demand.","Keep vendor tuning; enable or disable only after comparative testing.","Prediction can improve ramp-up or cause unnecessary boosting.");
        add(m,"Governor boost","Adjusts the vendor governor's workload or frequency boost behavior.","Keep the vendor percentage; zero may mean no extra boost in compatible implementations.","Positive boost may increase heat; negative boost may cause stalls.");
        add(m,"Swappiness","Controls how the kernel weighs swapping anonymous memory against reclaiming file cache.","For ZRAM, 100 is a documented Pixel example and a reasonable comparison point, not a universal recommendation. Keep vendor tuning unless memory-pressure tests support a change.","Too little swapping can increase reclaim pressure; too much can add compression or I/O work.");
        add(m,"Dirty ratio","Threshold at which a process generating dirty pages participates in writeback, as a percentage of eligible memory.","Keep the vendor setting and ensure it remains above the background threshold.","Higher values can cause larger write bursts; lower values can increase write frequency.");
        add(m,"Dirty background ratio","Threshold for background writeback of dirty pages.","Keep vendor tuning below the dirty ratio.","Low thresholds increase writeback frequency; high thresholds can defer too much work.");
        add(m,"VFS cache pressure","Controls reclaim preference for filesystem metadata caches.","100 is the upstream conventional balance when the denominator is 100; retain vendor ratios otherwise.","Higher values can increase filesystem lookup work.");
        add(m,"Dirty expiration","Age at which dirty data becomes eligible for periodic writeback, in centiseconds.","Keep vendor tuning; 3000 cs is a conventional upstream reference.","Longer delays can increase data at risk on sudden power loss.");
        add(m,"Dirty writeback interval","Interval between periodic dirty-page writeback wakeups, in centiseconds.","Keep vendor tuning; 500 cs is a conventional upstream reference.","Shorter intervals can increase wakeups; longer intervals defer writes.");
        add(m,"Swap page cluster","Log2 of the number of swap pages read ahead together.","Retain vendor tuning. A small value such as 0 can suit random ZRAM access; test before changing.","Larger clusters can waste reads and memory for random access.");
        add(m,"Compaction proactiveness","Controls how aggressively the kernel compacts memory before allocation pressure.","Keep vendor tuning; 20 is an upstream reference on many kernels.","Aggressive compaction can consume CPU and introduce latency.");
        add(m,"I/O scheduler","Organizes requests before dispatch to a block device.","For UFS or other flash, none or mq-deadline are reasonable candidates if supported; BFQ emphasizes fairness and responsiveness, Kyber targets latency. Keep the vendor selection unless tests favor another.","Scheduler overhead, latency and throughput depend on the device and workload.");
        add(m,"Read-ahead","Limits filesystem read-ahead on a block device, in KiB.","128 KiB is used in some Pixel configurations; retain vendor tuning unless sequential-read tests justify a change.","Excessive read-ahead wastes RAM and I/O; too little can reduce sequential throughput.");
        add(m,"Request queue depth","Limits allocated block requests, with behavior depending on the queue and driver.","128 is a documented Pixel example; retain vendor tuning for your storage device.","Larger queues can increase latency and memory use; smaller queues may limit throughput.");
        add(m,"Request merging","Controls block-request merging: 0 allows all merges, 1 only simple merges, 2 disables merges.","Keep 0 for general use unless driver-specific testing supports a different value.","Disabling merging can reduce CPU search work but increase individual I/O requests.");
        add(m,"Request affinity","Controls CPU placement of I/O completions: 0 no explicit affinity, 1 prefer the submitting CPU group, 2 force the requesting CPU.","1 is a reasonable general-purpose starting point where supported; preserve vendor tuning if different.","Strict affinity may improve locality but concentrate work.");
        add(m,"Rotational storage","Tells the block layer whether the device is rotational.","0 for flash (UFS/eMMC/SSD), 1 for actual rotational media. Do not mislabel hardware.","Incorrect classification can alter scheduler and queue behavior.");
        add(m,"I/O statistics","Enables block I/O accounting.","Keep enabled (1) for diagnostics and normal use.","Disabling removes useful statistics and is not a proven battery optimization.");
        add(m,"Add random","Allows block-device events to contribute entropy.","Keep the vendor setting; predictable flash timing is not a reason to override entropy policy.","Changes affect entropy accounting, not storage speed directly.");
        add(m,"Back seek maximum","BFQ limit for considering backward seeks.","Keep scheduler tuning, especially on flash.","Changing it affects request ordering and fairness.");
        add(m,"Back seek penalty","BFQ cost multiplier for backward seeks.","Keep scheduler tuning.","May change throughput and request selection.");
        add(m,"Async FIFO expiration","BFQ age threshold for asynchronous requests.","Keep scheduler tuning.","Shorter deadlines may reduce delay at the cost of batching.");
        add(m,"Sync FIFO expiration","BFQ age threshold for synchronous requests.","Keep scheduler tuning.","Shorter deadlines can prioritize responsiveness over throughput.");
        add(m,"Low latency","BFQ heuristics favor interactive and soft real-time workloads.","Enabled (1) is reasonable for interactive use when BFQ is selected.","May reduce throughput or strict bandwidth fairness.");
        add(m,"Maximum budget","BFQ service budget in sectors; zero enables automatic sizing where supported.","Prefer automatic sizing (0) if supported, or the vendor value.","Large budgets can increase waiting time for other queues.");
        add(m,"Slice idle","BFQ waiting time for additional requests from a queue.","Keep vendor tuning; shorter or zero idle can suit fast flash but needs testing.","Less idling may improve throughput but reduce service guarantees.");
        add(m,"Sync timeout","BFQ time limit for serving a synchronous queue budget.","Keep scheduler tuning.","Changes trade service fairness against throughput.");
        add(m,"Read latency target","Kyber target for read latency in nanoseconds.","Keep the vendor target; measure latency before adjusting.","Too-low targets may reduce allowed concurrency and throughput.");
        add(m,"Write latency target","Kyber target for write latency in nanoseconds.","Keep the vendor target.","Too-low targets can throttle writes.");
        add(m,"FIFO batch","mq-deadline number of requests dispatched before checking deadlines again.","Keep scheduler tuning; smaller batches favor latency, larger batches throughput.","Too-large batches can delay other requests.");
        add(m,"Front merges","mq-deadline front-merge lookup control.","Keep enabled unless profiling shows lookup overhead is excessive.","Disabling can reduce merging opportunities.");
        add(m,"Priority aging expiration","mq-deadline age at which lower-priority requests become eligible for service.","Keep scheduler tuning.","Shorter aging improves fairness but can reduce high-priority preference.");
        add(m,"Read expiration","mq-deadline read request age target.","Keep scheduler tuning.","Lower values can improve read latency at the cost of write batching.");
        add(m,"Write expiration","mq-deadline write request age target.","Keep scheduler tuning.","Lower values can improve write latency but interfere with reads.");
        add(m,"Writes starved","Number of read dispatch preferences allowed before writes get service.","Keep scheduler tuning.","Higher values favor reads but may delay writes.");
        add(m,"Compression algorithm","Selects how ZRAM compresses swapped pages.","LZ4 or LZO variants favor speed; ZSTD can favor compression. Retain the vendor algorithm unless measured memory pressure justifies a change.","Higher compression can cost more CPU; algorithm changes require an eligible uninitialized device.");
        add(m,"Initialize disk size","Sets ZRAM's logical capacity, not an immediate reservation of that much physical RAM.","Use the vendor-sized swap configuration or a measured workload-based size. No universal fraction of RAM is optimal.","Too-large swap can increase compression/reclaim pressure. HYDRA only initializes eligible blank devices.");
        add(m,"TCP congestion control","Selects how TCP adjusts sending rate in response to congestion.","Keep the ROM choice; CUBIC is a conventional general-purpose option, BBR is a model-based alternative when supported.","Does not directly improve UDP gaming latency; results depend on the network.");
        add(m,"TCP window scaling","Allows larger TCP receive windows.","Enabled (1) for normal networks.","Disabling can limit high-bandwidth or high-latency connections.");
        add(m,"TCP selective ACK","Allows selective acknowledgment of received TCP segments.","Enabled (1) for normal use.","Disabling can worsen loss recovery.");
        add(m,"TCP duplicate SACK","Reports duplicate segments to improve TCP loss recovery.","Enabled (1) for normal use.","Disabling removes useful feedback.");
        add(m,"TCP slow start after idle","Reduces sending window after an idle period.","Keep enabled for normal congestion behavior.","Disabling may cause bursts after idle and worsen congestion.");
        add(m,"TCP timestamps","Adds TCP timing information for RTT estimation and protection against old segments.","Keep enabled (1) with randomized offsets where supported.","Disabling removes timing and sequence protection features.");
        add(m,"TCP ECN","Negotiates explicit congestion notification instead of relying only on packet loss.","Keep the ROM mode; mode 2 accepts incoming ECN without requesting it on outgoing connections in conventional kernels.","Behavior varies by kernel and network compatibility.");
        add(m,"TCP Fast Open","Allows data during TCP connection establishment where supported.","Keep the ROM bitmask; 1 enables client support, 2 server support, 3 both on conventional kernels.","Applications and peers must support it; middleboxes can interfere.");
        add(m,"Transmit queue","Controls the software transmit queue length for a network interface.","Keep driver and ROM tuning.","Large queues may increase latency; small queues may reduce throughput.");
        add(m,"SELinux","Enforces Android mandatory access-control policy.","Enforcing (1), always for normal use.","Permissive removes important security protections.");
        add(m,"Light Doze","Android's lighter idle power-saving state.","Enabled for normal use.","Disabling can increase standby drain.");
        add(m,"Deep Doze","Android's deeper idle power-saving state.","Enabled for normal use.","Disabling can increase standby drain.");
        add(m,"Userspace kernel logging","Controls userspace writes to the kernel log.","Keep rate limiting or the vendor policy.","Disabling may hide diagnostics; unrestricted logging can add overhead.");
        add(m,"Kernel logger","Vendor-specific kernel logging switch.","Keep the vendor setting to preserve diagnostics.","Disabling can hide useful crash evidence.");
        add(m,"Logger mode","Vendor-specific logging control.","Keep vendor configuration.","Meaning varies; changes may hide diagnostics.");
        add(m,"Filesystem leases","Allows applications to request filesystem leases.","Keep enabled where supported.","Disabling may affect applications relying on leases.");
        add(m,"Lease break time (s)","Time allowed for a filesystem lease to be broken.","Keep the vendor or kernel value.","Changes can affect application coordination and wait time.");
        add(m,"Power-efficient workqueues","Allows eligible workqueues to favor power-efficient placement.","Keep vendor tuning; enabling can be tested for standby efficiency where writable.","May change locality and scheduling latency; some kernels reject runtime writes.");
        add(m,"Kernel samepage merging","KSM scans eligible memory for identical pages to share.","Keep vendor policy; enable only if memory savings justify scan cost.","Scanning consumes CPU; disabling may reduce future sharing.");
        add(m,"KSM sleep (ms)","Time between KSM scan batches.","Keep vendor tuning; longer intervals reduce scan frequency.","Too-long intervals delay memory savings.");
        add(m,"KSM pages to scan","Number of pages KSM examines per scan batch.","Keep vendor tuning; adjust with measured sharing and CPU cost.","Larger batches can increase CPU usage.");
        add(m,"UKSM","Vendor alternative to KSM for merging identical pages.","Keep the vendor policy.","Implementation varies; scanning may increase power.");
        add(m,"KCAL red","Adjusts the display red-channel gain.","Keep calibrated vendor settings unless adjusting color to preference.","Changes can distort color accuracy.");
        add(m,"KCAL green","Adjusts the display green-channel gain.","Keep calibrated vendor settings unless adjusting color to preference.","Changes can distort color accuracy.");
        add(m,"KCAL blue","Adjusts the display blue-channel gain.","Keep calibrated vendor settings unless adjusting color to preference.","Changes can distort color accuracy.");
        add(m,"KCAL","Enables supported kernel display color adjustment.","Keep vendor calibration or use personal preference.","Changes can affect color accuracy.");
        add(m,"KCAL saturation","Changes display color saturation.","Keep calibrated vendor value.","Excessive saturation can clip or distort colors.");
        add(m,"KCAL contrast","Changes display contrast.","Keep calibrated vendor value.","Excessive contrast can clip shadow or highlight detail.");
        add(m,"K-Lapse mode","Vendor-specific time or state-based color adjustment mode.","Keep vendor value or configure only after checking the exact implementation.","Mode numbers are not universal.");
        add(m,"K-Lapse start minute","Start time in minutes after midnight for a supported K-Lapse schedule.","Set according to personal preference.","Incorrect times can activate unexpected color changes.");
        add(m,"K-Lapse stop minute","End time in minutes after midnight for a supported K-Lapse schedule.","Set according to personal preference.","Incorrect times can activate unexpected color changes.");
        add(m,"K-Lapse target R","Target red-channel level for a K-Lapse transition.","Keep calibrated settings or tune to personal preference.","Changes can distort colors.");
        add(m,"K-Lapse target G","Target green-channel level for a K-Lapse transition.","Keep calibrated settings or tune to personal preference.","Changes can distort colors.");
        add(m,"K-Lapse target B","Target blue-channel level for a K-Lapse transition.","Keep calibrated settings or tune to personal preference.","Changes can distort colors.");
        add(m,"Speaker gain","Vendor audio gain adjustment for the speaker.","Keep calibrated vendor gain; lower playback volume before testing.","Positive gain can distort audio, harm hearing or damage speakers.");
        add(m,"Microphone gain","Vendor audio gain adjustment for the microphone.","Keep calibrated vendor gain.","Excessive gain can clip recordings or increase noise.");
        add(m,"Double tap to wake","Enables waking with a supported double-tap gesture.","Personal preference; leave vendor setting for predictable behavior.","May increase standby consumption on some devices.");
        add(m,"Sweep to sleep","Enables a supported gesture to turn off the display.","Personal preference.","May conflict with touch gestures.");
        add(m,"Vibration amplitude","Adjusts intensity on supported haptic drivers.","Use vendor calibration or a comfortable lower intensity.","Excessive values can cause uncomfortable vibration.");
        add(m,"Vibration level","Adjusts a vendor-specific haptic intensity level.","Use vendor calibration or a comfortable lower intensity.","Scale varies by device.");
        add(m,"Battery charge limit (%)","Requests a charging ceiling through a supported battery driver.","80% can be a practical optional longevity target; use 100% when full runtime is needed.","A lower ceiling reduces available runtime; enforcement depends on the driver.");
        add(m,"Thermal profiles","Selects vendor-defined thermal management behavior.","Keep the normal vendor profile; never disable thermal protection.","Aggressive profiles may increase heat or reduce sustained performance.");
        add(m,"Strict guarantees","BFQ's stricter service guarantees can favor predictability over throughput.","Read-only in HYDRA; keep the vendor policy.","May reduce throughput on some storage.");
        add(m,"Async depth","Controls or reports the allowed asynchronous request depth, depending on the scheduler.","Read-only in HYDRA; keep the scheduler policy.","Affects parallelism and latency.");
        add(m,"Minimum free memory","Memory reserve used to establish VM watermarks.","Read-only; leave vendor tuning intact.","An inadequate reserve can cause allocation failures.");
        add(m,"Watermark scale factor","Controls the distance between reclaim watermarks.","Read-only; keep vendor tuning.","Changes can increase reclaim frequency or reserve more RAM.");
        add(m,"Watermark boost factor","Controls reclaim-watermark increases following fragmentation.","Read-only; keep vendor tuning.","Aggressive reclaim can add CPU work.");
        add(m,"VFS cache pressure denominator","Reference denominator for the VFS cache-pressure ratio on supported kernels.","Read-only; interpret together with VFS cache pressure.","The same numerator can have different effects with a different denominator.");
        add(m,"VMA swap readahead","Controls whether supported swap readahead follows virtual memory access patterns.","Read-only; leave vendor tuning intact.","May change swap-in latency and extra reads.");
        add(m,"TCP receive buffer","TCP receive buffer size limits and targets.","Read-only; keep vendor autotuning.","Changes affect memory and throughput.");
        add(m,"TCP send buffer","TCP send buffer size limits and targets.","Read-only; keep vendor autotuning.","Changes affect memory and throughput.");
        add(m,"Kernel log levels","Logging severity thresholds used by the kernel.","Read-only in HYDRA.","Log policy affects diagnostic visibility.");
        add(m,"Available entropy","Kernel-reported entropy availability.","Read-only; no tuning needed.","Not a performance score.");
        add(m,"Filesystem sync","Reports vendor filesystem synchronization behavior.","Read-only; preserve data-integrity protections.","Disabling sync can risk data loss.");
        add(m,"Filesystem sync (vendor)","Reports the vendor synchronization interface.","Read-only; preserve data-integrity protections.","Disabling sync can risk data loss.");
        add(m,"Dynamic fsync","Reports a vendor-specific synchronization policy.","Read-only; preserve data-integrity protections.","Behavior and risk vary by implementation.");
        add(m,"KSM pages shared","Count of shared KSM pages.","Read-only; inspect alongside scanning cost.","A count alone does not measure net power savings.");
        add(m,"KSM pages sharing","Count of additional mappings using shared KSM pages.","Read-only; use as a memory-sharing indicator.","Does not measure scanning overhead.");
        add(m,"Boeffla wakelock block list","Reports vendor wakelock blocking configuration.","Read-only; do not block arbitrary wakelocks.","Blocking can disrupt device functions.");
        add(m,"WLAN wake control","Reports a vendor WLAN wake setting.","Read-only; preserve connectivity behavior.","Changes may affect notifications or network reliability.");
        add(m,"IPA wake control","Reports a vendor network accelerator wake setting.","Read-only; preserve vendor behavior.","Changes may affect connectivity.");
        add(m,"KCAL RGB","Reports a vendor display color calibration value.","Read-only in HYDRA.","Color changes can affect accuracy.");
        add(m,"Headphone gain","Reports vendor headphone gain.","Read-only; keep safe calibrated levels.","Excessive gain can harm hearing.");
        add(m,"Faux headphone gain","Reports a vendor headphone gain interface.","Read-only; keep safe calibrated levels.","Excessive gain can harm hearing.");
        add(m,"Boeffla headphone gain","Reports a vendor headphone volume interface.","Read-only; keep safe calibrated levels.","Excessive gain can harm hearing.");
        add(m,"Sweep to wake","Reports a supported wake gesture configuration.","Read-only; use vendor behavior.","May affect standby consumption.");
        add(m,"Vibration voltage","Reports a vendor haptic voltage setting.","Read-only; keep hardware calibration.","Improper voltage can damage hardware.");
        add(m,"Power suspend mode","Reports vendor power-suspend behavior.","Read-only; keep vendor policy.","Changes can affect sleep and wake reliability.");
        add(m,"GPU idle timer (ms)","Sets how long the KGSL driver waits before checking whether the GPU can idle.","Keep the observed value unless you are comparing wake latency and idle consumption.","A longer wait can waste power. A shorter wait can delay work on wake. Some drivers round the request.");
        add(m,"CPU idle governor","Selects eligible CPU idle states according to expected idle time and latency.","Read-only; keep vendor governor.","Idle-state choices trade wake latency against power.");
        add(m,"CPU0 idle state","Reports an exposed CPU idle state name.","Read-only; no tuning needed.","A name alone does not establish residency.");
        add(m,"Battery charge start (%)","Reports the driver's charging restart threshold.","Read-only; interpret with the charging ceiling.","Support and hysteresis vary by driver.");
        add(m,"Charge current limit (µA)","Reports a driver's charging current limit.","Read-only; preserve charging and thermal protections.","Unsafe changes can increase heat or damage the battery.");
        add(m,"WireGuard version","Reports the installed kernel WireGuard version.","Read-only; no tuning needed.","Version alone does not measure network performance.");
        add(m,"K-Lapse version","Reports the vendor color-adjustment module version.","Read-only; no tuning needed.","Features depend on the implementation.");
        return Collections.unmodifiableMap(m);
    }
    private static void add(Map<String,Entry> m,String label,String description,String recommendation,String tradeoff) {
        if(m.put(normalize(label),new Entry(description,recommendation,tradeoff))!=null)
            throw new IllegalStateException("Duplicate guide: "+label);
    }
    public static Entry find(String label,boolean gpu) {
        if(label==null)return null;
        String key=normalize(label.replace(" • Pending",""));
        if("governor".equals(key))key=gpu?"gpu governor":"cpu governor";
        if("minimum".equals(key))key="minimum frequency";
        if("maximum".equals(key))key="maximum frequency";
        if("current compression".equals(key))key="compression algorithm";
        if("disk size".equals(key))key="initialize disk size";
        if(key.endsWith(" transmit queue"))key="transmit queue";
        return ENTRIES.get(key);
    }
}
