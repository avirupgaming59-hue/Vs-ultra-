package com.vsultra.app.core.storage

import android.content.Context
import android.os.Build
import android.os.FileObserver
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.WorkspaceFile
import com.vsultra.app.domain.WorkspaceSearchMatch
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class WorkspaceMetadata(
    val workspaceId: String,
    val projectId: String,
    val workspaceSlug: String,
    val scope: EnvironmentScope,
    val rootPath: String,
    val linkedUserSlug: String? = null,
    val lastSyncedAt: Long = System.currentTimeMillis(),
)

class InternalStorageManager(private val context: Context) {
    val rootFilesDir: File = context.filesDir
    val userWorkspacesRoot: File = File(rootFilesDir, "workspaces").apply { mkdirs() }
    val internalRoot: File = File(rootFilesDir, "internal").apply { mkdirs() }

    val internalRuntimeDir: File = File(internalRoot, "runtime").apply { mkdirs() }
    val internalProjectsDir: File = File(internalRoot, "projects").apply { mkdirs() }
    val internalServersDir: File = File(internalRoot, "servers").apply { mkdirs() }
    val internalSessionsDir: File = File(internalRoot, "sessions").apply { mkdirs() }
    val internalAiContextDir: File = File(internalRoot, "ai-context").apply { mkdirs() }
    val internalRecoveryEngineDir: File = File(internalRoot, "recovery-engine").apply { mkdirs() }
    val internalSecurityDir: File = File(internalRoot, "security").apply { mkdirs() }
    val internalBackupManifestDir: File = File(internalRoot, "backup-manifest").apply { mkdirs() }
    val backupsExportDir: File = File(rootFilesDir, "backups").apply { mkdirs() }

    private val _lastSyncEvent = MutableStateFlow("Idle")
    val lastSyncEvent: StateFlow<String> = _lastSyncEvent.asStateFlow()

    private var activeObserver: FileObserver? = null

    init {
        ensureDefaultUserWorkspace()
        ensureInternalAiProject("ai_internal_default")
    }

    fun sanitizeSlug(raw: String): String =
        raw.trim().lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').ifBlank { "default-workspace" }

