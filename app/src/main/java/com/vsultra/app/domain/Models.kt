package com.vsultra.app.domain

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import com.vsultra.app.ui.theme.ThemePreset
import kotlinx.serialization.Serializable

enum class AppTab(val label: String) {
    SERVERS("Servers"),
    TERMINAL("Terminal"),
    FILES("Files"),
    AI_CHAT("AI Chat"),
    SETTINGS("Settings"),
    WORKSPACE("Workspace"),
}

enum class ConnectionMode(val label: String, val subtitle: String) {
    BUILTIN_WORKBENCH("Built-in VS Code Workbench", "Self-contained in-app Web IDE with local Explorer, Terminal & Preview"),
    DIRECT_CODE_SERVER("Remote / Local code-server", "Connect to remote code-server, OpenVSCode Server, or Termux fallback"),
    GITHUB_CODESPACES("GitHub Codespaces", "Authenticate with GitHub and launch remote Codespace Workbench"),
    VSCODE_DEV("VS Code Web / Tunnel", "Connect to remote vscode.dev or authenticated VS Code Tunnel"),
    CUSTOM_URL("Custom Workbench URL", "Open any genuine remote VS Code-compatible endpoint in WebView"),
}

enum class LocalhostRuntimeKind(val label: String) {
    BUILTIN_INAPP_WORKBENCH("Built-in In-App Web IDE (Default)"),
    REMOTE_SERVER_PRIMARY("Remote code-server / OpenVSCode (Primary)"),
    EXTERNAL_TERMUX_CODE_SERVER("Termux code-server (Optional)"),
    BUILTIN_DEV_PREVIEW("Localhost Dev Server (No Workbench)"),
    REMOTE_CLOUD_IDE("Remote Cloud VS Code / Codespaces"),
}

enum class WorkbenchKind(val label: String) {
    BUILTIN_INAPP_WORKBENCH("Built-in VS Code Workbench"),
    REMOTE_CODE_SERVER("Remote VS Code / code-server"),
    TERMUX_CODE_SERVER("Termux code-server (Optional)"),
    VSCODE_TUNNEL_WEB("VS Code Tunnel / vscode.dev"),
    GITHUB_CODESPACES("GitHub Codespaces"),
}

enum class RuntimeLifecycleState(val label: String) {
    RUNTIME_MISSING("Runtime Missing"),
    AUTHENTICATION_REQUIRED("Authentication Required"),
    STARTING("Starting"),
    RUNNING("Running"),
    UNREACHABLE("Unreachable"),
    CRASHED("Crashed"),
    READY("Ready"),
}

enum class RuntimePortRole(val label: String) {
    WORKBENCH("VS Code Workbench"),
    WORKSPACE_API("Workspace API"),
    PROJECT_DEV_SERVER("Project Dev Server"),
    GATEWAY_PROXY("Secure Gateway Proxy"),
}

enum class EnvironmentScope(val label: String) {
    USER_FACING("USER_FACING"),
    INTERNAL_AI("INTERNAL_AI"),
}

@Serializable
data class RuntimeRegistryEntry(
    val runtimeId: String,
    val workspaceId: String,
    val serverId: String,
    val workspaceSlug: String,
    val environmentScope: EnvironmentScope,
    val role: RuntimePortRole,
    val allocatedPort: Int,
    val endpointUrl: String,
    val state: RuntimeLifecycleState,
    val lastHealthCode: Int = 0,
    val lastCheckedAt: Long = System.currentTimeMillis(),
    val lastError: String? = null,
    val recentLogs: List<String> = emptyList(),
)

@Serializable
data class ServerProfile(
    val id: String,
    val name: String,
    val url: String,
    val mode: ConnectionMode,
    val workspaceSlug: String,
    val projectId: String,
    val workspaceId: String = "ws_$workspaceSlug",
    val localhostPort: Int = 0,
    val apiPort: Int = 0,
    val runtimeKind: LocalhostRuntimeKind = LocalhostRuntimeKind.REMOTE_SERVER_PRIMARY,
    val workbenchKind: WorkbenchKind = WorkbenchKind.REMOTE_CODE_SERVER,
    val remoteFolderPath: String = "",
    val requiresDevServer: Boolean = true,
    val autoStartLocalhost: Boolean = true,
    val authUsername: String = "",
    val isDefault: Boolean = false,
    val environmentScope: EnvironmentScope = EnvironmentScope.USER_FACING,
    val runtimeState: RuntimeLifecycleState = RuntimeLifecycleState.UNREACHABLE,
    val isHealthy: Boolean = false,
    val lastLatencyMs: Long = 0L,
    val lastError: String? = null,
    val lastUpdatedAt: Long = System.currentTimeMillis(),
)

