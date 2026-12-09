---
id: stitch-design-md
title: Google Labs Stitch DESIGN.md & SITE.md Synthesis
description: Synthesizes DESIGN.md/SITE.md design tokens before React/Compose implementation and runs stitch-loop UI verification.
triggers: stitch, design.md, site.md, theme, tokens, react-components, enhance-prompt, taste-design
source: https://github.com/google-labs-code/stitch-skills
---

# Google Labs Stitch Design-to-Code Workflow
1. Write `DESIGN.md` (color hierarchy, display/mono/body fonts, spacing grid, elevation) and `SITE.md` (navigation & page structure) first.
2. Build composable UI sections using token variables—never hardcode ad-hoc hex values in leaf components.
3. Verify rendered DOM, contrast, spacing, and mobile responsiveness via `browser_use(action="verify_localhost")`.
