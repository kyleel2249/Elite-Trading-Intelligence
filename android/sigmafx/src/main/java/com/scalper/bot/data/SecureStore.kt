package com.scalper.bot.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** State of one venue's stored credentials, safe to show in the UI (never contains secrets). */
sealed interface VaultStatus {
    /** Nothing stored for this venue. */
    object Empty : VaultStatus

    /** Stored, decryptable and complete. [savedAt] is epoch millis, or null for entries saved before timestamps existed. */
    data class Saved(val maskedKey: String, val savedAt: Long?) : VaultStatus

    /** Ciphertext exists but can no longer be decrypted (device key was lost or changed). Must be removed and re-entered. */
    object Unreadable : VaultStatus
}

/**
 * AES-256-GCM credential vault using a non-exportable Android Keystore key.
 *
 * All methods do blocking Keystore work: call them from a background dispatcher, not from composition.
 */
class SecureStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("venue_vault_v2", Context.MODE_PRIVATE)

    init {
        // Credentials saved by older versions for venues that no longer exist are erased rather than left on the device.
        val retired = prefs.all.keys.filter { it.substringBefore('.') in RETIRED_VENUES }
        if (retired.isNotEmpty()) prefs.edit().apply { retired.forEach { remove(it) } }.apply()
    }

    /** Human-readable reason the last [save] failed, or null. */
    @Volatile var lastError: String? = null
        private set

    /** Non-error information about the last [save], for example that the device key had to be reset. */
    @Volatile var lastNotice: String? = null
        private set

    val isAvailable: Boolean
        get() = try { KeyStore.getInstance(KEYSTORE).apply { load(null) }; true } catch (_: Exception) { false }

    @Synchronized
    fun save(venue: String, key: String, secret: String, extra: String): Boolean {
        lastError = null
        lastNotice = null
        val v = VaultFormat.normalizeVenue(venue)
        val problem = VaultFormat.validate(v, key, secret, extra)
        if (problem != null) {
            lastError = problem.message
            return false
        }
        val cleanKey = key.trim()
        val cleanSecret = secret.trim()
        val cleanExtra = extra.trim()
        return try {
            val k = usableKey()
            val editor = prefs.edit()
                .putString("$v.key", encrypt(k, v, "key", cleanKey))
                .putString("$v.secret", encrypt(k, v, "secret", cleanSecret))
                .putString("$v.extra", encrypt(k, v, "extra", cleanExtra))
                .putLong("$v.savedAt", System.currentTimeMillis())
            if (!editor.commit()) {
                lastError = "Android could not save the encrypted credentials. Check device storage and try again."
                return false
            }
            // Read everything back from disk and decrypt it: only report success if the data really round-trips.
            val verified = decrypt(k, v, "key", prefs.getString("$v.key", null).orEmpty()) == cleanKey &&
                decrypt(k, v, "secret", prefs.getString("$v.secret", null).orEmpty()) == cleanSecret &&
                decrypt(k, v, "extra", prefs.getString("$v.extra", null).orEmpty()) == cleanExtra
            if (!verified) {
                clearEntries(v)
                lastError = "Credential verification failed after saving. Nothing was kept; please try again."
                false
            } else true
        } catch (e: Exception) {
            clearEntries(v)
            lastError = "Secure storage failed (${e.javaClass.simpleName}). No plaintext copy was saved."
            false
        }
    }

    /** Status of every supported venue, keyed by the normalized (lowercase) venue name. */
    fun snapshot(): Map<String, VaultStatus> =
        VaultFormat.VENUES.associate { VaultFormat.normalizeVenue(it) to status(it) }

    @Synchronized
    fun status(venue: String): VaultStatus {
        val v = VaultFormat.normalizeVenue(venue)
        val encKey = prefs.getString("$v.key", null)
        val encSecret = prefs.getString("$v.secret", null)
        if (encKey == null && encSecret == null) return VaultStatus.Empty
        if (encKey == null || encSecret == null) return VaultStatus.Unreadable
        return try {
            val k = existingKey() ?: return VaultStatus.Unreadable
            val apiKey = decrypt(k, v, "key", encKey)
            val secret = decrypt(k, v, "secret", encSecret)
            if (apiKey.isBlank() || secret.isBlank()) {
                VaultStatus.Unreadable
            } else {
                val savedAt = if (prefs.contains("$v.savedAt")) prefs.getLong("$v.savedAt", 0L) else null
                VaultStatus.Saved(VaultFormat.mask(apiKey), savedAt)
            }
        } catch (_: Exception) {
            VaultStatus.Unreadable
        }
    }

    fun has(venue: String): Boolean = status(venue) is VaultStatus.Saved

    fun maskedKey(venue: String): String? = (status(venue) as? VaultStatus.Saved)?.maskedKey

    /** Internal integration accessor. Never log or display the returned secrets. */
    @Synchronized
    fun credentials(venue: String): VenueCredentials? {
        val v = VaultFormat.normalizeVenue(venue)
        return try {
            val k = existingKey() ?: return null
            val apiKey = prefs.getString("$v.key", null)?.let { decrypt(k, v, "key", it) } ?: return null
            val secret = prefs.getString("$v.secret", null)?.let { decrypt(k, v, "secret", it) } ?: return null
            val extra = prefs.getString("$v.extra", null)?.let { decrypt(k, v, "extra", it) }.orEmpty()
            if (apiKey.isBlank() || secret.isBlank()) null else VenueCredentials(apiKey, secret, extra)
        } catch (_: Exception) { null }
    }

    @Synchronized
    fun clear(venue: String): Boolean = clearEntries(VaultFormat.normalizeVenue(venue))

    private fun clearEntries(v: String): Boolean =
        prefs.edit().remove("$v.key").remove("$v.secret").remove("$v.extra").remove("$v.savedAt").commit()

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** The existing vault key, or null if the Keystore has none. Never creates a key. */
    private fun existingKey(): SecretKey? = keyStore().getKey(KEY_ALIAS, null) as? SecretKey

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    /**
     * Returns a key that has just passed an encrypt/decrypt self-test, creating one if needed.
     * If the stored key is broken, or credentials exist without a key, the vault is reset (and
     * [lastNotice] says so) instead of silently saving data that could never be read back.
     */
    private fun usableKey(): SecretKey {
        val existing = existingKey()
        if (existing != null && selfTest(existing)) return existing
        val hadData = prefs.all.isNotEmpty()
        if (existing != null) keyStore().deleteEntry(KEY_ALIAS)
        if (hadData) {
            prefs.edit().clear().commit()
            lastNotice = "The device's secure key had changed, so older saved credentials could not be read and were cleared. " +
                "Re-enter any other venues you had saved."
        }
        val fresh = createKey()
        check(selfTest(fresh)) { "Keystore key failed its self-test" }
        return fresh
    }

    private fun selfTest(key: SecretKey): Boolean = try {
        decrypt(key, "selftest", "probe", encrypt(key, "selftest", "probe", "ok")) == "ok"
    } catch (_: Exception) { false }

    private fun encrypt(key: SecretKey, venue: String, field: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD("$venue:$field:v2".toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(key: SecretKey, venue: String, field: String, value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        require(bytes.size > IV_BYTES) { "Invalid encrypted credential" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, IV_BYTES)))
        cipher.updateAAD("$venue:$field:v2".toByteArray(Charsets.UTF_8))
        return cipher.doFinal(bytes.copyOfRange(IV_BYTES, bytes.size)).toString(Charsets.UTF_8)
    }

    companion object {
        private val RETIRED_VENUES = setOf("bybit", "mt5")
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "jp_sigma_fx_api_vault_v2"
        private const val IV_BYTES = 12
    }
}

data class VenueCredentials(val apiKey: String, val secret: String, val extra: String)
