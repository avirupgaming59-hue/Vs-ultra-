package com.vsultra.app.core.runtime

import android.content.Context
import com.vsultra.app.domain.EnvironmentScope
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
 * Self-contained In-App VS Code-style Web Workbench server bound strictly to 127.0.0.1.
 *
 * Serves static Web IDE assets from `assets/workbench/` and proxies same-origin `/api/...` and
 * `/preview/...` calls to the workspace's isolated WorkspaceApiServer and ProjectDevServer
 * while enforcing an app-bound workbench token (`X-Workbench-Token`, `wb_token`, or `HttpOnly` cookie).
 */
class EmbeddedWorkbenchServer(
    private val context: Context,
    val port: Int,
    val workspaceId: String,
    val workspaceSlug: String,
    val workspaceDirPath: String,
    val environmentScope: EnvironmentScope,
    private val apiServerLookup: () -> WorkspaceApiServer?,
    private val devPortLookup: () -> Int?,
    private val scope: CoroutineScope,
) {
    private val random = SecureRandom()
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val running = AtomicBoolean(false)
    val startedAt = AtomicLong(0L)
    val requestCount = AtomicLong(0L)
    val logs = CopyOnWriteArrayList<String>()

    @Volatile
    var workbenchToken: String = generateToken()
        private set

    private val forwardClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private fun generateToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun buildLaunchUrl(folderPath: String = workspaceDirPath): String {
        val encodedToken = URLEncoder.encode(workbenchToken, "UTF-8")
        val encodedFolder = URLEncoder.encode(folderPath.ifBlank { workspaceDirPath }, "UTF-8")
        return "http://127.0.0.1:$port/?wb_token=$encodedToken&folder=$encodedFolder"
    }

    fun isRunning(): Boolean = running.get() && serverSocket?.isClosed == false

    fun start(): Result<Int> = runCatching {
        if (isRunning()) return@runCatching port
        val socket = ServerSocket(port, 32, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        running.set(true)
        startedAt.set(System.currentTimeMillis())
        appendLog("EmbeddedWorkbenchServer [$workspaceId] listening on http://127.0.0.1:$port")

        acceptJob = scope.launch(Dispatchers.IO) {
            while (running.get() && !socket.isClosed) {
                try {
                    val client = socket.accept()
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
        appendLog("EmbeddedWorkbenchServer [$workspaceId] stopped.")
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 10_000
            val input = BufferedInputStream(sock.getInputStream())
            val req = readHttpRequest(input) ?: return
            requestCount.incrementAndGet()
            val out = sock.getOutputStream()

            val rawPathOnly = req.target.substringBefore("?")
            val queryString = req.target.substringAfter("?", "")
            val decodedPath = runCatching { URLDecoder.decode(rawPathOnly, "UTF-8") }.getOrDefault(rawPathOnly)
            val normalizedPath = runCatching { URI(decodedPath).normalize().path }.getOrNull().orEmpty().ifBlank { "/" }
            val headOnly = req.method == "HEAD"

            if (normalizedPath == "/health") {
                val json = JSONObject().apply {
                    put("status", "ok")
                    put("role", "WORKBENCH")
                    put("isVsCodeWorkbench", true)
                    put("signature", "vsultra-monaco-workbench")
                    put("workspaceId", workspaceId)
                    put("workspaceSlug", workspaceSlug)
                    put("port", port)
                }.toString().toByteArray(Charsets.UTF_8)
                writeBytes(out, 200, "OK", "application/json; charset=utf-8", json, headOnly = headOnly)
                return
            }

            if (decodedPath.contains("..") || normalizedPath.contains("..")) {
                writeJson(out, 403, "Forbidden", JSONObject().put("error", "Path traversal blocked").toString())
                return
            }

            // Static Workbench IDE assets (shell HTML/CSS/JS contain zero workspace secrets)
            when (normalizedPath) {
                "/", "/index.html" -> {
                    val bytes = readAssetBytes("workbench/index.html")
                    if (bytes == null) {
                        writeJson(out, 500, "Internal Server Error", JSONObject().put("error", "Workbench asset missing").toString())
                        return
                    }
                    val presented = extractToken(req.headers, queryString)
                    val cookieHeader = if (isTokenValid(presented)) {
                        "Set-Cookie: vsultra_wb_session=$workbenchToken; HttpOnly; SameSite=Strict; Path=/\r\n"
                    } else {
                        ""
                    }
                    writeBytes(out, 200, "OK", "text/html; charset=utf-8", bytes, extraHeader = cookieHeader, headOnly = headOnly)
                    return
                }
                "/workbench.css" -> {
                    val bytes = readAssetBytes("workbench/workbench.css")
                    if (bytes != null) {
                        writeBytes(out, 200, "OK", "text/css; charset=utf-8", bytes, headOnly = headOnly)
                    } else {
                        writeJson(out, 404, "Not Found", JSONObject().put("error", "Not found").toString())
                    }
                    return
                }
                "/workbench.js" -> {
                    val bytes = readAssetBytes("workbench/workbench.js")
                    if (bytes != null) {
                        writeBytes(out, 200, "OK", "application/javascript; charset=utf-8", bytes, headOnly = headOnly)
                    } else {
                        writeJson(out, 404, "Not Found", JSONObject().put("error", "Not found").toString())
                    }
                    return
                }
            }

            // Reject untrusted cross-origin calls
            val origin = req.headers["origin"]
            if (!origin.isNullOrBlank() &&
                !origin.startsWith("http://127.0.0.1") &&
                !origin.startsWith("http://localhost")
            ) {
                writeJson(out, 403, "Forbidden", JSONObject().put("error", "Cross-origin workbench request blocked").toString())
                return
            }

            // Enforce workbench session authentication for workspace metadata, file CRUD, terminal, and preview routes
            val presentedToken = extractToken(req.headers, queryString)
            if (!isTokenValid(presentedToken)) {
                writeJson(out, 401, "Unauthorized", JSONObject().put("error", "Workbench session token required").toString())
                return
            }

            if (normalizedPath == "/api/workspace-info" && req.method == "GET") {
                val apiPort = apiServerLookup()?.port ?: 0
                val devPort = devPortLookup() ?: 0
                val previewUrl = if (devPort > 0) {
                    "/preview/index.html?wb_token=${URLEncoder.encode(workbenchToken, "UTF-8")}"
                } else {
                    ""
                }
                val info = JSONObject().apply {
                    put("workspaceId", workspaceId)
                    put("workspaceSlug", workspaceSlug)
                    put("workspaceDir", workspaceDirPath)
                    put("scope", environmentScope.name)
                    put("apiPort", apiPort)
                    put("devPort", devPort)
                    put("previewUrl", previewUrl)
                    put("workbenchPort", port)
                }.toString()
                writeJson(out, 200, "OK", info)
                return
            }

            if (normalizedPath.startsWith("/api/")) {
                val api = apiServerLookup()
                if (api == null || !api.isRunning()) {
                    writeJson(out, 502, "Bad Gateway", JSONObject().put("error", "Workspace API is not running").toString())
                    return
                }
                val targetUrl = if (queryString.isNotEmpty()) {
                    "http://127.0.0.1:${api.port}$normalizedPath?$queryString"
                } else {
                    "http://127.0.0.1:${api.port}$normalizedPath"
                }
                forwardHttp(
                    out = out,
                    method = req.method,
                    targetUrl = targetUrl,
                    headers = req.headers,
                    bodyBytes = req.bodyBytes,
                    injectBearer = api.sessionToken,
                )
                return
            }

            if (normalizedPath.startsWith("/preview")) {
                val devPort = devPortLookup()
                if (devPort == null || devPort !in 1024..65535) {
                    writeJson(out, 502, "Bad Gateway", JSONObject().put("error", "Project Dev Server is not running").toString())
                    return
                }
                val subPath = normalizedPath.removePrefix("/preview").ifBlank { "/index.html" }
                val sanitizedQuery = queryString.split("&")
                    .filter { it.isNotBlank() && !it.startsWith("wb_token=") }
                    .joinToString("&")
                val upstreamUrl = if (sanitizedQuery.isNotEmpty()) {
                    "http://127.0.0.1:$devPort$subPath?$sanitizedQuery"
                } else {
                    "http://127.0.0.1:$devPort$subPath"
                }
                forwardHttp(
                    out = out,
                    method = req.method,
                    targetUrl = upstreamUrl,
                    headers = req.headers,
                    bodyBytes = req.bodyBytes,
                    injectBearer = null,
                )
                return
            }

            writeJson(out, 404, "Not Found", JSONObject().put("error", "Unknown workbench route").toString())
        }
    }

    private fun forwardHttp(
        out: OutputStream,
        method: String,
        targetUrl: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        injectBearer: String?,
    ) {
        runCatching {
            val builder = Request.Builder().url(targetUrl)
            headers.forEach { (k, v) ->
                if (k !in setOf("host", "content-length", "connection", "authorization", "cookie", "x-workbench-token")) {
                    builder.header(k, v)
                }
            }
            if (!injectBearer.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $injectBearer")
            }
            val reqBody = if (method in setOf("POST", "PUT", "PATCH")) {
                bodyBytes.toRequestBody(headers["content-type"]?.toMediaTypeOrNull())
            } else {
                null
            }
            builder.method(method, reqBody)
            forwardClient.newCall(builder.build()).execute().use { resp ->
                val respBytes = resp.body?.bytes() ?: ByteArray(0)
                val ctype = resp.header("Content-Type") ?: "application/json; charset=utf-8"
                writeBytes(out, resp.code, resp.message.ifBlank { "OK" }, ctype, respBytes)
            }
        }.onFailure { err ->
            writeJson(out, 502, "Bad Gateway", JSONObject().put("error", "Upstream forward failed: ${err.message}").toString())
        }
    }

    private fun readAssetBytes(assetPath: String): ByteArray? =
        runCatching {
            context.assets.open(assetPath).use { it.readBytes() }
        }.getOrNull()

    private fun isTokenValid(candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            workbenchToken.toByteArray(Charsets.UTF_8),
        )
    }

    private fun extractToken(headers: Map<String, String>, queryString: String): String? {
        val headerToken = headers["x-workbench-token"]?.trim()
        if (!headerToken.isNullOrBlank()) return headerToken
        val bearer = headers["authorization"]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
        if (!bearer.isNullOrBlank()) return bearer
        val queryToken = queryString.split("&")
            .firstOrNull { it.startsWith("wb_token=") }
            ?.substringAfter("wb_token=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.trim()
        if (!queryToken.isNullOrBlank()) return queryToken
        val cookieHeader = headers["cookie"].orEmpty()
        return cookieHeader.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("vsultra_wb_session=") }
            ?.substringAfter("vsultra_wb_session=")
            ?.trim()
    }

    private data class ParsedHttpRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val bodyBytes: ByteArray,
    )

    private fun readHttpRequest(input: BufferedInputStream): ParsedHttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var p3 = 0; var p2 = 0; var p1 = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
            if (headerBytes.size() > 32_768) return null
            p3 = p2; p2 = p1; p1 = b
        }
        val headerLines = headerBytes.toString(Charsets.US_ASCII.name()).split("\r\n").filter { it.isNotEmpty() }
        val reqParts = headerLines.firstOrNull()?.split(" ") ?: return null
        val method = reqParts.getOrNull(0)?.uppercase() ?: return null
        val target = reqParts.getOrNull(1) ?: "/"
        val headers = mutableMapOf<String, String>()
        headerLines.drop(1).forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 2_097_152) ?: 0
        val bodyBytes = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
            if (n <= 0) break
            readTotal += n
        }
        return ParsedHttpRequest(method, target, headers, bodyBytes.copyOf(readTotal))
    }

    private fun writeJson(out: OutputStream, code: Int, status: String, jsonBody: String) {
        writeBytes(out, code, status, "application/json; charset=utf-8", jsonBody.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytes(
        out: OutputStream,
        code: Int,
        status: String,
        contentType: String,
        body: ByteArray,
        extraHeader: String = "",
        headOnly: Boolean = false,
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
        if (!headOnly) out.write(body)
        out.flush()
    }

    private fun appendLog(line: String) {
        logs.add("[${System.currentTimeMillis()}] $line")
        if (logs.size > 120) logs.removeAt(0)
    }
}
