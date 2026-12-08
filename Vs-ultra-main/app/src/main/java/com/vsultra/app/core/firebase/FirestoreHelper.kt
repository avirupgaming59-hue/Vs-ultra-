package com.vsultra.app.core.firebase

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import com.vsultra.app.R
import com.vsultra.app.domain.CloudBackupManifestDoc
import com.vsultra.app.domain.CloudSpringCheckpointDoc
import com.vsultra.app.domain.CloudWorkspaceDoc
import com.vsultra.app.domain.SpringCheckpoint
import com.vsultra.app.domain.UserAccountDoc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

fun handleFirestoreError(exception: Throwable, operationType: OperationType, path: String?): String {
    val causes = generateSequence(exception) { it.cause }
    val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
        ?: causes.firstOrNull { it !is CancellationException }
        ?: exception

    val currentUser = runCatching { Firebase.auth?.currentUser }.getOrNull()
    val providerInfoList = currentUser?.providerData?.map { provider ->
        JSONObject().apply {
            put("providerId", provider.providerId)
            put("email", provider.email)
        }
    } ?: emptyList()

    val authInfoJson = JSONObject().apply {
        put("userId", currentUser?.uid)
        put("email", currentUser?.email)
        put("emailVerified", currentUser?.isEmailVerified)
        put("tenantId", currentUser?.tenantId)
        put("providerInfo", JSONArray(providerInfoList))
    }

    val errorInfoJson = JSONObject().apply {
        put("error", rootError.message ?: rootError.toString())
        put("operationType", operationType.value)
        put("path", path)
        put("authInfo", authInfoJson)
    }

    val jsonString = errorInfoJson.toString()
    Log.e("FirestoreError", "Firestore Error: $jsonString")
    return jsonString
}

