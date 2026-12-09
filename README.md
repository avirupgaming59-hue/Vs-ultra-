# VS Shell (VS Ultra) — Native Android Application

VS Shell (VS Ultra) is a native **Kotlin + Jetpack Compose + Material 3** Android workbench (`compileSdk = 36`, `minSdk = 26`, JDK 17, AGP `9.1.1`, Gradle `9.3.1`) that connects cleanly to genuine VS Code-compatible environments while preserving an isolated internal AI autonomous development environment, Spring Context Recovery Engine, Owner-secured cryptography, and separated backup/restore workflows.

## Core Architecture

- **User-Facing Environment**: Tabs (`Servers`, `Terminal`, `Files`, `AI Chat`, `Settings`), Server Profiles / Localhost / Official VS Code CLI / Termux `code-server` / GitHub Codespaces management, and `Launch In App` opening a zero-chrome full-screen Android `WebView` with a draggable Floating Control Button.
- **AI-Only Internal Environment & 3-Way Sync**: Isolated directory hierarchy inside `filesDir/internal/...` (`runtime`, `projects/<id>/{source,config,metadata,recovery}`, `servers`, `sessions`, `ai-context`, `recovery-engine`, `security`, `backup-manifest`) with thread-safe `syncLinkedProjectBidirectional()` using versioned sync manifests, deletion tombstones (preventing deletion resurrection), conflict resolution policies, and pre-overwrite backups under `recovery/sync_backups/`.
- **Loopback Runtime & Terminal Safety**: Embedded `127.0.0.1` `ServerSocket` HTTP engine (`/health` probe, dynamic port allocation avoiding reserved port `8085`), `ProcessBuilder` sandbox shell (`sh`, `ws-info`, `ws-ports`, `ws-files`), Termux `RUN_COMMAND` intent integration, and two-layer `CommandSafetyValidator` enforcement (`allowed` + `requiresConfirmation` gating in both `RuntimeManager.executeCommand()` and `VsUltraViewModel` / `UserTerminalScreen` approval dialog with re-validation on approval).
- **Official VS Code Installer Security**: `OfficialVsCodeInstaller` validates URLs via strict `URI` parsing, exact hostname allowlisting, mandatory HTTPS (explicit loopback exception), per-hop redirect host verification, bounded download/extraction limits (tar-slip, symlink, and decompression-bomb guards), and SHA-256 checksum verification (`checksumVerified = false` whenever unverified).
- **Self-Evolution & External Knowledge Safety**: `SelfEvolutionEngine` treats external GitHub documentation as untrusted reference data (`UNTRUSTED_EXTERNAL_REFERENCE`) with full provenance (`sourceUrl`, `repository`, `retrievalTimestampMs`), prompt-injection filtering, secret redaction, core-skill protection, human-review gating before promotion, and explicit test-execution tracking (`UNVERIFIED`, `SCHEMA_VALIDATED`, `TESTS_PASSED`, `TESTS_FAILED`).
- **GitHub Knowledge Sync & Scheduler**: `GitHubRepoCrawler` separates `api.github.com` Bearer auth from `raw.githubusercontent.com` (never forwarding credentials across hosts or redirects), `GitHubKnowledgeEngine` uses `try/finally` state resets, per-repo error isolation, ETag `304` caching, retry with exponential backoff, and `KnowledgeRefreshScheduler` enforces unmetered Wi-Fi (`TRANSPORT_WIFI` + `NET_CAPABILITY_NOT_METERED`) and device idle constraints via `JobScheduler`.
- **Spring Context Recovery & Owner Security**: Persistent JSON checkpointing with `SpringPhase` state machine and idempotency keys; Firebase Google Sign-In Owner gate, PBKDF2-HMAC-SHA256 + AES-256-GCM encryption, and separated ordinary vs. Owner encrypted backups (`.vsuenc`).

## Build & CI

- **Local Build**: `./gradlew assembleDebug`
- **Unit Tests (Robolectric + Compose UI)**: `./gradlew testDebugUnitTest`
- **Android Lint**: `./gradlew lintDebug`
- **GitHub Actions CI**: Configured in `.github/workflows/android-ci.yml` (JDK 17, Android SDK 36, Gradle validation, `assembleDebug`, `testDebugUnitTest`, `lintDebug`).
- Optional offline Robolectric mode can be enabled via `-Probolectric.offline=true -Probolectric.dependency.dir=<path>` without hardcoded machine paths.
