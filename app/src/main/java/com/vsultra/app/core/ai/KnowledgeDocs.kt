package com.vsultra.app.core.ai

import com.vsultra.app.domain.CommandKnowledgeEntry
import com.vsultra.app.domain.ServerTemplateDefinition

object KnowledgeDocs {
    val developmentTopics: List<Pair<String, String>> = listOf(
        "VS Code Workbench Architecture" to "User-facing Workbench runs genuinely in full-screen WebView connected to Termux code-server (:8080), remote tunnel, or GitHub Codespaces.",
        "User-Facing vs AI-Only Isolation" to "User workspaces live in filesDir/workspaces/<slug>; AI internal workspaces live in filesDir/internal/projects/<id>/{source,config,metadata,recovery}.",
        "Android ARM64 Runtime Realities" to "Desktop Electron VS Code cannot run natively inside an unprivileged APK sandbox; real code-server runs via Termux Linux userland or remote host.",
        "Loopback Server Architecture" to "EmbeddedHttpServer binds 127.0.0.1 ports (avoiding 8085), serves static workspace assets, and exposes /health JSON verification.",
        "Port & Process Lifecycle" to "RuntimeManager checks ServerSocket availability before start, tracks active sockets, and handles graceful stop/restart.",
        "Spring Context Recovery Engine" to "Tracks taskId, projectId, workspaceId, step, modified files, and idempotency keys in internal/recovery-engine/ to resume cleanly without duplicates.",
        "Android Foreground Service Bounds" to "RuntimeForegroundService uses foregroundServiceType=dataSync; Android OS may still reclaim memory under extreme battery pressure.",
        "Owner Security & PBKDF2/AES-GCM" to "Owner identity requires Firebase Google Sign-In verification; Security Code derives a 256-bit key via PBKDF2-HMAC-SHA256 for AES-256-GCM encryption.",
        "Separated Backup & Restore" to "Ordinary backups exclude internal/, node_modules, caches, and .env; Owner internal backups require Security Code verification.",
        "WebView Security & Native Bridge" to "Bridge verifies loopback/HTTPS origin allowlist and never exposes Security Codes or internal filesystem tokens to web pages.",
        "GitHub & Codespaces Integration" to "Connects directly to api.github.com via EncryptedSharedPreferences token or Device Flow to list/start/stop/open Codespaces.",
        "Linux Terminal Mastery" to "Full POSIX/GNU shell: find, grep/rg, sed, awk, jq, xargs, tar, curl, ss/lsof, ps/kill, tmux, git, ssh/scp/rsync, chmod/chown, symlinks, pipes & redirection.",
        "Android Termux Environment" to "Prefix=/data/data/com.termux/files/usr, Home=/data/data/com.termux/files/home, pkg/apt, tur-repo, proot-distro (Ubuntu/Debian/Alpine), termux-setup-storage, termux-wake-lock, ~/.termux/termux.properties (allow-external-apps=true).",
    )

