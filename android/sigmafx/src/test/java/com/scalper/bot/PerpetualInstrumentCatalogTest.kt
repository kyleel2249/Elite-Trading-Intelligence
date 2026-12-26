package com.scalper.bot

import com.scalper.bot.data.DirectMarketData
import org.junit.Assert.assertEquals
import org.junit.Test

class PerpetualInstrumentCatalogTest {
    @Test fun bitgetCatalogKeepsOnlyActiveUsdtContracts() {
        val body = """{"code":"00000","data":[
            {"symbol":"BTCUSDT","symbolStatus":"normal","quoteCoin":"USDT"},
            {"symbol":"GBPUSDUSDT","symbolStatus":"normal","quoteCoin":"USDT"},
            {"symbol":"ETHUSDT","symbolStatus":"normal","quoteCoin":"USDT"},
            {"symbol":"BTCUSD","symbolStatus":"normal","quoteCoin":"USD"},
            {"symbol":"OLDUSDT","symbolStatus":"offline","quoteCoin":"USDT"}
        ]}"""
        assertEquals(listOf("GBPUSDUSDT"), DirectMarketData.parseInstruments("bitget", body))
    }

    @Test fun invalidExchangeReturnsNoContracts() {
        assertEquals(emptyList<String>(), DirectMarketData.parseInstruments("mt5", """{}"""))
    }
}
