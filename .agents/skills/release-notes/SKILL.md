---
name: release-notes
description: Write concise user-facing release notes from a verified Git range.
---

1. Confirm the target and previous published release or requested base. Distinguish a published release from a newer tag or prerelease. If history is shallow, verify the range remotely or label the draft partial.
2. Start with the commit list and diff summary. Inspect only ambiguous changes and verify they survive at the target. Exclude reverted work, internal churn and unmerged branches.
3. Group by user impact. Lead with the biggest change. Include relevant device limits, companion requirements and upgrade steps. Avoid unsupported performance claims.
4. Return short paste-ready Markdown in the project’s voice. Keep uncertainty outside the draft. Do not publish unless requested.
