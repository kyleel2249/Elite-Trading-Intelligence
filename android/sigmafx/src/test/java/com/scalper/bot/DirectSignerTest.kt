package com.scalper.bot

import com.scalper.bot.trading.DirectSigner
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

class DirectSignerTest {
    @Test fun hmacMatchesPublishedSha256Vector() {
        val mac = DirectSigner.hex(DirectSigner.hmacSha256("key", "The quick brown fox jumps over the lazy dog"))
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8", mac)
    }

    @Test fun bitgetSignatureCoversMethodPathWithQueryAndBody() {
        val path = "/api/v2/mix/position/all-position?productType=USDT-FUTURES&marginCoin=USDT"
        val sig = DirectSigner.bitgetSignature("SECRET", 1700000000000L, "get", path, "")
        val expected = Base64.getEncoder().encodeToString(DirectSigner.hmacSha256("SECRET", "1700000000000GET$path"))
        assertEquals(expected, sig)
        val h = DirectSigner.bitgetHeaders("K", "SECRET", "PASS", "GET", path, "", 1700000000000L)
        assertEquals(sig, h["ACCESS-SIGN"])
        assertEquals("PASS", h["ACCESS-PASSPHRASE"])
    }
}
