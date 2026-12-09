---
id: self-upgrade
title: Autonomous Self-Upgrade & Continuous Evolution
description: ECC continuous-learning & anthropics/skills schema gate: convert solved bugs, user corrections, and newly fetched docs into verified, rollback-safe SKILL.md modules.
triggers: self-upgrade, evolve, evolution, lesson, recurring error, postmortem, improve skill, continuous learning, telemetry, weak spot
source: builtin://self-upgrade
protected: true
---

# Autonomous Self-Upgrade & Continuous Evolution Skill

## 1. Performance & Weak-Spot Analysis
- Inspect `AgentPerformanceTracker` metrics (first-pass compile/test success rate, self-healing retries, user rollbacks, and recurring weak spots) before drafting new skills.
- Prioritize high-leverage recurring failures (Gradle/AGP matrix errors, Kotlin null/coroutine issues, missing WebView/VS Code launch checks, React/Vite runtime overlays, Python/FastAPI validation gaps).

## 2. Concrete Rule Extraction (Zero Generic Fluff)
- Every drafted `SKILL.md` MUST contain:
  1. Valid YAML frontmatter (`id`, `title`, `description`, `triggers` >= 2 concrete keywords, `source`, `version`, `evolved: true`).
  2. `## Root-Cause Rules` naming the exact failure signature, why it happens, and the deterministic fix.
  3. `## Exact Verification & Fix Commands` with runnable tools/commands (`android_build_doctor`, `run_tests`, `security_audit_workspace`, `browser_use`, `./gradlew assembleDebug`).
  4. `## Anti-Patterns to Reject` banning the exact mistake that caused retries or rollbacks.

## 3. Safe Verification & Rollback Gate
- NEVER delete or overwrite core safety/security skills (`security-audit`, `cloudflare-security-audit`, `codeql-owasp-audit`, `self-upgrade`) or user-locked skills without explicit confirmation.
- Validate `SKILL.md` schema + sanity-test against the triggering failure case BEFORE activating in `UnifiedBrainStore`.
- Always snapshot prior versions into `skills_history/` so 1-tap Rollback restores the exact previous state cleanly.

## 4. Online <-> Offline Shared Parity
- Persist all evolved skills into `SkillRegistryManager`, sync `UnifiedBrainStore`, and record `LEARNED_RULE` edges in `PersistentMemoryEngine` so Online and Offline AI apply identical upgraded rules on the very next turn.
