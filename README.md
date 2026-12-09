# HYDRA

Modern, lightweight Android kernel manager — an independent companion project to ONYX.

**Status: K7.1–K7.2 / 0.7.0-dev.** Early development, not a production kernel manager yet.

## Foundation

- Java, Android 8.0+ (API 26), compile/target API 37.
- Material 3 and Classic interface styles, system/light/dark modes.
- Home, CPU, GPU, System and Settings navigation.
- Read-only Android device and kernel version information.
- Explicit root connection using a persistent `su` process, verified with `id -u`.
- Read-only connection test, disconnect, bounded output, command timeouts and fresh reconnect after a failure.
- Root session survives configuration changes; it closes when the Activity is permanently destroyed. Root is requested once on app startup, subject to the root manager's grant. No boot receivers, background services or polling. Manual CPU limit and governor writes are available.

CPU, GPU and System automatically load a cached snapshot of matching kernel interfaces. Missing nodes are not replaced with fake values. CPU and Qualcomm KGSL frequency summaries use MHz; other GPU frequency nodes remain raw until their units are validated. Memory summaries use GiB. Raw values are available under expandable details.

## Build

Use Android Studio with Android SDK 37, JDK 17+ compatible with the pinned Gradle/AGP versions, and the included Gradle wrapper.

Windows PowerShell:
```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

Linux/macOS:
```sh
./gradlew :app:assembleDebug
```

Install: `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## K1.2 testing

On Home, press Connect to root and grant access in your root manager. Test connection should show UID 0 and the kernel release. Repeat the test, switch themes, disconnect, reconnect, and deny root once (revoke the existing grant first). CPU/GPU/System remain read-only. A root prompt times out after approximately 30 seconds; normal shell commands time out after 3 seconds each.

## K1.3 testing

Connect to root, press Scan hardware and inspect the CPU, GPU and System tabs. Rescan to refresh; switching tabs does not poll. Disconnect clears the snapshot. GPU discovery is best-effort (KGSL and recognizable devfreq paths); additional vendor interfaces will require device evidence.

## K1.4 testing

After connecting and scanning, inspect formatted CPU/GPU/System cards and expand raw details to compare with the previous build. On Home, copy diagnostics or export TXT via Android's document picker. The report contains the captured raw hardware snapshot and basic device details, not identifiers such as serial numbers. No new kernel reads occur on export. No kernel writes are enabled.

## K1.5 validation

On the Xiaomi 25053RT47C (Android 15 / kernel 6.6), the user confirmed the K1.4 functional checklist and exported a snapshot of four CPU policies, KGSL/devfreq and the auxiliary kgsl-busmon interface, memory, ZRAM and seven block devices. K1.5 separates bandwidth monitors from GPU clock summaries, shows the actual listed CPU frequency steps (which can differ from the hardware maximum), and labels zero-capacity ZRAM as unconfigured. KernelSU Next root connection worked; real-device permission prompt/denial and other vendor interfaces remain unverified. No kernel writes are enabled.

## K2.1: CPU limit transaction backend

K1.5 passed the six functional checks on the test Xiaomi device. K2.1 adds a typed CPU min/max limit transaction to the persistent root transport, but no UI invokes it yet. The app remains read-only during normal operation.

The backend validates the policy and numeric request, reads fresh hardware bounds, current limits and listed frequency steps, rejects stale requests and crossed bounds, and verifies both limits immediately before and after a write. A mismatched write may trigger a best-effort verified rollback if the observed limits have not changed again. Transport loss or concurrent changes return an uncertain outcome rather than retrying blindly. External kernel writers cannot be locked out by this transaction, so verification is point-in-time. No frequency table means no write. No arbitrary path or shell command input is exposed.

Run the JVM tests (including seven fake-kernel transaction tests) with ` .\gradlew.bat :app:testDebugUnitTest ` in PowerShell. No real kernel writes or apply-on-boot tests are required in K2.1. Real-device write verification is reserved for K2.2.

## K2.2: manual CPU frequency selectors

Connect to root, scan hardware, then open CPU. Each discovered policy has independent minimum and maximum frequency selectors. Choices are filtered by the listed steps, hardware bounds and the other configured limit. Select a different value and explicitly press Apply; Cancel never writes. Controls are disabled during a root operation and when the required data is unavailable. A stale dialog cannot submit against a replaced snapshot.

Each attempt uses the K2.1 transaction, displays its outcome and refreshes the snapshot from the kernel. An uncertain result requires a manual scan before another change. Verification is point-in-time; vendor services or other kernel managers can override a value afterward. No automatic reapplication, saved profiles, apply-on-boot or governor writes.

