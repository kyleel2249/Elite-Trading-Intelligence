# Portfolio-bound agent runtime

The production trading roster contains exactly six agents:

| Portfolio | Contract | Strategy | Long day trader | Short scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | Intraday | `gold_day_long` · 15m | `gold_scalper_short` · 1m |
| GBP | `GBPUSDUSDT` | Swing | `gbp_day_long` · 15m | `gbp_scalper_short` · 1m |
| EUR | `EURUSDUSDT` | Position | `eur_day_long` · 15m | `eur_scalper_short` · 1m |

The assignments are fixed in `worker/agents/portfolio-config.ts`. Environment variables and client requests cannot add symbols, change strategies, change directions or register additional trading actors.

## Responsibilities and controls

Each agent evaluates only its portfolio's symbol and assigned strategy. Day traders may open LONG exposure only. Scalpers may open SHORT exposure only. The scalping profile runs every minute; the day-trading profile runs every fifteen minutes.

Market-data quality, liquidity/FVG confirmation, strategy validation, risk veto, execution authorization, idempotency, exchange validation and reconciliation are shared control services. They do not have independent trading authority. The analysis calculations are deterministic and LLM-free.

## Execution modes

- Day traders support internal paper and gated Bitget USDT-futures execution.
- Short-only scalpers require live futures. The long-only internal-paper ledger skips scalping entries; a SELL is never treated as a new short.
- Live mode is fail-closed until Bitget credentials, live enablement, verified Worker egress, audit storage, protective levels, risk approval and kill-switch checks all pass.
- A broker acknowledgement is not a fill. Final state comes from exchange reconciliation.

## Retired trading paths

Generic scheduled paper trading, Global Alpha execution loops, AOTI, precision auto-trading, the separate Binance testnet Futures agent and other legacy autonomous trading actors are retired. Read-only Omnisignal and universe research endpoints may remain for diagnostics and analysis; they have no execution authority and cannot create orders. The Binance testnet gateway is close-only for existing positions. The Worker execution gateway, futures endpoints, Bitget adapter and legacy Python execution engine reject new exposure outside the three enabled contracts. Existing off-scope positions are retained for close-only management and reconciliation.

## D1 boundaries

The portfolio database remains authoritative for portfolio and execution records. Agent state and market catalogue data use their dedicated workload databases. Live autopilot scans do not initialize or read the internal-paper ledger. Runtime DDL is prohibited; schema changes are migration-managed.

## Runtime endpoints

- `GET /api/agents` — six-agent roster and runtime readiness.
- `GET /api/agents/autopilot` — fixed assignments, cadence and latest cycle.
- `POST /api/agents/analyze` — read-only analysis for an enabled symbol.
- `POST /api/agents/execute` — portfolio-bound, risk-checked execution.
- `GET /api/agents/decisions` and `GET /api/agents/audit` — durable audit history.
