# Portfolio and execution model

## Active trading universe

Automated trading is restricted to these three portfolios:

| Portfolio | Contract | Assigned strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | Intraday | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | Swing | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | Position | LONG · 15m | SHORT · 1m |

There are exactly six autonomous trading agents: one long-only day trader and one short-only scalper per portfolio. Each pair has one fixed strategy. Agents cannot change symbols, directions or strategy assignments. The assignments are defined in `worker/agents/portfolio-config.ts` and mirrored in the Android `TradeRules` allowlist.

Risk, security, audit, market-data, liquidity and execution checks are shared control services. They do not have independent order-submission authority and are not additional trading agents. The deterministic analysis modules provide evidence to the six assigned traders; they cannot trade independently.

## Execution rules

- New automated exchange exposure is routed through Bitget USDT-margined perpetual futures only.
- Bitget spot, cross/isolated margin products, USDC futures and coin-margined futures are not active portfolio venues.
- The internal-paper ledger supports long-only day-trading tests. Short-only scalping requires the explicitly enabled Bitget live-futures route; it is never converted into a paper buy or spot sell.
- Live execution requires the Worker live flag, verified Bitget egress, complete credentials, account readiness, execution audit storage, risk approval and a disabled kill switch.
- Each portfolio is protected against duplicate symbol/slot processing, duplicate open orders and overlapping positions. Existing exchange positions and orders are reconciled before opening exposure.
- Protective-order and risk checks remain mandatory. A risk or security veto is binding.
- Historical records and off-scope legacy positions are retained for audit and close-only reconciliation; they do not authorize new trades.

## Scope enforcement

The three-symbol allowlist is applied by the Worker market and agent routes, scheduled autopilot, final execution gateway, Bitget instrument adapter, internal-paper engine and Android client. Unsupported symbols and retired brokers are rejected before a new order can be sent. The mobile Trade Desk presents only Gold, GBP and EUR.

Legacy broker integrations or old portfolio records may remain in the repository for historical reconciliation and controlled closure. They are not selectable autonomous trading destinations and cannot open new exposure.

## Portfolio data and audit

The portfolio ledger remains the durable source for portfolio events and execution history. Agent decisions and outcomes are persisted separately in the agent database; market catalogue data is isolated in the market database. Cross-database writes are not assumed to be atomic, so durable records use idempotent identifiers and reconciliation.

Runtime schema creation is not permitted. Schema changes are migration-managed. Expired transient KV records are pruned on the scheduled cleanup path rather than during reads. Historical trade, decision and audit records are retained.

## Operational endpoints

- `GET /api/agents` — six-agent roster and runtime readiness.
- `GET /api/agents/autopilot` — fixed assignments, cadence and latest cycle.
- `GET /api/agents/runtime` — market, audit and execution readiness.
- `POST /api/agents/analyze` — read-only analysis for an enabled portfolio symbol.
- `POST /api/agents/execute` — assignment-bound execution with independent risk validation.
- `GET /api/agents/decisions` and `GET /api/agents/audit` — durable decision and outcome history.
- `GET /api/portfolio/state` and `GET /api/portfolio/history` — portfolio ledger views.

## Interpretation

An accepted HTTP response is not proof of a fill. Confirm exchange order status, fills, protective orders and reconciled portfolio state. Confidence scores are heuristic evidence scores, not probabilities of profit; no strategy or return is guaranteed.