class FirestoreSyncRepository(
    private val db: FirebaseFirestore?,
    private val auth: FirebaseAuth?,
) {
    val isAvailable: Boolean get() = db != null && auth != null

    companion object {
        fun safeCreate(context: Context): FirestoreSyncRepository =
            try {
                val appCtx = context.applicationContext
                val dbId = appCtx.getString(R.string.firestore_database_id)
                val firestore = FirebaseFirestore.getInstance(dbId)
                val firebaseAuth = Firebase.auth
                FirestoreSyncRepository(firestore, firebaseAuth)
            } catch (e: Exception) {
                Log.w("FirestoreSyncRepo", "Firebase unavailable (running in local offline mode): ${e.message}")
                FirestoreSyncRepository(null, null)
            }
    }

    private fun requireDb(): FirebaseFirestore =
        db ?: throw IllegalStateException("Firebase Firestore is unavailable (missing google-services.json).")

    private fun requireUserId(): String =
        auth?.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    fun observeUserAccount(): Flow<UserAccountDoc?> = flow {
        val uid = requireUserId()
        val path = "users/$uid"
        emitAll(
            requireDb().collection("users").document(uid)
                .snapshots()
                .map { snap -> snap.toObject(UserAccountDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth?.currentUser?.uid == uid) handleFirestoreError(fsErr ?: error, OperationType.GET, path)
                    throw error
                },
        )
    }

    fun observeWorkspaces(): Flow<List<CloudWorkspaceDoc>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/workspaces"
        emitAll(
            requireDb().collection("users").document(uid).collection("workspaces")
                .snapshots()
                .map { snap -> snap.toObjects(CloudWorkspaceDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth?.currentUser?.uid == uid) handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    throw error
                },
        )
    }

    fun observeBackupManifests(): Flow<List<CloudBackupManifestDoc>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/backupManifests"
        emitAll(
            requireDb().collection("users").document(uid).collection("backupManifests")
                .snapshots()
                .map { snap -> snap.toObjects(CloudBackupManifestDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth?.currentUser?.uid == uid) handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    throw error
                },
        )
    }

    suspend fun upsertUserAccount(
        email: String,
        displayName: String,
        role: String,
        ownerVaultConfigured: Boolean,
        ownerSaltB64: String? = null,
        ownerVerifierHash: String? = null,
    ): Result<Unit> {
        val docPath = "users/${auth?.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val ref = requireDb().collection("users").document(uid)
            val existing = ref.get().await()
            val cleanRole = if (role == "OWNER") "OWNER" else "USER"
            if (!existing.exists()) {
                val payload = mapOf(
                    "userId" to uid,
                    "email" to email.take(254),
                    "displayName" to displayName.ifBlank { "Developer" }.take(120),
                    "role" to cleanRole,
                    "ownerVaultConfigured" to ownerVaultConfigured,
                    "ownerSaltB64" to ownerSaltB64?.take(128),
                    "ownerVerifierHash" to ownerVerifierHash?.take(128),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                ref.set(payload).await()
            } else {
                val updates = mapOf(
                    "email" to email.take(254),
                    "displayName" to displayName.ifBlank { "Developer" }.take(120),
                    "role" to cleanRole,
                    "ownerVaultConfigured" to ownerVaultConfigured,
                    "ownerSaltB64" to ownerSaltB64?.take(128),
                    "ownerVerifierHash" to ownerVerifierHash?.take(128),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                ref.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun upsertWorkspaceRecord(docId: String, doc: CloudWorkspaceDoc): Result<Unit> {
        val docPath = "users/${auth?.currentUser?.uid ?: "unauthenticated"}/workspaces/$docId"
        return try {
            val uid = requireUserId()
            val cleanId = docId.replace(Regex("[^a-zA-Z0-9_\\-:.]"), "_").take(128).ifBlank { "ws_default" }
            val ref = requireDb().collection("users").document(uid).collection("workspaces").document(cleanId)
            val snap = ref.get().await()
            if (!snap.exists()) {
                val payload = mapOf(
                    "userId" to uid,
                    "workspaceSlug" to doc.workspaceSlug.take(80).ifBlank { "workspace" },
                    "name" to doc.name.take(120).ifBlank { "Workspace" },
                    "mode" to doc.mode,
                    "endpointUrl" to doc.endpointUrl.take(500).ifBlank { "http://127.0.0.1:8081" },
                    "localhostPort" to doc.localhostPort.coerceIn(0L, 65535L),
                    "runtimeKind" to doc.runtimeKind.take(60),
                    "environmentScope" to doc.environmentScope,
                    "projectId" to doc.projectId.take(128).ifBlank { "proj_default" },
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                ref.set(payload).await()
            } else {
                ref.update(
                    mapOf(
                        "workspaceSlug" to doc.workspaceSlug.take(80).ifBlank { "workspace" },
                        "name" to doc.name.take(120).ifBlank { "Workspace" },
                        "mode" to doc.mode,
                        "endpointUrl" to doc.endpointUrl.take(500).ifBlank { "http://127.0.0.1:8081" },
                        "localhostPort" to doc.localhostPort.coerceIn(0L, 65535L),
                        "runtimeKind" to doc.runtimeKind.take(60),
                        "environmentScope" to doc.environmentScope,
                        "projectId" to doc.projectId.take(128).ifBlank { "proj_default" },
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveSpringCheckpoint(checkpoint: SpringCheckpoint): Result<Unit> {
        val docPath = "users/${auth?.currentUser?.uid ?: "unauthenticated"}/springCheckpoints/${checkpoint.taskId}"
        return try {
            val uid = requireUserId()
            val cleanId = checkpoint.taskId.replace(Regex("[^a-zA-Z0-9_\\-:.]"), "_").take(128).ifBlank { "task_0" }
            val ref = requireDb().collection("users").document(uid).collection("springCheckpoints").document(cleanId)
            val existing = ref.get().await()
            if (!existing.exists()) {
                val payload = mapOf(
                    "userId" to uid,
                    "taskId" to cleanId,
                    "projectId" to checkpoint.projectId.take(128).ifBlank { "proj_default" },
                    "workspaceId" to checkpoint.workspaceId.take(128).ifBlank { "ws_default" },
                    "environmentScope" to checkpoint.environmentScope.name,
                    "taskSummary" to checkpoint.taskSummary.take(500).ifBlank { "Task" },
                    "currentStep" to checkpoint.currentStep.take(200).ifBlank { "Initialized" },
                    "phase" to checkpoint.phase.name,
                    "lastError" to checkpoint.lastError?.take(1000),
                    "completedKeysCount" to checkpoint.completedIdempotencyKeys.size.toLong(),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                ref.set(payload).await()
            } else {
                val updates = mapOf(
                    "taskId" to cleanId,
                    "projectId" to checkpoint.projectId.take(128).ifBlank { "proj_default" },
                    "workspaceId" to checkpoint.workspaceId.take(128).ifBlank { "ws_default" },
                    "environmentScope" to checkpoint.environmentScope.name,
                    "taskSummary" to checkpoint.taskSummary.take(500).ifBlank { "Task" },
                    "currentStep" to checkpoint.currentStep.take(200).ifBlank { "Initialized" },
                    "phase" to checkpoint.phase.name,
                    "lastError" to checkpoint.lastError?.take(1000),
                    "completedKeysCount" to checkpoint.completedIdempotencyKeys.size.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                ref.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveBackupManifest(
        backupId: String,
        packageType: String,
        sha256Checksum: String,
        includedCount: Int,
        excludedCount: Int,
        encryptedInternalIncluded: Boolean,
        summaryNote: String,
    ): Result<Unit> {
        val docPath = "users/${auth?.currentUser?.uid ?: "unauthenticated"}/backupManifests/$backupId"
        return try {
            val uid = requireUserId()
            val cleanId = backupId.replace(Regex("[^a-zA-Z0-9_\\-:.]"), "_").take(128).ifBlank { "bk_1" }
            val ref = requireDb().collection("users").document(uid).collection("backupManifests").document(cleanId)
            val payload = mapOf(
                "userId" to uid,
                "packageType" to packageType,
                "sha256Checksum" to sha256Checksum.take(64).padEnd(64, '0'),
                "includedCount" to includedCount.toLong().coerceAtLeast(0L),
                "excludedCount" to excludedCount.toLong().coerceAtLeast(0L),
                "encryptedInternalIncluded" to encryptedInternalIncluded,
                "summaryNote" to summaryNote.take(500).ifBlank { "Backup completed" },
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            ref.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }
}
