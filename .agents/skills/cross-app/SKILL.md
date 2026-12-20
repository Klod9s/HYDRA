---
name: cross-app
description: Check companion integration, foreground detection handoff or recording snapshots across Android apps.
---

1. Identify actual participants and versions from the manifest and call sites. Trace sender and receiver for action, package, identity checks, payload keys, units, timing and fallback.
2. Compare both ends when accessible. Mark an unavailable side unverified. Preserve permission and signing checks.
3. Test affected cases with the companion present, missing, incompatible or stopped. For handoff, check duplicate work and recovery. For snapshots, match session IDs and check late replies, rapid stop and cleanup.
4. Report evidence by app and variant. Distinguish mocked contracts from device results. Keep unrelated repositories untouched.
