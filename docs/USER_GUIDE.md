# Sigmael Auto Trade user guide

The production trading interface exposes three portfolios and six fixed directional agents. It does not provide arbitrary pair discovery, user-added trading pairs or strategy switching.

## Trading portfolios

| Portfolio | Contract | Strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | Intraday | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | Swing | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | Position | LONG · 15m | SHORT · 1m |

The day trader opens long positions only. The scalper opens short positions only. Both agents for a portfolio use that portfolio's assigned strategy.

## Agent and execution status

- `GET /api/agents` lists the six active agents.
- `GET /api/agents/autopilot` reports fixed assignments, scheduler cadence and the most recent cycle.
- `GET /api/agents/runtime` reports data-provider and execution readiness.
- `GET /api/agents/audit` reports recorded decisions and outcomes.

The system uses deterministic calculations and does not use LLMs. Risk approval and data-quality checks are mandatory. A WAIT/NO TRADE result is a valid outcome.

## Paper and live

Day traders can use the internal-paper ledger or gated Bitget USDT futures. Internal paper is long-only. Short-only scalpers therefore skip paper execution and require live futures mode.

Live execution requires explicit enablement, verified Worker-to-Bitget private API connectivity, complete credentials, audit storage, fresh data, protective levels and risk approval. A submitted/accepted order is not necessarily filled; confirm its exchange status and reconciled position.

## Managing positions

Use the Positions and Orders views to inspect exposure and order state. Existing legacy positions outside the three active portfolios are retained for close-only management and reconciliation; they cannot receive new exposure. Keep the kill switch available for emergencies.
