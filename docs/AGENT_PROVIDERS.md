# Agent analysis providers and execution boundary

## Active trading roster

There are exactly six autonomous trading agents:

| Portfolio | Agent | Role | Side | Timeframe | Strategy |
|---|---|---|---|---|---|
| Gold | `gold_day_long` | Day trader | LONG | 15m | Intraday |
| Gold | `gold_scalper_short` | Scalper | SHORT | 1m | Intraday |
| GBP | `gbp_day_long` | Day trader | LONG | 15m | Swing |
| GBP | `gbp_scalper_short` | Scalper | SHORT | 1m | Swing |
| EUR | `eur_day_long` | Day trader | LONG | 15m | Position |
| EUR | `eur_scalper_short` | Scalper | SHORT | 1m | Position |

The internal Commander, Quant, Trend, Momentum, Liquidity, Risk, Execution and other deterministic evidence modules are analysis/control components. They are not independent trading agents and have no order-submission authority.

## Analysis inputs

The six agents use deterministic market-data and evidence modules: OHLCV structure, volatility, trend/momentum, liquidity/FVG, volume and order-flow context, exchange filters, funding and execution-state checks. Provider failures, stale candles, missing contract metadata or inconsistent account state fail closed.

No LLM provider, SDK, prompt runtime or model-generated trading decision is used. The assigned strategy and direction are fixed in code; runtime environment variables cannot add symbols, agents, strategies or intervals.

## Execution boundary

New autonomous entries use Bitget USDT-margined futures only and are accepted only from one of the six registered agent IDs. The only permitted contracts are:

- Gold: `XAUUSDT`
- GBP: `GBPUSDUSDT`
- EUR: `EURUSDUSDT`

The Worker independently validates portfolio, agent identity, assigned side, strategy, timeframe, risk and execution readiness. The Android client is not trusted to enforce these restrictions.

The separate Binance testnet Futures agent and dashboard/analyze/execute endpoints are retired. The remaining Binance testnet gateway is close-only for existing positions. Legacy Global Alpha, AOTI, generic paper-autopilot and broad-universe scheduled trading paths are retired.

See [Agent assignments](AGENTS.md), [Agent autopilot](AGENT_AUTOPILOT.md), [Bitget live trading](BITGET_LIVE_TRADING.md) and [D1 architecture](D1_ARCHITECTURE.md).
