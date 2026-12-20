---
name: signature-ui
description: Implement or review ONYX, HYDRA or ION signature themes and related Android UI consistency.
---

1. Find the closest existing component and theme tokens in the current app. Use the supplied reference for layout and the target app palette for color.
2. Reuse shape, spacing, typography and state styles. Trace affected dialogs, menus, snackbars, disabled controls and system insets. Preserve other themes and existing interactions.
3. Check switching away and back, recreation, large text and narrow screens as relevant. Check animation cleanup when hidden. Compare screenshots if available. State what still needs visual confirmation.
