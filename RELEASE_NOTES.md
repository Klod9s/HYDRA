# HYDRA v1.2.0 (build 49)

Changes since [v1.0.0](https://github.com/Klod9s/HYDRA/releases/tag/v1.0.0), including the work from build 48.

## Advisor

- Review CPU, GPU, governor and scheduling suggestions in one checklist. Expand a suggestion to see the evidence and risks. Tap ⓘ in Advisor for the full guide.
- Choose **Eco** (formerly Battery), **Balanced** or **Performance**. Eco and Balanced also offer **Optimize for thermals** when a recording shows sustained heat and enough headroom.
- Advisor checks whether high CPU or GPU demand actually overlaps FPS drops. It considers shared CPU limits, brief spikes, sustained load and available frequency steps. Device-wide memory and storage activity stays diagnostic only.
- Uneven frame pacing now shows a warning. A low 1% result alone won't block advice. Sustained FPS loss, thermal pressure and unreliable readings can still rule out a change.
- Rare, brief GPU spikes can qualify for a smaller reduction. Without individual frames, a long, steady run may qualify for an optional **FPS only** trial, unchecked by default.
- Advisor checks GPU identity, locked clocks, overlapping CPU policies and governor availability. When a game profile has ended, compatible recommendations can use the limits recorded during play.
- A change to WALT scheduler boost alone can leave CPU maximum trials eligible. Advisor still checks related scheduler settings separately.
- Review changes before applying them, or save them to a new or existing profile. Recent CPU constraints and similar past trials can add notes without changing single-session suggestions.

## ONYX and Compare Sessions

- Browse ONYX groups and local imports together or separately. Renaming a session in HYDRA leaves ONYX unchanged.
- Swipe left or hold to pin the baseline, then pin the tuned recording to open Compare. Swap the runs or tap **Analyze** under Verdict for a follow-up trial.
- Review kernel settings captured at the start and end of supported ONYX recordings. Faster history loading and frame processing help with long sessions.
- Updated 1% low calculations and gap-aware Worst 1% comparisons. A 10% drop in Worst 1% FPS counts as a regression.
- Compare shows differences for unequal recordings and flags low confidence. Upper FPS ranges more than 10% apart give an inconclusive verdict. Power savings require paired FPS and discharge readings for at least 80% of each run.
- Advisor learns from comparable runs locally. Reanalyze matching pairs to rebuild older trial history. Saved recordings and profiles stay intact.

## Profiles, Apply and Restore

- Store up to **128 profiles** with **256 settings each**, up from 32 profiles and 64 settings. Review unavailable settings and save a compatible copy without changing the original.
- Rapid app switches cancel obsolete work and combine overlapping requests. A verified profile keeps its restoration delay. Leaving mid-apply cancels pending writes.
- Improved recovery when CPU limits and WALT settings change together. Faster storage discovery and verification reduce repeated work on supported devices.
- Manual Apply rechecks changed CPU limits once before writing and adjusts the order of paired changes when needed. If a minimum stays unchanged, a compatible maximum can still proceed, and vice versa.
- Restore verifies eligible settings already back at their original values without rewriting them. The hardware log separates unchanged limits from skipped dependencies. Copy either log tab for troubleshooting.
- The Profiles log keeps up to 96 local checks for possible overrides. A mismatch shows what changed, but cannot identify the process responsible.
- **Apply on boot** waits 60 seconds after unlock. **Cancel** disarms future boot application and keeps your profile selection. ZRAM has its own switch and 20-second delay.

## Hardware and interface

- Expand setting labels for built-in explanations. Choose **HYDRA**, **Light** or **Dark**, with optional logo animation. Updated Apply, Discard and Restore controls, backup previews and light-mode styling.
- Expanded support for verified legacy CPU controls, standard devfreq GPU limits and governors, named cgroup v2 controls and eligible app and boot settings. Availability depends on your kernel.
- Boot profiles can include eligible Doze and charging controls. A separate opt-in covers previously tested CPU core selections. Supported uclamp controls accept percentages to two decimal places.
- The GPU picker shows blocked steps and explains read-only interfaces. Improved KGSL limit restoration and added a KGSL idle timer on supported devices. MediaTek vendor reports and Mali performance hints remain read-only.
- Manage ZRAM swap, size and compression on supported devices. Restore saved settings independently after reboot. Backup restoration runs in the background and blocks conflicting edits.

## Requirements and safety

Android 8.0+ and root are required for tuning. [ONYX](https://github.com/Klod9s/ONYX) is optional. Back up your profiles and test changes manually before enabling automation. Kernel settings affect the whole device. A stopped batch can leave verified changes active. Check **Home → Hardware diagnostics → View log** and review current values before retrying.

[README](README.md) · [Companion signing](COMPANION_SIGNING.md) · [Full comparison](https://github.com/Klod9s/HYDRA/compare/v1.0.0...43dbfd113ad936ae6533cb8ad0d7dbd0b9ef593c)
