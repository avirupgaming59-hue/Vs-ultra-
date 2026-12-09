package com.vsultra.app.core.ai

import android.content.Context
import com.vsultra.app.domain.AnalyzedModelProfile
import com.vsultra.app.domain.ChatRole

/**
 * Loads `coding_knowledge_base.md` from app assets (with built-in fallback) and injects
 * Android, QEMU/Linux, Polyglot Full-Stack, and Root-Cause Debugging practices plus the
 * discovered model knowledge summary into the primary AI's system instructions.
 */
class CodingPlaybookProvider(private val context: Context) {

    fun loadPlaybookMarkdown(): String {
        val assetText = runCatching {
            context.assets.open(ASSET_FILE_NAME).bufferedReader().use { it.readText() }
        }.getOrNull()
        return if (!assetText.isNullOrBlank()) assetText else BUILTIN_PLAYBOOK_MARKDOWN
    }

    fun buildSelfTeachingSystemContext(
        role: ChatRole,
        analyzedProfiles: List<AnalyzedModelProfile>,
        includeCompactSummary: Boolean = false,
    ): String {
        val playbook = loadPlaybookMarkdown()
        val kbBlock = if (includeCompactSummary) {
            playbook.lines().take(48).joinToString("\n")
        } else {
            playbook
        }
        val modelKnowledgeSummary = if (analyzedProfiles.isEmpty()) {
            "No custom provider benchmarks cached yet; relying on calibrated primary defaults."
        } else {
            analyzedProfiles.take(12).joinToString("\n") { p ->
                "- ${p.model.id} [${p.model.providerSlot.name}, ${p.model.pricing.label}, ${p.strength.label}, " +
                    "ctx=${p.model.contextWindow}, latency=${p.latencyMs}ms, tools=${p.supportsToolCalling}]"
            }
        }
        return """
            === EMBEDDED CODING PLAYBOOK (${role.label}) ===
            $kbBlock

            === MODEL CAPABILITY KNOWLEDGE BASE (model_knowledge_base.json) ===
            $modelKnowledgeSummary
        """.trimIndent()
    }

    fun buildFixWithAiPrompt(terminalTailLines: List<String>, workingDir: String): String {
        val clipped = terminalTailLines.takeLast(40).joinToString("\n")
        return """
            Fix with AI — Root-Cause Terminal Diagnosis Request:
            Working Directory: $workingDir
            Analyze the last ${terminalTailLines.takeLast(40).size} log lines below, pinpoint the exact root cause (missing package, port conflict, syntax/import error, or path/permission issue), and provide a one-tap runnable shell command or exact workspace patch:
            ```log
            $clipped
            ```
        """.trimIndent()
    }

    companion object {
        const val ASSET_FILE_NAME = "coding_knowledge_base.md"

        val BUILTIN_PLAYBOOK_MARKDOWN = """
            # VS Ultra Senior Coding & Mobile-VM Engineering Knowledge Base

            ## 1. Android & Mobile Workspace Engineering
            - Lifecycle-safe architecture: avoid main-thread network/disk I/O; use Kotlin coroutines (`Dispatchers.IO`) and ViewModel scopes.
            - Chromeless VS Code WebView rules: `NoActionBar`, `adjustResize`, `javaScriptEnabled`, `domStorageEnabled`, `MIXED_CONTENT_COMPATIBILITY_MODE`, Desktop User-Agent toggle, `CookieManager` persistence, and domain locking (`github.com`, `*.github.dev`, `localhost`, `127.0.0.1`).
            - Background reliability on ColorOS/Android 11+: run long builds, `npm install`, and `code-server` inside a `ForegroundService` (`dataSync`) with optional `PARTIAL_WAKE_LOCK` and live RAM/port notification.

            ## 2. QEMU, Linux & Localhost Optimization
            - Memory & CPU safety: clamp automatic VM RAM to `min(55% available, available - 1024 MB)`, per-VM clamp `total - 900 MB`, cap vCPUs `max(2, min(4, host - 2))`.
            - Preserve `tcg,thread=multi` on 64-bit, gate `gl=on` strictly to Adreno GPUs, enable qcow2 L2 caching, and never silently convert existing disks to VirtIO.
            - Prefer `code-server --auth none --bind-addr 127.0.0.1:<port>` (or `code serve-web`) + QEMU `hostfwd` in the chromeless WebView over heavy VNC; use `--disable-gpu` for desktop Electron VS Code.

            ## 3. Polyglot Full-Stack Coding Standards
            - Python: `python3 -m venv`, FastAPI/Flask clean routing, type hints, and `requirements.txt`.
            - JS/TS: ES modules, clean React/Vite/Next.js structure, async error handling, and `.env` hygiene.
            - Java/Kotlin: strict null-safety, clean imports, XML/Compose separation, and zero unresolved symbols.
            - Shell/Git: safe non-destructive commands (`git status`, `git diff`, venvs, free port checks before binding servers).

            ## 4. Agentic Coding & Root-Cause Debugging Protocol
            - Always inspect existing files and full stack traces before editing; make minimal syntax-verified edits preserving CRLF/LF line endings.
            - For terminal errors (`Fix with AI`), inspect the last 20-40 log lines, isolate missing package / port conflict / syntax / path-permission cause, and return a one-tap runnable command or exact patch.
        """.trimIndent()
    }
}
