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
