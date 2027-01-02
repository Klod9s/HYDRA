<div align="center">

# HYDRA

**Tune. Profile. Analyze.**

An open-source kernel manager for rooted Android devices. Tune your CPU, GPU and storage, save profiles for individual apps, and restore your usual settings when you leave a game.

Pair Hydra with [ONYX Performance Monitor](https://github.com/Klod9s/ONYX) to see which kernel settings were active during a recording and compare performance before and after a change.

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge)](#requirements)
[![Root](https://img.shields.io/badge/Root-Required-16a34a?style=for-the-badge)](#requirements)
[![License](https://img.shields.io/badge/License-GPL--3.0--or--later-475569?style=for-the-badge)](LICENSE)

[Releases](https://github.com/Klod9s/HYDRA/releases) · [Report an issue](https://github.com/Klod9s/HYDRA/issues) · [ONYX](https://github.com/Klod9s/ONYX)

</div>

> **Current source: v1.2.0 (build 49)** · [Download a published APK](https://github.com/Klod9s/HYDRA/releases) · [Release notes](RELEASE_NOTES.md)
>
> Check the version on GitHub Releases before installing. The source on `main` may be newer.

## What's new in 1.2.0

- Expand a kernel setting to learn what it does. Choose **HYDRA**, **Light** or **Dark** in Settings.
- **Advisor** checks when CPU and GPU load coincide with frame drops. Review suggestions together, try thermal optimization when eligible, and compare recordings to check the result.
- Browse ONYX groups alongside imports. Pin two sessions to compare them.
- Save up to **128 profiles** with **256 settings each**. Use **Review copy** to keep a compatible subset without editing the original.
- Improved CPU and WALT conflict recovery, rapid switching, storage discovery, GPU compatibility and Restore. Copy the Operations or Profiles log to troubleshoot a change.
- Cancel a boot profile during its 60-second countdown. ZRAM restoration stays independent.

See the [full changes since v1.0.0](RELEASE_NOTES.md).

## Features

| Category | Controls and tools |
| :-- | :-- |
| **CPU** | Per-policy frequency limits, governors, supported WALT and schedutil controls, cpusets, utilization clamps, CPU boost and manual core online/offline controls. |
| **GPU** | Frequency limits and governors on supported devices, including Qualcomm KGSL. Other compatible devfreq controls are experimental. |
| **System** | Virtual memory, ZRAM, I/O schedulers, read-ahead, scheduler tunables and experimental queue settings. |
| **Extras** | Network, memory and power controls exposed by the kernel, including power-efficient workqueues. SELinux changes are temporary. Keep Enforcing enabled. |
| **Profiles** | Save, edit, compare, import and export profiles. Assign profiles to apps and set priority and restoration delay. |
| **Automation** | Automatic profile switching, a Quick Settings tile and optional Apply on boot for eligible settings. |
| **Advisor** | Review a recording or compare two runs and analyze the next trial. |
| **Interface** | Choose **HYDRA**, **Light** or **Dark** in **Settings → Theme**. **Animate logo** controls the shine and glow. Motion pauses when Hydra loses focus or moves to the background. |

Available controls depend on the kernel, ROM, hardware and root permissions.

## Requirements

- Android 8.0+ (API 26).
- A rooted Android device with a working `su` implementation and permission granted to Hydra. Shizuku and Wireless ADB alone are not sufficient.
- ONYX is optional. Hydra manages kernel settings and profiles on its own.

## Getting started

1. Install the signed APK from [GitHub Releases](https://github.com/Klod9s/HYDRA/releases), grant root access and check **Home → Root access**.
2. Open **CPU**, **GPU** or **System**. Tap a label with a chevron for an offline explanation of the setting and its trade-offs. Tap the value to edit it.
3. Start with one small change. Review the pending edit under **Apply**, confirm it, then check the value read back from the kernel. Some controls require a separate confirmation.
4. Use **Restore** to return eligible settings to their tracked original values. If a write is uncertain, refresh and verify the live value before trying again.
5. Open **Home → Manage profiles** to save a configuration. Test it manually before assigning it under **Home → App profiles**.

**CPU core switches** stay separate from app profiles. To repeat a reduced core configuration at boot, apply and verify the core selection manually under **CPU**. While that selection is still current in the same Hydra session, open **Settings → Apply on boot**, choose a profile without CPU, governor, Cpuset or Uclamp settings and opt in to the displayed core list. CPU 0 and at least one other core must stay online. HYDRA checks the topology and Cpuset dependencies again at boot and verifies the online cores after applying the profile.

When editing a profile, choose **Save edited settings** to keep its existing settings and your edits. **Include current settings** also brings in supported live CPU, GPU, scheduling, memory and storage values. Only saved or edited Extras are included. Saving a profile leaves the running kernel unchanged.

## App profiles

**Manual Apply.** If CPU limits have changed since review, HYDRA can refresh them once before a batch starts. It checks CPU identity, supported values and the order of paired limits. If the limits keep moving, rescan and review them. During manual profile application, an unchanged CPU limit can still allow a compatible opposite limit to proceed.

**Partial results.** Check **Home → Hardware diagnostics → View log → Operations** for requested and effective values and skipped dependencies. A stopped batch does not automatically roll back earlier writes. Use **Copy log** on either tab to share the selected report. Review it for private information first.

When you open an assigned app, Hydra captures the original values of the settings it will manage and applies the compatible profile. The restoration delay keeps a verified profile active during brief interruptions. If you leave while settings are still being applied, Hydra cancels remaining writes and checks the latest target immediately. If WALT values keep changing after two retries, Hydra attempts to restore Normal and waits for a new app transition before trying that assignment again. Use profile priority when assignments overlap.

- Toggle automation with the **HYDRA Profiles** Quick Settings tile. Closing the interface leaves enabled automatic profiles running. Turn them off explicitly to request restoration.
- Keep a CPU policy on WALT across assigned profiles if you use its WALT settings. Switching governors on that policy can remove controls needed to restore Normal.
- Kernel settings affect the whole device. An interrupted process, a failed write or another tuning tool can leave values changed. Restore uses tracked originals, which can differ from factory defaults.

**Unavailable settings** appears when restrictions apply. Use **Review copy** to save eligible settings separately. The original profile and its assignments stay unchanged. Check **Hardware diagnostics → View log → Profiles** for the last blocked change.

**Profile checks and overrides.** Open **Home → Hardware diagnostics → View log → Profiles**. HYDRA automatically logs possible overrides when it checks an active app profile before switching to different settings. The first mismatch shows the saved and observed values when available. Opening **Operations** checks tracked manual CPU limits and governors once when root is ready, automatic profiles are off and no edits are pending. The check only reads values.

HYDRA keeps the last 96 checks across profiles on this device. The log groups checks by the current saved settings, with the most recently checked profile first. Renaming preserves checks. **Clear** on the Profiles tab removes checks for all profiles after confirmation. Profile checks stay out of TXT diagnostics, profile exports and backups.

Manual applications, verified launches and boot profiles can add entries. Automatic profiles reuse verification and the next preflight before a different set of values takes effect. Identical effective settings can skip a transition. Missing readings are marked unavailable. A possible override means an observed value differed from the profile. The history cannot identify who changed it or detect a temporary change between checks. It never triggers a write. Use ONYX session comparisons to measure actual FPS and power changes.

**GPU support.** HYDRA checks kernel interfaces on each device. Qualcomm KGSL has dedicated controls, including an idle timer under **System → Extras** on supported devices. Test it manually first. Driver rounding can cause verification to fail.

Hydra skips an app profile change if a separate KGSL ceiling blocks the original GPU limit or the driver drops that frequency from its list. If either happens during play, Hydra can restore and verify unrelated settings on exit and report a partial restore. Check the GPU limits before resuming automation.

Mali, Samsung GPU, AMD and PowerVR drivers can expose a standard devfreq interface. A recognized driver name alone does not enable writes. After a verified manual adjustment, **Restore** offers the previous displayed value while the same snapshot and valid choices remain available. Refreshing, switching hardware state or making another change can end that opportunity.

**Experimental GPU profiles.** On supported standard devfreq drivers, app and boot profiles can set frequency limits and the governor. HYDRA checks GPU identity, supported choices, writable controls and return values. MediaTek vendor tables and Mali performance hints remain read-only.

Test limits manually first. App switching restores the effective limits seen when automation started. A thermal or vendor constraint can hide the underlying request. If the root helper dies, Hydra cannot confirm the same GPU identity across processes and refuses automatic recovery for these profiles. Check the current settings before restarting.

**Apply on boot** is opt-in. After unlock, HYDRA waits 60 seconds before checking and applying the profile. Allow notifications to see the countdown. Tap **Cancel** or turn off **Apply on boot** in Settings to stop the pending profile and disable it for future boots. Your saved selection stays available. ZRAM restoration has its own switch and keeps its 20-second delay. It uses the copy saved when you enable it. Select the profile again to include later edits.

Both modes support eligible CPU, GPU, memory and storage controls, including verified legacy CPU paths, named cgroup v2 leaves, and per-policy WALT or schedutil settings. Keep the required governor active on policies with dependent tunables. Supported Extras include TCP, KSM/UKSM, workqueues, KGSL idle timer, display calibration, gestures and vibration.

Doze and charging thresholds are eligible for boot only. Audio stays manual. ZRAM has a separate boot switch. HYDRA checks the live configuration and verifies the result. Android or another service can still change those values later.

If a boot write starts and Hydra cannot record final verification, Hydra disables this feature on the next boot. It cannot detect a crash that occurs after successful verification.

Hydra restores backups in the background and blocks competing settings changes and new automatic profile starts while it saves and verifies the restored data.

## ZRAM

Open **System → ZRAM** with root access. The **ON/OFF** pill beside each device shows its current swap state. Tap **OFF** to choose a disk size and supported compression algorithm, or tap **ON** to review disabling swap. Use **Change size or compression** to adjust an active device. Expand **Set up without activating swap** to initialize a blank disk. This separate setup and resetting an empty disk leave the saved startup choice unchanged.

- To stop swap, Hydra requires available RAM to cover the selected device’s used swap plus a reserve of 10% of total RAM or 256 MiB, whichever is larger. This estimate cannot guarantee that apps will stay open.
- Changing an active device stops swap, resets the disk and creates a new swap area. Hydra checks each step and stops on error. A partial change can leave swap off. Check the current state before trying again.
- Hydra targets one ZRAM device at a time. It skips ambiguous swap entries, mounted devices, devices with holders or backing storage, and unsupported tools or kernel controls.

**Apply and save** remembers the last verified choice for one device, including **Off**. After each reboot, Hydra tries to restore it once after unlock, before any regular boot profile. Root access and the same safety checks are required. A rejected preflight keeps the previous choice. An interrupted or unverified write disables automatic restoration. After reopening Hydra, apply and verify the setting again, then turn restoration on if wanted. Use the **ZRAM** toggle under **Settings → Apply on boot** to pause or resume restoration independently of your profile. Turning it off keeps the saved choice and leaves live swap unchanged. Avoid running a boot script that changes the same device.

## ONYX integration

Install compatible signed builds of [ONYX](https://github.com/Klod9s/ONYX) and Hydra under the same Android user. Each app works independently. For builds signed with different keys, integration requires Android 12 or newer and matching trusted certificate pins. See [companion signing](COMPANION_SIGNING.md).

### Record a session with kernel snapshots

1. Open Hydra once and grant root access. You can then leave Hydra in the background. Automatic profiles are optional.
2. Start a recording from the ONYX dashboard or overlay, play, then stop the recording.
3. Open **Hydra → Advisor**, select the original ONYX recording and expand **Kernel configuration**. Review the start, stop and current settings. Differences can reveal a profile switch. Matching endpoints cannot rule out changes during the session.

A compatible ONYX build signals the start and stop of a recording. Hydra can wake on demand and reuse an active root session or open a temporary shell for one read. It closes the temporary shell afterward. There is no continuous kernel sampler for this feature.

Hydra stores snapshots privately on the device. ONYX keeps the recording and a session identifier. Sharing grants ONYX no access to Hydra’s root shell. Advisor reads shared history on demand. You can also import supported CSV files, but imported files cannot recover private snapshots.

### Shared foreground detection

When automatic profiles and eligible ONYX monitoring are both active, ONYX can reuse Hydra's foreground app detection to avoid duplicate checks. ONYX handles FPS measurements independently and resumes its own detection if the connection drops, data becomes stale or the display is unsupported. Foreground sharing and recording snapshots work separately.

## Using Advisor

Tap ⓘ in the Advisor header for **How Advisor works**. The history picker includes ONYX groups and local imports. Renaming a session in HYDRA does not rename it in ONYX.

| Goal | What to do |
| :-- | :-- |
| Review a session | Open a recording to inspect performance, frame pacing, power and thermal evidence. Advisor can suggest changes for supported controls when enough evidence is available. |
| Compare two runs | Swipe left or hold a session to pin it as the baseline. Pin the tuned run to open Compare automatically. Use the swap button to reverse them. Expand **Verdict details** for thresholds and missing evidence. |

For a fair comparison, record at least two minutes of active gameplay per run. Avoid menus and loading screens. Keep the app, scene, graphics settings, FPS cap, measurement source, access mode and starting temperature consistent. Run unplugged for power comparisons.

**Unequal lengths.** Compare still shows valid differences. If the shorter recording covers 50% to under 80% of the longer one, the verdict shows a moderate confidence warning. Below 50% it shows low confidence. Longer runs can include more heat buildup or rare stutters. You can inspect recorded settings with **Analyze**, but Hydra needs at least an 80% duration match to save the pair to trial history or suggest a follow-up change.

### Review recommendations

CPU and GPU trials share one list. Expand a row for the reasoning behind it. **Evidence and withheld changes** sits above **Findings** and explains why other settings stayed unchanged.

Uneven frame pacing and poor 1% lows trigger a warning. The warning alone does not change suggested values, selection or eligibility. Advisor still checks sustained FPS loss, load during slow periods, heat and measurement quality. Retest with the same scene and graphics settings.

**Recent device constraints.** If the kernel accepted a manual CPU limit but the effective value stayed unchanged through a second check, Advisor can show a note beside the same suggested limit. This leaves the value, checkbox and Apply action unchanged. Notes stay in memory for up to 30 minutes and can clear sooner when HYDRA observes the target in effect.

- **Save to profile** creates a new profile or updates a compatible one after review. Advisor and **Compare → Analyze** suggest the app’s display name and the first available number, such as `MLBB 1` or `MLBB 2`. You can edit the suggestion. Updating a profile keeps its name. Saving leaves the running kernel unchanged.
- **Apply to current settings** is available for compatible live selections. Hydra rechecks the hardware and the selected changes before applying them.

When CPU limits match at the start and end of a game but differ afterward, Advisor uses the recorded limits for affected trials. Save those trials to a matching profile or create one. The confirmation lists any recorded settings needed to reproduce the starting configuration. To apply those trials directly, restore the original configuration and reopen the recording. Independent settings such as an unchanged GPU limit can still be selected separately.

In Eco and Balanced, an **Optional** GPU maximum starts unchecked if it would have covered the entire recorded clock range. This cap can limit future boosts, though the same scene may use just as much power. The first reduction is limited to 50% in Eco and 30% in Balanced. Hydra rounds up to a supported step.

Advisor checks whether FPS was also low during busy intervals. A slow scene with no clear limit or repeated unexplained dips can withhold efficiency trials. A single brief FPS dip alone does not establish a bottleneck. Device-wide swap and storage counters cannot locate individual stalls, so they do not generate tuning suggestions.

A few short GPU spikes can still qualify for a lower maximum if FPS and individual frame times stay steady around them. Record individual frame intervals in ONYX to check this. For this exception, load above 65% must cover less than 3% of measured time in Eco or 1% in Balanced. Three continuous seconds at 90% load or higher always protect the busy clock. Advisor protects the busy clock if nearby FPS falls below 90% of the session’s upper reference or a frame takes more than 1.5 times the reference interval. When load reaches 90%, a trial below that busy clock is limited to one supported step and a 15% reduction. Thermal trials keep the stricter peak check.

Without individual frames, a recording with at least five minutes of measured GPU demand may qualify for an unchecked **FPS only** trial. It requires isolated peaks, near-complete paired readings, steady FPS and no recorded hitches or gaps. Elevated load must cover less than 0.5% of measured time in Eco or 0.35% in Balanced. The cap stays within one supported step and 10% of the busy clock. FPS can hide individual stutters, so retest with frame capture.

HYDRA cannot detect a game's graphics preset. Match graphics, FPS cap and scene when comparing runs. On a single recording, suggested values come from that recording and the hardware checks. A history note may appear under a value if past configurations differed only by that setting and their measured workloads were similar. The note never changes the value or its selection.

### Analyze a comparison

Pin the baseline and tuned recordings, then tap **Analyze** under Verdict. Pick Eco, Balanced or Performance. Advisor checks how FPS, frame lows, battery use and time under thermal pressure changed. A missing power reading leaves savings unverified. Missing frame data limits conclusions about pacing.

Use original local ONYX recordings with stable HYDRA start and stop snapshots, comparable gameplay and reliable Android thermal readings. Imported comparisons remain read-only. For a follow-up, keep the tuned settings active. Advisor checks the current hardware and offers at most one supported change. A frequency trial moves one supported step. Review and approve it, replay the scene, then compare the previous tuned run with the new recording. Review any recorded settings included with the change before saving a new profile.

Expand **Trial history** to see measured settings and earlier candidates. Hydra groups runs by device, build, kernel, app, measurement source, power conditions, similar duration and similar upper FPS. It takes the median for repeated settings and compares like-for-like temperature sensors when available. A drop in FPS or frame lows, new Severe status or at least 10 percentage points more time at Moderate or above can stop further changes. Two runs per configuration with no meaningful gain can suggest a stopping point. A previous winner is a candidate to retest, never an automatic rollback. If the same settings were compared in another game, Hydra reports conflicting results separately.

To enter history, the shorter run must last at least 80% as long as the longer run, and the two upper FPS estimates must be within 10% of the higher estimate. Power comparisons require matching FPS and discharge readings for at least 80% of each run. Earlier observations must also match both runs on display mode, typical and high GPU demand, busiest CPU demand when available, and thermal status. These measurements can differ with graphics settings, but they cannot identify a preset. Older preview builds saved observations without tracking which pairs qualified. Reanalyze matching sessions to rebuild history. **Clear trial history** removes all versions and leaves recordings and profiles intact.

History keeps up to 96 unique analyzed recordings in private local storage outside Android backup. Summaries include app and device identifiers, measured settings and metrics. No raw traces are copied. Entries expire from analysis after 90 days and are pruned on the next save. Swapping or reopening a pair adds no extra votes. Use **Clear trial history** in Compare to remove all learned summaries without deleting recordings or profiles.

### Thermal trials

Open **Eco** or **Balanced** and choose **Optimize for thermals** to review a separate experimental plan. Use **Back to standard** to return to the usual recommendations. Switching plans never applies a change.

The button appears when the recording has at least five minutes of comparable gameplay, reliable Android thermal status (at least 80% of samples and aligned time), and Moderate or Severe status for at least 30 seconds and 10% of the entire run. Only adjacent valid readings count. Any Critical, Emergency or Shutdown reading blocks tuning. Let the device cool and record again.

Hydra checks each shared CPU policy and the GPU against the full workload and, when available, demand before the first elevated reading. It checks the selected changes together against that workload. Measured CPU, GPU and SoC temperatures can support the analysis. Each maximum can drop by one supported step, up to 10%. If there is too little headroom, try lower graphics settings or a lower in-game FPS cap.

**Performance** can suggest one higher step (up to 15%) at Moderate only with clear pressure near the current limit, reliable readings and no detected heat-related slowdown. Higher clocks may bring on throttling sooner. Severe blocks increases.

Review and confirm any change. Retest under the same conditions and restore the original settings if FPS or frame pacing worsens. Cooler operation and unchanged performance are not guaranteed. Advisor leaves thermal protections enabled.

### Comparing results

**Read the results.** Green indicates a favorable change and red indicates a regression for that metric. Higher FPS and FPS/W are favorable, as are lower power draw and energy per frame. Gray marks changes below the review threshold. Amber flags uncertainty. A dash means the value or comparison is unavailable. Individual metrics can be useful even when the overall verdict is inconclusive.

| Frame metric | How Hydra calculates it |
| :-- | :-- |
| **1% low** | Take the slowest 1% of valid frame intervals, rounded up. Divide that frame count by their total time in seconds. At least 1,000 valid intervals are required. |
| **Worst 1%** | Find the lowest 1% low in overlapping 1,000-frame windows. Advance 500 frames at a time and include a final window ending at each segment's last frame. Windows never cross recording or capture gaps. |

Older ONYX builds may calculate lows differently. Use versions with the same calculation when comparing results across apps.

**Try a recommendation.** Choose **Save to profile** and review the proposed settings. Apply the profile manually when ready, repeat the same workload and compare the results. A difference between runs alone cannot establish its cause.

## Safety and compatibility

> [!WARNING]
> Root kernel changes can cause instability, overheating, reduced battery life or boot problems. Start with small changes, record original settings and verify read-back. Keep a recovery method available before enabling apply-on-boot. Do not disable thermal protections or SELinux enforcement for routine tuning.

Hydra checks supported settings against the live kernel and reports failed or uncertain writes. A vendor service may override a verified value later. If applying several settings fails, some earlier changes may already have taken effect. Refresh the affected controls before retrying.

## Performance and privacy

Hydra discovers hardware and exports diagnostics on demand. It caches readings and batches root requests. Automatic profiles use an event-driven helper. Foreground sharing reuses that helper.

Profiles, app assignments and kernel snapshots stay on the device. Backup and profile exchange use Android's document picker. Advisor analyzes recordings locally.

### App updates

Open **Settings → About HYDRA** to check for a newer release or review release notes. Automatic checks are off by default. If enabled, Hydra checks when About opens or resumes, waiting six hours after a successful check and 15 minutes between attempts. You can always check manually.

The Internet permission lets Hydra request public release metadata from GitHub. Version comparison happens locally. The request includes no device readings, profiles, diagnostics or installed version. Leaving About cancels the request. **View release** opens GitHub in your browser. Hydra never downloads or installs an APK automatically.

## MediaTek and Mali diagnostics

Open **GPU → ⓘ** on a MediaTek or Mali hints card. Legacy DVFS and DVFS v2 reports show sampled operating points by their original index. The working and signed reference tables are separate. Explicit MHz, kHz and Hz values are shown in Hz. Unlabelled values stay raw. Samples can omit steps and do not establish which speeds are safe or available.

For a MediaTek compatibility report, stop automatic profiles, connect root and use **Home → Hardware diagnostics → Collect full diagnostics**. Wait for completion, then **Export TXT** and review the single file before sharing. Export alone uses cached results. Repeat collection after a reboot or kernel change.

Only manual collection reads the extended GPU reports. Look for **MANUAL GPU DIAGNOSTICS** in the TXT. It includes the exposed legacy or v2 operating point tables, separate GPU and stack tables where present, status, limiter priorities and active bounds when reported, GED and Mali values. Large reports are capped at 15,000 bytes per file and small fields at 512 bytes. Missing, failed, empty and truncated reads are marked. Driver values are a snapshot and cannot prove write or restore behavior.

Full diagnostics list detected limit, lock and hint interfaces and access flags. A writable flag alone never enables tuning. Vendor controls remain read-only, including voltage and thermal controls. Standard GPU controls still require independent devfreq validation. For compatibility reports, include the phone model, ROM, kernel and a reviewed diagnostics export. No manual kernel writes are needed.

## Hardware diagnostics

Open **Home → Hardware diagnostics → Collect full diagnostics → Export TXT**. For a full scan, grant root access and turn off automatic profiles first. The report covers device and chipset details, the ROM, detected kernel controls, recent operations, boot profile status and companion status.

If root is denied or a scan fails, use **Export TXT** directly for basic device information and available partial results. Review the report before sharing it. Logs may include profile or app names.

## Troubleshooting

| Issue | What to check |
| :-- | :-- |
| Root unavailable | Grant Hydra access in the root manager and reconnect from Settings. |
| Setting unavailable | The kernel may hide the control, restrict access or expose it as read-only. |
| Write failed or uncertain | Refresh the live value and check for vendor restrictions before retrying. |
| Automatic profile fails to switch | Check the assignment, service status, profile compatibility and restoration delay. |
| Advisor cannot see ONYX sessions | Check both app versions and companion signatures. Direct CSV import is also available. |
| A recording has no kernel snapshots | Use the original ONYX recording and a build that sends recording events. Check root access and finish pending operations. A busy root session or a read taking over three seconds can cause a missed snapshot. |
| Foreground sharing unavailable | Keep automatic profiles and ONYX monitoring active. ONYX can continue detecting apps independently. |

Include the device model, Android/ROM version, kernel version, Hydra version and relevant logs when [reporting a problem](https://github.com/Klod9s/HYDRA/issues). Review diagnostic exports before sharing.

## Build from source

Use Android Studio with Android SDK 37 and a JDK compatible with the pinned Gradle/AGP versions. Use the included Gradle wrapper.

**Windows**

```cmd
gradlew.bat testDebugUnitTest lintDebug assembleRelease
```

**Linux/macOS**

```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
```

Release signing is configured through local environment variables (`HYDRA_KEYSTORE_PATH`, `HYDRA_KEYSTORE_PASSWORD`, `HYDRA_KEY_ALIAS`, `HYDRA_KEY_PASSWORD`) or Android Studio's signed APK workflow. Keep credentials private. Use compatible companion signing certificates for integration tests. Never distribute a debug-signed or unsigned APK as the official release.

To run the signed companion tests, connect a device with a compatible ONYX build installed and set all four signing variables. On Windows, run `gradlew.bat -PhydraReleaseInstrumentation=true :app:connectedReleaseAndroidTest`. On Linux or macOS, replace `gradlew.bat` with `./gradlew`.

## Development

- [v1.2.0 release notes](RELEASE_NOTES.md)
- [Historical development milestones](docs/development-history.md)

Hydra is developed with AI assistance and real-device testing. Contributions and reproducible bug reports are welcome.

## License

Copyright © 2026 Klod9s. Licensed under the [GNU GPL v3.0 or later](LICENSE). Provided without warranty.