For the first real-device test, record the current limits, select a nearby supported lower maximum on a single policy, verify it with an independent read, then restore the original maximum manually. Test minimum changes separately without crossing the maximum. Do not change multiple policies at once during initial validation.

## K2.3: CPU governor selectors

K2.2 passed all 12 functional tests, including independent ADB verification. Boot scripts that lock sysfs nodes can prevent writes; HYDRA does not alter their permissions.

Select a governor for one CPU policy, then explicitly Apply. The current governor is preselected; candidates come from the kernel's available governor list. The backend validates names and live state before writing and verifies the result. Unexpected third-party changes are not overwritten by a blind rollback. The hardware snapshot is refreshed after each attempt; uncertain outcomes require a manual scan. No governor tunable writes, automatic enforcement, or apply-on-boot.

Test one policy at a time and restore the original governor afterward. Check the frequency limits again because switching governors can affect kernel behavior. Logs: `adb logcat -d -s HydraCpuGovernor`.

## K2.4: original CPU value restoration

K2.3 passed all 10 functional tests on the test device. K2.4 records the live value before each setting's first verified modification, separately for each policy and for minimum, maximum and governor. Subsequent verified edits preserve the first original while the edit chain is intact. A manual edit after detected drift or an uncertain result starts a new chain from the newly verified pre-write value.

Restore buttons appear only for tracked settings. Restoration requires confirmation, a matching current snapshot and the usual live kernel validation and read-back. It is blocked if the current value differs from the last verified write, the original is outside the currently valid choices, or the previous write outcome is uncertain. Successful restoration removes that entry. Values are held in memory across scans, theme changes and disconnect/reconnect within the same controller lifetime; they do not survive app process termination and are not factory defaults. Nothing is restored automatically on exit or boot. Other settings are not automatically reset.

Test repeated changes to one limit, restore the first original, and repeat for the governor and another policy. Cancel a restore to verify it does not write. If both frequency limits have been changed, restore them in an order that keeps minimum <= maximum. Stop and rescan if a write is uncertain. Apply-on-boot and persistent recovery remain future work.

## K2.5: final CPU validation and hardening

K2.4 passed all 12 device tests. Failed scans now discard the old editable snapshot; a new successful scan is required. Observed external drift invalidates the affected restoration entry even if its value later matches again. Rejected frequency writes with changed read-back values are treated as uncertain, rather than rolling back a possible external writer. Post-write scans also report if a verified frequency limit subsequently changes. Two new regression tests cover observed drift and a rejected write with changed read-back.

Repeat a normal frequency change and restoration, a governor change and restoration, and a scan/reconnect. Verify actual values with ADB. Cross-device support and real-device failure injection remain unverified; no automatic enforcement, permission changes or apply-on-boot are introduced.

## K3.1: GPU compatibility and write backend

K2.5 passed all seven device tests. K3.1 adds a fixed-path Qualcomm KGSL devfreq min/max transaction in Hz, with dynamic listed steps, fresh bounds checks, advisory writability probes and verified read-back. Other GPU interfaces, including bandwidth monitors, remain read-only. Zero/default or unlisted limits are not supported for editing yet. An unexpected GPU read-back produces an uncertain outcome without blindly overwriting a possible thermal/QoS or external change.

The GPU dashboard reports table compatibility and read-only node access probes. No GPU writes are exposed in the UI yet. Build and run the six new fake-kernel tests; connect, scan and verify the GPU compatibility rows. A passed access probe is not a guarantee of a successful real write. Actual GPU modifications are reserved for K3.2. No permission changes or thermal overrides are performed.

## K3.2: manual GPU frequency selectors

K3.1 passed all eight device checks. K3.2 exposes minimum and maximum controls for the Qualcomm KGSL core devfreq interface. Only valid listed frequencies that respect the opposite limit are offered, in MHz; writes use the original Hz values. The current limit is preselected, and changes require Apply. Read-only or unsupported nodes have disabled controls.

The serialized root worker rejects stale snapshots, revalidates live limits and permissions, performs the typed transaction, and refreshes hardware after every attempt. Uncertain outcomes require a manual scan. A post-write change is reported rather than enforced. Other GPU interfaces and bandwidth monitors remain read-only. No permission or thermal protection changes, governor writes, persistent profiles, or automatic GPU restoration are introduced.

Record the actual original GPU limits, change one limit by a nearby supported step, verify with ADB, and manually restore it before testing the other limit. Logs: `adb logcat -d -s HydraGpuWrite`. Automatic original-value history for GPU is planned for K3.4.

## K3.2a: GPU constraint awareness

