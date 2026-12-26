package com.scalper.bot.trading

/** Application portfolio ceilings and duplicate-position rules are disabled. */
object DeviceExposure {
    /** Bitget remains authoritative for actual available margin and contract execution rules. */
    fun refusal(positions: List<ExchangePosition>?, symbol: String, notionalUsd: Double, config: RiskConfig, gold: Boolean): String? = null
}
