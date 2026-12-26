package com.scalper.bot

import com.scalper.bot.data.VaultField
import com.scalper.bot.data.VaultFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VaultFormatTest {
    private val goodKey = "AbCdEf1234567890"
    private val goodSecret = "s3cr3tValue-XYZ"

    @Test fun normalizesVenueNames() {
        assertEquals("bitget", VaultFormat.normalizeVenue(" Bitget "))
        assertEquals("Bitget", VaultFormat.displayName("bitget"))
    }

    @Test fun masksAllButLastFour() {
        assertEquals("••••7890", VaultFormat.mask(goodKey))
        assertEquals("••••", VaultFormat.mask("abcd"))
        assertEquals("••••", VaultFormat.mask(""))
    }

    @Test fun bitgetRequiresPassphrase() {
        val p = VaultFormat.validate("Bitget", goodKey, goodSecret, "  ")
        assertNotNull(p)
        assertEquals(VaultField.EXTRA, p!!.field)
        assertNull(VaultFormat.validate("Bitget", goodKey, goodSecret, "myPassphrase1"))
    }

    @Test fun blankKeyAndSecretAreRejectedWithTheirField() {
        assertEquals(VaultField.KEY, VaultFormat.validate("Bitget", " ", goodSecret, "pass1")!!.field)
        assertEquals(VaultField.SECRET, VaultFormat.validate("Bitget", goodKey, "\n", "pass1")!!.field)
    }

    @Test fun exchangeKeysWithInnerWhitespaceAreRejected() {
        assertEquals(VaultField.KEY, VaultFormat.validate("Bitget", "abc def", goodSecret, "pass1")!!.field)
        assertEquals(VaultField.SECRET, VaultFormat.validate("Bitget", goodKey, "abc\ndef", "pass1")!!.field)
    }

    @Test fun surroundingWhitespaceFromPastingIsTolerated() {
        assertNull(VaultFormat.validate("Bitget", "  $goodKey\n", "\t$goodSecret ", "pass1"))
    }

    @Test fun unknownVenueIsRejected() {
        assertNotNull(VaultFormat.validate("Binance", goodKey, goodSecret, ""))
    }

    @Test fun oversizedInputIsRejected() {
        assertNotNull(VaultFormat.validate("Bitget", "a".repeat(300), goodSecret, "pass1"))
        assertNotNull(VaultFormat.validate("Bitget", goodKey, "a".repeat(600), "pass1"))
    }

    @Test fun bitgetIsTheOnlyVenue() {
        assertEquals(listOf("Bitget"), VaultFormat.VENUES)
        assertEquals("Bitget Passphrase", VaultFormat.labels("Bitget").third)
        assertNotNull(VaultFormat.validate("Bybit", goodKey, goodSecret, ""))
        assertNotNull(VaultFormat.validate("MT5", "12345678", goodSecret, "wss://bridge.example.com"))
    }
}