K3.2 device checks passed for normal min/max edits, but follow-up logs showed an accepted request to increase the effective GPU maximum from 873 to 1150 MHz left the observed limit unchanged. The device reported KGSL max 873 MHz and thermal power level 4, even at a low reported temperature and with throttling flag 0. The source of the constraint is not established.

Discovery now includes read-only KGSL thermal and power levels, frequency table, temperature and throttling fields when present. The dashboard distinguishes the highest listed step from the reported KGSL maximum and flags choices above the latter. Such choices require additional confirmation because a request could become effective later. The reported maximum is advisory, not a guaranteed independent thermal ceiling; it never filters the valid devfreq choices. An accepted write with unchanged effective read-back is explicitly explained. No thermal or power-level nodes are written. A new regression test checks advisory ceiling detection without preventing restoration to higher listed steps.

## K3.3: GPU governor selection

K3.2a passed the device validation checks, including export of the new KGSL constraint fields. K3.3 adds a governor access probe and a manual selector for the exact KGSL core devfreq interface. Only kernel-listed governors are offered. The current governor must be listed, the node must pass the writable probe, and at least two choices must exist. The test device exposes only msm-adreno-tz, so its selector is intentionally disabled.

The root worker validates the snapshot, rechecks live choices and access, verifies the write, and refreshes the hardware snapshot. Unexpected results require a manual rescan; no blind retry or rollback is performed. Bandwidth and other GPU interfaces remain read-only. Six new fake-kernel tests cover switching and restoration, unsupported choices, permissions and uncertain outcomes. Real governor switching requires a compatible device with multiple choices. Logs: `adb logcat -d -s HydraGpuGovernor`.

## K3.4: GPU original-value restoration

K3.3 passed all ten device checks, including simulated governor transaction tests. K3.4 tracks verified GPU minimum, maximum and governor changes independently of CPU history. Original values survive rescans, theme changes and root disconnect/reconnect within the controller lifetime, but not process termination. Restore requires confirmation, matching snapshot and last verified value, available choices, writability and live transaction verification. Original frequencies above the reported KGSL maximum receive a specific confirmation warning. Successful restoration clears the tracked entry. Detected drift or disappearance of the supported GPU interface invalidates history.

An accepted GPU frequency write with unchanged effective read-back is now uncertain, rather than rejected, because a hidden request might take effect later. Existing history for that setting is invalidated; a manual scan is required before further changes. A new verified explicit edit can establish a new baseline. No thermal nodes are written, no automatic rollback or enforcement is introduced.

Five new restoration tests and one additional transaction regression test cover repeated edits, CPU/GPU isolation, eligibility, drift, missing interfaces and ineffective writes. Real GPU governor restoration remains untested on hardware exposing multiple governors.

## K3.5: GPU validation and hardening

K3.4 passed all thirteen device validation checks. K3.5 rechecks the listed GPU frequency table and both limits before writing. Missing or invalid individual GPU values invalidate existing restoration history, even if the value later reappears. Drift observed during a rejected transaction also invalidates history rather than relying only on the subsequent scan. Accepted but unchanged GPU governor writes now use the same uncertain outcome handling as GPU frequency writes. The discovery batch explicitly selects the KGSL devfreq path before probing writable nodes.

Three regression tests cover a changing frequency table, temporary missing fields, and transient transaction drift; the governor test now checks the uncertain outcome. Run the full unit suite, repeat normal min/max restoration, and verify diagnostics and CPU controls. Non-KGSL editing and real multi-governor device validation remain future compatibility work. No automatic enforcement, background polling, or thermal protection changes.

## K4.1: memory and storage compatibility backend

K3.5 passed all nine device checks. K4.1 adds read-only access probes for VM and whole-disk queue nodes and a typed root transaction backend for swappiness, dirty ratios, I/O scheduler and read-ahead. The initial HYDRA policy allows swappiness 0–100, positive dirty percentages with background strictly below foreground, and read-ahead 0–4096 KiB. These are conservative application bounds, not universal kernel limits. Dirty-ratio editing requires both byte-based limits to be zero; byte-mode configurations remain read-only. Only explicitly recognized whole-disk queue names (sd, mmcblk, nvme and vd) are eligible; MTD, partitions and other interfaces remain read-only. Scheduler selection requires a valid bracketed current value and listed alternatives.

Every transaction checks the original value, availability, writability, and relevant companion state before writing and verifies the read-back afterward. An uncertain outcome never triggers a retry or blind rollback. Nine fake-kernel tests cover the supported paths, invalid input, dry runs, byte mode, races, and verification. K4.1 does not expose writes through the UI. ZRAM and swap remain read-only.

## K4.2: manual virtual memory controls

