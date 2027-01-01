# HYDRA v1.2.0 (build 49)

## Profiles

- Apply on boot now waits 60 seconds after unlock. Tap **Cancel** in the countdown notification to turn it off. ZRAM restoration stays separate.
- HYDRA shows unavailable settings when restrictions apply. **Review copy** saves compatible settings separately.
- Open **Hardware diagnostics → View log → Profiles** to review matches, unavailable readings and possible overrides. HYDRA checks automatically before switching to different settings. History is local and includes up to 96 checks across profiles.
- App and boot profiles support verified legacy CPU controls, standard devfreq governors and limits, named cgroup v2 controls and selected Extras. Test changes manually before enabling automation.
- Apply on boot also supports eligible Doze and charging settings. A separate opt-in can repeat a manually tested CPU core selection with a compatible profile.

## Hardware

- The GPU picker shows every frequency step and labels blocked choices. Lowering the maximum no longer hides higher steps when KGSL mirrors that setting.

- The GPU page identifies supported driver families and explains why some interfaces stay read-only. Restore the previous displayed minimum, maximum or governor after a verified manual devfreq change while the snapshot is still current.
- Supported Qualcomm devices gain a KGSL idle timer under **System → Extras**. Driver rounding can prevent verification.
- MediaTek vendor reports and Mali performance hints remain read-only. Support varies by kernel and device.

## Advisor and settings

- Advisor checks that high utilization overlaps slow gameplay. Repeated unexplained drops can prevent a lower frequency suggestion. Device-wide memory and storage stalls are diagnostic only.

- Advisor shows past results beside matching suggestions without changing the recommended value. HYDRA cannot see in-game graphics settings. Retest with the same preset and scene.
- Without individual frame data, long steady recordings with rare isolated GPU peaks can qualify for a small, optional **FPS only** trial.
- Advisor skips faster CPU governor update suggestions when busy cores already run near their limit.

- Eco and Balanced can now suggest a small GPU cap reduction after rare, brief spikes when FPS and frame times stay steady. Sustained load, frequent bursts and nearby stutters still protect the busy clock.
- Governor suggestions now check CPU policy overlap, locked clocks and recorded peaks. GPU efficiency suggestions require measured headroom.
- Compare keeps the measured differences visible and reports an inconclusive verdict when upper FPS ranges differ by more than 10%.
- Advisor now learns only from runs with comparable durations and upper FPS. Swapping the two sessions keeps the same pool of matching history. Reanalyze matching recordings to rebuild trial history from older builds. Your recordings and profiles stay intact.
- Advisor requires matching FPS and discharge readings for at least 80% of each run before crediting power savings. A 10% drop in Worst 1% FPS counts as a regression.
- Advisor withholds GPU frequency trials when it cannot identify a single supported GPU. It checks the GPU again when you save a trial profile.
- Browse ONYX groups in Advisor and use the group picker to view imports separately. Renaming a session in HYDRA leaves ONYX unchanged.
- Advisor checks whether gameplay recovered after an uneven start. It preserves the original frame statistics and continues to screen for sustained stutters.
- An isolated change in WALT scheduler boost can leave CPU maximum trials eligible. Related scheduler changes remain withheld.
- Repeated storage explanations are grouped. Returning from a game refreshes recording history when the list is visible.
- Review backup details on demand and turn saved ZRAM restoration on or off independently of your boot profile.

## Earlier release

# HYDRA v1.1.0 (build 48)

HYDRA is a free, open-source kernel manager for rooted Android devices, focused on clear controls, verified tuning and efficient background operation.

## Profile and restore changes

- On supported KGSL devices, HYDRA can restore a higher GPU range by raising the maximum first and checking the new ceiling before changing the minimum.
- Automatic profiles and Apply on boot check GPU limits before the first write.
- HYDRA checks for conflicting WALT settings and governor changes on the same CPU policy, including settings inherited from Normal.
- Apply and Restore check paired limits in execution order. You can correct conflicting edits before anything is written.
- Uclamp accepts percentages to two decimal places on supported groups. Saving a profile also checks utilization limits and dirty ratios.
- Automatic profile refresh and final verification read only the relevant Extras controls when supported.
- Backup restore runs in the background. HYDRA blocks competing settings changes and automatic profile starts while it saves and verifies the restored data.
- The profile editor explains which current settings it includes. Saved and edited Extras are preserved.

## Features

- Modern monochrome interface with dedicated CPU, GPU, System, Profiles and Advisor tools.
- CPU frequency limits, governors, supported WALT/schedutil tunables, cpusets, utilization clamps, core online/offline controls and CPU boost.
- GPU frequency and governor controls on supported interfaces; experimental non-KGSL support where eligible.
- Memory, protected ZRAM configuration, storage schedulers, read-ahead, scheduler tunables and supported network/power extras.
- Staged Apply and Restore with verified read-back, capability checks and explicit uncertain-result reporting.
- Save, compare, import and export profiles; assign them to apps with configurable priorities and restoration delays.
- Quick Settings toggle for automatic profiles and separately authorized apply-on-boot for eligible settings.
- Local backup and restore, performance session analysis and comparison.
- Optional ONYX companion integration: protected read-only session access and shared foreground detection with automatic independent fallback.
- Event-driven foreground monitoring, cached hardware discovery, batched root reads and targeted refreshes.
- Expanded hardware diagnostics: device/SoC and ROM details, known control access summaries, bounded read-only kernel path inventory, recent lifecycle events, boot and companion status, and basic export without a working root connection.

## Requirements and safety

Android 8.0+ and working root access. ONYX is optional. Different signing certificates require Android 12+ and mutual explicit trust. Kernel interfaces vary by device, ROM and chipset; unsupported controls may be unavailable. Power-efficient workqueues may be restricted by the kernel.

Kernel tuning is device-wide. Review changes, verify read-back and test profiles before enabling apply-on-boot. Keep SELinux Enforcing for routine use. Restore is limited to eligible tracked originals; abrupt termination can leave settings changed.

Rooted full diagnostics and shared foreground detection with ONYX Root, Shizuku and WADB passed development-device tests. Basic diagnostics without root remain to be verified on-device. No controlled battery-saving percentage is claimed.

[ONYX](https://github.com/Klod9s/ONYX) · [README](README.md) · [Companion signing](COMPANION_SIGNING.md)
