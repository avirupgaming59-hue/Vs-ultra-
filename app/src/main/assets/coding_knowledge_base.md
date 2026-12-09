# VS Ultra Senior Coding & Mobile-VM Engineering Knowledge Base

## 1. Android & Mobile Workspace Engineering
- **Lifecycle-Safe Architecture**: Never perform network calls, socket binds, or disk I/O on Android's main/UI thread. Use structured Kotlin coroutines (`Dispatchers.IO`), ViewModel scopes, or dedicated executors with proper cancellation and cleanup.
- **Chromeless VS Code WebView Rules**:
  - Host VS Code (`*.github.dev`, `vscode.dev`, `http://127.0.0.1:<port>`) inside a `NoActionBar` edge-to-edge Activity with `android:windowSoftInputMode="adjustResize"` so the soft keyboard never covers VS Code's status bar or integrated terminal.
  - Enable `javaScriptEnabled`, `domStorageEnabled`, `databaseEnabled`, `allowFileAccess`, and `mixedContentMode = MIXED_CONTENT_COMPATIBILITY_MODE`.
  - Provide a configurable Desktop User-Agent toggle so GitHub Codespaces renders the full desktop workbench rather than a degraded mobile fallback.
  - Persist OAuth sessions with `CookieManager` (`setAcceptCookie(true)`, `setAcceptThirdPartyCookies(..., true)`, and `flush()` on pause/finish).
  - Enforce domain locking (`github.com`, `*.github.dev`, `vscode.dev`, `localhost`, `127.0.0.1`) inside WebView and route unrelated external URLs out cleanly.
- **Background Reliability on ColorOS / Android 11+**:
  - Run long builds, `npm install`, and `code-server` inside a `ForegroundService` (`foregroundServiceType="dataSync"`) displaying active port and live memory status.
  - Offer an optional bounded `PARTIAL_WAKE_LOCK` (`WakeLock`) toggle so OEM battery managers (ColorOS/Doze) do not throttle builds when the screen dims.

## 2. QEMU, Linux & Localhost Optimization
- **Memory & CPU Safety Guardrails**:
  - Automatic VM RAM clamp: `min(55% of available host RAM, available host RAM - 1024 MB)`.
  - Per-VM RAM clamp: keep at least `900 MB` headroom (`total host RAM - 900 MB`).
  - vCPU cap: `max(2, min(4, hostCores - 2))`.
  - Preserve `tcg,thread=multi` on 64-bit targets, gate `gl=on` strictly to Adreno GPUs, and enable qcow2 L2 caching (`l2-cache-size`) to minimize disk stalls.
  - Never silently convert existing VM disk images from IDE/SATA/SCSI to VirtIO—Windows guests without pre-installed VirtIO storage drivers will BSOD (`INACCESSIBLE_BOOT_DEVICE`).
- **Low-Latency IDE Serving**:
  - Prefer `code-server --auth none --bind-addr 127.0.0.1:<port>` (or `code serve-web`) paired with QEMU `hostfwd=tcp:127.0.0.1:<hostPort>-:<guestPort>` directly inside the chromeless WebView rather than heavy VNC/X11 streaming for sharp fonts and crisp input.
  - When running desktop Electron VS Code in Linux/proot, pass `--disable-gpu` if hardware GPU acceleration crashes headless/software compositors.

## 3. Polyglot Full-Stack Coding Standards
- **Python**: Always isolate dependencies with `python3 -m venv .venv`, use `FastAPI` or `Flask` clean router separation, enforce explicit type hints, and maintain pinned `requirements.txt`.
- **JavaScript / TypeScript**: Use modern ES modules, clean React / Vite / Next.js component boundaries, explicit `try/catch` async error handling, and `.env` hygiene (never commit secrets or bundle server secrets into client code).
- **Java / Kotlin**: Enforce strict null-safety (`?.`, `?:`, avoid `!!`), clean minimal imports, clear XML/Compose state separation, Material 3 spacing/insets (`enableEdgeToEdge`, 48dp touch targets), and zero unresolved symbols.
- **Shell / Git**: Prefer safe non-destructive diagnostics (`git status`, `git diff`, virtual environments, `ss -tulpn` / `ServerSocket` free-port checks before binding servers) and `set -euo pipefail` in scripts.

## 4. Agentic Coding & Root-Cause Debugging Protocol
- **Inspect First**: Always read existing files, manifests, imports, and full stack traces before proposing edits. Never invent APIs or hallucinate symbols.
- **Targeted Edits**: Make minimal, surgical, syntax-verified changes that preserve original line endings (`CRLF` vs `LF`) and existing working architecture.
- **Terminal Error Root-Cause Protocol (`Fix with AI`)**:
  - Inspect the last 20–40 log lines carefully.
  - Identify the exact root cause category: missing package/binary, port already in use (`EADDRINUSE`), syntax/type/import error, or path/permission issue (`EACCES` / `ENOENT`).
  - Provide a clear explanation plus a one-tap runnable command or exact patch verified against the project files.
