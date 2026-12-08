package com.vsultra.app.core.runtime

import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.RuntimePortRole
import com.vsultra.app.domain.RuntimeRegistryEntry
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class PersistedRuntimeRegistry(storage: InternalStorageManager) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val registryFile = File(storage.internalRuntimeDir, "port_runtime_registry.json")
    private val entries = ConcurrentHashMap<String, RuntimeRegistryEntry>()

    private val _records = MutableStateFlow<List<RuntimeRegistryEntry>>(emptyList())
    val records: StateFlow<List<RuntimeRegistryEntry>> = _records.asStateFlow()

    init {
        loadFromDisk()
    }

    private fun keyOf(workspaceId: String, role: RuntimePortRole): String =
        "${workspaceId}_${role.name}"

    fun upsert(entry: RuntimeRegistryEntry) {
        entries[keyOf(entry.workspaceId, entry.role)] = entry
        persistToDisk()
    }

    fun updateState(
        workspaceId: String,
        role: RuntimePortRole,
        state: RuntimeLifecycleState,
        error: String? = null,
        healthCode: Int? = null,
        logs: List<String>? = null,
    ) {
        val k = keyOf(workspaceId, role)
        val existing = entries[k] ?: return
        entries[k] = existing.copy(
            state = state,
            lastCheckedAt = System.currentTimeMillis(),
            lastError = error,
            lastHealthCode = healthCode ?: existing.lastHealthCode,
            recentLogs = logs ?: existing.recentLogs,
        )
        persistToDisk()
    }

    fun findByWorkspaceAndRole(workspaceId: String, role: RuntimePortRole): RuntimeRegistryEntry? =
        entries[keyOf(workspaceId, role)]

    fun findPreferredPort(workspaceId: String, role: RuntimePortRole): Int? =
        entries[keyOf(workspaceId, role)]?.allocatedPort?.takeIf { it in 1024..65535 }

    fun allEntries(): List<RuntimeRegistryEntry> =
        entries.values.sortedWith(compareBy<RuntimeRegistryEntry> { it.workspaceSlug }.thenBy { it.role.ordinal })

    fun entriesForWorkspace(workspaceId: String): List<RuntimeRegistryEntry> =
        entries.values.filter { it.workspaceId == workspaceId }.sortedBy { it.role.ordinal }

    private fun loadFromDisk() {
        if (!registryFile.exists()) return
        runCatching {
            val parsed = json.decodeFromString<List<RuntimeRegistryEntry>>(registryFile.readText())
            parsed.forEach { item ->
                // Honest cold-start reconciliation: never claim a previously running local socket is still live until re-probed.
                val reconciledState = if (item.state in setOf(RuntimeLifecycleState.RUNNING, RuntimeLifecycleState.READY, RuntimeLifecycleState.STARTING)) {
                    RuntimeLifecycleState.UNREACHABLE
                } else {
                    item.state
                }
                entries[keyOf(item.workspaceId, item.role)] = item.copy(state = reconciledState)
            }
            _records.value = allEntries()
        }
    }

    @Synchronized
    private fun persistToDisk() {
        val snapshot = allEntries()
        _records.value = snapshot
        runCatching {
            registryFile.parentFile?.mkdirs()
            registryFile.writeText(json.encodeToString(snapshot))
        }
    }
}
