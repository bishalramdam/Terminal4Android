package com.terminal4android.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

interface AuthStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun getLong(key: String, defaultValue: Long): Long
    fun putLong(key: String, value: Long)
    fun removeAll()
}

class SharedPrefsAuthStorage(context: Context) : AuthStorage {
    private val prefs = context.getSharedPreferences("t4a_auth_store", Context.MODE_PRIVATE)

    override fun getString(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        // Backward-compatibility: if value was previously encrypted with KeyStore AES, attempt recovery
        if (raw.contains(":") && raw.length > 30) {
            try {
                val parts = raw.split(":", limit = 2)
                if (parts.size == 2) {
                    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    val secretKey = ks.getKey("t4a_sudo_master_key", null) as? SecretKey
                    if (secretKey != null) {
                        val iv = Base64.getDecoder().decode(parts[0])
                        val cipherBytes = Base64.getDecoder().decode(parts[1])
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
                        val decrypted = String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
                        // Migrate to direct storage so subsequent reads are immediate
                        putString(key, decrypted)
                        return decrypted
                    }
                }
            } catch (_: Exception) {
            }
        }
        return raw
    }

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun getLong(key: String, defaultValue: Long): Long = prefs.getLong(key, defaultValue)

    override fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).apply()
    }

    override fun removeAll() {
        prefs.edit().clear().apply()
    }
}

class InMemoryAuthStorage : AuthStorage {
    private val map = HashMap<String, Any>()
    override fun getString(key: String): String? = map[key] as? String
    override fun putString(key: String, value: String) { map[key] = value }
    override fun getLong(key: String, defaultValue: Long): Long = (map[key] as? Long) ?: defaultValue
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun removeAll() { map.clear() }
}

sealed class SudoVerifyResult {
    data object Success : SudoVerifyResult()
    data object InvalidPassword : SudoVerifyResult()
    data class LockedOut(val remainingSeconds: Long) : SudoVerifyResult()
}

class SudoAuthManager(
    private val storage: AuthStorage,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val random = SecureRandom()

    val sessionToken: String = ByteArray(24).also { random.nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    @Volatile
    private var cachedUntilMs: Long = 0L

    @Volatile
    private var failedCount: Int = 0

    @Volatile
    private var lockoutUntilMs: Long = 0L

    fun isConfigured(): Boolean =
        !storage.getString(KEY_USERNAME).isNullOrBlank() &&
            !storage.getString(KEY_SALT).isNullOrBlank() &&
            !storage.getString(KEY_HASH).isNullOrBlank()

    fun getUsername(): String = storage.getString(KEY_USERNAME) ?: "user"

    fun getCacheTimeoutMinutes(): Long = storage.getLong(KEY_CACHE_MINUTES, DEFAULT_CACHE_MINUTES)

    fun setCacheTimeoutMinutes(minutes: Long) {
        storage.putLong(KEY_CACHE_MINUTES, minutes.coerceIn(0L, 60L))
        if (minutes <= 0L) invalidateCache()
    }

    @Synchronized
    fun configure(username: String, password: String) {
        val cleanUser = sanitizeUsername(username)
        require(password.length >= 4) { "Password must be at least 4 characters" }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val hash = pbkdf2(password, salt)
        storage.putString(KEY_USERNAME, cleanUser)
        storage.putString(KEY_SALT, Base64.getEncoder().encodeToString(salt))
        storage.putString(KEY_HASH, Base64.getEncoder().encodeToString(hash))
        invalidateCache()
        failedCount = 0
        lockoutUntilMs = 0L
    }

    @Synchronized
    fun changePassword(currentPassword: String, newPassword: String): Boolean {
        if (verifyPassword(currentPassword) != SudoVerifyResult.Success) return false
        configure(getUsername(), newPassword)
        return true
    }

    @Synchronized
    fun isCacheValid(): Boolean {
        val timeoutMs = getCacheTimeoutMinutes() * 60_000L
        if (timeoutMs <= 0L) return false
        return clockMs() < cachedUntilMs
    }

    @Synchronized
    fun invalidateCache() {
        cachedUntilMs = 0L
    }

    @Synchronized
    fun verifyPassword(password: String): SudoVerifyResult {
        val now = clockMs()
        if (now < lockoutUntilMs) {
            val remSec = ((lockoutUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
            return SudoVerifyResult.LockedOut(remSec)
        }

        val saltB64 = storage.getString(KEY_SALT) ?: return SudoVerifyResult.InvalidPassword
        val hashB64 = storage.getString(KEY_HASH) ?: return SudoVerifyResult.InvalidPassword
        val salt = Base64.getDecoder().decode(saltB64)
        val expectedHash = Base64.getDecoder().decode(hashB64)
        val actualHash = pbkdf2(password, salt)

        return if (MessageDigest.isEqual(expectedHash, actualHash)) {
            failedCount = 0
            lockoutUntilMs = 0L
            val timeoutMs = getCacheTimeoutMinutes() * 60_000L
            cachedUntilMs = if (timeoutMs > 0L) now + timeoutMs else 0L
            SudoVerifyResult.Success
        } else {
            failedCount++
            if (failedCount >= MAX_ATTEMPTS) {
                lockoutUntilMs = now + LOCKOUT_MS
                failedCount = 0
            }
            SudoVerifyResult.InvalidPassword
        }
    }

    @Synchronized
    fun resetAll() {
        invalidateCache()
        failedCount = 0
        lockoutUntilMs = 0L
        storage.removeAll()
    }

    private fun pbkdf2(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        private const val KEY_USERNAME = "username"
        private const val KEY_SALT = "salt"
        private const val KEY_HASH = "hash"
        private const val KEY_CACHE_MINUTES = "cache_minutes"
        private const val ITERATIONS = 120_000
        private const val DEFAULT_CACHE_MINUTES = 5L
        private const val MAX_ATTEMPTS = 3
        private const val LOCKOUT_MS = 5_000L

        fun sanitizeUsername(raw: String): String {
            val cleaned = raw.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
            return if (cleaned.isEmpty() || cleaned == "root" || !cleaned[0].isLetter()) {
                "user"
            } else {
                cleaned.take(24)
            }
        }
    }
}