    fun getUserWorkspaceDir(workspaceSlug: String): File {
        val dir = File(userWorkspacesRoot, sanitizeSlug(workspaceSlug))
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getInternalProjectRoot(projectId: String): File {
        val cleanId = sanitizeSlug(projectId)
        val projectRoot = File(internalProjectsDir, cleanId)
        listOf("source", "config", "metadata", "recovery").forEach { sub ->
            File(projectRoot, sub).mkdirs()
        }
        return projectRoot
    }

    fun getInternalProjectSourceDir(projectId: String): File =
        File(getInternalProjectRoot(projectId), "source").apply { mkdirs() }

    fun ensureDefaultUserWorkspace(): File {
        val dir = getUserWorkspaceDir("ai-workspace")
        val index = File(dir, "index.html")
        if (!index.exists()) {
            index.writeText(
                """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8" />
                  <meta name="viewport" content="width=device-width,initial-scale=1" />
                  <title>VS Shell Localhost Workspace</title>
                </head>
                <body style="font-family:system-ui,sans-serif;background:#111317;color:#E6EDF3;padding:24px;">
                  <h1>VS Ultra Workspace Ready</h1>
                  <p>Served directly from Android loopback engine on 127.0.0.1 with /health check.</p>
                </body>
                </html>
                """.trimIndent(),
            )
        }
        val readme = File(dir, "README.md")
        if (!readme.exists()) {
            readme.writeText("# VS Shell Workspace\n\nAuthoritative local project workspace.\n")
        }
        return dir
    }

    fun ensureInternalAiProject(projectId: String): WorkspaceMetadata {
        val root = getInternalProjectRoot(projectId)
        val metaFile = File(root, "metadata/workspace.json")
        if (metaFile.exists()) {
            runCatching {
                val json = JSONObject(metaFile.readText())
                return WorkspaceMetadata(
                    workspaceId = json.optString("workspaceId", "ws_$projectId"),
                    projectId = projectId,
                    workspaceSlug = projectId,
                    scope = EnvironmentScope.INTERNAL_AI,
                    rootPath = root.absolutePath,
                    linkedUserSlug = json.optString("linkedUserSlug").ifBlank { null },
                    lastSyncedAt = json.optLong("lastSyncedAt", System.currentTimeMillis()),
                )
            }
        }
        val meta = WorkspaceMetadata(
            workspaceId = "ws_internal_${sanitizeSlug(projectId)}",
            projectId = sanitizeSlug(projectId),
            workspaceSlug = sanitizeSlug(projectId),
            scope = EnvironmentScope.INTERNAL_AI,
            rootPath = File(root, "source").absolutePath,
        )
        writeInternalMetadata(meta)
        val manifest = File(root, "source/ai_workspace_manifest.json")
        if (!manifest.exists()) {
            manifest.writeText(
                JSONObject().apply {
                    put("projectId", meta.projectId)
                    put("workspaceId", meta.workspaceId)
                    put("scope", EnvironmentScope.INTERNAL_AI.name)
                    put("isolated", true)
                }.toString(2),
            )
        }
        return meta
    }

    private fun writeInternalMetadata(meta: WorkspaceMetadata) {
        val root = getInternalProjectRoot(meta.projectId)
        val metaFile = File(root, "metadata/workspace.json")
        metaFile.writeText(
            JSONObject().apply {
                put("workspaceId", meta.workspaceId)
                put("projectId", meta.projectId)
                put("workspaceSlug", meta.workspaceSlug)
                put("scope", meta.scope.name)
                put("rootPath", meta.rootPath)
                put("linkedUserSlug", meta.linkedUserSlug ?: "")
                put("lastSyncedAt", meta.lastSyncedAt)
            }.toString(2),
        )
    }

    fun resolveSafeFile(baseDir: File, relativePath: String): File {
        val cleanRel = relativePath.trim().trimStart('/').ifBlank {
            throw SecurityException("Relative path cannot be blank.")
        }
        val target = File(baseDir, cleanRel)
        val canonicalBase = baseDir.canonicalPath
        val canonicalTarget = target.canonicalPath
        if (canonicalTarget != canonicalBase && !canonicalTarget.startsWith(canonicalBase + File.separator)) {
            throw SecurityException("Path traversal blocked outside workspace root: $relativePath")
        }
        return target
    }

    fun listWorkspaceFiles(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
    ): List<WorkspaceFile> {
        val baseDir = when (scope) {
            EnvironmentScope.USER_FACING -> getUserWorkspaceDir(workspaceSlugOrProjectId)
            EnvironmentScope.INTERNAL_AI -> getInternalProjectSourceDir(workspaceSlugOrProjectId)
        }
        if (!baseDir.exists()) return emptyList()
        val result = mutableListOf<WorkspaceFile>()
        baseDir.walkTopDown()
            .maxDepth(5)
            .filter { it != baseDir }
            .forEach { file ->
                val rel = file.relativeTo(baseDir).path.replace(File.separatorChar, '/')
                val skip = rel.startsWith(".git/") || rel.startsWith("node_modules/")
                if (!skip) {
                    val preview = if (!file.isDirectory && file.length() <= 64_000L && isTextFile(file.name)) {
                        runCatching { file.readText() }.getOrDefault("")
                    } else ""
                    result += WorkspaceFile(
                        relativePath = rel,
                        name = file.name,
                        isDirectory = file.isDirectory,
                        sizeBytes = if (file.isDirectory) 0L else file.length(),
                        modifiedAt = file.lastModified(),
                        language = detectLanguage(file.name),
                        previewContent = preview,
                    )
                }
            }
        return result.sortedWith(compareBy<WorkspaceFile> { !it.isDirectory }.thenBy { it.relativePath.lowercase() })
    }

    fun ensureWorkspaceRegistered(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
    ): WorkspaceMetadata {
        val cleanSlug = sanitizeSlug(workspaceSlugOrProjectId)
        if (scope == EnvironmentScope.INTERNAL_AI) {
            return ensureInternalAiProject(cleanSlug)
        }
        val dir = getUserWorkspaceDir(cleanSlug)
        val marker = File(dir, ".vsultra_workspace.json")
        if (marker.exists()) {
            runCatching {
                val json = JSONObject(marker.readText())
                return WorkspaceMetadata(
                    workspaceId = json.optString("workspaceId", "ws_$cleanSlug"),
                    projectId = json.optString("projectId", "proj_$cleanSlug"),
                    workspaceSlug = cleanSlug,
                    scope = EnvironmentScope.USER_FACING,
                    rootPath = dir.absolutePath,
                    lastSyncedAt = json.optLong("lastSyncedAt", System.currentTimeMillis()),
                )
            }
        }
        val meta = WorkspaceMetadata(
            workspaceId = "ws_$cleanSlug",
            projectId = "proj_$cleanSlug",
            workspaceSlug = cleanSlug,
            scope = EnvironmentScope.USER_FACING,
            rootPath = dir.absolutePath,
        )
        marker.writeText(
            JSONObject().apply {
                put("workspaceId", meta.workspaceId)
                put("projectId", meta.projectId)
                put("workspaceSlug", meta.workspaceSlug)
                put("scope", EnvironmentScope.USER_FACING.name)
                put("rootPath", meta.rootPath)
                put("createdAt", System.currentTimeMillis())
            }.toString(2),
        )
        return meta
    }

    fun searchWorkspaceFiles(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        query: String,
    ): List<WorkspaceSearchMatch> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val baseDir = baseDirFor(scope, workspaceSlugOrProjectId)
        if (!baseDir.exists()) return emptyList()
        val matches = mutableListOf<WorkspaceSearchMatch>()
        baseDir.walkTopDown().maxDepth(6).filter { it != baseDir }.forEach { f ->
            val rel = f.relativeTo(baseDir).path.replace(File.separatorChar, '/')
            if (rel.startsWith(".git/") || rel.startsWith("node_modules/")) return@forEach
            if (rel.contains(needle, ignoreCase = true)) {
                matches += WorkspaceSearchMatch(
                    relativePath = rel,
                    matchType = "filename",
                    lineNumber = 0,
                    snippet = f.name,
                )
            }
            if (f.isFile && f.length() <= 128_000L && isTextFile(f.name)) {
                runCatching {
                    f.readLines().forEachIndexed { idx, line ->
                        if (line.contains(needle, ignoreCase = true) && matches.size < 100) {
                            matches += WorkspaceSearchMatch(
                                relativePath = rel,
                                matchType = "content",
                                lineNumber = idx + 1,
                                snippet = line.trim().take(120),
                            )
                        }
                    }
                }
            }
        }
        return matches
    }

