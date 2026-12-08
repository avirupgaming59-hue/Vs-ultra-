# Terminal Architecture

## Multi-Session Isolated Shell (`src/screens/UserTerminalScreen.tsx`)
- Supports multiple concurrent named shell tabs (`+ New Shell`, close tab, per-session command history & exit-code status indicator) backed by `/api/terminal/sessions` and `server/workspaceRuntime.ts`.
- **Split View**: Displays two active shell sessions side-by-side when multiple sessions exist.
- **ANSI SGR Color Renderer (`src/utils/ansiParser.ts`)**: Parses foreground, background, bold, dim, and underline SGR escape sequences cleanly into React spans with zero raw HTML injection.
- **Command Safety Engine (`server/safety.ts`)**: Blocks destructive wipes/fork bombs/pipe-to-shell payloads, flags `rm -r` / `git reset --hard` for explicit user confirmation, and auto-runs safe read-only diagnostics.
- **Built-in Commands**: `help`, `ws-info`, `ws-tools`, `ws-files`, `ws-ansi`, and `clear`.
