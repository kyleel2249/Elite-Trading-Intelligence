# Trading agents and control services

Sigmael Auto Trade has exactly **six autonomous trading agents**, assigned permanently to three portfolios. No other agent is registered as an autonomous trader.

| Portfolio | Instrument | Day trader | Scalper | Assigned strategy |
|---|---|---|---|---|
| Gold | `XAUUSDT` | `gold_day_long` — LONG only | `gold_scalper_short` — SHORT only | `intraday` |
| GBP | `GBPUSDUSDT` | `gbp_day_long` — LONG only | `gbp_scalper_short` — SHORT only | `swing` |
| EUR | `EURUSDUSDT` | `eur_day_long` — LONG only | `eur_scalper_short` — SHORT only | `position` |

The pair-to-strategy mapping is exclusive: both agents assigned to a portfolio use that portfolio's strategy. Day traders use the 15-minute execution profile; scalpers use the one-minute profile. The Worker does not accept a user-supplied symbol or strategy override for scheduled autonomous trading.
Scheduled execution defaults OFF. The minute and 15-minute Cron dispatchers read the saved in-app control before every cycle; no saved control means no trades, and Stop disables both schedules. A live selection is persisted only after the app's explicit LIVE confirmation and remains subject to all Bitget and Worker gates.

## Shared control services

Risk approval, security checks, execution safeguards, persistence and performance measurement remain shared platform services. They are not additional trading agents and cannot trade independently. A risk rejection is binding; the execution gateway independently validates the portfolio allowlist.

The deterministic analysis implementation remains LLM-free. It uses structured market data, indicators and statistical calculations. Missing market/account inputs fail closed; no missing data is invented.

## Portfolio enforcement

The only permitted trading symbols are `XAUUSDT`, `GBPUSDUSDT` and `EURUSDUSDT`. The legacy Binance testnet agent and its dashboard/analyze/execute endpoints are retired; its remaining gateway is close-only for legacy positions. The allowlist is enforced in:
- the scheduled agent autopilot;
- agent analysis and provider routes;
- the general order execution gateway;
- the Bitget live adapter;
- the internal paper portfolio engine;
- the Android Trade Desk and Android order client.

Unsupported symbols are refused before a broker is contacted or a paper order is recorded. Existing historical records are retained; the scope change does not delete prior trades or audit history.

## Trading responsibilities

- Day trader: long entries only, 15-minute profile.
- Scalper: short entries only, one-minute profile.
- Each portfolio is assigned one strategy; agents cannot borrow another portfolio's strategy.
- No cross-portfolio routing, symbol discovery, user-added trading pairs or strategy switching is available in the Android Trade Desk.
- The short-only scalper requires a live futures venue. Internal paper mode does not open short positions and therefore skips scalper entries rather than misusing a sell-to-close order.

## Execution safety

Live Bitget orders remain gated by explicit live configuration, verified egress, complete exchange credentials, the execution audit binding and the kill switch. Existing positions and orders are reconciled before a new entry. Exchange order filters, idempotency, protective-order checks and the independent risk veto remain in force.

## Endpoints

- `GET /api/agents` — six-agent roster and runtime status.
- `GET /api/agents/runtime` — control-service and venue readiness.
- `GET /api/agents/autopilot` — fixed portfolio assignments, cadence and latest cycle.
- `GET|POST /api/agents/analyze` — analysis restricted to the three enabled symbols.
- `POST /api/agents/execute` — risk-approved execution, independently portfolio-scoped.
- `GET /api/agents/decisions` and `GET /api/agents/audit` — existing durable decision and outcome history.

Confidence values are heuristic scores, not probabilities of profit. No outcome or return is guaranteed.