    fun readFile(scope: EnvironmentScope, workspaceSlugOrProjectId: String, relativePath: String): String {
        val baseDir = baseDirFor(scope, workspaceSlugOrProjectId)
        val target = resolveSafeFile(baseDir, relativePath)
        require(target.exists() && target.isFile) { "File not found: $relativePath" }
        return target.readText()
    }

    fun writeFile(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        relativePath: String,
        content: String,
    ): WorkspaceFile {
        val baseDir = baseDirFor(scope, workspaceSlugOrProjectId)
        val target = resolveSafeFile(baseDir, relativePath)
        target.parentFile?.mkdirs()
        target.writeText(content)
        _lastSyncEvent.value = "${scope.name}:$workspaceSlugOrProjectId updated $relativePath"
        return WorkspaceFile(
            relativePath = relativePath.trimStart('/'),
            name = target.name,
            isDirectory = false,
            sizeBytes = target.length(),
            modifiedAt = target.lastModified(),
            language = detectLanguage(target.name),
            previewContent = content.take(64_000),
        )
    }

    fun writeBinaryFile(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        relativePath: String,
        bytes: ByteArray,
    ): WorkspaceFile {
        val baseDir = baseDirFor(scope, workspaceSlugOrProjectId)
        val target = resolveSafeFile(baseDir, relativePath)
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        _lastSyncEvent.value = "${scope.name}:$workspaceSlugOrProjectId imported $relativePath (${bytes.size}B)"
        return WorkspaceFile(
            relativePath = relativePath.trimStart('/'),
            name = target.name,
            isDirectory = false,
            sizeBytes = target.length(),
            modifiedAt = target.lastModified(),
            language = detectLanguage(target.name),
            previewContent = "",
        )
    }

    fun createDirectory(scope: EnvironmentScope, workspaceSlugOrProjectId: String, relativePath: String): Boolean {
        val baseDir = baseDirFor(scope, workspaceSlugOrProjectId)
        val target = resolveSafeFile(baseDir, relativePath)
        return target.mkdirs() || target.isDirectory
    }

    fun deletePath(scope: EnvironmentScope, workspaceSlugOrProjectId: String, relativePath: String): Boolean {
        val baseDir = baseDirFor(scope, workspaceSlugOrProjectId)
        val target = resolveSafeFile(baseDir, relativePath)
        if (!target.exists()) return false
        val deleted = target.deleteRecursively()
        if (deleted) {
            _lastSyncEvent.value = "${scope.name}:$workspaceSlugOrProjectId deleted $relativePath"
        }
        return deleted
    }

    fun renamePath(scope: EnvironmentScope, workspaceSlugOrProjectId: String, fromRel: String, toRel: String): Boolean {
        val baseDir = baseDirFor(scope, workspaceSlugOrProjectId)
        val src = resolveSafeFile(baseDir, fromRel)
        val dst = resolveSafeFile(baseDir, toRel)
        if (!src.exists()) return false
        dst.parentFile?.mkdirs()
        return src.renameTo(dst)
    }

