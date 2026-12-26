package com.scalper.bot.trading

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Request signing for direct exchange calls. Pure and Android-free so it is unit tested on the JVM. */
object DirectSigner {
    fun hmacSha256(secret: String, message: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** Bitget v2: Base64(HMAC_SHA256(secret, timestamp + METHOD + requestPath(with query) + body)). */
    fun bitgetSignature(apiSecret: String, timestamp: Long, method: String, requestPath: String, body: String): String =
        Base64.getEncoder().encodeToString(hmacSha256(apiSecret, "$timestamp${method.uppercase()}$requestPath$body"))

    fun bitgetHeaders(apiKey: String, apiSecret: String, passphrase: String, method: String, requestPath: String, body: String, timestamp: Long): Map<String, String> =
        mapOf(
            "ACCESS-KEY" to apiKey,
            "ACCESS-SIGN" to bitgetSignature(apiSecret, timestamp, method, requestPath, body),
            "ACCESS-PASSPHRASE" to passphrase,
            "ACCESS-TIMESTAMP" to timestamp.toString(),
            "locale" to "en-US"
        )
}