    val linuxAndTermuxMastery: String = """
        === COMPLETE CODING WORLD: LINUX TERMINAL & ANDROID TERMUX ENCYCLOPEDIA ===
        You are an elite systems & coding-world AI (Gemini / Claude Code / Codex class). You synthesize exact, safe, environment-aware commands from first principles.

        [A. HOW TO CREATE NEW COMMANDS, SCRIPTS & CLI TOOLS]
        1. Quick Alias (in `~/.bashrc` or `~/.zshrc`):
           `echo "alias ll='ls -la --color=auto'" >> ~/.bashrc && source ~/.bashrc`
        2. Reusable Shell Function (accepts arguments `$1`, `$@`):
           `mkcd() { mkdir -p "$1" && cd "$1"; }`
        3. Standalone Executable Command (available globally in `${'$'}PATH`):
           - In Termux: place in `${'$'}PREFIX/bin/<cmd>` or `~/.local/bin/<cmd>` (add `export PATH="${'$'}HOME/.local/bin:${'$'}PATH"` to `~/.bashrc`).
           - Create with safe heredoc + fix Android shebang:
             ```sh
             cat << 'EOF' > ~/.local/bin/mycmd
             #!/usr/bin/env bash
             set -euo pipefail
             echo "Running in $(pwd) with args: $*"
             EOF
             chmod +x ~/.local/bin/mycmd
             termux-fix-shebang ~/.local/bin/mycmd 2>/dev/null || true
             ```
        4. Node.js / Python Custom CLI:
           - Node: add `"bin": { "mycli": "./cli.js" }` in `package.json` with `#!/usr/bin/env node` -> `npm link`.
           - Python: `python3 -m venv ~/.venvs/cli && ~/.venvs/cli/bin/pip install ...`.

        [B. TERMUX VS CODE LOCALHOST SETUP (`code-server` on :8080)]
        1. Update & install repo + `code-server`:
           `pkg update && pkg upgrade -y && pkg install -y tur-repo && pkg install -y code-server`
        2. Enable external launch from VS Ultra (`~/.termux/termux.properties`):
           `mkdir -p ~/.termux && grep -q "allow-external-apps=true" ~/.termux/termux.properties 2>/dev/null || echo "allow-external-apps=true" >> ~/.termux/termux.properties && termux-reload-settings`
        3. Start VS Code Workbench on loopback :8080:
           `termux-wake-lock && code-server --bind-addr 127.0.0.1:8080 --auth none ~/workspace`
           (With password: omit `--auth none` and set `PASSWORD=yourpass code-server --bind-addr 127.0.0.1:8080`).

        [C. CLAUDE CODE SETUP IN TERMUX TERMINAL]
        1. Native Termux Node.js path:
           `pkg update && pkg install -y nodejs-lts git ripgrep && npm install -g @anthropic-ai/claude-code`
           `export ANTHROPIC_API_KEY="sk-ant-..." && claude`
        2. If native modules fail on Android Bionic libc, use `proot-distro` Ubuntu:
           `pkg install -y proot-distro && proot-distro install ubuntu`
           `proot-distro login ubuntu --shared-tmp -- bash -lc "apt update && apt install -y curl git ripgrep && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - && apt install -y nodejs && npm install -g @anthropic-ai/claude-code && claude"`

        [D. CURSOR IDE IN TERMUX — TRUTHFUL BOUNDS & ALTERNATIVES]
        - FACT: Cursor IDE is a proprietary desktop Electron GUI app (Windows/macOS/Linux desktop). It CANNOT run natively inside Android Termux (no Android ARM64 Electron build). Never tell users to install a `.AppImage` or `.deb` natively in Termux.
        - WORKING ALTERNATIVES:
          1. Remote-SSH from Desktop Cursor to Termux: in Termux run `pkg install -y openssh && passwd && sshd` (listens on port `8022`), then connect Desktop Cursor Remote-SSH to `ssh -p 8022 <termux_user>@<phone_ip>`.
          2. On-device IDE + AI: run `code-server` (:8080) in Termux + launch AI coding CLIs (`claude`, `aider`, or local `ollama` / VS Ultra's built-in AI Agent).

        [E. FULL LINUX & TERMUX DEV STACKS, SERVICES & DEBUGGING]
        - Languages: `pkg install -y python rust golang clang cmake make ninja openjdk-17`
        - Databases: `pkg install -y sqlite postgresql redis`
        - Services: `pkg install -y termux-services` -> `sv-enable sshd`, `sv up sshd`
        - Tunnels: `pkg install -y cloudflared` -> `cloudflared tunnel --url http://127.0.0.1:8080` or `ssh -N -L 8080:127.0.0.1:8080 user@host`
        - Process & Port Diagnostics: `ss -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null`, `lsof -i :8080`, `ps aux`, `nohup cmd > app.log 2>&1 &`, `tmux new -s dev`
        - File/Text Surgery: `find . -maxdepth 3 -type f -size +1M`, `grep -rn "pat" .`, `rg`, `sed -n '1,50p'`, `awk`, `jq '.'`, `tar -czvf`, `rsync -avz --exclude .git`

        [F. TERMINAL DO's & DON'Ts]
        - DO: Verify binaries (`command -v tool`), quote variables (`"${'$'}VAR"`), use `set -euo pipefail` in scripts, and test loopback endpoints with `curl -i http://127.0.0.1:<port>/health`.
        - DON'T: Never run `rm -rf /`, never leak API keys/Owner Security Codes, never confuse `EmbeddedHttpServer` (`P_dev`) with `code-server` (`:8080`), and never assume `/bin/bash` exists on Android without `termux-fix-shebang`.
    """.trimIndent()

