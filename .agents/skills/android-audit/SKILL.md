---
name: android-audit
description: Review Android performance, battery overhead, lifecycle leaks or background work in a named feature.
---

1. Bound the review to the requested feature or changed paths. Trace start, steady state, stop and restart.
2. Match each registration, job, process or wake lock to cleanup on normal and error exits. Check duplicate polling, blocking UI work and allocations inside frequent callbacks.
3. Rank actionable findings by user impact. Give file and symbol, trigger, evidence, and a minimal verification step. Separate measured costs from plausible risks. Never infer battery savings from code alone.
4. For an audit, report findings first and leave code unchanged unless fixes were requested.
