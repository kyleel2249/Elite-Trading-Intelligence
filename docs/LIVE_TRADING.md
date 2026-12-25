# Live execution policy

The only enabled live trading portfolios are Gold (`XAUUSDT`), GBP (`GBPUSDUSDT`) and EUR (`EURUSDUSDT`). New live exposure outside these contracts is rejected by the Worker execution gateway and exchange adapters.

## Agent assignments

| Portfolio | Strategy | Day trader | Scalper |
|---|---|---|---|
| Gold | Intraday | LONG · 15m | SHORT · 1m |
| GBP | Swing | LONG · 15m | SHORT · 1m |
| EUR | Position | LONG · 15m | SHORT · 1m |

Only the six registered agents and an authenticated operator may open new exposure. Retired actors cannot place new orders. Reduce-only closes and reconciliation remain available for legacy positions.

## Bitget live prerequisites

- `ETI_BITGET_LIVE_ENABLED=true`
- `ETI_BITGET_EGRESS_VERIFIED=true`, set only after private API connectivity is verified from the deployed Worker
- Complete server-side Bitget API credentials with trading permission and no withdrawal permission
- `ETI_EXECUTION_LOG` audit/idempotency binding
- `ETI_KILL_SWITCH` is not active
- Fresh market data, valid contract filters, account state, leverage and margin configuration
- Exchange-attached protective stop and take-profit levels for futures entries
- Independent risk approval and a unique client order ID

The Worker uses Bitget USDT perpetual futures for the six-agent live autopilot. Other Bitget product categories are not enabled for autonomous entries.

## Order lifecycle

An accepted order is not necessarily filled. The Worker stores an execution record before broker submission, retains ambiguous outcomes for reconciliation, and must reconcile exchange order/fill state before treating the position as confirmed. Existing positions missing protective stops block additional exposure until resolved.

## Emergency operations

The kill switch blocks new exposure. Reduce-only close, cancel and reconciliation paths remain available to manage existing positions. Never disable the kill switch or weaken the audit, risk or protective-order gates to force an entry.