    /**
     * Bidirectional file synchronization with timestamp + SHA-256 comparison when AI explicitly
     * mirrors/links to a specific user-facing project. Keeps unlinked internal projects isolated.
     */
    fun syncLinkedProjectBidirectional(internalProjectId: String, userWorkspaceSlug: String): Int {
        val internalSrc = getInternalProjectSourceDir(internalProjectId)
        val userDir = getUserWorkspaceDir(userWorkspaceSlug)
        var syncedCount = 0

        val internalMap = collectRelativeFileHashes(internalSrc)
        val userMap = collectRelativeFileHashes(userDir)

        for ((rel, uInfo) in userMap) {
            val iInfo = internalMap[rel]
            if (iInfo == null || (iInfo.sha256 != uInfo.sha256 && uInfo.lastModified >= iInfo.lastModified)) {
                val dst = resolveSafeFile(internalSrc, rel)
                dst.parentFile?.mkdirs()
                uInfo.file.copyTo(dst, overwrite = true)
                dst.setLastModified(uInfo.lastModified)
                syncedCount++
            }
        }
        for ((rel, iInfo) in internalMap) {
            val uInfo = userMap[rel]
            if (uInfo == null || (iInfo.sha256 != uInfo.sha256 && iInfo.lastModified > uInfo.lastModified)) {
                val dst = resolveSafeFile(userDir, rel)
                dst.parentFile?.mkdirs()
                iInfo.file.copyTo(dst, overwrite = true)
                dst.setLastModified(iInfo.lastModified)
                syncedCount++
            }
        }
        _lastSyncEvent.value = "Synced $syncedCount file(s) between $internalProjectId and $userWorkspaceSlug"
        return syncedCount
    }

    fun startWatchingUserWorkspace(workspaceSlug: String, onChanged: (() -> Unit)? = null) {
        activeObserver?.stopWatching()
        val dir = getUserWorkspaceDir(workspaceSlug)
        val mask = FileObserver.CREATE or FileObserver.MODIFY or FileObserver.DELETE or FileObserver.MOVED_TO
        val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (path != null) {
                        _lastSyncEvent.value = "Detected change in $workspaceSlug/$path"
                        onChanged?.invoke()
                    }
                }
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(dir.absolutePath, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (path != null) {
                        _lastSyncEvent.value = "Detected change in $workspaceSlug/$path"
                        onChanged?.invoke()
                    }
                }
            }
        }
        observer.startWatching()
        activeObserver = observer
    }

    fun stopWatching() {
        activeObserver?.stopWatching()
        activeObserver = null
    }

    fun baseDirFor(scope: EnvironmentScope, workspaceSlugOrProjectId: String): File =
        when (scope) {
            EnvironmentScope.USER_FACING -> getUserWorkspaceDir(workspaceSlugOrProjectId)
            EnvironmentScope.INTERNAL_AI -> getInternalProjectSourceDir(workspaceSlugOrProjectId)
        }

    private data class FileDigest(val file: File, val sha256: String, val lastModified: Long)

    private fun collectRelativeFileHashes(dir: File): Map<String, FileDigest> {
        if (!dir.exists()) return emptyMap()
        val map = mutableMapOf<String, FileDigest>()
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(dir).path.replace(File.separatorChar, '/')
            if (!rel.startsWith(".git/") && !rel.startsWith("node_modules/") && f.length() <= 20L * 1024L * 1024L) {
                map[rel] = FileDigest(f, sha256OfFile(f), f.lastModified())
            }
        }
        return map
    }

    companion object {
        fun sha256OfFile(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { fis ->
                DigestInputStream(fis, md).use { dis ->
                    val buf = ByteArray(8192)
                    while (dis.read(buf) != -1) { /* stream */ }
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256OfBytes(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun isTextFile(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext in setOf(
                "kt", "kts", "java", "ts", "tsx", "js", "jsx", "py", "html", "css", "scss",
                "json", "xml", "yaml", "yml", "toml", "md", "txt", "sh", "sql", "env", "csv",
                "php", "go", "rs", "c", "cpp", "h", "svg", "gitignore", "properties",
            ) || !name.contains('.')
        }

        fun detectLanguage(name: String): String =
            when (name.substringAfterLast('.', "").lowercase()) {
                "kt", "kts" -> "Kotlin"
                "java" -> "Java"
                "ts", "tsx" -> "TypeScript"
                "js", "jsx" -> "JavaScript"
                "py" -> "Python"
                "html", "htm" -> "HTML"
                "css", "scss" -> "CSS"
                "json" -> "JSON"
                "xml" -> "XML"
                "md" -> "Markdown"
                "sh" -> "Shell"
                "sql" -> "SQL"
                "yaml", "yml" -> "YAML"
                "toml" -> "TOML"
                "csv" -> "CSV"
                "svg" -> "SVG"
                else -> "Text"
            }
    }
}
