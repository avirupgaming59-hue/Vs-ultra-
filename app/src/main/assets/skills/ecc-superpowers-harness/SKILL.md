---
id: ecc-superpowers-harness
title: Autonomous Agent Harness, TDD & 3-Layer Memory Graph
description: ECC plan->test->implement->review->verify loop, Anthropic progressive SKILL.md loading, Superpowers TDD & Cognee/Claude-Mem memory.
triggers: skill, agent, ecc, superpowers, bmad, harness, workflow, openhands, roo, tdd, memory, plan
source: https://github.com/affaan-m/ECC
---

# Unified Agent Harness & Methodology
1. **Plan (`BMad` + `Superpowers`)**: Check 3-layer memory (`memory_query`) + Workspace Brain (`knowledge_query`) and outline minimal milestones (`task_plan`).
2. **Test-First (`TDD`)**: Reproduce failing test or command output before mutating production modules.
3. **Precision Implementation (`ECC` + `OpenHands`)**: Inspect exact lines (`read_file_range`), edit minimally (`apply_exact_patch`), and guard destructive commands.
4. **Independent Verification & Memory Sync (`Claude-Mem` + `Cognee`)**: Run tests/build/browser verification AND persist Bug -> FIXED_BY edges into the Knowledge Graph.
