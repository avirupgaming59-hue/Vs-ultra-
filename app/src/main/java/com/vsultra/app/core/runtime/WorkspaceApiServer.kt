package com.vsultra.app.core.runtime

import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.EnvironmentScope
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Isolated Workspace Management API Server running on its own dynamically allocated loopback port (P_api).
 * Separated cleanly from ProjectDevServer (P_dev) and gated by an internal session bearer token.
 */
class WorkspaceApiServer(
    val port: Int,
    val workspaceId: String,
    val workspaceSlug: String,
    val environmentScope: EnvironmentScope,
    private val storage: InternalStorageManager,
    private val commandRunner: suspend (command: String) -> TerminalExecResult,
    private val scope: CoroutineScope,
    val sessionToken: String = UUID.randomUUID().toString().replace("-", ""),
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val running = AtomicBoolean(false)
    val startedAt = AtomicLong(0L)
    val requestCount = AtomicLong(0L)
    val logs = CopyOnWriteArrayList<String>()

    fun isRunning(): Boolean = running.get() && serverSocket?.isClosed == false

    fun start(): Result<Int> = runCatching {
        if (isRunning()) return@runCatching port
        val socket = ServerSocket(port, 32, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        running.set(true)
        startedAt.set(System.currentTimeMillis())
        appendLog("WorkspaceApiServer [$workspaceId] listening on 127.0.0.1:$port")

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
        appendLog("WorkspaceApiServer [$workspaceId] stopped.")
    }

    private suspend fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 8000
            val input = BufferedInputStream(sock.getInputStream())
            val req = readHttpRequest(input) ?: return
            requestCount.incrementAndGet()
            val out = sock.getOutputStream()

            val pathOnly = req.target.substringBefore("?")
            val query = parseQuery(req.target.substringAfter("?", ""))
            appendLog("${req.method} $pathOnly")

            if (req.method == "GET" && (pathOnly == "/health" || pathOnly == "/api/health")) {
                val payload = JSONObject().apply {
                    put("status", "ok")
                    put("role", "WORKSPACE_API")
                    put("workspaceId", workspaceId)
                    put("workspaceSlug", workspaceSlug)
                    put("scope", environmentScope.name)
                    put("port", port)
                    put("requests", requestCount.get())
                }.toString()
                writeJson(out, 200, "OK", payload)
                return
            }

            // Enforce Bearer session authentication for all management endpoints
            val authHeader = req.headers["authorization"].orEmpty()
            val presentedToken = authHeader.removePrefix("Bearer ").trim()
            if (presentedToken.isEmpty() || !MessageDigest.isEqual(presentedToken.toByteArray(), sessionToken.toByteArray())) {
                writeJson(out, 401, "Unauthorized", JSONObject().put("error", "Workspace API bearer token required").toString())
                return
            }

            try {
                when {
                    req.method == "GET" && pathOnly == "/api/files" -> {
                        val files = storage.listWorkspaceFiles(environmentScope, workspaceSlug)
                        val arr = JSONArray()
                        files.forEach { f ->
                            arr.put(
                                JSONObject().apply {
                                    put("relativePath", f.relativePath)
                                    put("name", f.name)
                                    put("isDirectory", f.isDirectory)
                                    put("sizeBytes", f.sizeBytes)
                                    put("language", f.language)
                                },
                            )
                        }
                        writeJson(out, 200, "OK", JSONObject().put("workspaceId", workspaceId).put("files", arr).toString())
                    }

                    req.method == "GET" && pathOnly == "/api/file" -> {
                        val rel = query["path"].orEmpty()
                        val content = CommandSafetyValidator.redactSecrets(storage.readFile(environmentScope, workspaceSlug, rel))
                        writeJson(out, 200, "OK", JSONObject().put("path", rel).put("content", content).toString())
                    }

                    req.method == "POST" && pathOnly == "/api/file" -> {
                        val bodyJson = JSONObject(req.body)
                        val rel = bodyJson.getString("path")
                        val content = bodyJson.getString("content")
                        val saved = storage.writeFile(environmentScope, workspaceSlug, rel, content)
                        writeJson(out, 200, "OK", JSONObject().put("saved", saved.relativePath).put("sizeBytes", saved.sizeBytes).toString())
                    }

                    req.method == "POST" && pathOnly == "/api/mkdir" -> {
                        val bodyJson = JSONObject(req.body)
                        val rel = bodyJson.getString("path")
                        val created = storage.createDirectory(environmentScope, workspaceSlug, rel)
                        writeJson(out, 200, "OK", JSONObject().put("created", created).put("path", rel).toString())
                    }

                    req.method == "POST" && pathOnly == "/api/rename" -> {
                        val bodyJson = JSONObject(req.body)
                        val fromRel = bodyJson.getString("from")
                        val toRel = bodyJson.getString("to")
                        val ok = storage.renamePath(environmentScope, workspaceSlug, fromRel, toRel)
                        if (ok) {
                            writeJson(out, 200, "OK", JSONObject().put("renamed", true).put("from", fromRel).put("to", toRel).toString())
                        } else {
                            writeJson(out, 404, "Not Found", JSONObject().put("error", "Source path not found").toString())
                        }
                    }

                    req.method == "DELETE" && pathOnly == "/api/file" -> {
                        val rel = query["path"].orEmpty()
                        val ok = storage.deletePath(environmentScope, workspaceSlug, rel)
                        writeJson(out, if (ok) 200 else 404, if (ok) "OK" else "Not Found", JSONObject().put("deleted", ok).toString())
                    }

                    req.method == "GET" && pathOnly == "/api/search" -> {
                        val q = query["q"].orEmpty()
                        val hits = storage.searchWorkspaceFiles(environmentScope, workspaceSlug, q)
                        val arr = JSONArray()
                        hits.forEach { m ->
                            arr.put(
                                JSONObject().apply {
                                    put("relativePath", m.relativePath)
                                    put("matchType", m.matchType)
                                    put("lineNumber", m.lineNumber)
                                    put("snippet", m.snippet)
                                },
                            )
                        }
                        writeJson(out, 200, "OK", JSONObject().put("query", q).put("matches", arr).toString())
                    }

                    req.method == "POST" && pathOnly == "/api/terminal" -> {
                        val cmd = JSONObject(req.body).getString("command")
                        val res = commandRunner(cmd)
                        val payload = JSONObject().apply {
                            put("exitCode", res.exitCode)
                            put("stdout", res.stdout)
                            put("stderr", res.stderr)
                            put("durationMs", res.durationMs)
                        }.toString()
                        writeJson(out, 200, "OK", payload)
                    }

                    else -> writeJson(out, 404, "Not Found", JSONObject().put("error", "Unknown Workspace API route").toString())
                }
            } catch (sec: SecurityException) {
                writeJson(out, 403, "Forbidden", JSONObject().put("error", sec.message ?: "Access denied").toString())
            } catch (e: Exception) {
                writeJson(out, 400, "Bad Request", JSONObject().put("error", e.message ?: "Request failed").toString())
            }
        }
    }

    private data class ParsedHttpRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun readHttpRequest(input: BufferedInputStream): ParsedHttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
            if (headerBytes.size() > 32_768) return null
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        val headerText = headerBytes.toString(Charsets.US_ASCII.name())
        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
        val requestLine = lines.firstOrNull()?.split(" ") ?: return null
        val method = requestLine.getOrNull(0)?.uppercase() ?: return null
        val target = requestLine.getOrNull(1) ?: "/"
        val headers = mutableMapOf<String, String>()
        lines.drop(1).forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 1_048_576) ?: 0
        val bodyBytes = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
            if (n <= 0) break
            readTotal += n
        }
        val body = String(bodyBytes, 0, readTotal, Charsets.UTF_8)
        return ParsedHttpRequest(method, target, headers, body)
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        return qs.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    private fun writeJson(out: OutputStream, code: Int, status: String, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(header)
        out.write(bytes)
        out.flush()
    }

    private fun appendLog(line: String) {
        logs.add("[${System.currentTimeMillis()}] $line")
        if (logs.size > 120) logs.removeAt(0)
    }
}