    val commandCatalog: List<CommandKnowledgeEntry> = listOf(
        CommandKnowledgeEntry("ws_info", "ws-info", "Workspace", "ws-info", "Displays active scope, workspace path, free space, Termux availability, and active ports.", "Verify environment before starting servers.", true),
        CommandKnowledgeEntry("ws_ports", "ws-ports", "Network", "ws-ports", "Lists active loopback HTTP servers and checks TCP port 8080 (Termux code-server).", "Diagnose port collisions cleanly.", true),
        CommandKnowledgeEntry("ws_files", "ws-files", "Files", "ws-files", "Lists files and sizes inside the active workspace scope.", "Confirm synced file state.", true),
        CommandKnowledgeEntry("ls_la", "ls -la", "Navigation", "ls -la [PATH]", "Lists files, hidden dotfiles, and permissions in the current shell directory.", "Check pwd if path not found.", true),
        CommandKnowledgeEntry("grep_rn", "grep -rn", "Search", "grep -rn PATTERN .", "Searches workspace text files for symbols, routes, or port bindings.", "Exit 1 simply means zero matches.", true),
        CommandKnowledgeEntry("uname_a", "uname -a", "System", "uname -a", "Prints Android Linux kernel release and ARM64/x86_64 architecture.", "Confirm CPU ABI.", true),
        CommandKnowledgeEntry("df_h", "df -h", "Diagnostics", "df -h .", "Shows available device storage capacity.", "Diagnose ENOSPC storage errors.", true),
        CommandKnowledgeEntry("rm_confirm", "rm", "File Edit", "rm PATH", "Deletes files inside workspace (always gated behind confirmation).", "Inspect target path first.", false),
    )

    fun getServerTemplates(port: Int = 8081): List<ServerTemplateDefinition> {
        val cleanPort = port.coerceIn(1024, 65535)
        return listOf(
            ServerTemplateDefinition(
                id = "vsultra_web_starter",
                title = "VS Ultra Built-in Web Workspace",
                runtime = "Built-in Loopback HTTP Engine",
                framework = "HTML + JS + /health",
                defaultPort = cleanPort,
                workspaceSubdir = "web-starter",
                healthEndpoint = "/health",
                files = mapOf(
                    "index.html" to """
                        <!doctype html>
                        <html lang="en">
                        <head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>VS Ultra Workspace</title></head>
                        <body style="font-family:system-ui;background:#111317;color:#E6EDF3;padding:24px;">
                          <h1>VS Ultra Web Workspace (:$cleanPort)</h1>
                          <pre id="health">Probing /health...</pre>
                          <script>
                            fetch('./health').then(r=>r.json()).then(d=>{document.getElementById('health').textContent=JSON.stringify(d,null,2);});
                          </script>
                        </body>
                        </html>
                    """.trimIndent(),
                    "app.js" to "console.log('VS Ultra Web Starter loaded on port $cleanPort');\n",
                ),
            ),
            ServerTemplateDefinition(
                id = "node_express_starter",
                title = "Node.js Express Template (Termux / Host)",
                runtime = "Node.js",
                framework = "Express",
                defaultPort = cleanPort,
                workspaceSubdir = "express-api",
                healthEndpoint = "/health",
                files = mapOf(
                    "server.js" to """
                        const express = require('express');
                        const app = express();
                        app.get('/', (_, res) => res.send('VS Ultra Express Running'));
                        app.get('/health', (_, res) => res.json({ status: 'ok', port: $cleanPort }));
                        app.listen($cleanPort, '127.0.0.1');
                    """.trimIndent(),
                    "package.json" to """{"name":"vsultra-express","version":"1.0.0","main":"server.js","dependencies":{"express":"^4.19.2"}}""",
                ),
            ),
            ServerTemplateDefinition(
                id = "python_fastapi_starter",
                title = "Python FastAPI Template (Termux / Host)",
                runtime = "Python 3",
                framework = "FastAPI",
                defaultPort = cleanPort,
                workspaceSubdir = "fastapi-service",
                healthEndpoint = "/health",
                files = mapOf(
                    "main.py" to """
                        from fastapi import FastAPI
                        app = FastAPI()
                        @app.get('/health')
                        def health():
                            return {'status': 'ok', 'server': 'FastAPI'}
                    """.trimIndent(),
                    "requirements.txt" to "fastapi>=0.110.0\nuvicorn>=0.29.0\n",
                ),
            ),
        )
    }
}
