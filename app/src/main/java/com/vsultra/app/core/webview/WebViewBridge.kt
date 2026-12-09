package com.vsultra.app.core.webview

import android.net.Uri
import android.webkit.JavascriptInterface
import org.json.JSONObject

object WebViewOriginPolicy {
    private val trustedHostSuffixes = listOf(
        "github.dev",
        "app.github.dev",
        "vscode.dev",
        "vscode-cdn.net",
        "github.com",
        "githubusercontent.com",
        "githubassets.com",
        "codespaces.new",
        "tunnels.api.visualstudio.com",
        "visualstudio.com",
        "login.microsoftonline.com",
        "login.live.com",
        "msauth.net",
        "msftauth.net",
        "microsoft.com",
        "live.com",
    )

    fun isTrustedOrigin(pageUrl: String?, allowedCustomHost: String? = null): Boolean {
        if (pageUrl.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(pageUrl) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val rawHost = uri.host?.lowercase() ?: return false
        val host = rawHost.removePrefix("[").removeSuffix("]")

        if (scheme == "http" && (host == "127.0.0.1" || host == "localhost" || host == "10.0.2.2" || host == "::1")) {
            return true
        }
        if (scheme == "http" && !allowedCustomHost.isNullOrBlank() && host == allowedCustomHost.lowercase()) {
            // Allow explicitly configured LAN code-server host (e.g. 192.168.x.x) when matched exactly
            return isPrivateLanHost(host)
        }
        if (scheme == "https") {
            if (trustedHostSuffixes.any { host == it || host.endsWith(".$it") }) return true
            if (!allowedCustomHost.isNullOrBlank() && host == allowedCustomHost.lowercase()) return true
        }
        return false
    }

    private fun isPrivateLanHost(host: String): Boolean =
        host.startsWith("192.168.") || host.startsWith("10.") || host.matches(Regex("""172\.(1[6-9]|2\d|3[01])\..*"""))
}

/**
 * Domain locking policy for chromeless VsCodeWorkspaceActivity:
 * keeps GitHub OAuth (`github.com`), Codespaces (`*.github.dev`), VS Code tunnels (`vscode.dev`),
 * and loopback (`127.0.0.1` / `localhost` / `10.0.2.2` / `::1`) inside the dedicated WebView while routing
 * unrelated external links out to Android's external browser handler without disrupting the workspace.
 */
object VsCodeDomainPolicy {
    fun shouldStayInsideWebView(url: String?, allowedCustomHost: String? = null): Boolean {
        if (url.isNullOrBlank()) return false
        if (url.startsWith("chrome-error://", ignoreCase = true) ||
            url.startsWith("javascript:", ignoreCase = true)
        ) {
            return false
        }
        if (url == "about:blank" || url.startsWith("blob:")) return true
        return WebViewOriginPolicy.isTrustedOrigin(url, allowedCustomHost)
    }
}

class VsUltraWebBridge(
    private val currentOriginProvider: () -> String?,
    private val allowedHostProvider: () -> String?,
    private val activeWorkspaceSlugProvider: () -> String,
    private val onRequestOpenMenu: () -> Unit,
    private val onHostStatusMessage: (String) -> Unit,
) {
    private fun verifyCaller(): Boolean =
        WebViewOriginPolicy.isTrustedOrigin(currentOriginProvider(), allowedHostProvider())

    @JavascriptInterface
    fun getWorkspaceMetadata(): String {
        if (!verifyCaller()) {
            return JSONObject().put("error", "UNTRUSTED_ORIGIN").toString()
        }
        return JSONObject().apply {
            put("workspaceSlug", activeWorkspaceSlugProvider())
            put("environment", "USER_FACING")
            put("bridgeVersion", "2.0-android")
            // Explicitly NEVER exposes internal AI workspace paths, Security Codes, or tokens
        }.toString()
    }

    @JavascriptInterface
    fun openFloatingControlMenu() {
        if (!verifyCaller()) return
        onRequestOpenMenu()
    }

    @JavascriptInterface
    fun postStatusNotice(message: String) {
        if (!verifyCaller()) return
        onHostStatusMessage(message.take(180))
    }
}
