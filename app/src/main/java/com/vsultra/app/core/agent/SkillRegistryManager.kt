package com.vsultra.app.core.agent

import android.content.Context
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
    private val context: Context? = null,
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
        val mgr = context?.assets ?: return
        val listedDirs = runCatching { mgr.list("skills").orEmpty().toList() }.getOrDefault(emptyList())
        val candidateFolders = (listedDirs + BUNDLED_ASSET_SKILL_IDS).distinct()
        candidateFolders.forEach { folder ->
            runCatching {
                val skillText = mgr.open("skills/$folder/SKILL.md").bufferedReader().use { it.readText() }
                if (skillText.isNotBlank()) {
                    val destDir = File(skillsDir, storage.sanitizeSlug(folder)).apply { mkdirs() }
                    val destFile = File(destDir, "SKILL.md")
                    if (!destFile.exists()) {
                        destFile.writeText(skillText)
                    }
                }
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

    fun selectRelevantSkills(prompt: String, workspaceFileNames: List<String>, maxSkills: Int = 4): List<CodingSkillDocument> {
        val haystack = (prompt + " " + workspaceFileNames.joinToString(" ")).lowercase()
        val scored = _catalog.value.map { meta ->
            meta to scoreSkillMatch(meta, haystack)
        }.filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<SkillMetadata, Int>> { it.second }
                    .thenByDescending { it.first.isEvolved },
            )
            .take(maxSkills)

        val docs = scored.mapNotNull { (meta, _) -> loadSkill(meta.id) }
        _loadedForTurn.value = docs.map { it.metadata }
        return docs
    }

    fun scoreSkillMatch(meta: SkillMetadata, haystackLower: String): Int {
        val triggerHits = meta.triggers.sumOf { trig ->
            val clean = trig.trim().lowercase()
            when {
                clean.isEmpty() -> 0
                haystackLower.contains(clean) -> if (clean.contains(' ') || clean.contains('-') || clean.contains('_')) 3 else 2
                else -> 0
            }
        }
        val titleBoost = if (meta.title.lowercase().split(' ').count { it.length >= 4 && haystackLower.contains(it) } >= 2) 1 else 0
        val evolvedBoost = if (meta.isEvolved && triggerHits > 0) 1 else 0
        return triggerHits + titleBoost + evolvedBoost
    }

    fun readRawSkillMarkdown(skillId: String): String? {
        val cleanId = storage.sanitizeSlug(skillId)
        val file = File(File(skillsDir, cleanId), "SKILL.md")
        return if (file.exists()) file.readText() else null
    }

    fun isCoreProtectedSkill(skillId: String): Boolean =
        storage.sanitizeSlug(skillId) in CORE_PROTECTED_SKILL_IDS

    fun setSkillUserLocked(skillId: String, locked: Boolean): Boolean {
        val cleanId = storage.sanitizeSlug(skillId)
        val file = File(File(skillsDir, cleanId), "SKILL.md")
        if (!file.exists()) return false
        val doc = parseSkillDocument(cleanId, file.readText(), isCustom = false) ?: return false
        upsertSkillDocument(
            id = doc.metadata.id,
            title = doc.metadata.title,
            description = doc.metadata.description,
            triggers = doc.metadata.triggers,
            sourceUrl = doc.metadata.sourceUrl,
            markdownBody = doc.markdownBody,
            isCustom = doc.metadata.isCustomImported,
            isEvolved = doc.metadata.isEvolved,
            isCoreProtected = doc.metadata.isCoreProtected,
            isUserLocked = locked,
            version = doc.metadata.version,
        )
        return true
    }

    fun deleteSkillSafely(skillId: String, confirmedUserLocked: Boolean = false): Result<String> {
        val cleanId = storage.sanitizeSlug(skillId)
        if (isCoreProtectedSkill(cleanId)) {
            return Result.failure(SecurityException("Core safety/evolution skill '$cleanId' cannot be deleted."))
        }
        val existing = _catalog.value.firstOrNull { it.id == cleanId }
        if (existing?.isCoreProtected == true) {
            return Result.failure(SecurityException("Protected skill '$cleanId' cannot be deleted."))
        }
        if (existing?.isUserLocked == true && !confirmedUserLocked) {
            return Result.failure(SecurityException("User-locked skill '$cleanId' requires confirmation before deletion."))
        }
        val dir = File(skillsDir, cleanId)
        if (dir.exists()) dir.deleteRecursively()
        refreshCatalog()
        return Result.success("Removed skill '$cleanId'.")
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

        upsertSkillDocument(
            id = doc.metadata.id,
            title = doc.metadata.title,
            description = doc.metadata.description,
            triggers = doc.metadata.triggers,
            sourceUrl = normalizedUrl,
            markdownBody = doc.markdownBody,
            isCustom = true,
        )
        Result.success(doc.metadata)
    }

    fun upsertSkillDocument(
        id: String,
        title: String,
        description: String,
        triggers: List<String>,
        sourceUrl: String,
        markdownBody: String,
        isCustom: Boolean = false,
        isEvolved: Boolean = false,
        isCoreProtected: Boolean = false,
        isUserLocked: Boolean = false,
        version: Int = 1,
    ): SkillMetadata {
        val cleanId = storage.sanitizeSlug(id)
        val protectedFlag = isCoreProtected || isCoreProtectedSkill(cleanId)
        val dir = File(skillsDir, cleanId).apply { mkdirs() }
        val targetFile = File(dir, "SKILL.md")
        targetFile.writeText(
            buildString {
                appendLine("---")
                appendLine("id: $cleanId")
                appendLine("title: ${title.replace('\n', ' ')}")
                appendLine("description: ${description.replace('\n', ' ')}")
                appendLine("triggers: ${triggers.joinToString(", ")}")
                appendLine("source: $sourceUrl")
                if (isCustom) appendLine("custom: true")
                if (isEvolved) appendLine("evolved: true")
                if (protectedFlag) appendLine("protected: true")
                if (isUserLocked) appendLine("locked: true")
                if (version > 1) appendLine("version: $version")
                appendLine("---")
                appendLine()
                appendLine(markdownBody.trim())
            },
        )
        refreshCatalog()
        return SkillMetadata(
            id = cleanId,
            title = title,
            description = description,
            triggers = triggers,
            sourceUrl = sourceUrl,
            isCustomImported = isCustom,
            isEvolved = isEvolved,
            isCoreProtected = protectedFlag,
            isUserLocked = isUserLocked,
            version = version,
        )
    }

    fun writeRawSkillMarkdown(skillId: String, rawMarkdown: String): SkillMetadata? {
        val cleanId = storage.sanitizeSlug(skillId)
        val doc = parseSkillDocument(cleanId, rawMarkdown, isCustom = true) ?: return null
        val dir = File(skillsDir, cleanId).apply { mkdirs() }
        File(dir, "SKILL.md").writeText(rawMarkdown.trimEnd() + "\n")
        refreshCatalog()
        return doc.metadata
    }

    fun buildCompactRegistryIndex(): String {
        val skills = _catalog.value
        if (skills.isEmpty()) return ""
        return buildString {
            appendLine("### On-Demand Coding Skills Index (call `load_skill` when needed)")
            skills.forEach { s ->
                val badge = if (s.isEvolved) " [evolved v${s.version}]" else ""
                appendLine("- `${s.id}`$badge: ${s.description}")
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

    fun parseSkillDocument(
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
        var evolvedFlag = false
        var protectedFlag = isCoreProtectedSkill(fallbackId)
        var lockedFlag = false
        var version = 1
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
                        "evolved" -> evolvedFlag = v.equals("true", ignoreCase = true)
                        "protected" -> protectedFlag = protectedFlag || v.equals("true", ignoreCase = true)
                        "locked" -> lockedFlag = v.equals("true", ignoreCase = true)
                        "version" -> version = v.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    }
                }
            }
        }
        if (isCoreProtectedSkill(id)) protectedFlag = true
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
                isEvolved = evolvedFlag,
                isCoreProtected = protectedFlag,
                isUserLocked = lockedFlag,
                version = version,
            ),
            markdownBody = body,
        )
    }

    companion object {
        val CORE_PROTECTED_SKILL_IDS = setOf(
            "security-audit",
            "cloudflare-security-audit",
            "codeql-owasp-audit",
            "self-upgrade",
        )

        private val BUNDLED_ASSET_SKILL_IDS = listOf(
            "ui-ux-pro-max",
            "stitch-design-md",
            "cloudflare-security-audit",
            "codeql-owasp-audit",
            "python-mypy-black-sqlalchemy",
            "polyglot-language-selector",
            "systems-cpp-rust-go",
            "jvm-java-kotlin-compose",
            "web-ts-react-vercel-supabase",
            "technical-seo-llms-txt",
            "ecc-superpowers-harness",
            "devops-system-design-primer",
            "self-upgrade",
        )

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