K4.1 passed all eleven device checks. K4.2 enables swappiness and percentage-based dirty-ratio selectors in the System tab. Choices respect the K4.1 application bounds and companion ratio; an unavailable, non-writable, byte-mode or single-choice setting remains disabled. The current value is preselected and Apply is enabled only after selecting a different value. The serialized root worker rejects stale snapshots, validates live state, verifies writes and refreshes the hardware snapshot. Uncertain outcomes require a manual scan. Logs: `adb logcat -d -s HydraMemoryWrite`.

Two additional tests cover snapshot choice generation and incompatible modes. Record original values before changing them; manual restoration only until K4.5. If the background ratio has only one allowed value, raise the foreground ratio first before testing it, and restore the background before the foreground. Storage and ZRAM remain read-only. No apply-on-boot or automatic tuning is introduced.

## K4.2b: VM read consistency

Device logs revealed that shell built-in read returned partial integer procfs values (150 appeared as 1, 20 appeared as 2). VM discovery and transactions now use /system/bin/cat. Swappiness accepts 0–200, including restoration to an original value above 100. The K4.2 validation passed all thirteen checks after this fix. Older kernels may reject values above 100; read-back verification remains mandatory.

## K4.3: manual storage queue controls

The System tab now exposes I/O scheduler and read-ahead selectors per supported whole-disk queue. Scheduler names are taken from the kernel's bracketed scheduler list; read-ahead uses common KiB presets from 0 to 4096 and includes the current value. Unsupported, inaccessible or invalid nodes remain read-only. Queue discovery uses the same absolute cat reader as the transaction backend to avoid partial reads. Each Apply targets only the selected queue and setting; stale snapshots and unsupported choices are rejected before the root worker writes. Live validation, verified read-back, refreshed snapshots and manual rescan after uncertain outcomes follow the memory controls. Logs: `adb logcat -d -s HydraStorageWrite`.

Two new tests cover storage choices and isolation between queues. Record original values before editing and restore manually until K4.5. No global storage changes, ZRAM changes or apply-on-boot are introduced.

## K4.4: protected ZRAM configuration

K4.3 passed all fifteen device checks. K4.4 captures /proc/swaps, initialization state, compression choices, disk size and memory usage. Active, initialized and unknown-state devices are protected. Only confirmed inactive devices with zero disk size and initstate can be configured; live checks and read-back verification are mandatory. Unknown swap aliases fail closed. Compression choices come from the kernel. Blank-device size initialization offers 256–4096 MiB presets bounded by detected physical RAM. Initialization requires a separate confirmation and cannot be undone by HYDRA in this build. No swap activation/deactivation, reset, live resizing, or automatic restoration of initialized ZRAM is introduced. Seven simulated tests cover safety and configuration. Actual writes require an independently available blank ZRAM device; do not disable or reset the phone's active swap for testing. Logs: `adb logcat -d -s HydraZramWrite`.

## K4.5: system original-value restoration

K4.4 passed all thirteen device checks; physical blank-device ZRAM writes remain unverified. K4.5 adds independent in-memory restoration histories for swappiness, dirty ratios, I/O scheduler and read-ahead, keyed by exact kernel path and setting. A verified edit records the original value and subsequent verified edits retain that original. Restore requires matching history and snapshot, valid live bounds, writability and explicit confirmation. A non-preset original read-ahead within the supported range remains restorable. Successful restoration removes its entry. Detected drift, missing values, byte-mode transition or uncertain outcomes block the affected restoration; uncertain dirty writes invalidate both ratio histories. Companion ratio conflicts temporarily disable otherwise valid restoration. CPU and GPU history remains separate. Eight unit tests cover history and eligibility. History is scoped to the controller lifetime, not persisted across process termination. No initialized ZRAM reset, automatic enforcement or apply-on-boot is introduced.

## K4.6: final System validation and hardening

K4.5 passed all seventeen device checks. K4.6 requires a complete counted swap-table snapshot, rejects malformed swap entries, and reads /proc/meminfo through cat before parsing the lines. Dirty-ratio transactions now carry explicit companion-state conflict evidence to restoration history even when a write was rejected. Both ratio histories become uncertain on that evidence; unrelated histories remain intact. A merely invalid requested ratio is not treated as external drift. Three additional regression tests and updated existing cases cover these checks. No additional tuning operations, swap resets, or background polling are introduced. K4 completion is subject to the final device regression pass; physical blank-ZRAM configuration and broader device compatibility remain outstanding.

## K5.1: read-only CPU scheduling discovery

