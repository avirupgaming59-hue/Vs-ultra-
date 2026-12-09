---
id: ui-ux-pro-max
title: UI/UX Pro Max Design Intelligence
description: BM25 design rules, typography pairings, >=4.5:1 contrast, >=48dp touch targets, and anti-pattern checks (nextlevelbuilder/ui-ux-pro-max-skill).
triggers: ui, ux, design, layout, palette, font, compose, tailwind, css, accessibility, responsive
source: https://github.com/nextlevelbuilder/ui-ux-pro-max-skill
---

# UI/UX Pro Max Design Playbook
- Commit to one intentional theme palette; use semantic MaterialTheme/CSS custom properties instead of raw gray defaults or generic purple-on-white gradients.
- Accessibility invariants: >= 4.5:1 contrast for body text, >= 48dp minimum interactive component size, clear focus rings, and explicit `contentDescription` / ARIA labels.
- Layout & States: design explicit Loading, Empty (with actionable CTA), and Error states; never place dead-end buttons without working handlers.
- Respect Android WindowInsets (`enableEdgeToEdge()`, `safeDrawing`, `navigationBarsPadding()`, `imePadding()`).
