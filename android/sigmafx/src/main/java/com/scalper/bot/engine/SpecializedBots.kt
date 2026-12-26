package com.scalper.bot.engine

enum class ScalperBotPersona(
    val botName: String,
    val specialization: String,
    val preferredTimeframe: String,
    val defaultTpPipsOrPct: String,
    val defaultSlPipsOrPct: String,
    val accentHex: Long
) {
    NYX(
        botName = "Nyx",
        specialization = "Order-book imbalance and liquidity persistence",
        preferredTimeframe = "15s",
        defaultTpPipsOrPct = "0.25%",
        defaultSlPipsOrPct = "0.12%",
        accentHex = 0xFF38BDF8
    ),
    VEGA(
        botName = "Vega",
        specialization = "Liquidity sweep and rejection",
        preferredTimeframe = "1m",
        defaultTpPipsOrPct = "18",
        defaultSlPipsOrPct = "9",
        accentHex = 0xFF00C087
    ),
    CIPHER(
        botName = "Cipher",
        specialization = "BOS, CHoCH, FVG and order-block structure",
        preferredTimeframe = "1m",
        defaultTpPipsOrPct = "22",
        defaultSlPipsOrPct = "10",
        accentHex = 0xFFA855F7
    ),
    RAZOR(
        botName = "Razor",
        specialization = "Execution costs and spread veto",
        preferredTimeframe = "15s",
        defaultTpPipsOrPct = "0.18%",
        defaultSlPipsOrPct = "0.09%",
        accentHex = 0xFFF0B90B
    ),
    PULSE(
        botName = "Pulse",
        specialization = "Relative volume and momentum expansion",
        preferredTimeframe = "1m",
        defaultTpPipsOrPct = "0.45%",
        defaultSlPipsOrPct = "0.20%",
        accentHex = 0xFF22D3EE
    ),
    WRAITH(
        botName = "Wraith",
        specialization = "RSI exhaustion and reversal context",
        preferredTimeframe = "3m",
        defaultTpPipsOrPct = "16",
        defaultSlPipsOrPct = "8",
        accentHex = 0xFFF6465D
    ),
    VECTOR(
        botName = "Vector",
        specialization = "Breakout and retest entries",
        preferredTimeframe = "5m",
        defaultTpPipsOrPct = "25",
        defaultSlPipsOrPct = "12",
        accentHex = 0xFF3861FB
    ),
    SHADE(
        botName = "Shade",
        specialization = "VWAP deviation and mean reversion",
        preferredTimeframe = "1m",
        defaultTpPipsOrPct = "0.30%",
        defaultSlPipsOrPct = "0.15%",
        accentHex = 0xFF94A3B8
    )
}

data class ExecutionCostProfile(
    val currentSpreadPipsOrPct: Float,
    val maxAllowedSpread: Float,
    val estimatedFeePct: Float,
    val estimatedSlippagePct: Float,
    val expectedGrossMovePct: Float
) {
    val totalCostPct: Float get() = estimatedFeePct + estimatedSlippagePct
    val netEdgePct: Float get() = expectedGrossMovePct - totalCostPct
    val isExecutionFavorable: Boolean get() = currentSpreadPipsOrPct <= maxAllowedSpread && netEdgePct > 0.05f
}

data class BotDecision(
    val bot: ScalperBotPersona,
    val signal: TradeSignalType,
    val confidence: Int,
    val reason: String,
    val executionApproved: Boolean
)
