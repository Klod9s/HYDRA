# HYDRA — First public release (draft)

Current build: **0.7.0-dev**. Final release version and signed APK are pending.

HYDRA is a free, open-source kernel manager for rooted Android devices, designed around clear controls, verified kernel writes and low background overhead. ONYX is optional.

## Highlights

- Modern monochrome interface, focused CPU/GPU/System pages and on-demand hardware discovery.
- CPU frequency and governor controls, WALT/schedutil tunables, cpuset and uclamp settings, supported core online/offline controls and boost.
- GPU frequency and governor tuning on supported interfaces, with experimental non-KGSL support where eligible.
- Memory, protected ZRAM configuration, storage schedulers, read-ahead, scheduler tunables and experimental queue controls.
- Capability-gated extras for networking, memory and power; SELinux is runtime-only. Keep Enforcing enabled for routine use.
- Staged batch Apply and Restore, verified read-back, targeted refresh and explicit uncertain-result handling.
- Save, compare, import and export profiles; assign profiles to apps and configure automatic switching with priorities and restoration delays.
- Quick Settings control for automatic profiles and separately authorized apply-on-boot for eligible settings.
- Private backup and restore, hardware diagnostics and performance Advisor with session analysis and comparison.
- Expanded on-demand support reports: SoC/ROM identity, known control access summaries, bounded read-only kernel path inventory, recent profile lifecycle events, boot/companion status and export without a working root connection. Device validation of the expanded report is pending.
- Optional ONYX integration: trusted read-only session history and shared foreground detection with independent fallback.
- Reduced redundant work through cached discovery, batched reads, scoped refreshes and an event-driven automatic profile helper.

## Requirements and limitations

Android 8.0+ with working root access. Controls vary across devices, kernels and ROMs; unsupported nodes are not forced. Experimental controls and OEM-restricted values may be ineffective. Power-efficient workqueues were reported as not applied/uncertain on the development device.

Kernel changes are device-wide. Abrupt termination or failed writes can leave settings active. Back up configurations, verify changes manually and leave apply-on-boot disabled until tested. Restore is limited to eligible tracked original values.

## Companion integration and verification

- Root + Root: device-tested automatic connection, rapid switching, profile restoration, disable/re-enable, force-stop fallback and reconnection. Screen locking and recording verified by the tester.
- Transient fullscreen task races no longer require immediate detector reactivation; the ownership grace is bounded to 150 ms and never confirms an invalid package.
- ONYX Shizuku and WADB shared detection, listener release, fallback and reconnection have passed development-device testing. Neither app is required for the other's standalone functionality.
- Shared sessions and foreground observations require compatible trusted signing certificates and platform permissions.
- No controlled battery or CPU overhead reduction figure is claimed; combined benchmarks are deferred.

## Before publishing

Confirm final version, run the complete release build and signing checks, verify APK install/update and companion permissions, complete pending regression tests, review license notices and release assets. This file is a draft, not a published GitHub release.
