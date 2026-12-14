# Advisor v2 device test

Use the experimental/advisor-v2 branch in both projects. Build the two APKs with the same signing certificate or follow the pinned companion setup in COMPANION_SIGNING.md. Keep both installed under the same Android user.

1. Open HYDRA, confirm root is connected, and finish any staged changes. A cold Quick Settings start of automatic profiles alone may leave the UI root session disconnected.
2. Run `adb logcat -v time -s HydraAdvisor`. Start an ONYX recording from the dashboard, play for at least two minutes, and stop. Expect start and stop snapshot messages. Repeat using the overlay.
3. In HYDRA Advisor, open the shared ONYX entry. Expand **Kernel configuration** and check start, stop and current settings. Changed values appear first. Matching endpoints cannot rule out mid-session changes. A profile switch as the game opens or closes can legitimately produce different settings.
4. Check an older session or an imported CSV. Live-only frequency and scheduling analysis should remain available. No local snapshot should be inferred from a filename or an imported token.
5. Disconnect HYDRA before a new recording. ONYX should still save the session. With only one boundary present, expect a partial record and paused trials. Reconnect before repeating.
6. On a supported device, review the selected changes. Save a new profile or update an existing one. Neither action applies the settings. Change the target through normal controls before saving and verify the stale target is rejected. Apply manually only after review. Compare the same scene with the same brightness, frame cap, charger state and starting temperature. Restore the baseline between trials.

## Evidence and limits

ONYX sends a random UUID and monotonic event time on a bounded worker. HYDRA checks caller identity and permission and reads a fixed list using its existing root shell. No additional background sampler runs. The UUID goes in CSV metadata. Kernel values stay in HYDRA private no-backup storage, with at most 200 boundary files under normal operation. Events delayed over three seconds are discarded. A force-stop, missing root process or busy root operation can leave incomplete readings.

New profile suggestions require a local matching identity, paired readings, consistent settings for the affected trial, adequate session duration and low thermal status. Each proposed value must pass the ordinary profile planner. Governor changes require offered alternatives. WALT and schedutil rate trials use per-policy controls only. Global CPU boost is diagnostic. GPU governor trials require an identified device and an unlocked frequency range.

Memory and I/O screening uses system-wide Linux pressure stall totals. One percent stalled time plus frame pacing or FPS variation triggers analysis. Swappiness trials require active zRAM, at least ten pages per second in each swap direction, and current swappiness of at least 100. Balanced trials reduce swappiness by five points and Performance trials by ten. Battery keeps swap policy unchanged. No zRAM resizing or swap reset occurs. Queue trials require at least 1,000 completed reads on the disk. Smaller read-ahead trials require mean read size at most 32 KiB and read-ahead of at least 512 KiB. An available mq-deadline scheduler may be compared with none. Other apps can cause these counters to increase. They cannot establish which operation caused a dropped frame.

## Selective comparison

Check a saved session where WALT sched_boost was 2 at both endpoints and is now 1. Advisor should report the current difference and still evaluate unchanged CPU and GPU limits. If the two endpoints differ, CPU trials are skipped. A change on a single policy or queue excludes trials for that policy or queue. Changes in CPU membership affect the whole CPU mapping. A missing boundary still pauses snapshot-based trials.

Older snapshots may contain only the first digit for multi-digit proc sysctls. A fresh recording is needed to recover trustworthy history for those specific settings. Compare new VM readings with the Memory page.

## Reviewing a combined profile

Reopen a paired ONYX recording in HYDRA and switch between Battery, Balanced and Performance. Expand a row for evidence and risks. The checklist shows one plan with all included changes selected. Inspect Keep current and Insufficient evidence for omitted controls. When a policy gets a 940.8 MHz maximum, its 1,056 MHz WALT hispeed suggestion is omitted.

Advisor evaluates eligible controls together before display. It prioritizes replacing an unsuitable fixed governor, then demand-based caps, then governor tuning. It proposes at most one adjustment per CPU policy, GPU or storage queue. Top-app changes are excluded alongside CPU policy tuning. A cap that the recorded workload never exceeded is omitted. Simultaneous CPU and GPU pressure leaves the plan empty. CPU or GPU pressure also excludes changes based only on system-wide memory and I/O stalls.

Lower caps share a workload check. For each affected CPU core and GPU, HYDRA measures the fraction of paired samples by duration above the proposed utilization target. Their sum must stay within 5% for Battery at 80% utilization or 1% for Balanced at 65% utilization. Missing fractions together must stay within 20%. Overlapping spikes can be counted twice. These are conservative screening thresholds. They do not predict FPS or battery savings.

Choose **Apply selected** to review and apply the checked settings immediately without saving a profile. A successful operation requires verified readback. If verification fails, check Home because some changes may have taken effect. **Save new profile** and **Update existing profile** leave live settings unchanged.

Record again in ONYX after applying the changes. Open **Compare sessions** in Advisor and pick the baseline first, then the tuned session. Comparison is independent of profile management.

