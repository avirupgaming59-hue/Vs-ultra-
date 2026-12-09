package com.vsultra.app.core.agent

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.KnowledgeGraphEdge
import com.vsultra.app.domain.MemoryLayer
import com.vsultra.app.domain.MemoryObservation
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * 3-Layer Persistent Memory & Knowledge Graph backed by local SQLite + FTS5 (with FTS4 fallback):
 * - Layer 1 (claude-mem style): Automatic secret-redacted session capture & observation compression.
 * - Layer 2 (Mem0 style): Multi-level user coding preferences, stacks, active ports, environment quirks.
 * - Layer 3 (Cognee style): File <-> Symbol <-> Bug <-> Verified Fix <-> Rationale knowledge graph.
 */
class PersistentMemoryEngine(
    context: Context,
    storage: InternalStorageManager,
) {
    private val dbFile = File(storage.internalAiContextDir, "vsultra_agent_memory.db")
    private val helper = MemoryDbHelper(context.applicationContext, dbFile.absolutePath)

    private val _recentHits = MutableStateFlow<List<MemoryObservation>>(emptyList())
    val recentHits: StateFlow<List<MemoryObservation>> = _recentHits.asStateFlow()

    private val _recentGraphEdges = MutableStateFlow<List<KnowledgeGraphEdge>>(emptyList())
    val recentGraphEdges: StateFlow<List<KnowledgeGraphEdge>> = _recentGraphEdges.asStateFlow()

    init {
        refreshSnapshotFlows()
    }

    private class MemoryDbHelper(
        context: Context,
        dbPath: String,
    ) : SQLiteOpenHelper(context, dbPath, null, 1) {
        var ftsTableAvailable: Boolean = true
            private set

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS observations (
                    id TEXT PRIMARY KEY,
                    session_id TEXT NOT NULL,
                    layer TEXT NOT NULL,
                    workspace_scope TEXT NOT NULL,
                    tool_name TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    tags TEXT NOT NULL,
                    file_path TEXT NOT NULL,
                    timestamp_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS user_project_memory (
                    mem_key TEXT PRIMARY KEY,
                    scope_key TEXT NOT NULL,
                    category TEXT NOT NULL,
                    mem_value TEXT NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS knowledge_graph (
                    id TEXT PRIMARY KEY,
                    from_node TEXT NOT NULL,
                    relation TEXT NOT NULL,
                    to_node TEXT NOT NULL,
                    rationale TEXT NOT NULL,
                    verified_fix TEXT NOT NULL,
                    workspace_slug TEXT NOT NULL,
                    timestamp_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_obs_ts ON observations(timestamp_ms DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_kg_nodes ON knowledge_graph(from_node, to_node)")
            val createdFts5 = runCatching {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS observations_fts USING fts5(
                        obs_id UNINDEXED,
                        workspace_scope,
                        tool_name,
                        summary,
                        tags,
                        file_path
                    )
                    """.trimIndent(),
                )
            }.isSuccess
            if (!createdFts5) {
                ftsTableAvailable = runCatching {
                    db.execSQL(
                        """
                        CREATE VIRTUAL TABLE IF NOT EXISTS observations_fts USING fts4(
                            obs_id,
                            workspace_scope,
                            tool_name,
                            summary,
                            tags,
                            file_path
                        )
                        """.trimIndent(),
                    )
                }.isSuccess
            }
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    suspend fun recordToolObservation(
        sessionId: String,
        workspaceScope: String,
        toolName: String,
        target: String,
        rawOutput: String,
        tags: String = "",
    ): MemoryObservation = withContext(Dispatchers.IO) {
        val compressed = compressObservation(toolName, target, rawOutput)
        val redactedTags = CommandSafetyValidator.redactSecrets(tags).take(120)
        val cleanTarget = CommandSafetyValidator.redactSecrets(target).take(180)
        val obs = MemoryObservation(
            id = "obs_${System.nanoTime()}",
            sessionId = sessionId,
            layer = MemoryLayer.OBSERVATION,
            workspaceScope = workspaceScope,
            toolName = toolName,
            summary = compressed,
            tags = redactedTags,
            filePath = cleanTarget,
            timestampMs = System.currentTimeMillis(),
        )
        insertObservation(obs)
        refreshSnapshotFlows()
        obs
    }

    suspend fun upsertUserProjectMemory(
        scopeKey: String,
        category: String,
        key: String,
        value: String,
    ) = withContext(Dispatchers.IO) {
        val redactedVal = CommandSafetyValidator.redactSecrets(value).take(500)
        val cleanKey = "${scopeKey.trim()}:${category.trim()}:${key.trim()}"
        val db = helper.writableDatabase
        val cv = ContentValues().apply {
            put("mem_key", cleanKey)
            put("scope_key", scopeKey.trim())
            put("category", category.trim())
            put("mem_value", redactedVal)
            put("updated_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("user_project_memory", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

        // Mirror into Layer 2 observation for hybrid FTS retrieval
        insertObservation(
            MemoryObservation(
                id = "mem2_${cleanKey.hashCode()}_${System.currentTimeMillis()}",
                sessionId = "persistent",
                layer = MemoryLayer.USER_PROJECT,
                workspaceScope = scopeKey,
                toolName = "mem0:$category",
                summary = "$key = $redactedVal",
                tags = category,
                filePath = key,
                timestampMs = System.currentTimeMillis(),
            ),
        )
        refreshSnapshotFlows()
    }

    suspend fun listUserProjectMemories(scopeKey: String? = null, limit: Int = 20): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            val db = helper.readableDatabase
            val sql = if (scopeKey.isNullOrBlank()) {
                "SELECT mem_key, mem_value FROM user_project_memory ORDER BY updated_at DESC LIMIT ?"
            } else {
                "SELECT mem_key, mem_value FROM user_project_memory WHERE scope_key = ? OR scope_key = 'global' ORDER BY updated_at DESC LIMIT ?"
            }
            val args = if (scopeKey.isNullOrBlank()) arrayOf(limit.toString()) else arrayOf(scopeKey, limit.toString())
            val out = mutableListOf<Pair<String, String>>()
            db.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    out += c.getString(0) to c.getString(1)
                }
            }
            out
        }

    suspend fun linkGraphEdge(
        fromNode: String,
        relation: String,
        toNode: String,
        rationale: String,
        verifiedFix: String = "",
        workspaceSlug: String = "",
    ): KnowledgeGraphEdge = withContext(Dispatchers.IO) {
        val cleanFrom = CommandSafetyValidator.redactSecrets(fromNode).take(160)
        val cleanTo = CommandSafetyValidator.redactSecrets(toNode).take(160)
        val cleanRationale = CommandSafetyValidator.redactSecrets(rationale).take(360)
        val cleanFix = CommandSafetyValidator.redactSecrets(verifiedFix).take(360)
        val edge = KnowledgeGraphEdge(
            id = "kg_${System.nanoTime()}",
            fromNode = cleanFrom,
            relation = relation.uppercase().take(48),
            toNode = cleanTo,
            rationale = cleanRationale,
            verifiedFix = cleanFix,
            workspaceSlug = workspaceSlug,
            timestampMs = System.currentTimeMillis(),
        )
        val db = helper.writableDatabase
        val cv = ContentValues().apply {
            put("id", edge.id)
            put("from_node", edge.fromNode)
            put("relation", edge.relation)
            put("to_node", edge.toNode)
            put("rationale", edge.rationale)
            put("verified_fix", edge.verifiedFix)
            put("workspace_slug", edge.workspaceSlug)
            put("timestamp_ms", edge.timestampMs)
        }
        db.insertWithOnConflict("knowledge_graph", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

        // Index graph edge in observations FTS so hybrid search finds fixes immediately
        insertObservation(
            MemoryObservation(
                id = "obs_kg_${edge.id}",
                sessionId = "graph",
                layer = MemoryLayer.KNOWLEDGE_GRAPH,
                workspaceScope = workspaceSlug.ifBlank { "global" },
                toolName = "cognee:${edge.relation}",
                summary = "${edge.fromNode} -[${edge.relation}]-> ${edge.toNode}: ${edge.rationale} ${edge.verifiedFix}".trim(),
                tags = edge.relation,
                filePath = edge.toNode,
                timestampMs = edge.timestampMs,
            ),
        )
        refreshSnapshotFlows()
        edge
    }

    suspend fun queryRelatedGraph(query: String, limit: Int = 10): List<KnowledgeGraphEdge> =
        withContext(Dispatchers.IO) {
            val tokens = extractKeywords(query)
            val db = helper.readableDatabase
            val out = mutableListOf<KnowledgeGraphEdge>()
            if (tokens.isEmpty()) {
                db.rawQuery(
                    "SELECT id, from_node, relation, to_node, rationale, verified_fix, workspace_slug, timestamp_ms FROM knowledge_graph ORDER BY timestamp_ms DESC LIMIT ?",
                    arrayOf(limit.toString()),
                ).use { c ->
                    while (c.moveToNext()) out += cursorToEdge(c)
                }
            } else {
                val clauses = tokens.joinToString(" OR ") {
                    "(from_node LIKE ? OR to_node LIKE ? OR rationale LIKE ? OR verified_fix LIKE ?)"
                }
                val args = tokens.flatMap { t ->
                    val pat = "%$t%"
                    listOf(pat, pat, pat, pat)
                } + limit.toString()
                db.rawQuery(
                    "SELECT id, from_node, relation, to_node, rationale, verified_fix, workspace_slug, timestamp_ms FROM knowledge_graph WHERE $clauses ORDER BY timestamp_ms DESC LIMIT ?",
                    args.toTypedArray(),
                ).use { c ->
                    while (c.moveToNext()) out += cursorToEdge(c)
                }
            }
            _recentGraphEdges.value = out.take(12)
            out
        }

    suspend fun searchHybrid(query: String, limit: Int = 10): List<MemoryObservation> =
        withContext(Dispatchers.IO) {
            val keywords = extractKeywords(query)
            val db = helper.readableDatabase
            val results = mutableListOf<MemoryObservation>()

            if (keywords.isNotEmpty()) {
                val ftsQuery = keywords.joinToString(" OR ") { "\"${it.replace("\"", "")}\"" }
                val ftsHits = runCatching {
                    val ids = mutableListOf<String>()
                    db.rawQuery(
                        "SELECT obs_id FROM observations_fts WHERE observations_fts MATCH ? LIMIT ?",
                        arrayOf(ftsQuery, limit.toString()),
                    ).use { c ->
                        while (c.moveToNext()) ids += c.getString(0)
                    }
                    ids
                }.getOrDefault(emptyList())

                if (ftsHits.isNotEmpty()) {
                    val placeholders = ftsHits.joinToString(",") { "?" }
                    db.rawQuery(
                        "SELECT id, session_id, layer, workspace_scope, tool_name, summary, tags, file_path, timestamp_ms FROM observations WHERE id IN ($placeholders) ORDER BY timestamp_ms DESC",
                        ftsHits.toTypedArray(),
                    ).use { c ->
                        while (c.moveToNext()) results += cursorToObservation(c)
                    }
                }
            }

            if (results.size < limit) {
                val seen = results.map { it.id }.toHashSet()
                if (keywords.isNotEmpty()) {
                    val likeClause = keywords.joinToString(" OR ") { "(summary LIKE ? OR file_path LIKE ? OR tags LIKE ?)" }
                    val likeArgs = keywords.flatMap { val p = "%$it%"; listOf(p, p, p) } + limit.toString()
                    db.rawQuery(
                        "SELECT id, session_id, layer, workspace_scope, tool_name, summary, tags, file_path, timestamp_ms FROM observations WHERE $likeClause ORDER BY timestamp_ms DESC LIMIT ?",
                        likeArgs.toTypedArray(),
                    ).use { c ->
                        while (c.moveToNext()) {
                            val obs = cursorToObservation(c)
                            if (seen.add(obs.id)) results += obs
                        }
                    }
                } else {
                    db.rawQuery(
                        "SELECT id, session_id, layer, workspace_scope, tool_name, summary, tags, file_path, timestamp_ms FROM observations ORDER BY timestamp_ms DESC LIMIT ?",
                        arrayOf(limit.toString()),
                    ).use { c ->
                        while (c.moveToNext()) {
                            val obs = cursorToObservation(c)
                            if (seen.add(obs.id)) results += obs
                        }
                    }
                }
            }

            val finalHits = results.take(limit)
            _recentHits.value = finalHits
            finalHits
        }

    suspend fun buildSessionStartContext(workspaceSlug: String, queryHint: String): String =
        withContext(Dispatchers.IO) {
            val obsHits = searchHybrid(queryHint.ifBlank { workspaceSlug }, limit = 6)
            val userMem = listUserProjectMemories(workspaceSlug, limit = 8)
            val graphEdges = queryRelatedGraph(queryHint.ifBlank { workspaceSlug }, limit = 5)

            if (obsHits.isEmpty() && userMem.isEmpty() && graphEdges.isEmpty()) {
                return@withContext ""
            }
            buildString {
                appendLine("### 3-Layer Persistent Memory & Knowledge Graph Index")
                if (userMem.isNotEmpty()) {
                    appendLine("- **User/Project Memory (L2):**")
                    userMem.forEach { (k, v) -> appendLine("  - `$k`: $v") }
                }
                if (graphEdges.isNotEmpty()) {
                    appendLine("- **Code & Decision Graph (L3 Verified Fixes / Rationale):**")
                    graphEdges.forEach { e ->
                        val fixSuffix = if (e.verifiedFix.isNotBlank()) " | VerifiedFix: ${e.verifiedFix}" else ""
                        appendLine("  - `${e.fromNode}` -[${e.relation}]-> `${e.toNode}` (${e.rationale}$fixSuffix)")
                    }
                }
                if (obsHits.isNotEmpty()) {
                    appendLine("- **Recent Observations (L1 Compressed):**")
                    obsHits.forEach { o ->
                        appendLine("  - [${o.toolName}] ${o.summary.take(150)}")
                    }
                }
            }.trimEnd()
        }

    private fun insertObservation(obs: MemoryObservation) {
        val db = helper.writableDatabase
        val cv = ContentValues().apply {
            put("id", obs.id)
            put("session_id", obs.sessionId)
            put("layer", obs.layer.name)
            put("workspace_scope", obs.workspaceScope)
            put("tool_name", obs.toolName)
            put("summary", obs.summary)
            put("tags", obs.tags)
            put("file_path", obs.filePath)
            put("timestamp_ms", obs.timestampMs)
        }
        db.insertWithOnConflict("observations", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

        runCatching {
            val ftsCv = ContentValues().apply {
                put("obs_id", obs.id)
                put("workspace_scope", obs.workspaceScope)
                put("tool_name", obs.toolName)
                put("summary", obs.summary)
                put("tags", obs.tags)
                put("file_path", obs.filePath)
            }
            db.insert("observations_fts", null, ftsCv)
        }

        // Keep observation table bounded for fast mobile storage (~600 rows)
        runCatching {
            db.execSQL(
                "DELETE FROM observations WHERE id NOT IN (SELECT id FROM observations ORDER BY timestamp_ms DESC LIMIT 600)",
            )
        }
    }

    private fun refreshSnapshotFlows() {
        runCatching {
            val db = helper.readableDatabase
            val obsList = mutableListOf<MemoryObservation>()
            db.rawQuery(
                "SELECT id, session_id, layer, workspace_scope, tool_name, summary, tags, file_path, timestamp_ms FROM observations ORDER BY timestamp_ms DESC LIMIT 8",
                null,
            ).use { c ->
                while (c.moveToNext()) obsList += cursorToObservation(c)
            }
            _recentHits.value = obsList

            val edgeList = mutableListOf<KnowledgeGraphEdge>()
            db.rawQuery(
                "SELECT id, from_node, relation, to_node, rationale, verified_fix, workspace_slug, timestamp_ms FROM knowledge_graph ORDER BY timestamp_ms DESC LIMIT 8",
                null,
            ).use { c ->
                while (c.moveToNext()) edgeList += cursorToEdge(c)
            }
            _recentGraphEdges.value = edgeList
        }
    }

    private fun compressObservation(toolName: String, target: String, rawOutput: String): String {
        val redacted = CommandSafetyValidator.redactSecrets(rawOutput).replace('\n', ' ').replace(Regex("""\s+"""), " ").trim()
        val prefix = if (target.isNotBlank()) "$toolName($target): " else "$toolName: "
        return (prefix + redacted).take(260)
    }

    private fun extractKeywords(text: String): List<String> =
        Regex("""[A-Za-z0-9_.\-]{3,}""")
            .findAll(text.lowercase())
            .map { it.value }
            .filterNot { it in STOPWORDS }
            .distinct()
            .take(6)
            .toList()

    private fun cursorToObservation(c: android.database.Cursor): MemoryObservation = MemoryObservation(
        id = c.getString(0),
        sessionId = c.getString(1),
        layer = runCatching { MemoryLayer.valueOf(c.getString(2)) }.getOrDefault(MemoryLayer.OBSERVATION),
        workspaceScope = c.getString(3),
        toolName = c.getString(4),
        summary = c.getString(5),
        tags = c.getString(6),
        filePath = c.getString(7),
        timestampMs = c.getLong(8),
    )

    private fun cursorToEdge(c: android.database.Cursor): KnowledgeGraphEdge = KnowledgeGraphEdge(
        id = c.getString(0),
        fromNode = c.getString(1),
        relation = c.getString(2),
        toNode = c.getString(3),
        rationale = c.getString(4),
        verifiedFix = c.getString(5),
        workspaceSlug = c.getString(6),
        timestampMs = c.getLong(7),
    )

    companion object {
        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "into", "your", "are", "was", "have",
            "use", "make", "code", "file", "app", "please", "fix", "build", "run",
        )
    }
}