K4.6 passed all eleven device regression checks. The CPU tab now reports possible, present, online and offline CPU lists, exposed Android cpuset/cpu/schedtune and cgroup-v2 control groups, configured/effective masks, utilization clamp values, selected global scheduler and Qualcomm WALT nodes, and known WALT/schedutil governor tunables. The scanner uses bounded batches and complete cat reads; it prioritizes standard Android groups and scans only a bounded number of immediate children, not per-app/PID trees. Missing interfaces remain absent, and explicitly empty masks are preserved. Export includes a SCHEDULING section with raw paths and values. Four unit tests cover list parsing, malformed input and snapshot/diagnostic behavior. This phase never writes scheduling settings or moves tasks. Vendor-specific paths and deeply nested groups may require future adapters. Physical validation on other kernels remains outstanding.

## K5.2: manual cpuset selection

K5.1 device diagnostics confirmed legacy Android cpuset groups, cgroup utilization clamps and Qualcomm WALT tunables. K5.2 allows manual CPU selection for writable leaf top-app, foreground, background and system-background groups under /dev/cpuset. Root, vendor groups, nested groups and cgroup-v2 writes remain protected. Candidates are the intersection of possible, online and parent configured/effective CPUs. The current configured and effective masks must agree. Top-app and foreground originally required two selected CPUs; UI6.5a allows one CPU in every supported group. Both the original and requested mask must fit these rules. The selector preselects the current mask and requires explicit confirmation. The serialized root worker validates live state twice, verifies both masks after a single write, and refreshes the snapshot. Uncertain outcomes require a manual scan; no retry or automatic enforcement. Six new unit tests cover safety and isolation. Restoration is manual until K5.5; record original masks before editing. Logs: `adb logcat -d -s HydraCpusetWrite`.

## K5.3: group utilization clamps

K5.2 passed all sixteen device checks. K5.3 exposes manual minimum and maximum utilization clamps for writable leaf top-app, foreground, background and system-background groups under /dev/cpuctl. Group values use percentages with up to two decimal places, not the global kernel 0–1024 scale. The maximum token max is normalized as 100%; minimum uses numeric percentages. The selector offers five-percent increments plus the current value and companion boundary. Both live values must match the snapshot; minimum cannot exceed maximum. Writes target one node, verify the pair, and refresh the snapshot; uncertain outcomes require manual scan. Global, nested and vendor groups remain read-only. Clamps are scheduler hints and do not guarantee CPU utilization or frequency; parent constraints can affect effective behavior. Record original values before editing; non-preset originals may require manual ADB restoration until K5.5. Six simulated tests cover parsing, bounds, independent writes, races and failure handling. Logs: `adb logcat -d -s HydraUclampWrite`.

## K5.4: selected WALT governor tunables

K5.3 passed all sixteen device checks. K5.4 adds manual hispeed frequency, hispeed load, and upward/downward rate-limit controls for writable per-policy WALT nodes. The active governor must be WALT; hispeed frequency uses the policy's verified hardware frequency table (plus zero), load uses percentages and rate limits use microseconds. Preset choices retain the current value. The transaction validates the active governor and live original, writes only the selected node and verifies read-back. A subsequent scan reports changes or missing values in other discovered policies; kernel implementations may share governor state. Global scheduler, migration, adaptive frequency and schedutil tunables remain read-only. No background enforcement. Five simulated tests cover validation and failure handling. Record originals before editing; non-preset originals may require manual restoration until K5.5. Logs: `adb logcat -d -s HydraWaltWrite`.

## K5.5: scheduling original-value restoration

K5.4 passed all sixteen device checks. K5.5 adds independent session-scoped restoration history for cpuset masks, minimum/maximum utilization clamps and the four supported per-policy WALT tunables. Verified edits retain the first original until restored. Restore uses the existing live validation and read-back transactions, with explicit confirmation. Non-preset decimal clamps, hispeed loads and rate limits can be restored within validated bounds; hispeed frequencies must remain valid kernel-listed steps. Offline CPUs or incompatible companion clamps block restoration. Missing values, observed drift, governor changes and uncertain writes invalidate affected ownership. Companion-clamp conflicts invalidate both histories; observed cross-policy WALT changes invalidate that field's restoration history across policies. No continuous monitoring, automatic enforcement or persistent history is introduced. Eight additional unit tests cover eligibility and ownership. K5.6 remains the final regression/hardening phase.

## K5.6: scheduling hardening

