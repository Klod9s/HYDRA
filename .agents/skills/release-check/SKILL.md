---
name: release-check
description: Assess Android release readiness and select necessary automated and device checks.
---

1. Identify target ref, variant and comparison tag. Check history completeness. If the baseline is missing, state the limits of the review.
2. Map changed behavior to risks and existing coverage. Check version metadata, migrations, permissions and signing only where relevant.
3. Follow repository release instructions and CI. Reuse matching results for the same revision and variant. Run applicable unit, lint and build gates together when possible. Check device and signing prerequisites before instrumentation. Keep secrets out of logs.
4. List blockers first, then passed, failed and skipped checks with reasons. Give only uncovered manual scenarios with steps and expected outcomes. A debug pass cannot establish signed release compatibility. Keep publishing separate.
