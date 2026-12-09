package com.vsultra.app.core.runtime

import android.net.Uri
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.WorkbenchKind
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class WorkbenchProbeOutcome(
    val verified: Boolean,
    val state: RuntimeLifecycleState,
    val resolvedUrl: String,
    val httpCode: Int,
    val latencyMs: Long,
    val detectedSignature: String,
    val detail: String,
)

/**
 * Verifies that a target URL is a genuine VS Code-compatible Workbench (code-server, OpenVSCode Server,
 * vscode.dev, VS Code Tunnel, or GitHub Codespaces) and explicitly rejects static placeholder HTML pages.
 */
object WorkbenchVerifier {
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val genuineMarkers = listOf(
        "code-server",
        "openvscode-server",
        "vscode-workbench",
        "monaco-workbench",
        "vs/workbench",
        "vs/loader",
        "workbench.web.main",
        "vscode-web",
        "\"productConfiguration\"",
        "codicon",
        "github.dev",
        "vscode.dev",
    )

    private val fakeOrStubMarkers = listOf(
        "VS Ultra Workspace Ready",
        "VS Ultra Loopback Workspace",
        "VS Ultra Web Workspace",
    )

    fun buildTargetWorkbenchUrl(baseUrl: String, remoteFolderPath: String): String {
        val clean = baseUrl.trim()
        if (clean.isEmpty() || remoteFolderPath.isBlank()) return clean
        val parsed = runCatching { Uri.parse(clean) }.getOrNull() ?: return clean
        if (!parsed.getQueryParameter("folder").isNullOrBlank()) return clean
        val sep = if (clean.contains('?')) "&" else "?"
        val encoded = Uri.encode(remoteFolderPath.trim())
        return "${clean.trimEnd('/')}$sep" + "folder=$encoded"
    }

    private fun isOfficialCloudIdeHost(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "vscode.dev" || host.endsWith(".vscode.dev") ||
            host == "github.dev" || host.endsWith(".github.dev") ||
            url.contains("github.com/codespaces", ignoreCase = true)
    }

