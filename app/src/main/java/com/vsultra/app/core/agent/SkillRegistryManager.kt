package com.vsultra.app.core.agent

import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.CodingSkillDocument
import com.vsultra.app.domain.SkillMetadata
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * On-Demand Progressive Coding Skill Loader (`SKILL.md` registry modeled after anthropics/skills
 * and sickn33/agentic-awesome-skills).
 * Keeps ONLY lightweight metadata in the global index and loads full skill Markdown instructions
 * ONLY when a task's triggers match or when explicitly requested via `load_skill`.
 */
class SkillRegistryManager(
    private val storage: InternalStorageManager,
) {
    private val skillsDir: File
        get() = File(storage.internalAiContextDir, "skills").apply { mkdirs() }

    private val _catalog = MutableStateFlow<List<SkillMetadata>>(emptyList())
    val catalog: StateFlow<List<SkillMetadata>> = _catalog.asStateFlow()

    private val _loadedForTurn = MutableStateFlow<List<SkillMetadata>>(emptyList())
    val loadedForTurn: StateFlow<List<SkillMetadata>> = _loadedForTurn.asStateFlow()

    init {
        seedBuiltInSkillsIfMissing()
        refreshCatalog()
    }

    private fun seedBuiltInSkillsIfMissing() {
        BUILT_IN_SKILLS.forEach { doc ->
            val dir = File(skillsDir, storage.sanitizeSlug(doc.metadata.id)).apply { mkdirs() }
            val file = File(dir, "SKILL.md")
            if (!file.exists()) {
                val content = buildString {
                    appendLine("---")
                    appendLine("id: ${doc.metadata.id}")
                    appendLine("title: ${doc.metadata.title}")
                    appendLine("description: ${doc.metadata.description}")
                    appendLine("triggers: ${doc.metadata.triggers.joinToString(", ")}")
                    appendLine("source: ${doc.metadata.sourceUrl}")
                    appendLine("---")
                    appendLine()
                    appendLine(doc.markdownBody.trim())
                }
                file.writeText(content)
            }
        }
    }

    fun refreshCatalog(): List<SkillMetadata> {
        val list = skillsDir.listFiles()?.filter { it.isDirectory }?.mapNotNull { dir ->
            val skillFile = File(dir, "SKILL.md")
            if (!skillFile.exists()) return@mapNotNull null
            parseSkillDocument(dir.name, skillFile.readText(), isCustom = false)?.metadata
        }?.sortedBy { it.id }.orEmpty()
        _catalog.value = list
        return list
    }

    fun selectRelevantSkills(prompt: String, workspaceFileNames: List<String>, maxSkills: Int = 2): List<CodingSkillDocument> {
        val haystack = (prompt + " " + workspaceFileNames.joinToString(" ")).lowercase()
        val scored = _catalog.value.map { meta ->
            val hits = meta.triggers.count { trig ->
                val clean = trig.trim().lowercase()
                clean.isNotEmpty() && haystack.contains(clean)
            }
            meta to hits
        }.filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(maxSkills)

        val docs = scored.mapNotNull { (meta, _) -> loadSkill(meta.id) }
        _loadedForTurn.value = docs.map { it.metadata }
        return docs
    }

    fun loadSkill(skillId: String): CodingSkillDocument? {
        val cleanId = storage.sanitizeSlug(skillId)
        val file = File(File(skillsDir, cleanId), "SKILL.md")
        if (!file.exists()) return null
        val doc = parseSkillDocument(cleanId, file.readText(), isCustom = false) ?: return null
        val current = _loadedForTurn.value.toMutableList()
        if (current.none { it.id == doc.metadata.id }) {
            current.add(doc.metadata)
            _loadedForTurn.value = current
        }
        return doc
    }

    fun clearActiveTurnSkills() {
        _loadedForTurn.value = emptyList()
    }

    suspend fun importSkillFromGitHubUrl(
        rawUrl: String,
        browserSubsystem: AgentBrowserSubsystem,
    ): Result<SkillMetadata> = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeGitHubRawSkillUrl(rawUrl)
        val fetched = browserSubsystem.fetchRawMarkdownOrText(normalizedUrl)
            .getOrElse { return@withContext Result.failure(it) }
        val trimmed = fetched.trim()
        if (trimmed.length < 24) {
            return@withContext Result.failure(IllegalArgumentException("Fetched SKILL.md is empty or too short."))
        }
        val derivedId = storage.sanitizeSlug(
            normalizedUrl.substringBeforeLast("/SKILL.md", "")
                .substringAfterLast('/', "imported_skill")
                .ifBlank { "imported_${System.currentTimeMillis().toString(36)}" },
        )
        val doc = parseSkillDocument(derivedId, trimmed, isCustom = true, sourceOverride = normalizedUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Unable to parse valid SKILL.md content."))

        val dir = File(skillsDir, doc.metadata.id).apply { mkdirs() }
        val targetFile = File(dir, "SKILL.md")
        targetFile.writeText(
            buildString {
                appendLine("---")
                appendLine("id: ${doc.metadata.id}")
                appendLine("title: ${doc.metadata.title}")
                appendLine("description: ${doc.metadata.description}")
                appendLine("triggers: ${doc.metadata.triggers.joinToString(", ")}")
                appendLine("source: $normalizedUrl")
                appendLine("custom: true")
                appendLine("---")
                appendLine()
                appendLine(doc.markdownBody.trim())
            },
        )
        refreshCatalog()
        Result.success(doc.metadata)
    }

    fun buildCompactRegistryIndex(): String {
        val skills = _catalog.value
        if (skills.isEmpty()) return ""
        return buildString {
            appendLine("### On-Demand Coding Skills Index (call `load_skill` when needed)")
            skills.forEach { s ->
                appendLine("- `${s.id}`: ${s.description}")
            }
        }.trimEnd()
    }

    private fun normalizeGitHubRawSkillUrl(input: String): String {
        val clean = input.trim()
        if (clean.startsWith("https://github.com/") && clean.contains("/blob/")) {
            return clean
                .replaceFirst("https://github.com/", "https://raw.githubusercontent.com/")
                .replaceFirst("/blob/", "/")
        }
        return clean
    }

    private fun parseSkillDocument(
        fallbackId: String,
        rawText: String,
        isCustom: Boolean,
        sourceOverride: String? = null,
    ): CodingSkillDocument? {
        val text = rawText.trim()
        if (text.isEmpty()) return null
        var id = fallbackId
        var title = fallbackId
        var description = "Coding skill playbook"
        var triggers = listOf(fallbackId)
        var source = sourceOverride ?: "builtin://skills"
        var customFlag = isCustom
        var body = text

        if (text.startsWith("---")) {
            val endIdx = text.indexOf("\n---", startIndex = 3)
            if (endIdx > 0) {
                val fm = text.substring(3, endIdx).trim()
                body = text.substring(endIdx + 4).trim()
                fm.lines().forEach { line ->
                    val k = line.substringBefore(":").trim().lowercase()
                    val v = line.substringAfter(":", "").trim()
                    when (k) {
                        "id", "name" -> if (v.isNotBlank()) id = storage.sanitizeSlug(v)
                        "title" -> if (v.isNotBlank()) title = v
                        "description" -> if (v.isNotBlank()) description = v
                        "triggers" -> if (v.isNotBlank()) triggers = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        "source" -> if (v.isNotBlank() && sourceOverride == null) source = v
                        "custom" -> customFlag = v.equals("true", ignoreCase = true)
                    }
                }
            }
        }
        if (title == fallbackId) {
            body.lines().firstOrNull { it.startsWith("# ") }?.let {
                title = it.removePrefix("# ").trim()
            }
        }
        return CodingSkillDocument(
            metadata = SkillMetadata(
                id = id,
                title = title,
                description = description,
                triggers = triggers,
                sourceUrl = source,
                isCustomImported = customFlag,
            ),
            markdownBody = body,
        )
    }

    companion object {
        private val BUILT_IN_SKILLS: List<CodingSkillDocument> = listOf(
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "android-kotlin-compose",
                    title = "Android, Kotlin & Jetpack Compose",
                    description = "Compose M3 state hoisting, edge-to-edge WindowInsets, WebView lifecycle, Coroutines & ViewModel.",
                    triggers = listOf("android", "kotlin", "compose", "webview", "viewmodel", "activity", "manifest"),
                ),
                markdownBody = """
                # Android & Jetpack Compose Mastery
                - Always read target files via `read_file_range` before patching with `apply_exact_patch`.
                - WebView checklist: `javaScriptEnabled=true`, `domStorageEnabled=true`, `databaseEnabled=true`, `MIXED_CONTENT_COMPATIBILITY_MODE`, third-party cookies flushed in `onPause`, guard `onPageStarted` against `chrome-error://`, and handle `onRenderProcessGone` via async parent detach (`post { destroy() }`) + software-layer fallback.
                - Compose rules: use `rememberSaveable` across rotation, avoid blocking main thread (`Dispatchers.IO` for disk/network/SQLite), respect `safeDrawing` + `ime` WindowInsets.
                """.trimIndent(),
            ),
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "gradle-sdk-doctor",
                    title = "Gradle, AGP & Android SDK Repair",
                    description = "Fixes AGP/Gradle/JDK mismatches, SDK licenses, ARM64 aapt2 overrides, and dependency resolution.",
                    triggers = listOf("gradle", "agp", "sdk", "aapt2", "build.gradle", "libs.versions.toml", "compiledebug", "assembledebug"),
                ),
                markdownBody = """
                # Gradle & Android SDK Doctor Rules
                - Inspect `gradle/wrapper/gradle-wrapper.properties`, `gradle/libs.versions.toml`, `JAVA_HOME`, and `ANDROID_HOME` BEFORE editing build scripts.
                - Use `web_search` / `fetch_docs` on `developer.android.com` or `docs.gradle.org` to confirm exact AGP <-> Gradle <-> JDK matrix versions.
                - Never write API keys to `local.properties` or fake `aapt2` override paths; only set `android.aapt2FromMavenOverride` when an executable ARM64 `aapt2` binary is verified on disk.
                - Verify every fix with `./gradlew assembleDebug --stacktrace` (exit code 0 required).
                """.trimIndent(),
            ),
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "fullstack-web-vite",
                    title = "Full-Stack Web (React, Next.js, Vite, Node)",
                    description = "Type-safe TypeScript/React/Vite/Express apps verified live with BrowserAgentController on localhost.",
                    triggers = listOf("react", "next", "vite", "node", "typescript", "tsx", "html", "npm", "package.json", "localhost"),
                ),
                markdownBody = """
                # Full-Stack Web & Live Browser Verification
                - Keep state hooks pure, bind clean accessible semantics, and surface async error/loading states cleanly.
                - Start dev servers via `background_process_manager` on collision-free ports and ALWAYS verify rendered DOM + 0 console errors using `browser_use(action="verify_localhost")`.
                """.trimIndent(),
            ),
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "python-fastapi",
                    title = "Python, FastAPI & pytest Engineering",
                    description = "Async FastAPI APIs, Pydantic validation, virtualenvs, and pytest TDD verification.",
                    triggers = listOf("python", "fastapi", "pytest", "uvicorn", "requirements.txt", "pip", ".py"),
                ),
                markdownBody = """
                # Python & FastAPI Engineering
                - Prefer virtualenvs cleanly, validate request/response schemas with Pydantic, parameterize SQL queries, and verify via `python3 -m pytest` + live HTTP `/health` check.
                """.trimIndent(),
            ),
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "qemu-linux-termux",
                    title = "QEMU, Termux & Mobile VM Runtimes",
                    description = "QEMU TCG/Slirp hostfwd, code-server flags, proot/ARM64 node flags, WakeLock & ColorOS survival.",
                    triggers = listOf("qemu", "termux", "code-server", "linux", "proot", "hostfwd", "wakelock", "coloros"),
                ),
                markdownBody = """
                # QEMU & Termux Runtime Engineering
                - QEMU acceleration: `-accel tcg,thread=multi` (if no KVM), dynamic `-m` bounded to free RAM, VirtIO net/blk (`if=virtio`), Slirp `hostfwd=tcp:127.0.0.1:<host>-:<guest>`.
                - Launch headless VS Code with `code-server --auth none --disable-telemetry --bind-addr 127.0.0.1:<port>` (or `--no-sandbox --disable-gpu` for Electron `code`).
                - Drain child stdout/stderr pipes asynchronously and poll TCP + HTTP readiness before loading WebView.
                """.trimIndent(),
            ),
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "security-audit",
                    title = "Application Security & Zero-Trust Audit",
                    description = "SSRF guards, path canonicalization, EncryptedSharedPreferences, secret redaction, WebView origin checks.",
                    triggers = listOf("security", "auth", "token", "encrypt", "ssrf", "traversal", "xss", "vulnerability", "audit"),
                ),
                markdownBody = """
                # Security Audit Checklist
                - Never hardcode API keys or expose tokens in logs/UI/prompts.
                - Canonicalize file paths against workspace root before reading/writing.
                - Gate WebView JS bridges and permission requests via explicit `WebViewOriginPolicy.isTrustedOrigin`.
                - Enforce SSRF protection (block metadata IPs `169.254.169.254`, require public `https://` or explicit loopback `127.0.0.1`/`localhost`).
                """.trimIndent(),
            ),
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "database-sql-sqlite",
                    title = "Database, SQL & FTS5 Indexing",
                    description = "Parameterized SQLite schemas, WAL/FTS5 full-text search, migrations, and leak-free cursor closure.",
                    triggers = listOf("sql", "sqlite", "fts5", "database", "query", "migration", "room", "schema"),
                ),
                markdownBody = """
                # SQL & SQLite Engineering
                - Always use `?` bind parameters (never concatenate untrusted strings into SQL).
                - Close every `Cursor` via `.use {}` and run queries on `Dispatchers.IO`.
                - Provide FTS5 with safe FTS4 fallback for portability across Android devices.
                """.trimIndent(),
            ),
            CodingSkillDocument(
                metadata = SkillMetadata(
                    id = "systematic-debugging",
                    title = "Root-Cause Systematic Debugging & TDD",
                    description = "Evidence-first trace debugging, minimal exact patches, and independent post-edit verification.",
                    triggers = listOf("error", "crash", "exception", "fail", "bug", "debug", "broken", "stacktrace", "unresolved"),
                ),
                markdownBody = """
                # Systematic Debugging & TDD Protocol
                1. Reproduce or capture exact compiler/runtime/console error first.
                2. Locate exact lines via `grep_search` + `read_file_range`.
                3. Apply minimal unique-anchor patch via `apply_exact_patch` (never rewrite whole files blindly).
                4. Run tests/build/browser verification AND inspect edge cases before reporting success.
                """.trimIndent(),
            ),
        )
    }
}
