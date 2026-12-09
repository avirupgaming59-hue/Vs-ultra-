package com.vsultra.app.core.runtime

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Central loopback Reverse Proxy & Security Gateway (P_gw).
 *
 * Security Model:
 * - Binds strictly to loopback 127.0.0.1.
 * - Requires a cryptographically random, app-bound 256-bit session token with configurable TTL & rotation
 *   on all `/preview/<workspaceId>/...` routes via `Authorization: Bearer`, `X-VsUltra-Gateway-Token`,
 *   initial `?token=` query (exchanged for an `HttpOnly; SameSite=Strict` session cookie for WebView subresources),
 *   or `Cookie: vsultra_gw_session=...`.
 * - Explicitly blocks `/api/` and `/internal/` routes and path-traversal attempts (`..`, `%2e%2e`).
 * - Strips gateway auth credentials before forwarding upstream to ProjectDevServer (P_dev).
 * - Never logs tokens, cookies, or query secrets.
 *
 * Limitation:
 * - Loopback TCP on Android is shared across UIDs; this token + HttpOnly cookie boundary prevents
 *   unauthenticated local apps from reading workspace previews, assuming the token is only passed to
 *   the app's own WebView.
 */
class LocalGatewayProxy(
    val port: Int,
    private val devPortLookup: (workspaceId: String) -> Int?,
    private val scope: CoroutineScope,
    private val tokenTtlMs: Long = 3_600_000L,
) {
    private val random = SecureRandom()
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val running = AtomicBoolean(false)
    val logs = CopyOnWriteArrayList<String>()

    @Volatile
    var sessionToken: String = generateToken()
        private set

    @Volatile
    private var previousToken: String? = null

    @Volatile
    private var previousTokenValidUntilMs: Long = 0L

    @Volatile
    var tokenIssuedAtMs: Long = System.currentTimeMillis()
        private set

    private val forwardClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private fun generateToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    @Synchronized
    fun rotateToken(gracePeriodMs: Long = 15_000L): String {
        previousToken = sessionToken
        previousTokenValidUntilMs = System.currentTimeMillis() + gracePeriodMs
        sessionToken = generateToken()
        tokenIssuedAtMs = System.currentTimeMillis()
        logs.add("[${System.currentTimeMillis()}] Gateway session token rotated.")
        return sessionToken
    }

    fun isTokenValid(candidate: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (candidate.isNullOrBlank()) return false
        val candBytes = candidate.toByteArray(Charsets.UTF_8)
        val currentNotExpired = (nowMs - tokenIssuedAtMs) <= tokenTtlMs
        if (currentNotExpired && MessageDigest.isEqual(candBytes, sessionToken.toByteArray(Charsets.UTF_8))) {
            return true
        }
        val prev = previousToken
        if (prev != null && nowMs <= previousTokenValidUntilMs) {
            if (MessageDigest.isEqual(candBytes, prev.toByteArray(Charsets.UTF_8))) {
                return true
            }
        }
        return false
    }

    fun isRunning(): Boolean = running.get() && serverSocket?.isClosed == false

    fun start(): Result<Int> = runCatching {
        if (isRunning()) return@runCatching port
        val sock = ServerSocket(port, 32, InetAddress.getByName("127.0.0.1"))
        serverSocket = sock
        running.set(true)
        tokenIssuedAtMs = System.currentTimeMillis()
        logs.add("Gateway Proxy listening on http://127.0.0.1:$port (token-authenticated)")
        acceptJob = scope.launch(Dispatchers.IO) {
            while (running.get() && !sock.isClosed) {
                try {
                    val client = sock.accept()
                    launch(Dispatchers.IO) { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
        port
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 6000
            val input = BufferedInputStream(sock.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var p3 = 0; var p2 = 0; var p1 = 0
            while (true) {
                val b = input.read()
                if (b == -1) return
                headerBytes.write(b)
                if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
                if (headerBytes.size() > 32_768) return
                p3 = p2; p2 = p1; p1 = b
            }
            val headerLines = headerBytes.toString(Charsets.US_ASCII.name()).split("\r\n").filter { it.isNotEmpty() }
            val reqLineParts = headerLines.firstOrNull()?.split(" ") ?: return
            val method = reqLineParts.getOrNull(0)?.uppercase() ?: "GET"
            val rawTarget = reqLineParts.getOrNull(1) ?: "/"
            val reqHeaders = mutableMapOf<String, String>()
            headerLines.drop(1).forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) reqHeaders[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val contentLength = reqHeaders["content-length"]?.toIntOrNull()?.coerceIn(0, 2_097_152) ?: 0
            val reqBodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(reqBodyBytes, readTotal, contentLength - readTotal)
                if (n <= 0) break
                readTotal += n
            }

            val out = sock.getOutputStream()
            val rawPathOnly = rawTarget.substringBefore("?")
            val queryString = rawTarget.substringAfter("?", "")
            val decodedPath = runCatching { URLDecoder.decode(rawPathOnly, "UTF-8") }.getOrDefault(rawPathOnly)
            val normalizedPath = runCatching { URI(decodedPath).normalize().path }.getOrNull().orEmpty()

            if (normalizedPath == "/health") {
                val json = JSONObject().put("status", "ok").put("role", "GATEWAY_PROXY").put("port", port).toString()
                writeBytes(out, 200, "OK", "application/json; charset=utf-8", json.toByteArray())
                return
            }

            // Block path traversal & internal API routes before auth or forwarding
            if (decodedPath.contains("..") || normalizedPath.contains("..") ||
                normalizedPath.startsWith("/api/") || normalizedPath.contains("/internal/")
            ) {
                val json = JSONObject().put("error", "Gateway isolates internal management APIs from preview traffic").toString()
                writeBytes(out, 403, "Forbidden", "application/json; charset=utf-8", json.toByteArray())
                return
            }

            if (normalizedPath.startsWith("/preview/")) {
                // Reject untrusted cross-origin requests from malicious pages
                val origin = reqHeaders["origin"]
                if (!origin.isNullOrBlank() &&
                    !origin.startsWith("http://127.0.0.1") &&
                    !origin.startsWith("http://localhost")
                ) {
                    writeBytes(out, 403, "Forbidden", "application/json; charset=utf-8", JSONObject().put("error", "Cross-origin preview blocked").toString().toByteArray())
                    return
                }

                val presentedToken = extractToken(reqHeaders, queryString)
                if (!isTokenValid(presentedToken)) {
                    val json = JSONObject().put("error", "Unauthorized: valid VS Ultra preview session token required").toString()
                    writeBytes(out, 401, "Unauthorized", "application/json; charset=utf-8", json.toByteArray())
                    return
                }

                val remainder = normalizedPath.removePrefix("/preview/")
                val workspaceId = remainder.substringBefore('/')
                if (workspaceId.isBlank()) {
                    writeBytes(out, 400, "Bad Request", "application/json; charset=utf-8", JSONObject().put("error", "Missing workspaceId").toString().toByteArray())
                    return
                }
                val forwardPath = "/" + remainder.substringAfter('/', "")
                val devPort = devPortLookup(workspaceId)
                if (devPort == null || devPort !in 1024..65535) {
                    val json = JSONObject().put("error", "No running dev server registered for workspace $workspaceId").toString()
                    writeBytes(out, 502, "Bad Gateway", "application/json; charset=utf-8", json.toByteArray())
                    return
                }

                // Strip gateway token from forwarded query string and headers
                val sanitizedQuery = queryString.split("&")
                    .filter { it.isNotBlank() && !it.startsWith("token=") }
                    .joinToString("&")
                val upstreamUrl = if (sanitizedQuery.isNotEmpty()) {
                    "http://127.0.0.1:$devPort$forwardPath?$sanitizedQuery"
                } else {
                    "http://127.0.0.1:$devPort$forwardPath"
                }

                runCatching {
                    val reqBuilder = Request.Builder().url(upstreamUrl)
                    reqHeaders.forEach { (k, v) ->
                        if (k !in setOf("host", "content-length", "connection", "authorization", "cookie", "x-vsultra-gateway-token")) {
                            reqBuilder.header(k, v)
                        }
                    }
                    val reqBody = if (method in setOf("POST", "PUT", "PATCH")) {
                        reqBodyBytes.copyOf(readTotal).toRequestBody(reqHeaders["content-type"]?.toMediaTypeOrNull())
                    } else null
                    reqBuilder.method(method, reqBody)
                    forwardClient.newCall(reqBuilder.build()).execute().use { resp ->
                        val body = resp.body?.bytes() ?: ByteArray(0)
                        val ctype = resp.header("Content-Type") ?: "text/html; charset=utf-8"
                        val setCookie = "vsultra_gw_session=$sessionToken; HttpOnly; SameSite=Strict; Path=/preview/"
                        writeBytes(out, resp.code, resp.message.ifBlank { "OK" }, ctype, body, extraHeader = "Set-Cookie: $setCookie\r\n")
                    }
                }.onFailure { err ->
                    val json = JSONObject().put("error", "Upstream dev server error: ${err.message}").toString()
                    writeBytes(out, 502, "Bad Gateway", "application/json; charset=utf-8", json.toByteArray())
                }
                return
            }

            writeBytes(out, 404, "Not Found", "application/json; charset=utf-8", JSONObject().put("error", "Unknown gateway route").toString().toByteArray())
        }
    }

    private fun extractToken(headers: Map<String, String>, queryString: String): String? {
        val bearer = headers["authorization"]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
        if (!bearer.isNullOrBlank()) return bearer
        val custom = headers["x-vsultra-gateway-token"]?.trim()
        if (!custom.isNullOrBlank()) return custom
        val queryToken = queryString.split("&")
            .firstOrNull { it.startsWith("token=") }
            ?.substringAfter("token=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.trim()
        if (!queryToken.isNullOrBlank()) return queryToken
        val cookieHeader = headers["cookie"].orEmpty()
        return cookieHeader.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("vsultra_gw_session=") }
            ?.substringAfter("vsultra_gw_session=")
            ?.trim()
    }

    private fun writeBytes(
        out: OutputStream,
        code: Int,
        status: String,
        contentType: String,
        body: ByteArray,
        extraHeader: String = "",
    ) {
        val header = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            if (extraHeader.isNotEmpty()) append(extraHeader)
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(header)
        out.write(body)
        out.flush()
    }
}