HYDRA regenerates the plan using fresh hardware readings and checks the merged profile. An existing profile with additional CPU or GPU changes outside the measured configuration can invalidate the workload estimate. Use a new profile in that case. Retest the same scene after manually applying the profile.

For stable light workloads, compare WALT hispeed and RTG steps against each policy’s measured demand. Battery can additionally test a higher hispeed load, a slightly longer up or schedutil interval, a lower GPU minimum or a narrower top-app mask. The mask trial requires a unique highest-clock singleton policy, light load on every core, at least four CPUs and low peak and average usage on the removed core. Core frequency alone cannot establish energy savings. Restore the baseline if touch response, frame pacing or temperature worsens.

A later change in global WALT sched_boost alone allows per-policy threshold and timing trials with consistent policy readings. Changes between recording boundaries still suppress them. Existing paired snapshots are sufficient for these checks.

## A9 compatibility and safety

- GPU boundary collection shares the hardware discovery identity probe and case-insensitive candidate pattern, including numbered devfreq aliases and non-Qualcomm interfaces. Known KGSL aliases are deduplicated. The existing GPU adapter, unit, identity and profile write checks remain authoritative; vendor-only or ambiguous interfaces are not automatically enabled for writes.
- The snapshot collector stops before exceeding the root transport output limit. Boundary files are published atomically, late live evidence is rejected, and Advisor actions with paired recordings refresh current kernel settings and verify the original boundaries again before the normal profile preflight. Leaving Advisor does not interrupt an in-flight bounded root read.
- Session analysis avoids repeated per-core key construction, temporary analysis arrays and exceptions for common unavailable cells; the original numeric parser and recommendation thresholds are preserved. CSV record and column limits also apply at end-of-file.
- Record a fresh session after upgrading: older boundary files may lack newly recognized GPU paths or contain duplicate aliases, so related trials can be conservatively withheld.

Earlier A9 host checks covered shell syntax, simulated GPU discovery, snapshot and CSV handling. The standalone workload check has been removed; rerun the Android Gradle checks and device regression after this change. No measured battery-overhead improvement is claimed.

Device regression: check both ONYX recording entry points; imported and old sessions; all Advisor objectives and comparison; Apply/Save/Update with settings changed after opening a recording; missing root and partial snapshots; and supported non-KGSL hardware where available. Run the full unit, lint and build checks before merging.

## A9.8 Batch analyze

Select Batch analyze from Advisor history, choose 2–6 local ONYX recordings and Analyze selected. Record the same app, graphics/FPS cap, workload, brightness, charging conditions and kernel configuration, for similar durations of at least two minutes. Imported files and old recordings without matching local boundary snapshots cannot authorize a batch plan. Duplicate recording IDs, different device/ROM/kernel, incompatible app/FPS source/access mode, unreliable or high thermal status, missing paired snapshots and changed endpoint configurations block a combined plan. The UI explains exclusions; no selected recording is silently dropped.

Batch analysis preserves each recording's evidence. FPS, captured lows, frame deviation, discharge, FPS/W, GPU/RAM usage and thermal metrics are displayed as ranges with valid-recording counts, with individual findings and pressure/swap evidence. No cross-recording samples are concatenated; missing measurements are not zero-filled. A shared current kernel snapshot is read once. CSVs are parsed sequentially; only bounded analysis summaries for up to six recordings are retained.

Each recording is evaluated by the existing united AdvisorPlan, including CPU/GPU shared exposure, conflicting limits, scheduling, memory/I/O screening and whole-profile validation. Each setting must be selected in every complete united plan. For differing lower CPU/GPU maximum frequency trials with matching current value, identity and direction, the batch selects the highest proposed supported maximum (the least restrictive reduction). Other targets, including raises, governors, clamps, timing, memory and I/O, must agree exactly. No averaging or extrapolating to an unproposed step. The full resolved plan is rerun through the original joint exposure budget, conflict rules and hardware/profile validation separately for every recording. If any recording rejects the combined result, no batch changes are offered. A higher shared cap may leave clocks unchanged in lighter recordings. Empty consensus is a valid result. This is trial guidance, not proof of energy savings; compare fresh recordings after changing settings.

Apply selected, Save new profile and Update existing profile use the existing review flow. Before submission, reread all original boundary files, reject missing or changed boundaries, read one fresh live snapshot, rescan required hardware, regenerate all united plans, and validate the selected subset in every plan. Existing profiles with unreviewed changes to any live setting are blocked (save a separate profile). Saving or updating does not write live settings; Apply uses the existing verified batch transaction.

Regression checks: choose two matched recordings, test Battery/Balanced/Performance, select and deselect changes, Apply/Restore, Save/Update, then repeat with a higher-demand session that produces a different lower frequency target, reversed selection order, differing snapshots, a missing boundary, mixed charging/thermal conditions, duplicate recording IDs and unsupported hardware. Verify conflicts cannot produce a combined trial; old single-session and two-session comparison behavior should remain unchanged. Run the full Android test suite and lint. The batch path adds no sampler, timer or background monitoring service.