data class WorkbenchLaunchVerification(
    val profile: ServerProfile,
    val state: RuntimeLifecycleState,
    val workspaceId: String,
    val workspaceDirPath: String,
    val targetWorkbenchUrl: String,
    val workbenchVerified: Boolean,
    val apiPort: Int,
    val apiHealthy: Boolean,
    val devServerPort: Int,
    val devServerHealthy: Boolean,
    val gatewayPort: Int,
    val summaryMessage: String,
    val remediationSteps: List<String> = emptyList(),
    val diagnosticLogs: List<String> = emptyList(),
)

@Serializable
data class WorkspaceSearchMatch(
    val relativePath: String,
    val matchType: String, // "filename" | "content"
    val lineNumber: Int = 0,
    val snippet: String = "",
)

@Serializable
data class WorkspaceFile(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean = false,
    val sizeBytes: Long = 0L,
    val modifiedAt: Long = 0L,
    val language: String = "Text",
    val previewContent: String = "",
)

@Serializable
data class LocalServerStatus(
    val port: Int,
    val workspaceSlug: String,
    val projectId: String,
    val environmentScope: EnvironmentScope,
    val isRunning: Boolean,
    val role: RuntimePortRole = RuntimePortRole.PROJECT_DEV_SERVER,
    val healthStatus: String = "STOPPED",
    val lifecycleState: RuntimeLifecycleState = RuntimeLifecycleState.UNREACHABLE,
    val url: String = "http://127.0.0.1:$port",
    val startedAt: Long = 0L,
    val requestCount: Long = 0L,
    val logs: List<String> = emptyList(),
)

enum class TerminalEnvironment(val label: String) {
    USER_SHELL("User Sandbox"),
    TERMUX_IPC("Termux Bridge"),
    AI_INTERNAL("AI Internal (Restricted)"),
}

