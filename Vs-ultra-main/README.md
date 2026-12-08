# VS Shell (VS Ultra) — Native Android Application

VS Shell (VS Ultra) is a native **Kotlin + Jetpack Compose + Material 3** Android workbench that connects cleanly to genuine VS Code-compatible environments while preserving an isolated internal AI autonomous development environment, Spring Context Recovery Engine, Owner-secured cryptography, and separated backup/restore workflows.

## Core Architecture

- **User-Facing Environment**: Preserved tabs (`Servers`, `Terminal`, `Files`, `AI Chat`, `Settings`), Server Profiles / Localhost / Code Server / GitHub Codespaces management, and `Launch In App` opening a zero-chrome full-screen Android `WebView` with a draggable Floating Control Button and categorized command menu.
- **AI-Only Internal Environment**: Isolated directory hierarchy inside `filesDir/internal/...` (`runtime`, `projects/<id>/{source,config,metadata,recovery}`, `servers`, `sessions`, `ai-context`, `recovery-engine`, `security`, `backup-manifest`) inaccessible from ordinary user navigation, with optional explicit bidirectional SHA-256 sync.
- **Loopback Runtime & Terminal**: Embedded `127.0.0.1` `ServerSocket` HTTP engine (`/health` probe, dynamic port allocation avoiding reserved port `8085`), `ProcessBuilder` sandbox shell (`sh`, `ws-info`, `ws-ports`, `ws-files`), Termux `RUN_COMMAND` intent integration, and `RuntimeForegroundService` (`dataSync`).
- **Spring Context Recovery Engine**: Persistent JSON checkpointing with `SpringPhase` state machine, idempotency keys preventing duplicate step execution after restart, and 11-step autonomous recovery.
- **AI Agent & Firebase AI Logic**: 20 workspace-scoped tools, Model Capability Registry (`gemini-2.5-flash`, `gemini-2.5-pro`, `gemini-2.5-flash-lite`, `offline-assistant`), Firebase AI Logic + App Check.
- **Owner Security & Separated Backup**: Firebase Google Sign-In (`CredentialManager`) Owner gate (`avirupbanik94@gmail.com` / Firestore `OWNER` role), PBKDF2-HMAC-SHA256 (100,000 iterations) + AES-256-GCM encryption, lockout rate limiting, ordinary backups excluding `internal/`, `node_modules`, caches, `.env`, and Owner internal encrypted backups (`.vsuenc`) with conflict resolution.
- **GitHub & Codespaces**: Real OkHttp REST API (`api.github.com`) + `EncryptedSharedPreferences` token & Device Flow OAuth.
