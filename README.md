# HYDRA

Modern, lightweight Android kernel manager — an independent companion project to ONYX.

**Status: K1.1 / 0.1.0-dev.** Early development, not a production kernel manager yet.

## Foundation

- Java, Android 8.0+ (API 26), compile/target API 37.
- Material 3 and Classic interface styles, system/light/dark modes.
- Home, CPU, GPU, System and Settings navigation.
- Read-only Android device and kernel version information.
- No root prompts, kernel writes, boot receivers, background services or polling in K1.1.

CPU, GPU and System control pages intentionally show unimplemented states rather than fake telemetry.

## Build

Use Android Studio with Android SDK 37, JDK 17+ compatible with the pinned Gradle/AGP versions, and the included Gradle wrapper.

Windows:
```bat
gradlew.bat :app:assembleDebug
```

Linux/macOS:
```sh
./gradlew :app:assembleDebug
```

Install: `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Roadmap

1. K1: UI foundation, root backend, dynamic read-only hardware discovery and diagnostics.
2. K2: CPU controls with validated writes and read-back verification.
3. K3: GPU controls.
4. K4: Memory and I/O.
5. K5: Scheduling.
6. K6–K7: Profiles, backup and recovery; apply-on-boot only after safety checks.
7. K8–K9: Optional ONYX launcher integration, compatibility and optimization.

## License

Copyright © 2026 Klod9s. GPL-3.0-or-later; see [LICENSE](LICENSE). No warranty.
