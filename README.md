<div align="center">

# HYDRA

**Tune. Profile. Analyze.**

A free, open-source root kernel manager for Android. Modern controls, verified tuning and optional integration with [ONYX Performance Monitor](https://github.com/Klod9s/ONYX).

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge)](#requirements)
[![Root](https://img.shields.io/badge/Root-Required-16a34a?style=for-the-badge)](#requirements)
[![License](https://img.shields.io/badge/License-GPL--3.0--or--later-475569?style=for-the-badge)](LICENSE)

[Releases](https://github.com/Klod9s/HYDRA/releases) · [Report an issue](https://github.com/Klod9s/HYDRA/issues) · [ONYX](https://github.com/Klod9s/ONYX)

</div>

> **v1.1.0** (build 48). See the [release notes](RELEASE_NOTES.md) and [GitHub Releases](https://github.com/Klod9s/HYDRA/releases) for published APK availability.

## Features

| Category | Controls and tools |
| :-- | :-- |
| **CPU** | Per-policy frequency limits, governors, supported WALT/schedutil tunables, cpusets, utilization clamps, core online/offline controls and CPU boost. |
| **GPU** | Supported frequency limits and governor controls, including Qualcomm KGSL; other compatible devfreq controls are experimental. |
| **System** | Virtual memory, protected ZRAM setup, storage schedulers, read-ahead, supported scheduler tunables and experimental queue settings. |
| **Extras** | Capability-gated network, memory and power controls, including power-efficient workqueues where exposed. SELinux is runtime-only; Enforcing is recommended. |
| **Profiles** | Save, edit, compare, import/export and apply compatible settings; assign profiles to apps with configurable priority and restoration delay. |
| **Automation** | Optional automatic per-app profiles, Quick Settings toggle, and separately authorized apply-on-boot for eligible settings. |
| **Advisor** | Analyze or compare performance sessions, access trusted ONYX recordings on demand, or import supported session files. Review recommendations before applying any tuning. |
| **Interface** | Open **Settings → Theme** and choose **HYDRA**, **Light** or **Dark**. Choose **HYDRA** for dark green gradients, illuminated headers and neon-green accents across tuning pages, Advisor and dialogs. **Animate logo** controls the sweep and glow. Motion pauses when HYDRA loses focus or leaves the foreground. |

Available controls depend on the kernel, ROM, hardware, root permissions and device-specific restrictions. Missing or unsupported values are not fabricated.

## Requirements

- Android 8.0+ (API 26).
- A rooted Android device with a working `su` implementation and permission granted to HYDRA. Shizuku and Wireless ADB alone are not sufficient.
- ONYX is optional; HYDRA's kernel management does not depend on it.

## Getting started

1. Install the official signed APK from GitHub Releases when available, then grant root access.
2. Visit CPU, GPU or System to discover supported controls. Discovery is on demand.
3. Select a supported value, review pending edits in Apply, and confirm. Certain higher-risk or experimental actions use separate manual confirmations.
4. Check the result and use Restore for eligible original values. If a write is uncertain, refresh and verify the actual kernel state before making another change.
5. Create a profile from selected settings or pending edits, then use App profiles to assign it to installed apps. Enable automatic switching only after checking the profile manually.

## App profiles

HYDRA detects foreground apps using task events and structured Binder queries, with existing bounded safety checks. It captures a session baseline for assigned settings, applies compatible profiles, and restores normal values when appropriate. Configure the normal restoration delay and optional profile priority to avoid unnecessary changes during brief app switches.

If you use WALT settings on a CPU policy, keep that policy on WALT across all assigned profiles. A governor change can remove the controls HYDRA needs to restore Normal. Other policies can still use different governors.

The **HYDRA Profiles** Quick Settings tile lets you toggle automatic profiles without opening the app. The foreground service is used only when automatic profiles are enabled. Closing the interface is not the same as explicitly stopping the service.

Kernel settings are device-wide, not isolated to an app. A normal stop attempts to restore the captured values; abrupt termination, external writers or a failed transaction may leave settings changed. Manual Restore is available only for eligible tracked originals, not factory defaults.

Apply on boot is a separate opt-in feature for eligible reviewed profiles. Leave it disabled until the configuration has been tested on your device. Unsupported or manual-only controls are excluded. If a boot write starts and HYDRA cannot record final verification, the next boot turns this feature off. Review the saved profile before enabling it again. This safeguard cannot detect crashes after successful verification.

## ONYX integration

Install compatible signed builds of [ONYX](https://github.com/Klod9s/ONYX) and HYDRA on the same device to use the optional companion features.

- **Frame lows:** Advisor uses the slowest 1% of valid captured intervals (rounded up), dividing their count by their total duration in seconds. Worst 1% uses overlapping 1,000-frame windows with a 500-frame step and a final end-aligned window per uninterrupted segment. Both metrics require at least 1,000 valid frames.
- **Shared sessions:** ONYX retains ownership of its recording history. HYDRA's Advisor queries it through a protected read-only provider; there is no second synchronized session database or public-storage exchange required.
- **Shared foreground detection:** While HYDRA automatic profiles and eligible ONYX monitoring are active, ONYX can consume HYDRA's authenticated foreground observations instead of repeating equivalent foreground lookups. This is separate from FPS and kernel profile decisions.
- **Automatic fallback:** ONYX retains independent detection when HYDRA stops, a connection fails, observations are stale, or the display is unsupported. Brief verified fullscreen transition races can keep detector ownership for up to 150 ms without confirming stale package data.
- **Standalone operation:** Neither app needs the other installed. Sharing does not start HYDRA merely because ONYX is running, and it does not grant ONYX root access or unlock unavailable hardware metrics.

Root, Shizuku and WADB companion sharing have been tested on the development device, including listener handoff, fallback and reconnection; external displays keep independent detection. Compatible signing certificates and Android's companion permissions are required. Official builds retain their respective signing keys; separate-key integration requires Android 12 or newer and matching trusted certificate pins. See [companion signing](COMPANION_SIGNING.md).

## Safety and compatibility

> [!WARNING]
> Root kernel changes can cause instability, overheating, reduced battery life or boot problems. Start with small changes, record original settings and verify read-back. Keep a recovery method available before enabling apply-on-boot. Do not disable thermal protections or SELinux enforcement for routine tuning.

HYDRA validates supported settings against live kernel state and reports failed or uncertain writes. A successful read-back is not a guarantee that a vendor service will not override the value later. Batch operations are not atomic; a failure can leave earlier verified changes in place. Unsupported interfaces are read-only or unavailable. Experimental controls are not universally compatible.

## Performance and privacy

Hardware discovery and diagnostic exports are on demand, with cached snapshots, targeted refreshes and batched root reads. Direct kernel writes are used where supported, with the existing shell fallback on older Android versions. Automatic profiles reuse an event-driven root helper; companion sharing does not add a second foreground detector or a separate persistent helper.

Profiles and app assignments are kept locally. Backup and profile exchange use Android's document picker. The Advisor reads trusted ONYX sessions on demand or uses explicitly imported files. No controlled battery-saving percentage is claimed; combined ONYX/HYDRA benchmarking is deferred until after release.

### App updates

Open **Settings → About HYDRA** to check for a newer release or review release notes. Automatic checks are off by default. If enabled, HYDRA checks when About opens or resumes, waiting six hours after a successful check and 15 minutes between attempts. You can always check manually.

The Internet permission lets HYDRA request public release metadata from GitHub. Version comparison happens locally. The request includes no device readings, profiles, diagnostics or installed version. Leaving About cancels the request. **View release** opens GitHub in your browser. HYDRA never downloads or installs an APK automatically.

## Hardware diagnostics

Open **Home → Hardware diagnostics → Collect full diagnostics → Export TXT**. Full collection requires root and automatic profiles stopped. The report includes device/SoC and ROM identity, known hardware values, advisory access checks, a bounded read-only inventory of CPU/GPU/thermal/scheduling/power/storage interfaces, recent hardware and automatic-profile lifecycle events, boot profile status and companion status. Unknown files are listed, not opened or modified. Collection is on demand; no diagnostic background polling is added.

If root is denied or a scan fails, use **Export TXT** directly to retain basic device information, connection status and available partial evidence. Scan coverage is intentionally bounded and access probes are not proof of working kernel writes. Review the report before sharing, since operation logs may include profile or app names.

## Troubleshooting

| Issue | What to check |
| :-- | :-- |
| Root unavailable | Grant HYDRA access in the root manager; reconnect from Settings. |
| Setting unavailable | The node may be absent, read-only, unsupported or restricted by the kernel. |
| Write not applied or uncertain | Refresh and verify the live value; check vendor restrictions before retrying. |
| Automatic profile not switching | Check assignments, service status, profile compatibility, and restoration delay. |
| Advisor cannot see ONYX sessions | Check both app versions and trusted release signatures; direct import remains available. |
| Foreground sharing unavailable | Keep automatic profiles and ONYX monitoring active; ONYX can still monitor independently. |

Include the device model, Android/ROM version, kernel version, HYDRA version and relevant logs when [reporting a problem](https://github.com/Klod9s/HYDRA/issues). Review diagnostic exports before sharing.

## Build from source

Use Android Studio with Android SDK 37 and a JDK compatible with the pinned Gradle/AGP versions. Use the included Gradle wrapper.

Windows:
```cmd
gradlew.bat testDebugUnitTest lintDebug assembleRelease
```

Linux/macOS:
```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
```

Release signing is configured through local environment variables (`HYDRA_KEYSTORE_PATH`, `HYDRA_KEYSTORE_PASSWORD`, `HYDRA_KEY_ALIAS`, `HYDRA_KEY_PASSWORD`) or Android Studio's signed APK workflow. Keep credentials private. Use compatible companion signing certificates for integration tests. Never distribute a debug-signed or unsigned APK as the official release.

## Development

- [v1.1.0 release notes](RELEASE_NOTES.md)
- [Historical development milestones](docs/development-history.md)

HYDRA is developed with AI assistance and real-device testing. Compatibility depends on device evidence; contributions and reproducible bug reports are welcome.

## License

Copyright © 2026 Klod9s. Licensed under the [GNU GPL v3.0 or later](LICENSE). Provided without warranty.
