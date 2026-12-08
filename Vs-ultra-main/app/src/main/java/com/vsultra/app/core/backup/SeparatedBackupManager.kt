package com.vsultra.app.core.backup

import com.vsultra.app.core.security.OwnerSecurityManager
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.BackupPackageSummary
import com.vsultra.app.domain.RestoreConflictPolicy
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject

class SeparatedBackupManager(
    private val storage: InternalStorageManager,
    private val securityManager: OwnerSecurityManager,
) {
    private val excludedPathTokens = setOf(
        "internal", "internal_vscode_runtime", "node_modules", ".cache", "logs", ".git",
    )

    fun isExcludedFromOrdinaryBackup(relativePath: String): Boolean {
        val segments = relativePath.replace('\\', '/').split('/')
        if (segments.any { it in excludedPathTokens }) return true
        val lower = relativePath.lowercase()
        return lower.endsWith(".log") || lower.endsWith(".pid") || lower.endsWith(".tmp") || lower == ".env"
    }

    /**
     * Ordinary backup: streams ONLY user-facing workspaces directly to disk. Strictly excludes
     * internal binaries, internal AI environment, node_modules, caches, logs, and .env secrets.
     */
    fun createOrdinaryBackup(): Result<BackupPackageSummary> = runCatching {
        val id = "bk_user_${System.currentTimeMillis()}"
        val outFile = File(storage.backupsExportDir, "$id.zip")
        val tmpZip = File.createTempFile("vsu_ord_", ".zip.tmp", storage.backupsExportDir)
        var included = 0
        var excluded = 0
        var totalBytes = 0L

        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZip))).use { zos ->
                storage.userWorkspacesRoot.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(storage.userWorkspacesRoot).path.replace(File.separatorChar, '/')
                    if (isExcludedFromOrdinaryBackup(rel)) {
                        excluded++
                    } else {
                        totalBytes += f.length()
                        require(totalBytes <= MAX_ARCHIVE_BYTES) { "Ordinary backup exceeds maximum archive limit (${MAX_ARCHIVE_BYTES / (1024 * 1024)}MB)." }
                        zos.putNextEntry(ZipEntry("workspaces/$rel"))
                        f.inputStream().buffered().use { it.copyTo(zos, 8192) }
                        zos.closeEntry()
                        included++
                    }
                }
                excluded += storage.internalRoot.walkTopDown().count { it.isFile }
            }
            if (!tmpZip.renameTo(outFile)) {
                tmpZip.copyTo(outFile, overwrite = true)
            }
            val sha = streamSha256(outFile)
            BackupPackageSummary(
                packageId = id,
                filePath = outFile.absolutePath,
                isOwnerEncryptedInternal = false,
                includedFilesCount = included,
                excludedItemsCount = excluded,
                sha256Checksum = sha,
                createdAt = System.currentTimeMillis(),
                note = "Ordinary user backup ($included files; excluded $excluded internal/runtime/cache files).",
            )
        } finally {
            tmpZip.delete()
        }
    }

    /**
     * Owner-only streaming AES-256-GCM encrypted backup of protected Internal VS Code environment.
     */
    fun createOwnerInternalEncryptedBackup(securityCode: CharArray): Result<BackupPackageSummary> = runCatching {
        val ownerState = securityManager.state.value
        check(ownerState.isVerifiedOwner && ownerState.isSecurityCodeConfigured) {
            "Verified Owner account & Security Code required for internal VS Code backup."
        }
        val id = "bk_owner_internal_${System.currentTimeMillis()}"
        val envelopeFile = File(storage.backupsExportDir, "$id.vsuenc")
        val tmpZip = File.createTempFile("vsu_plain_", ".zip.tmp", storage.backupsExportDir)
        val tmpCipher = File.createTempFile("vsu_enc_", ".bin.tmp", storage.backupsExportDir)
        val tmpEnvelope = File.createTempFile("vsu_env_", ".vsuenc.tmp", storage.backupsExportDir)
        var included = 0
        var excluded = 0
        var totalBytes = 0L

        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZip))).use { zos ->
                val protectedDirs = listOf(
                    storage.internalProjectsDir,
                    storage.internalAiContextDir,
                    storage.internalRecoveryEngineDir,
                    storage.internalBackupManifestDir,
                )
                protectedDirs.forEach { dir ->
                    dir.walkTopDown().filter { it.isFile }.forEach { f ->
                        val rel = f.relativeTo(storage.internalRoot).path.replace(File.separatorChar, '/')
                        if (rel.endsWith(".log") || rel.endsWith(".pid") || rel.startsWith("runtime/")) {
                            excluded++
                        } else {
                            totalBytes += f.length()
                            require(totalBytes <= MAX_ARCHIVE_BYTES) { "Owner internal backup exceeds maximum archive limit." }
                            zos.putNextEntry(ZipEntry("internal/$rel"))
                            f.inputStream().buffered().use { it.copyTo(zos, 8192) }
                            zos.closeEntry()
                            included++
                        }
                    }
                }
            }

            BufferedInputStream(FileInputStream(tmpZip)).use { plainIn ->
                BufferedOutputStream(FileOutputStream(tmpCipher)).use { cipherOut ->
                    securityManager.encryptInternalStream(plainIn, cipherOut, id, securityCode)
                }
            }

            val checksum = streamSha256(tmpCipher)
            val header = JSONObject().apply {
                put("packageId", id)
                put("ownerUid", ownerState.uid)
                put("sha256", checksum)
                put("includedCount", included)
                put("createdAt", System.currentTimeMillis())
            }.toString()
            val headerBytes = header.toByteArray(Charsets.UTF_8)

            BufferedOutputStream(FileOutputStream(tmpEnvelope)).use { fos ->
                val len = headerBytes.size
                fos.write(byteArrayOf((len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte()))
                fos.write(headerBytes)
                BufferedInputStream(FileInputStream(tmpCipher)).use { it.copyTo(fos, 8192) }
            }

            if (!tmpEnvelope.renameTo(envelopeFile)) {
                tmpEnvelope.copyTo(envelopeFile, overwrite = true)
            }
            val manifestFile = File(storage.internalBackupManifestDir, "$id.json")
            manifestFile.writeText(header)

            BackupPackageSummary(
                packageId = id,
                filePath = envelopeFile.absolutePath,
                isOwnerEncryptedInternal = true,
                includedFilesCount = included,
                excludedItemsCount = excluded,
                sha256Checksum = checksum,
                createdAt = System.currentTimeMillis(),
                note = "Owner AES-256-GCM encrypted internal backup ($included protected files).",
            )
        } finally {
            tmpZip.delete()
            tmpCipher.delete()
            tmpEnvelope.delete()
        }
    }

    fun restoreBackup(
        packageFile: File,
        conflictPolicy: RestoreConflictPolicy,
        securityCode: CharArray? = null,
    ): Result<Int> = runCatching {
        require(packageFile.exists() && packageFile.isFile) { "Backup file not found." }
        if (packageFile.name.endsWith(".vsuenc")) {
            val code = securityCode ?: error("Owner Security Code is required to restore protected internal backup.")
            val fileSize = packageFile.length()
            require(fileSize > 8L && fileSize <= MAX_ARCHIVE_BYTES + 65_536L) { "Invalid encrypted backup size." }

            val tmpDecryptedZip = File.createTempFile("vsu_dec_", ".zip.tmp", storage.backupsExportDir)
            try {
                val (packageId, expectedSha, headerLen) = BufferedInputStream(FileInputStream(packageFile)).use { bis ->
                    val lenBytes = ByteArray(4)
                    var r = 0
                    while (r < 4) {
                        val n = bis.read(lenBytes, r, 4 - r)
                        if (n <= 0) error("Corrupted encrypted backup header.")
                        r += n
                    }
                    val hLen = ((lenBytes[0].toInt() and 0xFF) shl 24) or
                        ((lenBytes[1].toInt() and 0xFF) shl 16) or
                        ((lenBytes[2].toInt() and 0xFF) shl 8) or
                        (lenBytes[3].toInt() and 0xFF)
                    require(hLen in 2..1_048_576 && 4L + hLen <= fileSize) { "Corrupted encrypted backup header length." }
                    val hBytes = ByteArray(hLen)
                    var hr = 0
                    while (hr < hLen) {
                        val n = bis.read(hBytes, hr, hLen - hr)
                        if (n <= 0) error("Truncated encrypted backup header.")
                        hr += n
                    }
                    val header = JSONObject(String(hBytes, Charsets.UTF_8))
                    Triple(header.getString("packageId"), header.getString("sha256"), hLen)
                }

                // Verify SHA-256 of ciphertext payload via streaming before/during decrypt
                val actualSha = BufferedInputStream(FileInputStream(packageFile)).use { bis ->
                    skipFully(bis, 4L + headerLen)
                    streamSha256FromStream(bis)
                }
                check(actualSha == expectedSha) { "Backup checksum verification failed!" }

                BufferedInputStream(FileInputStream(packageFile)).use { bis ->
                    skipFully(bis, 4L + headerLen)
                    BufferedOutputStream(FileOutputStream(tmpDecryptedZip)).use { zOut ->
                        securityManager.decryptInternalStream(bis, zOut, packageId, code)
                    }
                }

                extractZipAtomically(tmpDecryptedZip, storage.rootFilesDir, conflictPolicy, requiredPrefix = "internal/")
            } finally {
                tmpDecryptedZip.delete()
            }
        } else {
            require(packageFile.length() <= MAX_ARCHIVE_BYTES) { "Backup archive exceeds maximum allowed size." }
            extractZipAtomically(packageFile, storage.rootFilesDir, conflictPolicy, requiredPrefix = "workspaces/")
        }
    }

    /**
     * Stages all entries into a temporary directory, enforcing Zip Slip, scope prefix, entry count,
     * and uncompressed Zip Bomb limits BEFORE committing any file to `destRoot`.
     */
    private fun extractZipAtomically(
        zipFile: File,
        destRoot: File,
        conflictPolicy: RestoreConflictPolicy,
        requiredPrefix: String,
    ): Int {
        val stagingDir = File(storage.backupsExportDir, "staging_${System.nanoTime()}").apply { mkdirs() }
        val stagedEntries = mutableListOf<Pair<String, File>>()
        var totalUncompressed = 0L
        var entryCount = 0
        val canonicalStaging = stagingDir.canonicalPath
        val canonicalDest = destRoot.canonicalPath

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        entryCount++
                        require(entryCount <= MAX_ARCHIVE_ENTRIES) { "Archive exceeds maximum entry count ($MAX_ARCHIVE_ENTRIES)." }
                        val normalizedEntry = entry.name.replace('\\', '/').trimStart('/')
                        if (requiredPrefix.isNotEmpty() && !normalizedEntry.startsWith(requiredPrefix)) {
                            throw SecurityException("Backup entry '${entry.name}' violates scope boundary ($requiredPrefix).")
                        }
                        val destCheck = File(destRoot, normalizedEntry)
                        if (!destCheck.canonicalPath.startsWith(canonicalDest + File.separator)) {
                            throw SecurityException("Zip slip detected in backup entry: ${entry.name}")
                        }
                        val stagedTarget = File(stagingDir, normalizedEntry)
                        if (!stagedTarget.canonicalPath.startsWith(canonicalStaging + File.separator)) {
                            throw SecurityException("Zip slip detected in staging entry: ${entry.name}")
                        }
                        stagedTarget.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(stagedTarget)).use { out ->
                            val buf = ByteArray(8192)
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                totalUncompressed += n
                                require(totalUncompressed <= MAX_ARCHIVE_BYTES) { "Archive exceeds maximum uncompressed size limit (Zip Bomb guard)." }
                                out.write(buf, 0, n)
                            }
                        }
                        stagedEntries += normalizedEntry to stagedTarget
                    }
                    entry = zis.nextEntry
                }
            }

            // All entries validated & staged cleanly -> commit atomically to destination
            var restored = 0
            for ((rel, stagedFile) in stagedEntries) {
                var target = File(destRoot, rel)
                if (target.exists()) {
                    when (conflictPolicy) {
                        RestoreConflictPolicy.KEEP_EXISTING -> continue
                        RestoreConflictPolicy.OVERWRITE -> Unit
                        RestoreConflictPolicy.RESTORE_AS_COPY -> {
                            val ext = target.extension
                            val base = target.nameWithoutExtension
                            val copyName = if (ext.isNotEmpty()) "${base}_restored_${System.currentTimeMillis()}.$ext"
                            else "${base}_restored_${System.currentTimeMillis()}"
                            target = File(target.parentFile, copyName)
                        }
                    }
                }
                target.parentFile?.mkdirs()
                stagedFile.copyTo(target, overwrite = true)
                restored++
            }
            return restored
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    fun listBackups(): List<BackupPackageSummary> {
        return storage.backupsExportDir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".zip") || it.name.endsWith(".vsuenc")) }
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                val isEnc = f.name.endsWith(".vsuenc")
                BackupPackageSummary(
                    packageId = f.nameWithoutExtension,
                    filePath = f.absolutePath,
                    isOwnerEncryptedInternal = isEnc,
                    includedFilesCount = readManifestCount(f, isEnc),
                    excludedItemsCount = 0,
                    sha256Checksum = streamSha256(f),
                    createdAt = f.lastModified(),
                    note = if (isEnc) "Owner AES-256-GCM Encrypted Internal Backup" else "Ordinary User Workspace Backup",
                )
            } ?: emptyList()
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val skipBuf = ByteArray(4096)
        while (remaining > 0) {
            val n = stream.read(skipBuf, 0, minOf(remaining, skipBuf.size.toLong()).toInt())
            if (n <= 0) error("Unexpected EOF while reading encrypted backup.")
            remaining -= n
        }
    }

    private fun streamSha256(file: File): String =
        BufferedInputStream(FileInputStream(file)).use { streamSha256FromStream(it) }

    private fun streamSha256FromStream(stream: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        DigestInputStream(stream, md).use { dis ->
            val buf = ByteArray(8192)
            while (dis.read(buf) != -1) { /* streaming hash */ }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readManifestCount(file: File, isEnc: Boolean): Int = runCatching {
        if (isEnc) {
            val manifest = File(storage.internalBackupManifestDir, "${file.nameWithoutExtension}.json")
            if (manifest.exists()) JSONObject(manifest.readText()).optInt("includedCount", 0) else 0
        } else {
            ZipInputStream(file.inputStream().buffered()).use { zis ->
                var c = 0
                var e = zis.nextEntry
                while (e != null) {
                    if (!e.isDirectory) c++
                    e = zis.nextEntry
                }
                c
            }
        }
    }.getOrDefault(0)

    companion object {
        const val MAX_ARCHIVE_BYTES: Long = 256L * 1024L * 1024L
        const val MAX_ARCHIVE_ENTRIES: Int = 10_000
    }
}
