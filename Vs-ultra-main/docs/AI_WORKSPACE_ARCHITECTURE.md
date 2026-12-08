# AI Workspace Architecture

## Subsystems (`src/screens/AiChatScreen.tsx`)
1. **AI Chat**: Role-based modes (`General Assistant (Offline)`, `Server Agent`, `Code Architect`, `Debugger`, `Shell & DevOps`, `UI & Frontend`), conversation search, Markdown/code-block highlighting with copy buttons, transcript export (`.md`), retry, and streaming abort controls.
2. **Prompt Studio**: Library of reusable templates with live `{{variable}}` extraction (`src/utils/promptVariables.ts`), form substitution preview, persistent revision history, version diffing, and one-click execution in AI Chat.
3. **Code Review**: Line-level LCS diff engine (`src/utils/diffEngine.ts`) offering Unified and Side-by-Side views, `+add / -del` counters, and explicit Apply/Reject patch actions against workspace files.
4. **Project Intelligence**: Scans active workspace files via `GET /api/diagnostics/project/:slug` (`server/gitAndData.ts`) for language breakdown, `package.json` dependencies, and static token/`eval`/`innerHTML` security checks.

## Offline Resilience
When `GEMINI_API_KEY` is unset, `General Assistant (Offline)` remains fully operational for environment telemetry, localhost `/health` probing, 22-step template workflows, error diagnosis, and command catalog lookups (`src/ai/generalAssistant.ts`). Gemini routes return clear HTTP `503` guidance without crashing UI state.
