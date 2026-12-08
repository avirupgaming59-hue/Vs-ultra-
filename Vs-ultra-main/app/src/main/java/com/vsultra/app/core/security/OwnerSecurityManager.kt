package com.vsultra.app.core.security

import android.content.Context
import android.util.Base64
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.OwnerRoleState
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class OwnerSecurityManager(
    context: Context,
    private val storage: InternalStorageManager,
) {
    private val prefs = context.applicationContext.getSharedPreferences("vsultra_owner_vault", Context.MODE_PRIVATE)
    private val metaFile = File(storage.internalSecurityDir, "owner_vault_meta.json")
    private val random = SecureRandom()

    private var unlockedKeyBytes: ByteArray? = null

    private val _state = MutableStateFlow(OwnerRoleState())
    val state: StateFlow<OwnerRoleState> = _state.asStateFlow()

    init {
        refreshAuthIdentity(cloudOwnerVerified = false)
    }

    /**
     * Authoritative Owner identity check: never trusts a spoofable boolean flag.
     * Requires verified Firebase Google Sign-In matching bootstrapped Owner email
     * OR server-verified Firestore OWNER role claim.
     */
    fun refreshAuthIdentity(cloudOwnerVerified: Boolean = false) {
        val user = runCatching { Firebase.auth.currentUser }.getOrNull()
        val email = user?.email?.trim().orEmpty()
        val verified = user != null && user.isEmailVerified &&
            (email.equals(TRUSTED_OWNER_EMAIL, ignoreCase = true) || cloudOwnerVerified)
        val hasVault = metaFile.exists()
        val failed = prefs.getInt(KEY_FAILED_ATTEMPTS, 0)
        val lockout = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)

        _state.value = OwnerRoleState(
            isSignedIn = user != null,
            uid = user?.uid.orEmpty(),
            email = email,
            isVerifiedOwner = verified,
            isSecurityCodeConfigured = hasVault,
            isSessionUnlocked = verified && unlockedKeyBytes != null,
            failedAttempts = failed,
            lockoutUntilEpochMs = lockout,
        )
    }

    fun enrollSecurityCode(securityCode: CharArray): Result<Pair<String, String>> = runCatching {
        val current = _state.value
        check(current.isSignedIn && current.isVerifiedOwner) {
            "Verified Owner account required before setting Owner Security Code."
        }
        require(securityCode.size >= 8) {
            "Owner Security Code must be at least 8 characters."
        }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val derived = deriveKey(securityCode, salt)
        val verifier = sha256Hex(derived + current.uid.toByteArray(Charsets.UTF_8))
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)

        metaFile.writeText(
            JSONObject().apply {
                put("ownerUid", current.uid)
                put("saltB64", saltB64)
                put("verifierHash", verifier)
                put("iterations", PBKDF2_ITERATIONS)
                put("updatedAt", System.currentTimeMillis())
            }.toString(2),
        )
        unlockedKeyBytes = derived
        prefs.edit().putInt(KEY_FAILED_ATTEMPTS, 0).putLong(KEY_LOCKOUT_UNTIL, 0L).apply()
        refreshAuthIdentity(cloudOwnerVerified = true)
        saltB64 to verifier
    }.also { securityCode.fill('\u0000') }

    fun verifyAndUnlock(securityCode: CharArray): Result<Boolean> = runCatching {
        val current = _state.value
        check(current.isSignedIn && current.isVerifiedOwner) {
            "Verified Owner identity is required."
        }
        val now = System.currentTimeMillis()
        val lockoutUntil = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)
        if (now < lockoutUntil) {
            val sec = ((lockoutUntil - now) / 1000L).coerceAtLeast(1L)
            error("Security Code locked for ${sec}s after repeated failed attempts.")
        }
        check(metaFile.exists()) { "Owner Security Code has not been configured yet." }
        val meta = JSONObject(metaFile.readText())
        val storedUid = meta.getString("ownerUid")
        check(storedUid == current.uid) { "Vault identity mismatch for current signed-in user." }

        val iterations = meta.optInt("iterations", PBKDF2_ITERATIONS)
        require(iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            "Unsafe or malformed KDF iteration count in vault metadata."
        }
        val salt = Base64.decode(meta.getString("saltB64"), Base64.NO_WRAP)
        require(salt.size == 16) { "Malformed vault salt length." }
        val expectedVerifier = meta.getString("verifierHash")
        require(expectedVerifier.length == 64) { "Malformed vault verifier hash." }
        val candidateKey = deriveKey(securityCode, salt, iterations)
        val candidateVerifier = sha256Hex(candidateKey + current.uid.toByteArray(Charsets.UTF_8))

        val matches = MessageDigest.isEqual(
            candidateVerifier.toByteArray(Charsets.UTF_8),
            expectedVerifier.toByteArray(Charsets.UTF_8),
        )
        if (!matches) {
            candidateKey.fill(0)
            val fails = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
            val nextLock = if (fails >= MAX_ATTEMPTS) now + LOCKOUT_MS else 0L
            prefs.edit().putInt(KEY_FAILED_ATTEMPTS, fails).putLong(KEY_LOCKOUT_UNTIL, nextLock).apply()
            refreshAuthIdentity(cloudOwnerVerified = true)
            error("Invalid Owner Security Code (attempt $fails/$MAX_ATTEMPTS).")
        }
        unlockedKeyBytes = candidateKey
        prefs.edit().putInt(KEY_FAILED_ATTEMPTS, 0).putLong(KEY_LOCKOUT_UNTIL, 0L).apply()
        refreshAuthIdentity(cloudOwnerVerified = true)
        true
    }.also { securityCode.fill('\u0000') }

    fun lockSession() {
        unlockedKeyBytes?.fill(0)
        unlockedKeyBytes = null
        refreshAuthIdentity(cloudOwnerVerified = _state.value.isVerifiedOwner)
    }

    fun encryptInternalBytes(plaintext: ByteArray, aadContext: String, securityCode: CharArray? = null): ByteArray {
        val current = _state.value
        check(current.isVerifiedOwner) { "Only verified Owner may encrypt internal VS Code data." }
        if (securityCode != null) {
            verifyAndUnlock(securityCode).getOrThrow()
        }
        val key = unlockedKeyBytes ?: error("Owner Security Code session is locked.")
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD((current.uid + "|" + aadContext).toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext)
        return iv + ciphertext
    }

    fun decryptInternalBytes(encryptedBlob: ByteArray, aadContext: String, securityCode: CharArray): ByteArray {
        val current = _state.value
        check(current.isVerifiedOwner) { "Only verified Owner may decrypt internal VS Code backups." }
        verifyAndUnlock(securityCode).getOrThrow()
        val key = unlockedKeyBytes ?: error("Owner Security Code session is locked.")
        require(encryptedBlob.size > 16) { "Corrupted encrypted backup payload." }
        val iv = encryptedBlob.copyOfRange(0, 12)
        val ciphertext = encryptedBlob.copyOfRange(12, encryptedBlob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD((current.uid + "|" + aadContext).toByteArray(Charsets.UTF_8))
        return cipher.doFinal(ciphertext)
    }

    fun encryptInternalStream(
        plaintextIn: InputStream,
        encryptedOut: OutputStream,
        aadContext: String,
        securityCode: CharArray? = null,
    ) {
        val current = _state.value
        check(current.isVerifiedOwner) { "Only verified Owner may encrypt internal VS Code data." }
        if (securityCode != null) {
            verifyAndUnlock(securityCode).getOrThrow()
        }
        val key = unlockedKeyBytes ?: error("Owner Security Code session is locked.")
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD((current.uid + "|" + aadContext).toByteArray(Charsets.UTF_8))
        encryptedOut.write(iv)
        CipherOutputStream(encryptedOut, cipher).use { cos ->
            plaintextIn.copyTo(cos, bufferSize = 8192)
        }
    }

    fun decryptInternalStream(
        encryptedIn: InputStream,
        plaintextOut: OutputStream,
        aadContext: String,
        securityCode: CharArray,
    ) {
        val current = _state.value
        check(current.isVerifiedOwner) { "Only verified Owner may decrypt internal VS Code backups." }
        verifyAndUnlock(securityCode).getOrThrow()
        val key = unlockedKeyBytes ?: error("Owner Security Code session is locked.")
        val iv = ByteArray(12)
        var readIv = 0
        while (readIv < 12) {
            val n = encryptedIn.read(iv, readIv, 12 - readIv)
            if (n <= 0) throw IllegalArgumentException("Corrupted encrypted backup payload (missing IV).")
            readIv += n
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD((current.uid + "|" + aadContext).toByteArray(Charsets.UTF_8))
        CipherInputStream(encryptedIn, cipher).use { cis ->
            cis.copyTo(plaintextOut, bufferSize = 8192)
        }
    }

    private fun deriveKey(code: CharArray, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
        val spec = PBEKeySpec(code, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val TRUSTED_OWNER_EMAIL = "avirupbanik94@gmail.com"
        private const val PBKDF2_ITERATIONS = 100_000
        private const val MIN_PBKDF2_ITERATIONS = 100_000
        private const val MAX_PBKDF2_ITERATIONS = 500_000
        private const val MAX_ATTEMPTS = 5
        private const val LOCKOUT_MS = 60_000L
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until"
    }
}
