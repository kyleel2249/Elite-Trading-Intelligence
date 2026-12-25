# Production strategy assignments

Only three strategies are assigned to autonomous production trading. The assignment is compiled into the Worker and shared with the Android Trade Desk.

| Portfolio | Contract | Assigned strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | `intraday` | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | `swing` | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | `position` | LONG · 15m | SHORT · 1m |

## Assignment rules

- A portfolio has one strategy shared by its two assigned traders.
- The day trader may open long positions only.
- The scalper may open short positions only.
- The 15-minute day-trading and one-minute scalping profiles do not grant permission to change the portfolio's strategy.
- No user-supplied strategy or symbol override is accepted by scheduled autonomous trading.
- Shared analysis, risk and security components may evaluate evidence but cannot independently submit orders.

## Research-only algorithms

The native Android core includes deterministic EMA, RSI and Donchian research calculations. These are read-only research primitives and are not additional production assignments. They cannot expand the three-pair universe or independently create orders.

## Validation and change control

A strategy change must update the single source of truth in `worker/agents/portfolio-config.ts`, its tests and the Android presentation, then pass CI and deployment checks. A strategy is not considered production-enabled merely because it exists in the research catalogue.

No strategy is assumed to be profitable. Performance must be measured from reconciled fills, costs and realized outcomes; heuristic confidence is not a probability of profit.
