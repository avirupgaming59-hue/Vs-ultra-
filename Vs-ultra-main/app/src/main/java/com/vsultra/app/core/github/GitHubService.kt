package com.vsultra.app.core.github

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.domain.CodespaceRecord
import com.vsultra.app.domain.GitHubRepoRecord
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class DeviceCodePrompt(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresInSec: Int,
    val intervalSec: Int,
)

class GitHubService(
    context: Context,
    private val apiBaseUrl: String = "$apiBaseUrl",
    private val oauthBaseUrl: String = "https://github.com",
) {
    private val prefs: SharedPreferences = createSecurePrefs(context.applicationContext)
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    fun getStoredToken(): String = prefs.getString(KEY_TOKEN, "").orEmpty()

    fun getStoredUsername(): String = prefs.getString(KEY_USERNAME, "").orEmpty()

    fun saveToken(token: String, username: String = "") {
        prefs.edit()
            .putString(KEY_TOKEN, token.trim())
            .apply {
                if (username.isNotBlank()) putString(KEY_USERNAME, username.trim())
            }
            .apply()
    }

    fun disconnect() {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_USERNAME).apply()
    }

    suspend fun verifyAndFetchUser(tokenOverride: String? = null): Result<String> = withContext(Dispatchers.IO) {
        val token = (tokenOverride ?: getStoredToken()).trim()
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("No GitHub token provided."))
        runCatching {
            val req = Request.Builder()
                .url("$apiBaseUrl/user")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                checkRateLimitAndAuth(resp.code, resp.header("X-RateLimit-Remaining"), resp.header("Retry-After"), body, clearTokenOn401 = tokenOverride == null)
                val login = JSONObject(body).optString("login", "").also { require(it.isNotBlank()) { "Malformed GitHub /user response: missing login" } }
                saveToken(token, login)
                login
            }
        }
    }

    suspend fun requestDeviceCode(clientId: String): Result<DeviceCodePrompt> = withContext(Dispatchers.IO) {
        runCatching {
            require(clientId.isNotBlank()) { "GitHub OAuth Client ID is required for Device Flow." }
            val body = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("scope", "repo codespace read:user")
                .build()
            val req = Request.Builder()
                .url("$oauthBaseUrl/login/device/code")
                .header("Accept", "application/json")
                .post(body)
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Device Flow HTTP ${resp.code}: $raw")
                val json = JSONObject(raw)
                val dc = json.optString("device_code", "")
                val uc = json.optString("user_code", "")
                val vu = json.optString("verification_uri", "")
                require(dc.isNotBlank() && uc.isNotBlank() && vu.isNotBlank()) { "Malformed GitHub Device Flow response." }
                DeviceCodePrompt(
                    deviceCode = dc,
                    userCode = uc,
                    verificationUri = vu,
                    expiresInSec = json.optInt("expires_in", 900),
                    intervalSec = json.optInt("interval", 5),
                )
            }
        }
    }


    suspend fun pollDeviceToken(
        clientId: String,
        deviceCode: String,
        intervalSec: Int = 5,
        expiresInSec: Int = 900,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(clientId.isNotBlank() && deviceCode.isNotBlank()) { "Client ID and device code required." }
            var currentIntervalMs = (intervalSec.coerceAtLeast(5)) * 1000L
            val deadline = System.currentTimeMillis() + (expiresInSec.coerceAtLeast(30) * 1000L)
            while (System.currentTimeMillis() < deadline) {
                delay(currentIntervalMs)
                val body = FormBody.Builder()
                    .add("client_id", clientId.trim())
                    .add("device_code", deviceCode.trim())
                    .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                    .build()
                val req = Request.Builder()
                    .url("$oauthBaseUrl/login/oauth/access_token")
                    .header("Accept", "application/json")
                    .post(body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("Device Token HTTP ${resp.code}: $raw")
                    val json = JSONObject(raw)
                    val accessToken = json.optString("access_token", "")
                    if (accessToken.isNotBlank()) {
                        return@runCatching verifyAndFetchUser(accessToken).getOrThrow()
                    }
                    when (val err = json.optString("error", "")) {
                        "authorization_pending" -> Unit
                        "slow_down" -> currentIntervalMs += 5000L
                        "expired_token" -> error("GitHub Device Code expired. Please request a new code.")
                        "access_denied" -> error("GitHub Device Flow authorization was denied.")
                        else -> if (err.isNotBlank()) error("GitHub OAuth error: $err")
                    }
                }
            }
            error("GitHub Device Flow timed out before authorization completed.")
        }
    }

    suspend fun listRepositories(): Result<List<GitHubRepoRecord>> = withContext(Dispatchers.IO) {
        val token = getStoredToken()
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("Connect GitHub token first."))
        runCatching {
            val req = Request.Builder()
                .url("$apiBaseUrl/user/repos?sort=updated&per_page=25")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("GitHub repos HTTP ${resp.code}: ${extractMessage(raw)}")
                val arr = JSONArray(raw)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    GitHubRepoRecord(
                        id = o.getLong("id"),
                        fullName = o.getString("full_name"),
                        defaultBranch = o.optString("default_branch", "main"),
                        htmlUrl = o.getString("html_url"),
                        isPrivate = o.optBoolean("private", false),
                    )
                }
            }
        }
    }

    suspend fun listCodespaces(): Result<List<CodespaceRecord>> = withContext(Dispatchers.IO) {
        val token = getStoredToken()
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("Connect GitHub token first."))
        runCatching {
            val req = Request.Builder()
                .url("$apiBaseUrl/user/codespaces")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("GitHub Codespaces HTTP ${resp.code}: ${extractMessage(raw)}")
                val arr = JSONObject(raw).optJSONArray("codespaces") ?: JSONArray()
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val repo = o.optJSONObject("repository")
                    val gitStatus = o.optJSONObject("git_status")
                    val machine = o.optJSONObject("machine")
                    val csName = o.optString("name", "")
                    CodespaceRecord(
                        name = csName,
                        displayName = o.optString("display_name", csName).ifBlank { csName },
                        repositoryFullName = repo?.optString("full_name", "unknown/repo") ?: "unknown/repo",
                        state = o.optString("state", "Unknown"),
                        webUrl = o.optString("web_url", "https://github.com/codespaces"),
                        branch = gitStatus?.optString("ref", "main") ?: "main",
                        machineDisplay = machine?.optString("display_name", "2-core") ?: "standard",
                    )
                }
            }
        }
    }

    suspend fun startCodespace(name: String): Result<String> = toggleCodespace(name, "start")

    suspend fun stopCodespace(name: String): Result<String> = toggleCodespace(name, "stop")

    private suspend fun toggleCodespace(name: String, action: String): Result<String> = withContext(Dispatchers.IO) {
        val token = getStoredToken()
        if (token.isBlank()) return@withContext Result.failure(IllegalStateException("GitHub token required."))
        runCatching {
            val emptyBody = "{}".toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("$apiBaseUrl/user/codespaces/$name/$action")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .post(emptyBody)
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Codespace $action HTTP ${resp.code}: ${extractMessage(raw)}")
                JSONObject(raw).optString("state", action.uppercase())
            }
        }
    }

    fun isValidRepoFullName(fullName: String): Boolean = VALID_REPO_NAME.matches(fullName.trim())

    fun isValidCodespaceName(name: String): Boolean = VALID_CODESPACE_NAME.matches(name.trim())

    private fun checkRateLimitAndAuth(
        code: Int,
        rateRemaining: String?,
        retryAfter: String?,
        body: String,
        clearTokenOn401: Boolean = true,
    ) {
        if (code == 401) {
            if (clearTokenOn401) disconnect()
            error("GitHub token expired or revoked (HTTP 401). Please sign in again.")
        }
        if ((code == 403 || code == 429) && (rateRemaining == "0" || !retryAfter.isNullOrBlank())) {
            val waitHint = retryAfter?.let { " Retry after ${it}s." } ?: ""
            error("GitHub API rate limit exceeded (HTTP $code).$waitHint")
        }
        if (code !in 200..299) {
            error("GitHub API HTTP $code: ${CommandSafetyValidator.redactSecrets(extractMessage(body))}")
        }
    }

    private fun extractMessage(body: String): String =
        runCatching { JSONObject(body).optString("message", body.take(120)) }.getOrDefault(body.take(120))

    private fun createSecurePrefs(context: Context): SharedPreferences =
        try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "vsultra_github_creds",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (e: Exception) {
            throw SecurityException("Encrypted credential storage unavailable on this device: ${e.message}", e)
        }

    companion object {
        private const val KEY_TOKEN = "gh_token"
        private const val KEY_USERNAME = "gh_username"
    }
}
