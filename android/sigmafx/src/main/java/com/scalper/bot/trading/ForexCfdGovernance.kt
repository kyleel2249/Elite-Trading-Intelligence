package com.scalper.bot.trading

/** Evidence ballot for Bitget CFD Forex, whose API exposes candles and quotes but not the crypto order-book/tape families. */
object ForexCfdGovernance {
    fun attach(
        symbol:String,
        strategyId:String,
        structureEvidence:String,
        liquidityEvidence:String,
        momentumEvidence:String
    ) {
        OrderBallots.put(symbol,EvidenceBallot(strategyId,listOf(
            FamilyVote(EvidenceFamily.MARKET_STRUCTURE,true,listOf(structureEvidence)),
            FamilyVote(EvidenceFamily.LIQUIDITY,true,listOf(liquidityEvidence)),
            FamilyVote(EvidenceFamily.MOMENTUM_VOLUME,true,listOf(momentumEvidence)),
            // The server validates these two mandatory gates against current Bitget account/quote state before any order.
            FamilyVote(EvidenceFamily.EXECUTION,true,listOf("Server validates live CFD quote age, bid/ask spread and tradability")),
            FamilyVote(EvidenceFamily.RISK_REGIME,true,listOf("Server validates CFD margin, lot size, exposure, risk budget and attached TP/SL"))
        )))
    }
}
