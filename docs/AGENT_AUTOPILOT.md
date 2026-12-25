# Sigmael Auto Trade — portfolio autopilot

The autopilot runs exactly six dedicated trading agents across three fixed portfolios. The symbol universe and assignments are compiled into the Worker; deployment variables cannot expand the universe.

| Portfolio | Symbol | Strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | `intraday` | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | `swing` | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | `position` | LONG · 15m | SHORT · 1m |

## Responsibilities

Each portfolio has one day trader and one scalper. The day trader is long-only; the scalper is short-only. Both agents use their portfolio's single assigned strategy. They cannot select another symbol, borrow another portfolio's strategy or change their directional responsibility.

Agents run on demand by default. With `ETI_AGENT_SCHEDULE=auto`, the scheduler runs the scalping profile every minute and the day-trading profile every fifteen minutes. Each profile evaluates the three configured portfolios. Duplicate claims, existing orders/positions, exchange state, market-data integrity, strategy confirmation and the independent risk review remain mandatory.

## Execution modes

- Day traders can operate in internal paper mode or through the separately gated live Bitget futures path.
- The short-only scalpers require live futures execution. Internal paper currently models long holdings only, so the scalping cycle explicitly skips in paper mode rather than treating a sell as a new short.
- Live execution requires the existing Bitget live enablement, verified Worker egress, complete credentials, execution audit storage and inactive kill switch.
- A live order acknowledgement is not a guaranteed fill; exchange reconciliation remains required.

## Scope enforcement

The same three-symbol allowlist is enforced by the Worker execution gateway, Bitget adapter, internal paper ledger, agent analysis routes, shared instrument registry and Android client. Unsupported symbols are rejected before broker contact. Legacy history is preserved.

## API

- `GET /api/agents/autopilot` — scheduler cadence, readiness and the three fixed portfolio assignments.
- `GET /api/agents` — six active trading agents.
- `POST /api/agents/analyze` — analysis for an enabled portfolio only.
- `POST /api/agents/execute` — independent execution and risk validation.

## Safety

Risk-manager vetoes are binding. Kill switch, exchange-native validation, idempotency, position/order reconciliation, protective-order verification and execution audit requirements remain active. The agent engine is deterministic and uses no LLMs.