K5.5 passed all eighteen device checks. K5.6 preserves cpuset effective-mask/topology conflicts and WALT governor conflicts through rejected transactions, so a later coincidentally matching scan cannot revive affected restoration ownership. Observed governor changes conservatively invalidate the selected policy's WALT histories; the affected field remains protected across policies. Post-write clamp mismatches invalidate both clamp histories for that group. Oversized CPU lists are rejected before parsing. Four new regression tests and updated existing assertions cover conflict evidence and bounded parsing. Scheduling discovery remains on demand; no extra root polling, boot writes or new tuning controls are introduced. Scan timing and cross-device behavior are not yet benchmarked. K5 completion requires the final physical-device regression pass.

## UI6.1: pre-profile workflow refinements

Before K6, the CPU, GPU and System tabs gain a header Groups button that opens a side navigation panel for the current tab. Each card has a distinct navigation anchor, including individual CPU policies, cpusets, utilization clamp groups and WALT policies. During manual writes the existing screen remains in place with tuning buttons disabled; the completed refresh restores the visible card and its offset, and retains expanded raw details. Inline transaction traces are removed from hardware cards; completion shows a short notification and the header Logs chevron opens the last transaction detail on demand. No change to root transactions or verification. K5.6 regression validation is still pending. Batch staging, multi-select restoration and faster batch refresh are separate follow-up work, not implemented in this build.

## UI6.2: staged batch apply and restore

UI6.1 passed all twelve device checks. The hardware tabs now include a batch menu. Start staging, select values with existing dialogs, and review selected pending edits before execution. The same node can be staged again to replace its pending request. Batch Restore lists eligible originals across CPU, GPU, memory, storage and scheduling. Review supports select/clear all and individual selection. Staging is bound to the current snapshot, expires on refresh, and is scoped to the controller lifetime. Starting a batch discards unselected pending edits. Batch operations run sequentially using existing validated transactions and full refreshes, keeping the UI busy until the final result. A failed or unverifiable item stops the batch, reports completed and remaining items, and does not automatically undo earlier writes. GPU requests above a reported ceiling and ZRAM setup remain individual operations. Dependent edits may require separate batches or reordering; choices are based on current verified state, not simulated pending state. Four new unit tests cover outcome classification and refreshed values. Full-scan reduction remains UI6.3 work; no speedup from fewer scans is claimed yet.

## Roadmap

1. K1: UI foundation, root backend, dynamic read-only hardware discovery and diagnostics.
2. K2: CPU controls with validated writes and read-back verification.
3. K3: GPU controls.
4. K4: Memory and I/O.
5. K5: Scheduling.
6. K6–K7: Profiles and app assignments; recommendations and ONYX integration.
7. K8–K9: Optional ONYX launcher integration, compatibility and optimization.

## License

Copyright © 2026 Klod9s. GPL-3.0-or-later; see [LICENSE](LICENSE). No warranty.

## P1–P7: consolidated performance pass

Manual writes now refresh only their relevant policy, device or group; WALT/governor changes and ZRAM retain broader dependent-scope refreshes where necessary. Batched kernel reads preserve live validation and verified read-back. Batch apply/restore uses scoped snapshots plus final target and companion verification; an uncertain result still requires a manual scan. Full hardware discovery remains explicit. Partial snapshots retain the full-scan timestamp and expose their refresh status in diagnostics. `adb logcat -d -s HydraPerf` reports operation timings and shell request counts. JVM regression tests cover scoped snapshot merging, missing interfaces and batch response framing. Device latency and compatibility require validation; no performance improvement percentage is assumed.

## UI6.4: default batch workflow and restricted cpuset

All reversible setting selections are staged by default. Two floating buttons above bottom navigation show pending Apply and eligible Restore counts across hardware tabs. Pending choices are marked on controls and preselected when reopening; choosing the live value removes a queued edit. Apply and Restore open a selectable review before writing; unselected pending edits are discarded on confirmation, as stated in the dialog. Scans/disconnects warn before discarding pending changes. Above-reported-ceiling KGSL changes retain their advisory and the reviewed ceiling check; ZRAM setup remains separate because initialization is not reversible. Restricted cpuset is now eligible for verified leaf-group editing with at least one online parent-allowed CPU (UI6.5a); root and other unsupported groups remain protected. Singleton batches use their existing transaction read-back and targeted refresh without a duplicate final batch check. Multi-item batches retain final verification. Restoration is session-scoped. No boot writes or background enforcement. Build and physical validation pending.

## UI6.5: simplified startup and icon actions

Opening HYDRA requests root once per controller lifetime, then automatically discovers hardware on the existing root worker. A root denial or failed discovery offers an explicit retry rather than continuously prompting. Successful hardware pages no longer display discovery cards or scan controls. Manual refresh, root test and disconnect remain in Settings > Root & troubleshooting. Refresh and disconnect warn before discarding staged edits. Apply and Restore are compact icon-only floating buttons with accessibility descriptions and tooltips; review dialogs and pending labels are unchanged. No background polling or automatic tuning. Compilation and physical validation pending.

