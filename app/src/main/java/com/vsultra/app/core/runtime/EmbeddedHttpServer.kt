package com.vsultra.app.core.runtime

import com.vsultra.app.domain.EnvironmentScope
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

class EmbeddedHttpServer(
    val port: Int,
    val workspaceSlug: String,
    val projectId: String,
    val environmentScope: EnvironmentScope,
    private val workspaceDir: File,
    private val scope: CoroutineScope,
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
        appendLog("ProjectDevServer bound to http://127.0.0.1:$port (scope=${environmentScope.name})")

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
        appendLog("HTTP server on port $port stopped.")
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
            val requestLine = reader.readLine() ?: return
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isBlank()) break
            }
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase() ?: "GET"
            val rawPath = parts.getOrNull(1)?.substringBefore("?") ?: "/"
            val decoded = runCatching { URLDecoder.decode(rawPath, "UTF-8") }.getOrDefault("/")
            requestCount.incrementAndGet()
            appendLog("$method $decoded")

            val out = sock.getOutputStream()
            if (method !in setOf("GET", "HEAD")) {
                writeResponse(out, 405, "Method Not Allowed", "text/plain; charset=utf-8", "405 Method Not Allowed".toByteArray(), headOnly = false)
                return
            }
            val headOnly = method == "HEAD"
            when {
                decoded == "/health" || decoded == "/api/health" -> {
                    val body = JSONObject().apply {
                        put("status", "ok")
                        put("role", "PROJECT_DEV_SERVER")
                        put("isVsCodeWorkbench", false)
                        put("server", "VS Ultra Project Dev Server")
                        put("port", port)
                        put("workspaceSlug", workspaceSlug)
                        put("projectId", projectId)
                        put("scope", environmentScope.name)
                        put("uptimeMs", System.currentTimeMillis() - startedAt.get())
                        put("requests", requestCount.get())
                    }.toString().toByteArray(Charsets.UTF_8)
                    writeResponse(out, 200, "OK", "application/json; charset=utf-8", body, headOnly)
                }

                else -> serveWorkspacePath(out, decoded, headOnly)
            }
        }
    }

    private fun serveWorkspacePath(out: OutputStream, requestPath: String, headOnly: Boolean = false) {
        val normalized = requestPath.trimStart('/')
        val target = if (normalized.isEmpty()) File(workspaceDir, "index.html") else File(workspaceDir, normalized)
        val canonicalBase = workspaceDir.canonicalPath
        val canonicalTarget = target.canonicalPath
        if (canonicalTarget != canonicalBase && !canonicalTarget.startsWith(canonicalBase + File.separator)) {
            writeResponse(out, 403, "Forbidden", "text/plain", "403 Forbidden".toByteArray(), headOnly)
            return
        }
        if (target.exists() && target.isFile) {
            writeResponse(out, 200, "OK", mimeType(target.name), target.readBytes(), headOnly)
        } else {
            val listing = buildString {
                append("<!doctype html><html><body style='font-family:monospace;background:#111317;color:#E6EDF3;padding:20px'>")
                append("<h2>VS Ultra Loopback Workspace: ${htmlEscape(workspaceSlug)} (:$port)</h2><ul>")
                workspaceDir.listFiles()?.sortedBy { it.name }?.forEach {
                    val safeName = htmlEscape(it.name)
                    append("<li><a style='color:#4FC1FF' href='/$safeName'>$safeName</a> (${it.length()} B)</li>")
                }
                append("</ul><p><a style='color:#7CE38B' href='/health'>/health</a></p></body></html>")
            }.toByteArray(Charsets.UTF_8)
            writeResponse(out, 200, "OK", "text/html; charset=utf-8", listing, headOnly)
        }
    }

    private fun htmlEscape(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

    private fun writeResponse(
        out: OutputStream,
        code: Int,
        status: String,
        contentType: String,
        body: ByteArray,
        headOnly: Boolean = false,
    ) {
        val header = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(header)
        if (!headOnly) out.write(body)
        out.flush()
    }

    private fun appendLog(line: String) {
        logs.add("[${System.currentTimeMillis()}] $line")
        if (logs.size > 120) {
            logs.removeAt(0)
        }
    }

    private fun mimeType(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> "text/html; charset=utf-8"
            "js", "mjs" -> "application/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "md", "txt", "log" -> "text/plain; charset=utf-8"
            else -> "application/octet-stream"
        }
}
