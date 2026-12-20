---
name: bugfix
description: Diagnose and fix a reported Android regression or reproducible defect.
---

1. Capture expected vs observed behavior and the smallest failing input. Check device, permissions, API level or previous version only where they distinguish likely causes.
2. Trace the failing value or event from producer to consumer. Test the strongest hypothesis against a counterexample. Label uncertainty if reproduction is blocked.
3. For a requested fix, add a focused regression case where feasible. Show it fails before and passes after. Fix the cause and check one neighboring path.
4. Report evidence, changed behavior and the smallest remaining device check. For diagnosis alone, stop after findings.
