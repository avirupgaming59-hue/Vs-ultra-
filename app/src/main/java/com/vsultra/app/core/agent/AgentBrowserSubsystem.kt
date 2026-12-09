package com.vsultra.app.core.agent

import android.net.Uri
import android.webkit.WebView
import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.domain.BrowserSearchHit
import com.vsultra.app.domain.BrowserVerifySnapshot
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Real-Time Web Research & Browser-Using Subsystem (`web_search`, `fetch_docs`, `BrowserAgentController`).
 * Enforces SSRF guards while supporting both live documentation extraction and localhost web-app verification.
 */
class AgentBrowserSubsystem(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
    private val searchEndpointOverride: String? = null,
) {
    private val _latestSnapshot = MutableStateFlow<BrowserVerifySnapshot?>(null)
    val latestSnapshot: StateFlow<BrowserVerifySnapshot?> = _latestSnapshot.asStateFlow()

    private val liveConsoleErrors = CopyOnWriteArrayList<String>()

    @Volatile
    private var attachedWebView: WebView? = null

    fun attachWebView(webView: WebView?) {
        attachedWebView = webView
    }

    fun recordLiveConsoleError(message: String) {
        liveConsoleErrors.add(CommandSafetyValidator.redactSecrets(message).take(260))
        while (liveConsoleErrors.size > 40) {
            liveConsoleErrors.removeAt(0)
        }
    }

    fun clearLiveConsoleErrors() {
        liveConsoleErrors.clear()
    }

    fun isUrlSafeForFetch(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        if (host.isBlank()) return false

        val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
        if (scheme == "http" && !isLoopback) return false
        if (isLoopback) return true

        if (host == "0.0.0.0" ||
            host.startsWith("169.254.") ||
            host.startsWith("10.") ||
            host.startsWith("192.168.") ||
            host.matches(Regex("""172\.(1[6-9]|2\d|3[01])\..*""")) ||
            host.endsWith(".local")
        ) {
            return false
        }
        val resolved = runCatching { InetAddress.getByName(host) }.getOrNull()
        if (resolved != null && (resolved.isSiteLocalAddress || resolved.isLinkLocalAddress || resolved.isAnyLocalAddress)) {
            return false
        }
        return scheme == "https"
    }

    suspend fun webSearch(
        query: String,
        preferredDomain: String? = null,
        maxResults: Int = 6,
    ): Result<List<BrowserSearchHit>> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Search query cannot be empty."))
        }
        val scopedQuery = if (!preferredDomain.isNullOrBlank() && !cleanQuery.contains("site:")) {
            "site:$preferredDomain $cleanQuery"
        } else {
            cleanQuery
        }
        val encoded = URLEncoder.encode(scopedQuery, "UTF-8")
        val targetUrl = if (!searchEndpointOverride.isNullOrBlank()) {
            val sep = if (searchEndpointOverride.contains('?')) "&" else "?"
            "${searchEndpointOverride}${sep}q=$encoded"
        } else {
            "https://html.duckduckgo.com/html/?q=$encoded"
        }

        if (!isUrlSafeForFetch(targetUrl)) {
            return@withContext Result.failure(SecurityException("Blocked unsafe search endpoint: $targetUrl"))
        }

        runCatching {
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Search HTTP ${resp.code}: ${resp.message}")
                }
                val raw = resp.body?.string().orEmpty()
                val hits = if (raw.trimStart().startsWith("{")) {
                    parseJsonSearchHits(raw, maxResults)
                } else {
                    parseDuckDuckGoHtmlHits(raw, maxResults)
                }
                hits
            }
        }
    }

    suspend fun fetchDocs(rawUrl: String): Result<String> = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        if (!isUrlSafeForFetch(url)) {
            return@withContext Result.failure(SecurityException("Blocked SSRF or non-HTTPS URL: $url"))
        }
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (compatible; VSUltraDocsFetcher/1.0)")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("HTTP ${resp.code} fetching $url")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val raw = resp.body?.string().orEmpty().take(180_000)
                val extracted = when {
                    contentType.contains("json") -> raw.take(12_000)
                    contentType.contains("markdown") || url.endsWith(".md", ignoreCase = true) -> raw.take(12_000)
                    else -> htmlToCleanMarkdown(raw, maxChars = 12_000)
                }
                CommandSafetyValidator.redactSecrets(extracted)
            }
        }
    }

    suspend fun fetchRawMarkdownOrText(rawUrl: String): Result<String> = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        if (!isUrlSafeForFetch(url)) {
            return@withContext Result.failure(SecurityException("Blocked SSRF or invalid URL: $url"))
        }
        runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} fetching $url")
                resp.body?.string().orEmpty().take(64_000)
            }
        }
    }

    suspend fun verifyLocalhostOrNavigate(
        rawUrlOrPort: String,
    ): Result<BrowserVerifySnapshot> {
        val targetUrl = rawUrlOrPort.trim().let { raw ->
            val portOnly = raw.toIntOrNull()
            when {
                portOnly != null && portOnly in 1..65535 -> "http://127.0.0.1:$portOnly/"
                raw.startsWith("http://") || raw.startsWith("https://") -> raw
                else -> "http://127.0.0.1:8080/"
            }
        }
        if (!isUrlSafeForFetch(targetUrl)) {
            return Result.failure(SecurityException("BrowserAgentController blocked unsafe URL: $targetUrl"))
        }

        // First perform truthful HTTP probe + HTML DOM check on Dispatchers.IO
        val httpCheck = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(targetUrl).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty().take(120_000)
                    val title = extractHtmlTitle(body)
                    val visible = htmlToCleanMarkdown(body, maxChars = 3_000)
                    val overlays = detectBuildOrRuntimeOverlays(body)
                    BrowserVerifySnapshot(
                        url = targetUrl,
                        title = title,
                        httpCode = resp.code,
                        visibleTextPreview = visible,
                        consoleErrors = liveConsoleErrors.takeLast(10),
                        runtimeOverlaysDetected = overlays,
                        domReady = resp.isSuccessful && visible.isNotBlank() && overlays.isEmpty(),
                        usedLiveWebView = false,
                    )
                }
            }
        }

        val baseSnap = httpCheck.getOrElse { err ->
            val failed = BrowserVerifySnapshot(
                url = targetUrl,
                title = "Unreachable",
                httpCode = 0,
                visibleTextPreview = err.message ?: "Connection failed",
                consoleErrors = liveConsoleErrors.takeLast(10),
                domReady = false,
                usedLiveWebView = false,
            )
            _latestSnapshot.value = failed
            return Result.failure(err)
        }

        // If a live WebView is attached AND already pointing at this host, also sample live DOM & JS console
        val wv = attachedWebView
        val finalSnap = if (wv != null && baseSnap.httpCode in 200..399) {
            val liveDom = evaluateLiveWebViewDom(wv)
            if (liveDom != null) {
                val liveTitle = liveDom.optString("title", baseSnap.title)
                val liveText = liveDom.optString("text", baseSnap.visibleTextPreview).take(3_000)
                val overlays = detectBuildOrRuntimeOverlays(liveText) + baseSnap.runtimeOverlaysDetected
                baseSnap.copy(
                    title = liveTitle.ifBlank { baseSnap.title },
                    visibleTextPreview = liveText.ifBlank { baseSnap.visibleTextPreview },
                    consoleErrors = liveConsoleErrors.takeLast(12),
                    runtimeOverlaysDetected = overlays.distinct(),
                    domReady = liveText.isNotBlank() && liveConsoleErrors.isEmpty() && overlays.isEmpty(),
                    usedLiveWebView = true,
                )
            } else baseSnap
        } else baseSnap

        _latestSnapshot.value = finalSnap
        return Result.success(finalSnap)
    }

    suspend fun interactWithWebView(
        action: String,
        selector: String,
        value: String = "",
    ): Result<String> {
        val wv = attachedWebView
            ?: return Result.failure(IllegalStateException("No active WebView attached for interactive browser action '$action'."))
        val quotedSel = JSONObject.quote(selector)
        val quotedVal = JSONObject.quote(value)
        val script = when (action.lowercase()) {
            "click" -> """
                (function() {
                  var el = document.querySelector($quotedSel);
                  if (!el) return "NOT_FOUND";
                  el.click();
                  return "CLICKED:" + (el.innerText || el.tagName).slice(0, 80);
                })();
            """.trimIndent()
            "fill" -> """
                (function() {
                  var el = document.querySelector($quotedSel);
                  if (!el) return "NOT_FOUND";
                  el.focus();
                  el.value = $quotedVal;
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                  return "FILLED:" + $quotedSel;
                })();
            """.trimIndent()
            else -> return Result.failure(IllegalArgumentException("Unsupported browser interaction: $action"))
        }
        val evalRes = withTimeoutOrNull(3_000) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String?> { cont ->
                    wv.evaluateJavascript(script) { raw ->
                        if (cont.isActive) cont.resume(raw)
                    }
                }
            }
        }
        val clean = evalRes?.trim()?.removeSurrounding("\"")?.replace("\\\"", "\"")
            ?: return Result.failure(IllegalStateException("WebView JavaScript interaction timed out."))
        return if (clean == "NOT_FOUND") {
            Result.failure(IllegalStateException("Selector not found in active DOM: $selector"))
        } else {
            Result.success(clean)
        }
    }

    private suspend fun evaluateLiveWebViewDom(wv: WebView): JSONObject? =
        withTimeoutOrNull(2_000) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val js = """
                        (function() {
                          var t = document.title || "";
                          var txt = (document.body && document.body.innerText) ? document.body.innerText.slice(0, 3000) : "";
                          return JSON.stringify({ title: t, text: txt });
                        })();
                    """.trimIndent()
                    wv.evaluateJavascript(js) { raw ->
                        if (!cont.isActive) return@evaluateJavascript
                        val parsed = runCatching {
                            if (raw == null || raw == "null") null
                            else {
                                // WebView wraps string results in JSON quotes
                                val unquoted = JSONObject("{\"v\":$raw}").getString("v")
                                JSONObject(unquoted)
                            }
                        }.getOrNull()
                        cont.resume(parsed)
                    }
                }
            }
        }

    private fun parseJsonSearchHits(rawJson: String, maxResults: Int): List<BrowserSearchHit> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("results") ?: root.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<BrowserSearchHit>()
        for (i in 0 until minOf(arr.length(), maxResults)) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url", o.optString("link", ""))
            if (url.isBlank()) continue
            out += BrowserSearchHit(
                title = o.optString("title", o.optString("name", url)),
                url = url,
                snippet = o.optString("snippet", o.optString("description", "")).take(260),
            )
        }
        return out
    }

    private fun parseDuckDuckGoHtmlHits(html: String, maxResults: Int): List<BrowserSearchHit> {
        val linkRegex = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val snippetRegex = Regex(
            """<a[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</a>|<div[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val snippets = snippetRegex.findAll(html).map { m ->
            stripHtmlTags(m.groupValues[1].ifBlank { m.groupValues[2] })
        }.toList()

        val hits = mutableListOf<BrowserSearchHit>()
        linkRegex.findAll(html).take(maxResults).forEachIndexed { idx, match ->
            val rawHref = decodeHtmlEntities(match.groupValues[1])
            val resolvedUrl = extractDuckDuckGoTarget(rawHref)
            val title = stripHtmlTags(match.groupValues[2])
            if (resolvedUrl.startsWith("http://") || resolvedUrl.startsWith("https://")) {
                hits += BrowserSearchHit(
                    title = title.ifBlank { resolvedUrl },
                    url = resolvedUrl,
                    snippet = snippets.getOrElse(idx) { "" }.take(260),
                )
            }
        }
        return hits
    }

    private fun extractDuckDuckGoTarget(href: String): String {
        if (href.contains("uddg=")) {
            val encoded = href.substringAfter("uddg=").substringBefore("&")
            return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(href)
        }
        return if (href.startsWith("//")) "https:$href" else href
    }

    internal fun htmlToCleanMarkdown(html: String, maxChars: Int = 12_000): String {
        if (html.isBlank()) return ""
        var text = html
            .replace(Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n")
            .replace(Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n")
            .replace(Regex("""<nav\b[^>]*>.*?</nav>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n")
            .replace(Regex("""<h1[^>]*>(.*?)</h1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n# $1\n")
            .replace(Regex("""<h2[^>]*>(.*?)</h2>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n## $1\n")
            .replace(Regex("""<h3[^>]*>(.*?)</h3>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n### $1\n")
            .replace(Regex("""<pre[^>]*>(.*?)</pre>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n```\n$1\n```\n")
            .replace(Regex("""<code[^>]*>(.*?)</code>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "`$1`")
            .replace(Regex("""<li[^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "\n- $1")
            .replace(Regex("""<(br|p|div|tr)[^>]*/?>""", RegexOption.IGNORE_CASE), "\n")
        text = stripHtmlTags(text)
        text = text.replace(Regex("""[ \t]+\n"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        return text.take(maxChars)
    }

    private fun extractHtmlTitle(html: String): String {
        val m = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)
        return m?.groupValues?.getOrNull(1)?.let { stripHtmlTags(it) }.orEmpty().take(120)
    }

    private fun detectBuildOrRuntimeOverlays(content: String): List<String> {
        val lower = content.lowercase()
        val markers = listOf(
            "vite-error-overlay" to "Vite compile/runtime error overlay detected",
            "__next_error__" to "Next.js error boundary detected",
            "uncaught syntaxerror" to "JavaScript SyntaxError detected",
            "module not found:" to "Bundler missing module error detected",
            "failed to compile" to "Frontend bundler compilation error detected",
        )
        return markers.mapNotNull { (needle, label) -> if (lower.contains(needle)) label else null }
    }

    private fun stripHtmlTags(input: String): String =
        decodeHtmlEntities(input.replace(Regex("""<[^>]+>"""), " "))
            .replace(Regex("""[ \t]{2,}"""), " ")
            .trim()

    private fun decodeHtmlEntities(input: String): String =
        input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
}