## UI6.5a: single-CPU cpusets

All supported leaf cpusets now permit a single online parent-allowed CPU. Empty masks, unsupported groups and unavailable CPUs remain blocked. Existing live validation and restoration are unchanged. Two regression tests cover single-core writes/restoration across all supported groups and editability of a single-core baseline. Build and device validation pending.

## UI6.6: simpler tuning screens

Remove redundant subtitles, duplicate values, repeated compatibility explanations and inline eligible restoration originals. The tuning selectors display the current values; original values are reviewed in Restore. Raw CPU, GPU, scheduling and System data remain available under collapsed Details and in diagnostic exports. Unavailable restoration reasons remain accessible via tooltip and accessibility description. Keep concise constraint warnings, ZRAM confirmation and batch confirmation. The root transaction backend is unchanged. Compilation and device validation pending.

## UI6.7: focused category pages

CPU now has Frequencies, Cpuset, Uclamp, Governor and Advanced pages. The latter contains the remaining read-only scheduling interfaces. System has Memory, ZRAM and Storage pages. Category navigation stays above the scrollable content. Only the active category is rendered; each category retains its own scroll position during the activity lifetime and cached views are reused only for the same root state. Selected categories survive activity recreation. The existing group jump sidebar navigates cards in the active category. Pending edits and restoration reviews remain shared across all hardware pages. No changes to root transactions, scan policy or diagnostic exports. Build and physical validation pending.

## K5.7: expanded WALT governor controls

Governor pages now offer RTG boost frequency, conditional hispeed frequency, adaptive low/high frequency and levels 1/2 (where exposed), predictive load and signed governor boost, alongside existing hispeed/rate controls. Options require the active WALT policy and a detected writable node. Frequency selectors use policy steps plus zero and preserve valid off-table current values and originals; restoration accepts exact in-bounds original thresholds. Predictive load is boolean and governor boost is bounded to -100..1000 per related Onyx WALT source. All edits use existing staged apply, verified live write/read-back, cross-policy refresh and session restore. Unknown/variant target-load tables, write-once zone configuration, global scheduler parameters and unsupported governors remain read-only pending dedicated validation. Stock HyperOS compatibility is not yet tested. Three regression tests cover new fields, valid restoration and invalid inputs.

## P8: on-demand hardware discovery

Startup establishes root without scanning hardware. CPU, GPU and System category pages discover their data on first visit, including required dependencies, and reuse the cached snapshot on subsequent visits. Discovery runs on the existing serialized root worker. Pending edits remain queued when unrelated pages load; a target that changes during discovery is removed with a notification. Existing live write validation and scoped refresh remain in effect. Home offers Collect full diagnostics; Settings retains explicit full refresh for troubleshooting or recovery. Cached exports identify discovered pages and whether the snapshot is incomplete or mixed-age. No background polling. Build and device timing validation pending.

## P9: measured discovery and navigation optimization

Scheduling discovery now uses a shell single-line read for known sysfs/cgroup fields, falling back to cat on a short/failed read; proc sysctl and vendor table reads retain cat. Editable cpuset/uclamp discovery reads only the supported groups and required parents/topology. Governor and Advanced discovery no longer repeat each other's per-policy governor scans. WALT tunable writes refresh WALT policies and CPU dependencies while preserving unrelated Advanced data. Storage and ZRAM discovery use the same single-line fast path with fallback. Detached hardware pages are retained across unrelated state changes and checked against their actual data, dependencies and restoration history before reuse. Changed cards are rebuilt, unchanged cards retained; all existing transaction validation and read-back remain mandatory. HydraPerf reports individual discovery batch timings and cache hits. RecyclerView migration and finer-grained control updates are deferred until the new measurements justify them. Build and on-device timing/value parity validation pending.

## K6.1–K6.3: manual tuning profiles

Home > Profiles opens the profile manager. Save selected pending edits directly from Apply review without writing to the kernel, or create a sparse profile from discovered current values. Profiles can be renamed, have settings removed, updated from pending edits, and deleted. Storage is private and versioned, with strict typed setting allowlists, maximum 32 profiles and 64 settings each, unique IDs and case-insensitive unique names. Profiles are tied to the device codename and kernel release for this initial version. Review & apply reads only the profile's relevant hardware categories afresh, then shows changes, already-set counts and explicitly unavailable settings. Selected compatible changes use the existing verified batch transaction and session Restore history; nothing is applied on save or launch. Non-preset in-bounds WALT thresholds, uclamp values and read-ahead values use the existing validated exact-value path. ZRAM initialization, arbitrary shell commands, global/unknown nodes and automatic app or boot switching are excluded. Dependent combinations that cannot be safely validated against the current baseline are unavailable until their companion setting is adjusted; a batch may stop on a rejected or uncertain write. Profile import/export, comparison, app assignments and automatic enforcement are not implemented yet. Build and physical testing pending.

