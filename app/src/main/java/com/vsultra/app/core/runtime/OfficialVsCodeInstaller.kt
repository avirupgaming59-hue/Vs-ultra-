package com.vsultra.app.core.runtime

import android.content.Context
import android.os.Build
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface OfficialRuntimeInstallState {
    data class NotInstalled(
        val archLabel: String,
        val runtimeDir: String,
        val note: String = "",
    ) : OfficialRuntimeInstallState

    data class Downloading(
        val progressPct: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val sourceUrl: String,
    ) : OfficialRuntimeInstallState

    data class Extracting(val message: String) : OfficialRuntimeInstallState

    data class Installed(
        val binaryPath: String,
        val binaryKind: String,
        val sizeBytes: Long,
    ) : OfficialRuntimeInstallState

    data class Failed(
        val message: String,
        val remediation: String,
    ) : OfficialRuntimeInstallState
}

/**
 * Downloads, verifies, extracts, and sets executable permissions for genuine Microsoft VS Code
 * (`code serve-web`) or OpenVSCode Server / code-server binaries inside the app's private runtime
 * directory (`filesDir/runtime/`). Zero custom/fake HTML editors are ever bundled or installed.
 */
class OfficialVsCodeInstaller(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build(),
) {
    val runtimeRootDir: File
        get() = File(context.filesDir, "runtime").apply { mkdirs() }

    val runtimeBinDir: File
        get() = File(runtimeRootDir, "bin").apply { mkdirs() }

    private val _installState = MutableStateFlow<OfficialRuntimeInstallState>(computeCurrentState())
    val installState: StateFlow<OfficialRuntimeInstallState> = _installState.asStateFlow()

    fun primaryAbi(): String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "arm64-v8a" }

    fun recommendedDownloadUrl(): String {
        val abi = primaryAbi().lowercase()
        return if (abi.contains("x86_64") || abi.contains("x64")) {
            VSCODE_CLI_X64_URL
        } else {
            VSCODE_CLI_ARM64_URL
        }
    }

    fun findInstalledBinary(): File? {
        val candidates = listOf(
            File(runtimeBinDir, "code"),
            File(runtimeBinDir, "openvscode-server"),
            File(runtimeBinDir, "code-server"),
            File("/data/data/com.termux/files/usr/bin/code-server"),
        )
        return candidates.firstOrNull { f ->
            if (!f.exists() || !f.isFile || f.length() <= 0L) return@firstOrNull false
            if (!f.canExecute()) {
                runCatching { f.setExecutable(true, false) }
            }
            f.canExecute()
        }
    }

    fun refreshState(): OfficialRuntimeInstallState {
        val next = computeCurrentState()
        _installState.value = next
        return next
    }

    private fun computeCurrentState(): OfficialRuntimeInstallState {
        val bin = findInstalledBinary()
        return if (bin != null) {
            OfficialRuntimeInstallState.Installed(
                binaryPath = bin.absolutePath,
                binaryKind = bin.name,
                sizeBytes = bin.length(),
            )
        } else {
            OfficialRuntimeInstallState.NotInstalled(
                archLabel = primaryAbi(),
                runtimeDir = runtimeBinDir.absolutePath,
                note = "Download official VS Code CLI (`code serve-web`) or launch Termux `code-server`.",
            )
        }
    }

    suspend fun installFromTarGzUrl(
        downloadUrl: String = recommendedDownloadUrl(),
    ): Result<File> = withContext(Dispatchers.IO) {
        val cleanUrl = downloadUrl.trim()
        if (!cleanUrl.startsWith("https://") && !cleanUrl.startsWith("http://127.0.0.1") && !cleanUrl.startsWith("http://localhost")) {
            val err = IllegalArgumentException("Installer URL must use HTTPS (or loopback test mirror).")
            _installState.value = OfficialRuntimeInstallState.Failed(
                message = err.message ?: "Invalid download URL",
                remediation = "Use official Microsoft VS Code download URL or HTTPS mirror.",
            )
            return@withContext Result.failure(err)
        }

        val tempArchive = File(runtimeRootDir, "vscode-cli-download.tar.gz")
        val stagingDir = File(runtimeRootDir, "staging").apply {
            deleteRecursively()
            mkdirs()
        }

        runCatching {
            _installState.value = OfficialRuntimeInstallState.Downloading(
                progressPct = 0,
                downloadedBytes = 0L,
                totalBytes = -1L,
                sourceUrl = cleanUrl,
            )

            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", "VS-Shell-Android/1.0")
                .get()
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Download failed with HTTP ${resp.code} from $cleanUrl")
                }
                val body = resp.body ?: error("Empty response body from $cleanUrl")
                val totalBytes = body.contentLength()
                var downloaded = 0L
                val buf = ByteArray(16 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(tempArchive).use { out ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            downloaded += read
                            val pct = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            } else {
                                0
                            }
                            _installState.value = OfficialRuntimeInstallState.Downloading(
                                progressPct = pct,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                sourceUrl = cleanUrl,
                            )
                        }
                    }
                }
            }

            _installState.value = OfficialRuntimeInstallState.Extracting("Extracting official VS Code archive...")
            extractTarGz(tempArchive, stagingDir)

            val extractedBinary = locateBinaryRecursive(stagingDir)
                ?: error("Downloaded archive did not contain an executable `code`, `openvscode-server`, or `code-server` binary.")

            // Promote extracted tree cleanly if multi-file (openvscode-server/code-server) or copy single CLI binary
            val targetBin = if (File(stagingDir, "node").exists() || stagingDir.walkTopDown().any { it.name == "package.json" }) {
                val bundleDir = File(runtimeRootDir, "server_bundle").apply {
                    deleteRecursively()
                    mkdirs()
                }
                stagingDir.copyRecursively(bundleDir, overwrite = true)
                val bundledExec = locateBinaryRecursive(bundleDir) ?: error("Missing server executable after copy")
                bundledExec.setExecutable(true, false)
                val wrapper = File(runtimeBinDir, bundledExec.name)
                wrapper.writeText("#!/system/bin/sh\nexec \"${bundledExec.absolutePath}\" \"\$@\"\n")
                wrapper.setExecutable(true, false)
                wrapper
            } else {
                val destBin = File(runtimeBinDir, extractedBinary.name)
                extractedBinary.copyTo(destBin, overwrite = true)
                destBin.setExecutable(true, false)
                destBin
            }

            require(targetBin.exists() && targetBin.canExecute()) {
                "Failed to set +x permission on ${targetBin.absolutePath}"
            }

            tempArchive.delete()
            stagingDir.deleteRecursively()

            _installState.value = OfficialRuntimeInstallState.Installed(
                binaryPath = targetBin.absolutePath,
                binaryKind = targetBin.name,
                sizeBytes = targetBin.length(),
            )
            targetBin
        }.onFailure { err ->
            tempArchive.delete()
            stagingDir.deleteRecursively()
            _installState.value = OfficialRuntimeInstallState.Failed(
                message = err.message ?: "Official VS Code install failed",
                remediation = "Check network connectivity, or run `code-server` in Termux / remote Linux host and enter its URL.",
            )
        }
    }

    private fun locateBinaryRecursive(dir: File): File? {
        val preferredNames = listOf("code", "openvscode-server", "code-server")
        val allFiles = dir.walkTopDown().filter { it.isFile && it.length() > 0L }.toList()
        for (name in preferredNames) {
            allFiles.firstOrNull { it.name == name }?.let { return it }
        }
        return null
    }

    /**
     * Pure-Kotlin `.tar.gz` extractor built on JDK `GZIPInputStream` with strict canonical path
     * validation to prevent Tar/Zip-Slip traversal outside [destDir].
     */
    internal fun extractTarGz(archiveFile: File, destDir: File) {
        val destCanon = destDir.canonicalPath
        GZIPInputStream(BufferedInputStream(FileInputStream(archiveFile))).use { gzis ->
            val header = ByteArray(512)
            var pendingLongName: String? = null
            while (true) {
                val readHeader = readFullyOrEof(gzis, header)
                if (!readHeader || isAllZero(header)) break

                val rawName = parseTarString(header, 0, 100)
                val prefix = parseTarString(header, 345, 155)
                val sizeOctal = parseTarString(header, 124, 12).trim()
                val size = if (sizeOctal.isEmpty()) 0L else sizeOctal.toLong(8)
                val typeFlag = header[156].toInt().toChar()

                val fullName = pendingLongName ?: if (prefix.isNotBlank()) "$prefix/$rawName" else rawName
                pendingLongName = null

                if (typeFlag == 'L') {
                    // GNU tar long filename metadata block
                    val nameBytes = ByteArray(size.toInt())
                    readExactBytes(gzis, nameBytes)
                    skipTarPadding(gzis, size)
                    pendingLongName = nameBytes.toString(Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                    continue
                }

                if (typeFlag == 'x' || typeFlag == 'g') {
                    // PAX extended header — skip payload cleanly
                    skipExactBytes(gzis, size)
                    skipTarPadding(gzis, size)
                    continue
                }

                val unixName = fullName.replace('\\', '/')
                if (unixName.startsWith("/") || unixName.split('/').any { it == ".." }) {
                    throw SecurityException("Blocked Tar-Slip entry: $fullName")
                }

                var cleanRel = unixName
                while (cleanRel.startsWith("./")) {
                    cleanRel = cleanRel.removePrefix("./")
                }
                if (cleanRel.isEmpty() || cleanRel == ".") {
                    skipExactBytes(gzis, size)
                    skipTarPadding(gzis, size)
                    continue
                }

                val outFile = File(destDir, cleanRel)
                val outCanon = outFile.canonicalPath
                if (outCanon != destCanon && !outCanon.startsWith(destCanon + File.separator)) {
                    throw SecurityException("Blocked Tar-Slip entry: $fullName")
                }

                if (typeFlag == '5' || fullName.endsWith('/')) {
                    outFile.mkdirs()
                    skipExactBytes(gzis, size)
                    skipTarPadding(gzis, size)
                } else if (typeFlag == '0' || typeFlag == '\u0000') {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        val buf = ByteArray(8192)
                        var remaining = size
                        while (remaining > 0L) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = gzis.read(buf, 0, toRead)
                            if (n <= 0) throw EOFException("Unexpected EOF inside tar entry $cleanRel")
                            fos.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    skipTarPadding(gzis, size)
                    val modeOctal = parseTarString(header, 100, 8).trim()
                    val modeBits = modeOctal.toIntOrNull(8) ?: 0
                    if ((modeBits and 0b001_000_000) != 0 || outFile.name in setOf("code", "code-server", "openvscode-server")) {
                        outFile.setExecutable(true, false)
                    }
                } else {
                    skipExactBytes(gzis, size)
                    skipTarPadding(gzis, size)
                }
            }
        }
    }

    private fun readFullyOrEof(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) {
                return if (off == 0) false else throw EOFException("Truncated tar header")
            }
            off += n
        }
        return true
    }

    private fun readExactBytes(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) throw EOFException("Truncated tar block")
            off += n
        }
    }

    private fun skipExactBytes(input: InputStream, count: Long) {
        var rem = count
        val scratch = ByteArray(4096)
        while (rem > 0L) {
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), rem).toInt())
            if (n <= 0) throw EOFException("Truncated tar entry payload")
            rem -= n
        }
    }

    private fun skipTarPadding(input: InputStream, size: Long) {
        val mod = (size % 512L).toInt()
        if (mod != 0) {
            skipExactBytes(input, (512 - mod).toLong())
        }
    }

    private fun parseTarString(buf: ByteArray, offset: Int, length: Int): String {
        val end = (offset + length).coerceAtMost(buf.size)
        var actualEnd = offset
        while (actualEnd < end && buf[actualEnd] != 0.toByte()) {
            actualEnd++
        }
        return String(buf, offset, actualEnd - offset, Charsets.UTF_8)
    }

    private fun isAllZero(buf: ByteArray): Boolean = buf.all { it == 0.toByte() }

    companion object {
        const val VSCODE_CLI_ARM64_URL =
            "https://code.visualstudio.com/sha/download?build=stable&os=cli-alpine-arm64"
        const val VSCODE_CLI_X64_URL =
            "https://code.visualstudio.com/sha/download?build=stable&os=cli-alpine-x64"
    }
}