@Serializable
data class TerminalOutputLine(
    val id: String,
    val text: String,
    val isError: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
data class TerminalSessionState(
    val id: String,
    val title: String,
    val environment: TerminalEnvironment,
    val workingDir: String,
    val lines: List<TerminalOutputLine> = emptyList(),
)

enum class ChatRole(val label: String, val shortDesc: String) {
    ARCHITECT("Architect", "Designs workspaces, architecture & multi-step plans"),
    DEBUGGER("Debugger", "Diagnoses build/runtime logs, ports & crashes"),
    CODER("Coder", "Reads, writes & patches workspace files safely"),
    SECURITY("Security Guard", "Audits Owner crypto, Firebase rules & isolation"),
}

enum class AiExecutionMode(val label: String) {
    STANDARD("Standard"),
    PLAN("Plan Mode"),
    MAX("Max Mode"),
}

@Serializable
data class AgentExecutionStep(
    val id: String,
    val stepIndex: Int,
    val toolName: String,
    val targetScope: String,
    val detail: String,
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
data class PendingToolConfirmation(
    val id: String,
    val title: String,
    val reason: String,
    val commandOrTarget: String,
    val toolName: String,
    val argsJson: String,
    val scope: EnvironmentScope = EnvironmentScope.USER_FACING,
    val workspaceSlugOrProjectId: String = "",
)

@Serializable
data class ChatMessage(
    val id: String,
    val role: String, // "user" | "assistant"
    val content: String,
    val modelName: String = "",
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
)

enum class SpringPhase(val label: String) {
    PLANNING("PLANNING"),
    EXECUTING("EXECUTING"),
    VERIFYING("VERIFYING"),
    PAUSED("PAUSED"),
    INTERRUPTED("INTERRUPTED"),
    RECOVERING("RECOVERING"),
    COMPLETED("COMPLETED"),
    FAILED("FAILED"),
}

@Serializable
data class SpringCheckpoint(
    val taskId: String,
    val projectId: String,
    val workspaceId: String,
    val environmentScope: EnvironmentScope,
    val taskSummary: String,
    val currentStep: String,
    val phase: SpringPhase,
    val completedIdempotencyKeys: List<String> = emptyList(),
    val pendingOperations: List<String> = emptyList(),
    val modifiedFiles: List<String> = emptyList(),
    val lastCommand: String = "",
    val lastBuildResult: String = "",
    val lastError: String? = null,
    val discontinuityReason: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class ModelCapability(
    val id: String,
    val provider: String,
    val displayName: String,
    val supportsStreaming: Boolean,
    val supportsStructuredJson: Boolean,
    val supportsToolCalling: Boolean,
    val contextWindowTokens: Int,
    val isOfflineCapable: Boolean,
)

@Serializable
enum class ProviderSlotId(val displayTitle: String, val tokenFormatHint: String) {
    PROVIDER_1("Provider 1", "AQ token format"),
    PROVIDER_2("Provider 2", "sk-master-pool format"),
    PROVIDER_3("Provider 3", "sk-xt format"),
}

@Serializable
enum class ProviderApiType(val label: String) {
    OPENAI_COMPATIBLE("OpenAI-Compatible (/v1)"),
    GEMINI_COMPATIBLE("Gemini-Compatible (/v1beta)"),
}

@Serializable
data class ProviderConfig(
    val slot: ProviderSlotId,
    val providerName: String,
    val baseUrl: String,
    val apiKey: String,
    val apiType: ProviderApiType,
    val enabled: Boolean = true,
) {
    val isConfigured: Boolean
        get() = enabled && baseUrl.isNotBlank() && apiKey.isNotBlank()
}

@Serializable
enum class ModelPricingTier(val label: String) {
    FREE("FREE"),
    PREMIUM("PREMIUM"),
}

@Serializable
enum class ModelStrengthCategory(val label: String) {
    COMPLEX_CODING("COMPLEX_CODING"),
    FAST_AUTOCOMPLETE("FAST_AUTOCOMPLETE"),
    TERMINAL_ERROR_FIX("TERMINAL_ERROR_FIX"),
    ARCHITECTURE_REASONING("ARCHITECTURE_REASONING"),
    GENERAL_CHAT("GENERAL_CHAT"),
}

@Serializable
data class DiscoveredAiModel(
    val id: String,
    val providerSlot: ProviderSlotId,
    val providerName: String,
    val apiType: ProviderApiType,
    val ownedBy: String = "",
    val contextWindow: Int = 32_768,
    val inputTokenLimit: Int = 32_768,
    val outputTokenLimit: Int = 8_192,
    val pricing: ModelPricingTier = ModelPricingTier.FREE,
    val modalities: List<String> = listOf("text", "code"),
    val supportsToolCalling: Boolean = true,
)

@Serializable
data class AnalyzedModelProfile(
    val model: DiscoveredAiModel,
    val strength: ModelStrengthCategory,
    val latencyMs: Long = 0L,
    val structuredJsonScore: Float = 0.8f,
    val codeAccuracyScore: Float = 0.8f,
    val supportsToolCalling: Boolean = true,
    val reachable: Boolean = true,
    val analyzedAt: Long = System.currentTimeMillis(),
    val notes: String = "",
)

data class AiDiscoveryStatus(
    val isDiscovering: Boolean = false,
    val isAnalyzing: Boolean = false,
    val lastUpdatedAt: Long = 0L,
    val summaryText: String = "No provider models discovered yet.",
    val providerErrors: Map<ProviderSlotId, String> = emptyMap(),
)

@Serializable
data class ServerTemplateDefinition(
    val id: String,
    val title: String,
    val runtime: String,
    val framework: String,
    val defaultPort: Int,
    val workspaceSubdir: String,
    val files: Map<String, String>,
    val healthEndpoint: String,
)

@Serializable
data class CommandKnowledgeEntry(
    val id: String,
    val name: String,
    val group: String,
    val syntax: String,
    val summary: String,
    val diagnosisTip: String,
    val isReadOnlySafe: Boolean,
)

enum class FirebaseAvailabilityState(val label: String) {
    AVAILABLE("Connected"),
    MISSING_CONFIG("Local Mode (google-services.json missing)"),
    UNAVAILABLE("Firebase Unavailable"),
}

enum class RestoreConflictPolicy(val label: String) {
    KEEP_EXISTING("Keep Existing"),
    OVERWRITE("Overwrite"),
    RESTORE_AS_COPY("Restore as Copy"),
}

@Serializable
data class BackupPackageSummary(
    val packageId: String,
    val filePath: String,
    val isOwnerEncryptedInternal: Boolean,
    val includedFilesCount: Int,
    val excludedItemsCount: Int,
    val sha256Checksum: String,
    val createdAt: Long,
    val note: String,
)

@Serializable
data class CodespaceRecord(
    val name: String,
    val displayName: String,
    val repositoryFullName: String,
    val state: String,
    val webUrl: String,
    val branch: String,
    val machineDisplay: String,
    val lastUsedAt: String = "",
)

enum class WorkspaceHubMode(val label: String, val subtitle: String) {
    GITHUB_CODESPACES("GitHub Codespaces", "Cloud *.github.dev desktop workbench"),
    AI_LOCALHOST("AI Localhost", "AI-orchestrated code-server 127.0.0.1"),
    BUILTIN_TERMINAL("Built-in Terminal", "PTY/Shell & custom local code-server"),
    PORT_PREVIEW("Active Port Preview", "Live localhost:<port> app preview"),
}

@Serializable
data class LocalCodeServerSession(
    val port: Int,
    val workspaceSlug: String,
    val workspaceDir: String,
    val workbenchUrl: String,
    val launchCommand: String,
    val isCodeServerBinaryRunning: Boolean = false,
    val hostFwdSpec: String = "",
    val mode: WorkspaceHubMode = WorkspaceHubMode.AI_LOCALHOST,
    val httpReady: Boolean = false,
    val exitCode: Int? = null,
    val startupDiagnostics: String = "",
    val fallbackPreviewUrl: String? = null,
)

@Serializable
data class GitHubRepoRecord(
    val id: Long,
    val fullName: String,
    val defaultBranch: String,
    val htmlUrl: String,
    val isPrivate: Boolean,
)

data class OwnerRoleState(
    val isSignedIn: Boolean = false,
    val uid: String = "",
    val email: String = "",
    val isVerifiedOwner: Boolean = false,
    val isSecurityCodeConfigured: Boolean = false,
    val isSessionUnlocked: Boolean = false,
    val failedAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L,
)

data class NotificationItem(
    val id: String,
    val severity: String, // "info" | "success" | "warning" | "error"
    val title: String,
    val detail: String,
    val timestamp: Long = System.currentTimeMillis(),
)

data class AppSettingsState(
    val themePreset: ThemePreset = ThemePreset.VSCODE_DARK,
    val pinLockEnabled: Boolean = false,
    val isPinConfigured: Boolean = false,
    val privacyShieldEnabled: Boolean = false,
    val selectedModelId: String = "gemini-2.5-flash",
    val fabXFraction: Float = 0.88f,
    val fabYFraction: Float = 0.78f,
    val foregroundKeepAliveEnabled: Boolean = false,
    val desktopUserAgentEnabled: Boolean = true,
    val cpuWakeLockEnabled: Boolean = false,
)

// --- FIRESTORE DATA MODELS (1:1 PARITY WITH firestore.rules) ---

@Keep
@IgnoreExtraProperties
data class UserAccountDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val email: String = "",
    val displayName: String = "",
    val role: String = "USER",
    val ownerVaultConfigured: Boolean = false,
    val ownerSaltB64: String? = null,
    val ownerVerifierHash: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class CloudWorkspaceDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val workspaceSlug: String = "",
    val name: String = "",
    val mode: String = "DIRECT_CODE_SERVER",
    val endpointUrl: String = "",
    val localhostPort: Long = 8081L,
    val runtimeKind: String = "REMOTE_SERVER_PRIMARY",
    val environmentScope: String = "USER_FACING",
    val projectId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class CloudSpringCheckpointDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val taskId: String = "",
    val projectId: String = "",
    val workspaceId: String = "",
    val environmentScope: String = "USER_FACING",
    val taskSummary: String = "",
    val currentStep: String = "",
    val phase: String = "EXECUTING",
    val lastError: String? = null,
    val completedKeysCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class CloudBackupManifestDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val packageType: String = "ORDINARY_BACKUP",
    val sha256Checksum: String = "",
    val includedCount: Long = 0L,
    val excludedCount: Long = 0L,
    val encryptedInternalIncluded: Boolean = false,
    val summaryNote: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)