## K6.3a: profile persistence recovery

New profile preference values use a single-line encoded envelope. Existing v1 profiles remain readable, including whitespace-normalized records that pass the complete typed validation. Saves verify encoding and preference read-back. Unreadable records are preserved, logged under HydraProfiles, and shown as a count instead of blocking the entire manager. No automatic deletion, tuning writes, or data reset. The reported restart issue's exact cause is pending device logs and validation.

## K6.3b: create profiles directly after launch

New from current settings is available once root is connected, even before any tuning page has been visited. Choose categories, read only those categories and required dependencies on the existing root worker, and select settings to save. Previously discovered categories are initially selected (CPU is the default on a fresh launch). Pending edits can be saved directly without discovery; current-value capture does not silently discard pending edits. Startup remains lazy, and profile creation never writes kernel settings. Device testing pending.

## K6.4–K6.6: profile exchange and app assignments

Saved profiles support difference-only A/B comparison, with absent settings distinguished from equal settings. Import/export uses the Android document picker and the bounded, versioned HYDRA-PROFILE-1 text format. Imports validate all typed settings and save as new IDs after review; duplicate names require a rename. Imports never apply settings or override the source device/kernel identity. No public-storage database or broad storage permission is used.

Assign a compatible saved profile to an installed launchable package (one profile per package). Assignments are stored privately and persist across restarts. Home > App profiles opens the assignment list, where an assignment can be removed or reviewed, applied and launched. The launcher intent runs only after the complete profile and required companion values pass a final live read-back, including entries that were already set. Incompatible targets, a failed batch, changes to the assignment/profile, or leaving HYDRA before completion prevent the app handoff. Home also provides Restore changed settings when session-owned originals are eligible. Kernel settings remain device-wide, and the user must restore them manually after use. No automatic switching, boot application, foreground monitoring, or background root writes are enabled; automatic switching is future work and must use serialized, verified profile writes. Build and physical validation pending.

## UI7: profile-first app selection

Home > App profiles lists saved profiles with assigned app counts. Choose a profile, search installed launchable apps and select or deselect multiple packages. Existing selections are prechecked and retained across search filters. Done commits the entire membership in one preferences operation, with a confirmation before moving apps from another profile and a stale-assignment check. Other profiles' unrelated assignments remain unchanged. Previously assigned but uninstalled packages can be deselected, and orphaned entries remain removable. Launch app opens the saved assignment list and retains the existing reviewed, verified manual launch flow. No kernel writes occur when editing assignments; automatic switching remains deferred. Build and device validation pending.

## UI7.1: familiar ONYX controls

App assignment and launch pickers use recycled icon-first rows with installed app icons, app labels, package names and trailing selection indicators. Selected apps have an accent-tinted surface; the search field follows ONYX's rounded focus-outline pattern. App launch details also display the app icon. Shared Material 3 controls use rounded tonal backgrounds instead of repetitive outlines, with distinct selected/disabled states. Tunable selectors have a trailing dropdown chevron; Classic retains its outlined treatment. HYDRA's own colors, stored profiles, assignment behavior and validated kernel transactions are unchanged. No ONYX changes. Build and device visual/interaction testing pending.

## K7: simplify tuning

Persistent recovery was removed. Manual writes and profiles use live validation and read-back without a recovery journal. Manual Restore uses session-scoped original values only; old journal records are ignored and are not replayed. No automatic boot writes or background value enforcement. App assignments and saved profiles are unchanged. Build and physical validation pending.

## K7.1: automatic app profiles (initial implementation)

Opt in from Home > App profiles > Automatic switching. Grant Usage Access, assign apps, and choose a compatible default profile containing every setting used by assigned profiles. An assigned app overrides only its saved settings; other fields use the default. Unassigned apps and screen lock use the default. Normal Stop requests the default before stopping; permission loss, profile edits, incompatible settings, or failed verification stop switching without attempting recovery. A non-sticky foreground service uses incremental usage events and the same serialized root controller as the UI. No boot start, persistent recovery, continuous kernel-value enforcement, accessibility service, or wake lock. Manual tuning is paused while automatic mode owns writes. Usage events are a single-foreground heuristic; split-screen and vendor behavior require physical validation. Abrupt process termination can leave the last kernel settings active. Build and device tests pending.
