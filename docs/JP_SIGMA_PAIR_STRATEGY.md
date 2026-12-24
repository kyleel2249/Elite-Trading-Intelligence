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
3. Require a recent liquidity sweep and reclaim aligned with the candidate direction.
4. Require displacement and confirmed BOS/CHoCH/structure alignment.
5. Require a confirmed first-retest FVG entry and a structurally justified target of at least 2R.
6. Require the execution venue's tape/order-flow and order-book snapshot.
7. Require London or New York session confirmation (weekdays, 08:00–17:00 in each centre's local timezone; DST handled by IANA timezone data).
8. Pass the result through the existing deterministic agent council, strategy agreement, Risk Manager, execution gateway, duplicate protection, account reconciliation and kill switch.

A failed or unavailable check produces `NO_TRADE`. A score cannot override a failed check. No probability is inferred from the 0–100 setup score.

## API

- `GET /api/strategy/profiles` — profile definitions and strategy sequence.
- `GET /api/strategy/pair?symbol=BTCUSDT&style=scalping&provider=bybit&market=futures`
- `GET /api/strategy/pair?symbol=GBPUSDT&style=day_trading&provider=bitget&market=futures`
- `GET /api/strategy/pair?symbol=GBPUSD&style=day_trading&provider=oanda&market=spot` — requires a configured OANDA account and an OANDA-listed instrument.

Supported providers are the existing market adapters: Binance, Bybit, Bitget and OANDA. Market/category support remains venue-specific. A pair is not considered supported merely because it can be parsed. The selected provider must return the requested instrument and fresh market data.

## Autopilot integration

Both the one-minute scalping cycle and fifteen-minute day-trading cycle call this endpoint after the council preflight and before strategy quorum/execution. The endpoint's direction must match the council's direction; the setup must be tradeable; and its own evidence gates must pass. The existing Liquidity-FVG check, Omnisignal strategy quorum, execution gateway and Risk Manager remain additional independent gates.

The Worker records the pair-strategy result and gate diagnostics with the cycle outcome. No trade is sent if the endpoint fails, the session is closed, tape/order-flow is missing, data is stale/incomplete, or the candidate is not fully confirmed.

## Operational boundaries

- The strategy endpoint is analysis-only; `execution.submitsOrder` is always false.
- OANDA's current candle/depth adapter does not supply the same trade-tape/CVD evidence as exchange feeds. It therefore cannot pass the tape/order-flow gate until a compatible OANDA transaction/tick stream is available.
- A market-data provider's availability does not imply a live execution adapter or account permission.
- Existing account-level limits, protective-order verification, venue contract filters and emergency stop remain mandatory.
- This is a testable setup specification, not a claim of profitability. Validate per pair, venue, session and style using realistic fees, spread, slippage, funding and out-of-sample results.
