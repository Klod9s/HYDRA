# HYDRA

- Check the current branch and working changes. Start with the relevant symbol, callers and nearest tests. Expand only when evidence points elsewhere. Preserve unrelated work.
- Keep root operations off the UI thread. Check node availability, supported values and restore behavior on profile exit or failure. Keep Advisor suggestions separate from applying settings. Preserve standalone profiles and optional ONYX snapshots. Use existing green HYDRA tokens.
- Prefer a focused change using existing patterns. Avoid extra polling, dependencies and unrelated formatting. Keep device-specific assumptions explicit.
- For code changes, run the narrowest meaningful check first. Use `./gradlew :app:testDebugUnitTest --tests 'fully.qualified.TestClass'` for a known unit class. On Windows use `.\gradlew.bat`. Broaden for shared paths or release risk. Reuse unchanged results. For docs alone check the diff and referenced paths.
- Use only relevant workflows under `.agents/skills/`. Report the outcome, evidence and unverified risks briefly. Never claim device behavior from compilation alone.