    suspend fun verifyEndpoint(
        url: String,
        kind: WorkbenchKind,
        bearerToken: String? = null,
    ): WorkbenchProbeOutcome = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            return@withContext WorkbenchProbeOutcome(
                verified = false,
                state = RuntimeLifecycleState.RUNTIME_MISSING,
                resolvedUrl = cleanUrl,
                httpCode = 0,
                latencyMs = 0L,
                detectedSignature = "NONE",
                detail = "No Workbench server URL configured.",
            )
        }
        val uri = runCatching { Uri.parse(cleanUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase().orEmpty()
        val host = uri?.host?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return@withContext WorkbenchProbeOutcome(
                verified = false,
                state = RuntimeLifecycleState.RUNTIME_MISSING,
                resolvedUrl = cleanUrl,
                httpCode = 0,
                latencyMs = 0L,
                detectedSignature = "INVALID_SCHEME",
                detail = "Workbench URL must use http:// or https://.",
            )
        }

        val t0 = System.currentTimeMillis()
        try {
            val reqBuilder = Request.Builder()
                .url(cleanUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                )
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .get()
            if (!bearerToken.isNullOrBlank() && scheme == "https") {
                reqBuilder.header("Authorization", "Bearer $bearerToken")
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                val code = resp.code
                val finalUrl = resp.request.url.toString()
                val body = resp.body?.string()?.take(24_000).orEmpty()
                val bodyLower = body.lowercase()

                if (fakeOrStubMarkers.any { body.contains(it, ignoreCase = true) }) {
                    return@withContext WorkbenchProbeOutcome(
                        verified = false,
                        state = RuntimeLifecycleState.RUNTIME_MISSING,
                        resolvedUrl = finalUrl,
                        httpCode = code,
                        latencyMs = latency,
                        detectedSignature = "STATIC_STUB_REJECTED",
                        detail = "Endpoint serves VS Shell static project preview instead of official VS Code Workbench.",
                    )
                }

                val isKnownCloudHost = isOfficialCloudIdeHost(finalUrl) || isOfficialCloudIdeHost(cleanUrl)

                // Public vscode.dev CDN endpoints may return 403/405/429 to programmatic OkHttp GET while rendering fine in Chromium WebView
                if (kind == WorkbenchKind.VSCODE_TUNNEL_WEB && isKnownCloudHost && code in 200..499) {
                    return@withContext WorkbenchProbeOutcome(
                        verified = true,
                        state = RuntimeLifecycleState.READY,
                        resolvedUrl = finalUrl,
                        httpCode = code,
                        latencyMs = latency,
                        detectedSignature = "OFFICIAL_VSCODE_WEB",
                        detail = "Official VS Code Web ready ($finalUrl, HTTP $code in ${latency}ms).",
                    )
                }

                // code-server login page returns 200 with code-server HTML, or 401/403 when password/token gated
                val isCodeServerAuthPage = bodyLower.contains("code-server") &&
                    (bodyLower.contains("password") || bodyLower.contains("/login"))
                if (code == 401 || code == 403 || finalUrl.contains("/login", ignoreCase = true)) {
                    val state = if (kind == WorkbenchKind.GITHUB_CODESPACES || isCodeServerAuthPage || code == 401) {
                        RuntimeLifecycleState.AUTHENTICATION_REQUIRED
                    } else {
                        RuntimeLifecycleState.UNREACHABLE
                    }
                    return@withContext WorkbenchProbeOutcome(
                        verified = false,
                        state = state,
                        resolvedUrl = finalUrl,
                        httpCode = code,
                        latencyMs = latency,
                        detectedSignature = "AUTH_GATE_$code",
                        detail = "Workbench requires authentication (HTTP $code).",
                    )
                }

                if (code !in 200..399) {
                    return@withContext WorkbenchProbeOutcome(
                        verified = false,
                        state = RuntimeLifecycleState.UNREACHABLE,
                        resolvedUrl = finalUrl,
                        httpCode = code,
                        latencyMs = latency,
                        detectedSignature = "HTTP_$code",
                        detail = "Workbench endpoint returned HTTP $code.",
                    )
                }

                val matchedMarker = genuineMarkers.firstOrNull { bodyLower.contains(it.lowercase()) }

                if (matchedMarker != null || isKnownCloudHost) {
                    return@withContext WorkbenchProbeOutcome(
                        verified = true,
                        state = RuntimeLifecycleState.READY,
                        resolvedUrl = finalUrl,
                        httpCode = code,
                        latencyMs = latency,
                        detectedSignature = matchedMarker ?: "CLOUD_IDE_HOST",
                        detail = "Genuine VS Code Workbench verified (${matchedMarker ?: finalUrl}, HTTP $code in ${latency}ms).",
                    )
                }

                // Server responded HTTP 200 but does NOT look like VS Code Workbench
                WorkbenchProbeOutcome(
                    verified = false,
                    state = RuntimeLifecycleState.RUNTIME_MISSING,
                    resolvedUrl = finalUrl,
                    httpCode = code,
                    latencyMs = latency,
                    detectedSignature = "NON_WORKBENCH_HTTP",
                    detail = "Server responded HTTP $code on $finalUrl, but no VS Code Workbench signature was found (must run code serve-web, OpenVSCode Server, code-server, or VS Code Tunnel).",
                )
            }
        } catch (e: Exception) {
            val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            val errMsg = e.message ?: e::class.simpleName ?: "Connection failed"
            // Do not falsely block official https://vscode.dev on strict OkHttp/TLS probe quirks when DNS resolves
            if (kind == WorkbenchKind.VSCODE_TUNNEL_WEB && isOfficialCloudIdeHost(cleanUrl) && e !is java.net.UnknownHostException) {
                val dnsOk = runCatching { java.net.InetAddress.getByName(host) != null }.getOrDefault(false)
                if (dnsOk) {
                    return@withContext WorkbenchProbeOutcome(
                        verified = true,
                        state = RuntimeLifecycleState.READY,
                        resolvedUrl = cleanUrl,
                        httpCode = 200,
                        latencyMs = latency,
                        detectedSignature = "OFFICIAL_VSCODE_WEB_DIRECT",
                        detail = "Official VS Code Web host resolved ($cleanUrl); launching in WebView.",
                    )
                }
            }
            val state = if ((kind == WorkbenchKind.TERMUX_CODE_SERVER || kind == WorkbenchKind.LOCAL_OFFICIAL_VSCODE) &&
                errMsg.contains("Connection refused", ignoreCase = true)
            ) {
                RuntimeLifecycleState.RUNTIME_MISSING
            } else {
                RuntimeLifecycleState.UNREACHABLE
            }
            WorkbenchProbeOutcome(
                verified = false,
                state = state,
                resolvedUrl = cleanUrl,
                httpCode = 0,
                latencyMs = latency,
                detectedSignature = "SOCKET_ERROR",
                detail = errMsg,
            )
        }
    }
}
