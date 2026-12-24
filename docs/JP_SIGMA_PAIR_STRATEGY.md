# JP SIGMA pair strategy

Sigmael Auto Trade exposes the deterministic JP SIGMA pair-level setup through `GET /api/strategy/pair`. The endpoint is read-only and returns the complete evidence and gate result; it does not submit orders.

## Profiles

| Profile | Entry timeframe | Higher-timeframe context | Minimum setup score | Minimum gross target R:R |
|---|---:|---|---:|---:|
| Scalping | 1m | 15m + 1h | 75/100 | 2.0R |
| Day trading | 15m | 1h + 4h | 75/100 | 2.0R |

The endpoint uses completed candles only. A forming candle is excluded. All required timeframes must provide at least 40 completed candles.

## Setup sequence

1. Establish directional bias from higher-timeframe structure.
2. Map swing highs/lows, equal highs/lows, liquidity pools, FVGs and order-block/retest zones.
3. Qualify one of two independent setup families:
   - **Liquidity-sweep continuation/reversal:** recent same-direction liquidity sweep and reclaim, displacement, structure confirmation, and a confirmed first-retest FVG.
   - **Breakout-retest continuation:** a completed-candle close beyond the prior 20-bar range, displacement of at least 0.8 ATR, breakout volume of at least 1.2x the prior 20-bar average, a successful retest/hold of the broken level, and matching structure bias on every required higher timeframe.
4. Require a structurally justified target with at least 2R reward-to-risk.
5. Require directionally aligned aggressive tape delta/CVD and supportive order-book imbalance, at least 20 recent trades, fresh tape (15 seconds for scalping; 60 seconds for day trading), and a spread no wider than 12 bps for scalping or 20 bps for day trading.
6. Require London or New York session confirmation (weekdays, 08:00–17:00 in each centre's local timezone; DST handled by IANA timezone data).
7. Pass the result through the existing deterministic agent council, strategy agreement, Risk Manager, execution gateway, duplicate protection, account reconciliation and kill switch.

A failed or unavailable check produces `NO_TRADE`. A score cannot override a failed check. No probability is inferred from the 0–100 setup score.

## API

- `GET /api/strategy/profiles` — profile definitions and strategy sequence.
- `GET /api/strategy/pair?symbol=BTCUSDT&style=scalping&provider=bybit&market=futures`
- `GET /api/strategy/pair?symbol=GBPUSDT&style=day_trading&provider=bitget&market=futures`
- `GET /api/strategy/pair?symbol=GBPUSD&style=day_trading&provider=oanda&market=spot` — requires a configured OANDA account and an OANDA-listed instrument.

Supported providers are the existing market adapters: Binance, Bybit, Bitget and OANDA. Market/category support remains venue-specific. A pair is not considered supported merely because it can be parsed. The selected provider must return the requested instrument and fresh market data.

## Autopilot integration

Both the one-minute scalping cycle and fifteen-minute day-trading cycle call this endpoint after the council preflight and before strategy quorum/execution. The endpoint's direction must match the council's direction; the setup must be tradeable; and its own evidence gates must pass. The existing Liquidity-FVG check remains mandatory for the sweep/FVG branch. A validated breakout-retest plan is the explicit alternative to that particular FVG gate; it must still pass the pair strategy, Omnisignal strategy quorum, agent council, execution gateway and Risk Manager.

The Worker records the pair-strategy result and gate diagnostics with the cycle outcome. No trade is sent if the endpoint fails, the session is closed, tape/order-flow is missing, data is stale/incomplete, or the candidate is not fully confirmed.

## Operational boundaries

- The strategy endpoint is analysis-only; `execution.submitsOrder` is always false.
- OANDA's current candle/depth adapter does not supply the same trade-tape/CVD evidence as exchange feeds. It therefore cannot pass the tape/order-flow gate until a compatible OANDA transaction/tick stream is available.
- A market-data provider's availability does not imply a live execution adapter or account permission.
- Existing account-level limits, protective-order verification, venue contract filters and emergency stop remain mandatory.
- This is a testable setup specification, not a claim of profitability. Validate per pair, venue, session and style using realistic fees, spread, slippage, funding and out-of-sample results.
