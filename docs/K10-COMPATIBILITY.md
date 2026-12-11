# K10 — Hardware compatibility expansion

Status: K10.1 and K10.2a implemented; K10.2b live read-only discovery and diagnostics implemented. K10.2b passed Snapdragon testing and follow-up build; K10.3a.1 build passed; K10.3a.2 experimental manual root transport and controls implemented, pending build and hardware validation. This inventory records candidates, not a supported-device list.

## Reference evidence

- SmartPack Kernel Manager, master tree c886fc8eae90e74fcc6784813be28feca5b54080: [GPUFreq.java](https://github.com/SmartPack/SmartPack-Kernel-Manager/blob/master/app/src/main/java/com/smartpack/kernelmanager/utils/kernel/gpu/GPUFreq.java) and [CPUFreq.java](https://github.com/SmartPack/SmartPack-Kernel-Manager/blob/master/app/src/main/java/com/smartpack/kernelmanager/utils/kernel/cpu/CPUFreq.java). Reviewed blobs 25861a902e953324117132052b1b6286845d06bb and 2066f3a71768063dd529166a51e1f8f1b8a7f052.
- Kernel Adiutor, master tree 9468630c065739bedf42136bca6bbaf4dfb9cabb: [GPUFreq.java](https://github.com/Grarak/KernelAdiutor/blob/master/app/src/main/java/com/grarak/kerneladiutor/utils/kernel/gpu/GPUFreq.java) and [CPUFreq.java](https://github.com/Grarak/KernelAdiutor/blob/master/app/src/main/java/com/grarak/kerneladiutor/utils/kernel/cpu/CPUFreq.java). Both projects share ancestry; agreement is not independent validation.
- [Linux CPUFreq](https://docs.kernel.org/admin-guide/pm/cpufreq.html), [devfreq ABI](https://github.com/torvalds/linux/blob/master/Documentation/ABI/testing/sysfs-class-devfreq), [cgroup v2](https://docs.kernel.org/admin-guide/cgroup-v2.html), [utilization clamping](https://docs.kernel.org/scheduler/sched-util-clamp.html).
- [SmartPack issue #122](https://github.com/SmartPack/SmartPack-Kernel-Manager/issues/122): user-reported vendor Mali interface; not evidence that SmartPack implements it.
- [MKM GPU interface guide](https://github.com/zenithblue-oss/mkm/blob/main/docs/gpu_tuning.md): supplementary discovery leads for modern Mali, Xclipse and PowerVR; check driver source and device dumps before writes.

Path facts and behavior are reference material; no upstream implementation copied. If code is reused later, verify license compatibility and retain required notices and attribution.

## Existing HYDRA audit

| Subsystem | Current behavior | Compatibility gap |
|---|---|---|
| CPUFreq | policyN discovery, typed min/max/governor, related cores | Legacy cpuN/cpufreq-only topology; missing tables; aliases and shared domains |
| GPU | KGSL and GPU-like class/devfreq entries discovered | Only KGSL devfreq is editable/profile-compatible; name substring is not sufficient proof of GPU identity |
| Governor tuning | Active per-policy WALT attributes | Global/shared and per-policy schedutil; other governors require their own validation |
| CPU groups | /dev/cpuset and /dev/cpuctl typed controls; other groups discovered | cgroup v2 mount/layout and effective-mask semantics; vendor variants |
| Memory/storage | VM, ZRAM, common block queue controls | Unusual interfaces stay unsupported; do not broaden blindly |
| Profiles | Typed path keys, device+kernel identity, baseline union, strict verification | New adapter keys must be validated throughout serialization, backup/import, planning, recovery and readback |
| Advisor | CPU policy topology, KGSL GPU bounds, ONYX MHz data | Exact GPU identity and units; abstain when recording cannot be mapped to one supported GPU |

DiscoveryCommands already enumerates /sys/class/devfreq and filters GPU-like names. HardwareSnapshot refresh currently replaces only KGSL entries in GPU scope. GpuLimitTransaction, GpuGovernorTransaction, MainActivity, RootController, ProfileLiveNodes, ProfilePlanner, RootAutoProfileEngine, TuningProfile, ProfileDraft, SessionRecommendations and AdvisorTrialProfile require review before any new GPU write interface is enabled. Also audit restore history, backup/profile exchange, staged changes and tests. RootSession's existing typed transaction and direct IO design should be reused, not bypassed.

## Candidate inventory

| Interface | Paths / nodes | Native unit / caveat | Plan |
|---|---|---|---|
| Current KGSL | /sys/class/kgsl/kgsl-3d0/devfreq/{min_freq,max_freq,available_frequencies,governor,available_governors}; parent max_gpuclk | Hz; current vendor-ceiling behavior retained | Regression control |
| Standard GPU devfreq | /sys/class/devfreq/<GPU>/ with same node names; platform/misc aliases | Standard Hz; verify identity and table; zero can mean no requested limit, not 0 MHz | First new adapter |
| Mali (Tensor, MediaTek, Exynos, others) | Class devfreq, /sys/class/misc/mali0/device/devfreq/<GPU>, platform devfreq aliases | Standard devfreq semantics only when driver evidence agrees | First wave via standard adapter |
| Xclipse / PowerVR | GPU-specific class devfreq or platform aliases | Identify real driver; not all devices expose writable nodes | First wave when standard ABI confirmed |
| Vendor Mali | /sys/kernel/gpu/{gpu_min_clock,gpu_max_clock,gpu_freq_table,gpu_governor,gpu_available_governor}; possible platform power_policy | Vendor units/format not established by issue; power policy is not equivalent to a frequency governor | Separate adapter after evidence |
| Older KGSL | /sys/devices/platform/kgsl-3d0.0/kgsl/kgsl-3d0/{gpuclk,max_gpuclk,gpu_available_frequencies}; trustzone governor | SmartPack uses Hz for 3D clocks; different max-only semantics | Later, separate adapter |
| Legacy PowerVR | /sys/devices/platform/dfrgx/devfreq/dfrgx/{cur_freq,min_freq,max_freq,available_frequencies,governor,available_governors} | SmartPack assumes kHz for this specific path; confirm kernel implementation | Later, not generic devfreq |
| Legacy OMAP SGX | /sys/devices/platform/omap/pvrsrvkm.0/sgxfreq/{frequency,frequency_limit,frequency_list,governor,governor_list} | Reference assumes Hz; maximum-only | Low priority |
| Tegra | /sys/kernel/tegra_gpu/{gpu_rate,gpu_cap_rate,gpu_floor_rate,gpu_available_rates} | Reference assumes Hz | Low priority |
| CPU legacy | /sys/devices/system/cpu/cpuN/cpufreq/{scaling_min_freq,scaling_max_freq,scaling_available_frequencies,scaling_governor,scaling_available_governors} | CPUFreq kHz; frequently aliases policyN; deduplicate domains | Later CPU adapter |
| schedutil | /sys/devices/system/cpu/cpufreq/{schedutil,policyN/schedutil}/rate_limit_us | microseconds; vendor split up/down attributes need separate contracts | Later scheduler adapter |
| cgroup v2 | actual mounted hierarchy, cpuset.cpus, cpuset.cpus.effective, cpu.uclamp.min/max | inherited masks, percent/max semantics; discover mount and group identity | Later scheduling adapter |

Braces denote node alternatives, not executable shell commands. No arbitrary filesystem writes, thermal bypass, guessed frequency conversions, CPU hotplug, forced kernel modules or permissive SELinux changes.

## K10 implementation sequence

1. K10.2a: pure read-only GPU candidate model. Explicit adapter ID, identity evidence, canonical path, unit, node schema, immutable capabilities, rejection reason. Canonical alias deduplication; reject ambiguous GPU identity and non-GPU bus/memory/devfreq domains; preserve KGSL priority and legacy keys. Test Mali, Xclipse-like, unrelated buses, malicious names, aliases, missing tables, multiple GPUs, zero/unlimited and unit mismatches. No new writes.
2. K10.2b: bounded read-only discovery and diagnostics. Use actual driver/device evidence, not chipset labels alone. No new polling loops. Fixtures and device dumps establish candidate selection. Existing KGSL remains unchanged.
3. K10.3a: standard devfreq manual transactions after validating read/write semantics. Explicit native-unit conversion, requested vs effective bounds, fresh table/writability checks, companion checks, readback. Do not invent writable bounds where kernel exposes none; initially withhold ambiguous/zero-sentinel cases until modeled. Separate KGSL vendor ceiling logic from generic devfreq.
4. K10.3b: legacy CPU and schedutil discovery/transactions; cgroup v2 only after mount/hierarchy validation. Vendor GPU adapters only when backed by real driver/dump evidence; legacy interfaces lower priority than current phones.
5. K10.4: full adapter integration into typed profile keys, capture, serialization, apply/restore, baseline/retry, priority, backup/import and Advisor. Existing keys and profiles stay compatible; imports cannot turn arbitrary strings into root paths. Advisor converts ONYX MHz through the adapter and withholds recommendations for ambiguous GPU mapping. Keep unsupported settings read-only.
6. K10.5: real-device validation on Snapdragon, MediaTek, Tensor and Exynos; stock and custom ROM where available. Test discovery, individual writes and restore, profile capture/update, automatic switching, recovery and Advisor. Missing or unverified controls remain unsupported. Avoid claiming all devices in a chipset family work.

## Acceptance gates

- Existing Snapdragon test suite stays green; no changes to existing KGSL behavior in read-only phases.
- No writes during discovery; no untrusted shell interpolation or arbitrary sysfs paths. Resolve symlinks and recheck identity on write; only typed nodes and documented semantics.
- Distinguish detected, readable, eligible, and device-verified. Never equate chmod/access bits or a successful write syscall with effective application.
- Tests cover alias collisions, ambiguous device identity, malformed data, stale snapshots, missing companions, zero/unlimited semantics, vendor restrictions and partial failures.
- Do not advertise additional chipset compatibility until real hardware testing passes.
- K11 UI cleanup follows K10; K12 audit/overhead; K13 release.

## K10.2a implementation handoff

`hardware/GpuAdapterCatalog.java` classifies immutable GPU snapshots without IO. It expects optional `canonical_path` (resolved devfreq endpoint) and `driver` (resolved driver basename) evidence for generic GPU devices. Those fields are not collected by current discovery; K10.2b must gather and verify them with bounded read-only probes. Existing KGSL code does not depend on the catalog.

- Class-devfreq paths, canonical endpoint segments and known GPU driver identifiers must agree sufficiently for candidate classification. A device-name substring alone is not enough.
- Canonical aliases are deduplicated only with matching bounds, tables and access flags. Preserve the existing KGSL path when its alias is proven identical; withhold selection for distinct GPU domains, unresolved GPU candidates or conflicting aliases.
- Standard devfreq is interpreted as the documented Hz ABI only, with a conservative 10 MHz–10 GHz candidate-table sanity range. This is not a unit detector. Legacy/nonstandard units, missing tables and zero/unlimited bounds remain unresolved rather than guessed.
- Read-only candidates are allowed; writability flags are observed access evidence only. No writes, no changes to current profile schema, no integration into the existing transaction engine yet.
- The allowlist and fixtures are preliminary driver identification candidates, not a claim that any Mali, Xclipse or PowerVR device has been tested.
- Eight JUnit tests in `GpuAdapterCatalogTest` cover legacy KGSL, generic candidates, unrelated domains, alias collisions, multiple GPUs, malformed paths/tables and missing metadata.

Next: K10.2b bounded discovery and diagnostics. Full Gradle/device validation is pending.

## K10.2b implementation handoff

Full GPU discovery collects resolved devfreq endpoint paths and driver basenames from sysfs driver symlinks (device link, then canonical devfreq parent). Generic candidates include raw current/min/max, available frequencies/governors and access flags. The class scan is capped at 128 directory entries and reports truncation explicitly. Known KGSL aliases are skipped during full discovery. A missing driver or unconfirmed units remain unresolved. Existing targeted KGSL refresh remains scoped and may omit full-scan identity metadata; collect full diagnostics before exporting a compatibility report.

The existing Hardware diagnostics export now includes [GPU ADAPTER CATALOG] with selection state, preferred candidate, adapter, canonical path, driver, observed access flags and reasons for rejection. Generic GPU cards remain read-only. No new write actions, profile keys or Advisor changes. Four regression tests cover truncated scans, bandwidth exclusion, diagnostic evidence and scoped KGSL refresh.

Device verification: collect full diagnostics on current Snapdragon, verify KGSL controls and saved profile behavior unchanged, export the report. On non-Adreno test phones, verify raw interfaces and catalog classification before enabling tuning. The model still supports only preliminary standard-devfreq identification; vendor paths and driver-specific units require separate evidence.

Next: K10.3a standard devfreq manual transaction foundation, gated by real diagnostics and explicit unit/limit semantics.

## K10.3a.1 standard devfreq transaction foundation

Reference: [SmartPack GPUFreq.java](https://github.com/SmartPack/SmartPack-Kernel-Manager/blob/c886fc8eae90e74fcc6784813be28feca5b54080/app/src/main/java/com/smartpack/kernelmanager/utils/kernel/gpu/GPUFreq.java), [Ax Kernel Manager configuration](https://github.com/AxionAOSP/android/blob/lineage-23.2/README.mkdn), and upstream [devfreq.c at 0d19d9e](https://code.googlesource.com/linux/torvalds/linux/+/0d19d9e14687ff6f43d6c4806ace9ff682d7703f/drivers/devfreq/devfreq.c) (min_freq_store/show, max_freq_store/show and governor). No external implementation copied.

Upstream devfreq reads aggregate effective ranges, while stores update user PM QoS requests (min rounded down to kHz, max rounded up; zero max releases the request). Consequently an observed effective limit is not necessarily the original user request, and writing the old effective value is not guaranteed to restore original policy. A successful read-back also does not establish ownership. Do not reuse KGSL restore semantics blindly.

`StandardGpuTransaction` is a separate pure Java foundation for min/max/governor operations with a fresh-discovery transport contract. It accepts only an unambiguous standard Devfreq candidate, checks identity, both bounds, frequency table and governor choices before writing, uses a typed node on the canonical endpoint, and verifies the resulting value and companions. Only exact kHz-aligned listed frequency steps are offered initially. Ambiguous identity, stale state, non-table or zero/unlimited bounds, unavailable access, or unsupported choices reject. An uncertain result never triggers retry or rollback. Eight new simulated transport tests exercise this behavior.

No production root transport, UI write controls, profile keys or Advisor integration yet. K10.3a.2 must validate the real driver ABI and safe restore/reset semantics with non-KGSL diagnostics before enabling the controls. Keep generic devices read-only until then. KGSL remains unchanged. A reversible governor path can be considered separately from frequency request restoration. Device-level testing is required even when unit tests pass.

## K10.3a.2 experimental manual integration

The previously tested transaction foundation is now connected to the existing serialized RootSession and RootController worker. A single confirmed standard-devfreq candidate can expose manual min/max/governor selectors; unsupported or ambiguous candidates stay read-only. The governor must be identified and listed, bounds must be positive advertised steps, and controls require observed writable access and meaningful choices. Actual support remains unverified on non-Adreno devices.

- Explicit Review / Apply now confirmation, no silent application or batch staging. Generic writes are blocked while an automatic profile, pending edit or profile editor is active.
- Root transport verifies UID 0, discovers the GPU before the transaction, revalidates before writing and afterward, and checks the resolved alias and canonical leaf immediately before a typed, quoted shell write. No arbitrary paths or alternate write fallback.
- Final GPU-page discovery rechecks identity, requested value, table and companions. Uncertain outcomes invalidate the cached snapshot and require a scan, with no automatic retry or rollback.
- A successful governor change offers a one-step restore to the previous governor while the exact verified snapshot remains current. The restore uses the same guarded transaction and explicit confirmation. No generic frequency restore history: old effective QoS values do not necessarily represent the original requests. No claim that a manual reselection restores prior QoS policy.
- No generic profile serialization, automatic switching, Advisor integration, new background loops or changes to existing KGSL transactions. Generic changes apply immediately after confirmation rather than through the existing staged-edit system; later integration is planned only after restoration semantics are established.
- Three additional regression tests exercise shell command generation, invalid targets and values, final refresh identity/companion verification and missing governor evidence. Build and device validation remain pending.

Snapdragon regression test: verify GPU controls, profile switching, and diagnostic report are unchanged. On a supported-looking non-Adreno device, collect full diagnostics before attempting manual writes. Verify a conservative single change against the actual driver ABI and observed read-back; record logs under HydraGpuWrite. Do not advertise chipset-wide support until real-device validation.

## K10.3b.1 schedutil discovery and compatibility model

References: [Linux CPUFreq documentation](https://docs.kernel.org/admin-guide/pm/cpufreq.html#schedutil), [upstream schedutil implementation](https://github.com/torvalds/linux/blob/master/kernel/sched/cpufreq_schedutil.c), and [SmartPack CPUFreq.java](https://github.com/SmartPack/SmartPack-Kernel-Manager/blob/master/app/src/main/java/com/smartpack/kernelmanager/utils/kernel/cpu/CPUFreq.java) (global and per-CPU governor tunable paths). No external implementation copied.

- Both global `/sys/devices/system/cpu/cpufreq/schedutil` and per-policy `policyN/schedutil` scopes are discovered via shell and direct root reads. CPU-only discovery is unchanged. The Governor page and full diagnostics include standard rate limit and vendor split-rate nodes, observed write access and active policy scope.
- SchedutilCatalog distinguishes shared and independent policy tunables, verifies active governor and disjoint related CPU masks, and rejects mixed scopes, missing policy nodes, malformed or out-of-range values, and vendor split-rate evidence. The 0–1,000,000 microsecond candidate validation range is a conservative app policy, not a kernel-defined maximum; proposed choices are not tuning recommendations.
- No new kernel writes, new profile keys, or background loops. Existing WALT controls retain their transaction and restore behavior. Governor page refresh removes vanished schedutil nodes; Advanced no longer owns these entries.
- Eight new unit tests cover shared/local scopes, topology and vendor rejection, stale page merges and direct discovery. Build and physical device checks pending.
- Next: K10.3b.2 safe standard schedutil manual transaction and restoration; then legacy CPUFreq and cgroup v2 discovery/adapters. Vendor split-rate writes remain deferred until driver-specific validation.

## K10.3b.2 standard schedutil manual tuning

The standard single-rate interface (`rate_limit_us`, microseconds) now has an experimental, explicit manual selector for eligible global or per-policy scopes. The transaction reads the current complete Governor page, checks the same active policy topology/driver, governor and other schedutil scopes, checks writability, repeats discovery before writing, and verifies the result and companion scopes afterward. The shell write guards the exact node, every discovered policy governor and original rate immediately before the typed write. No arbitrary write paths or automatic retry/rollback. A failed or uncertain read-back requires rediscovery.

The controller offers one-step restore of the exact previous rate, including non-preset originals, bound to the last verified snapshot and scope. Restore is deliberately invalidated by snapshot changes and reuses the guarded transaction. Generic schedutil writes apply individually after confirmation and are excluded from staged edits, profile editing, auto switching and Advisor for now. The shared interface changes all listed active policies. Split-rate/vendor controls remain read-only. No changes to WALT writes or ongoing sampling.

Six new simulated transport tests cover shared/local writes, sibling drift, stale scope, off-grid restore, uncertainty and typed shell guard. Build and actual schedutil hardware validation remain pending (no discovery report received for this device yet). The next compatibility step is K10.3b.3 legacy CPUFreq discovery.

## K10.3c.3 legacy CPUFreq compatibility hardening

Legacy CPUFreq remains manual-only and uses real discovered paths, not synthesized modern policy IDs. Alias normalization now considers transitive alias groups; contradictory identities remain read-only even if an intermediate alias would otherwise be discarded. Unknown peer drivers, overlapping core masks and canonical collisions block legacy writes. Final transaction discovery must still match the verified value and (for frequency writes) its companion bound; late drift is uncertain and is not retried or rolled back blindly. Five additional simulated regression cases cover coherent aliases, transitive conflicts, unknown/overlapping peers and late governor/companion drift. Modern CPUFreq, automatic profiles and Advisor are unchanged. Actual legacy-device write validation remains pending.

Next: K10.3d governor loading and switching optimization.

## K10.3d.1 governor loading and switching optimization

Direct Governor-page discovery now reads each known editable attribute with one file-kind check and one value read, reusing the file-kind result for the advisory writability probe. A CPU governor switch now attempts fresh direct discovery of CPU policies, per-policy WALT, global/per-policy schedutil and diagnostic-only global WALT, with topology rechecks and the existing shell fallback. No cached governor topology is trusted across a switch. Successful full post-switch refresh marks the Governor page loaded, avoiding repeat discovery when the user opens it immediately afterward. Other subsystems and typed pre-write/read-back validation are unchanged. Three new simulated regression tests cover reduced duplicate stat calls, disappearance/creation of governor scopes, and diagnostic-only global WALT. Actual device timing and full Gradle validation remain pending.

## K10.3d.2 manual direct discovery

The app process now provides its installed APK path to the serialized root session. Manual CPU/Governor page discovery and post-governor-switch rediscovery can launch a short-lived, read-only app_process entry point on the existing verified root shell. The entry point only accepts CPU, GOVERNOR or SWITCH; it runs the same bounded direct discovery used by the profile helper, emits framed records, then exits. No persistent manual helper, polling or extra root write API is introduced. Clean unsupported or malformed results fall back to shell discovery (the unavailable mode is skipped until reconnect); a transport timeout still invalidates the root connection. Existing typed governor writes, final batch verification, profile behavior and legacy fallback are unchanged. Four protocol tests cover fixed launches, value round-trip, scope separation and invalid replies. Device performance and Gradle verification pending.

## K10.3d.3 reusable manual discovery channel

Device measurements showed that one-shot app_process startup dominated direct scan latency. Cold CPU discovery therefore uses the existing shell path; Governor and post-switch discovery lazily start a separate read-only root process and reuse its private framed stdin/stdout channel. The process exits on EOF, explicit shutdown or 30 seconds of inactivity, with a 10-second scan watchdog and a 5-second caller timeout. The UI releases the helper on stop or automatic profile ownership; no periodic sampling, persistent service, socket or new write API is introduced. A failed helper response falls back to the existing verified shell without invalidating that separate transport. Manual governor transactions and final read-back remain on the established typed path, pending warm-scan benchmarks. Four protocol/lifecycle unit tests cover fixed launch, reuse, unsupported response recovery and request bounds. No automatic profile engine changes. Full Gradle and physical device timing validation pending.

## K10.3d.4 warm manual governor transaction and WALT refresh

A warm, visible manual helper can now execute the existing typed modern CPU governor transaction using direct reads and writes. The private command accepts only numeric policy ID and validated governor names; it cannot take a path or arbitrary command. Both pre-write reads and read-back remain intact. Proven pre-write direct access failure can fall back to the existing shell transaction; unknown transport/write outcomes are uncertain and never retried. Cold writes retain the shell path. The helper's 30-second idle expiration and UI/automatic ownership lifecycle are unchanged. Automatic WALT full refresh can use bounded direct rediscovery with the same narrow merge scope, avoiding the shell fallback cost when direct reads are available. Live-refresh rejection reasons are logged; the earlier 2945 ms sample cannot establish the precise trigger. Five new transaction protocol regression tests cover stale requests, verified writes, safe fallback, uncertainty and malformed input. Build and device timings pending.

## K10.3d.4a automatic WALT pre-write drift

A three-way stale-value conflict (planned 1632000, live 1785600, target 0 on adaptive_high_freq) stopped a profile despite no write being attempted. WALT transactions now emit explicit retry evidence only for valid pre-write value drift with active WALT, permitted values, writable node and stable observed dependencies. The controller checks that the refreshed snapshot confirms the observed value and permits the requested target before setting its existing automatic WALT conflict flag. The rejected step remains unverified, and the existing bounded profile replan path handles it without service restart or blind write retry. Manual writes still stop on rejection. Unknown outcomes, permission failures and invalid values are not retryable. Four new tests cover the exact conflict, already-satisfied and second-read drift, invalid access/dependencies, and refreshed controller evidence; existing uncertainty tests strengthened. Manual governor fast path unchanged. Device validation pending.

## K10.4a policy-local schedutil manual profiles

Add typed profile keys only for standard per-policy schedutil rate_limit_us, 0–1000000 microseconds. Existing v1 encoding, draft, capture, export/import and backup validation remain shared. Profile editor can save eligible policy-local rates without touching the kernel; planning and application reuse the existing guarded transaction, require stable reviewed topology and verify final scope. Mixed profiles that change CPU governors while containing schedutil rates are blocked for those entries. Shared schedutil, vendor split rates, legacy CPU and generic GPU profiles remain excluded. Automatic schedutil assignments are explicitly rejected until session scope identity/baseline integration is validated. Existing automatic WALT/CPU/KGSL behavior is unchanged. Next: K10.4b automatic scope identity and baseline, then GPU/Advisor mapping. Device verification pending.

## K10.4b–f consolidated integration pass

Policy-local standard schedutil profiles now support automatic baseline capture and restore within the same session, with fresh scope discovery on each transition and a session-only topology guard. Governor-changing CPU profiles cannot share that automatic session; shared/split schedutil and recovered schedutil baselines without identity evidence stay blocked. Legacy CPUFreq and uniquely mapped standard Hz devfreq are supported in manually reviewed profiles, draft/capture/import/export and typed transactions, with live identity and final read-back. Automatic legacy and generic GPU profiles remain blocked: persistent adapter identity and exact generic QoS request restoration are not established. Advisor can generate manual generic GPU trials only for a unique eligible Hz GPU endpoint, with matching recording device/build/kernel metadata and current table validation; ambiguous mapping remains unsupported. Legacy CPU Advisor trials use the discovered representative's disjoint related-core mask, never a synthetic modern policy ID; ambiguous identity prevents recommendations. No new periodic work. Cross-device and full Gradle tests pending.

## K10.4g manual WALT batch revalidation and refresh

Manual profile preflight corroborates selected WALT fields using the same shell read transport as the typed transaction. Post-write WALT discovery reuses the existing idle-limited helper (with shell fallback) and corroborates the target, known peer values, and previously verified selected WALT fields through targeted shell reads. Missing peer/dependency evidence stops verification instead of trusting an incomplete helper scan. Discovery/live differences are logged, not attributed to a specific vendor component. Only explicitly selected manual profile WALT steps may rebind their live expected value; a typed, freshly corroborated pre-write conflict can replan within a three-replan total batch budget. Already-satisfied targets are verified by a no-write typed transaction. Verified writes with coherent peer changes may continue; changed previously verified selected peers are requeued without replaying CPU/GPU/other settings. Unknown outcomes, incompatible peers, exhausted budgets and final read-back failures stop the batch. Manual staged changes and automatic profile conflict rules remain strict and unchanged. Two regression fixtures cover no-write adaptive conflict and manual scope selection. Device timings and full Gradle verification pending.
