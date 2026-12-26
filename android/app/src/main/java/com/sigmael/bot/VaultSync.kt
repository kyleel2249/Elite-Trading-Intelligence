package com.sigmael.bot

import com.scalper.bot.AppGraph
import com.scalper.bot.data.VaultStatus
import com.sigmael.bot.data.PhoneDirect
import com.sigmael.bot.domain.BitgetKeys
import com.sigmael.bot.domain.KeyMirror
import java.security.MessageDigest

private fun fingerprint(key: String, secret: String, passphrase: String): String =
    MessageDigest.getInstance("SHA-256").digest("$key\u0000$secret\u0000$passphrase".toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * Keeps the API vault and the phone trader on the same Bitget keys, whichever one was edited.
 * Blocking Keystore work: call off the main thread. Returns true when the trader's keys changed.
 */
fun syncBitgetKeys(phone: PhoneDirect): Boolean {
    val vault = AppGraph.secureStore ?: return false
    // An unreadable copy is left for the user to re-enter; it must never erase the good one.
    if (vault.status("Bitget") is VaultStatus.Unreadable) return false
    val saved = vault.credentials("Bitget")
    val mine = runCatching { phone.savedKeys() }.getOrElse { return false }
    val v = saved?.let { fingerprint(it.apiKey, it.secret, it.extra) }
    val p = mine?.let { fingerprint(it.key, it.secret, it.passphrase) }
    return when (KeyMirror.decide(v, p, phone.mirrored)) {
        KeyMirror.Action.NONE -> { phone.mirrored = v; false }
        KeyMirror.Action.TO_PHONE -> {
            if (saved == null) phone.forgetKeys() else {
                phone.saveKeys(BitgetKeys(saved.apiKey, saved.secret, saved.extra))
                phone.enabled = true
            }
            phone.mirrored = v
            true
        }
        KeyMirror.Action.TO_VAULT -> {
            val done = if (mine == null) vault.clear("Bitget") else vault.save("Bitget", mine.key, mine.secret, mine.passphrase)
            if (done) phone.mirrored = p
            false
        }
    }
}
