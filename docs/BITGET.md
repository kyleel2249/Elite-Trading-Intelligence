# Bitget integration

Bitget is the production futures venue for the six portfolio agents. New automated exposure is restricted to the three USDT-margined perpetual contracts below.

| Portfolio | Contract | Strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | Intraday | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | Swing | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | Position | LONG · 15m | SHORT · 1m |

## Market data

The Worker fetches and validates market data for the assigned contracts. Futures analysis uses Bitget USDT-futures contract metadata and market data. Market data must be fresh and exchange-reported; missing or stale inputs cause the agent to abstain.

The portfolio universe is fixed in `worker/agents/portfolio-config.ts`. Pair discovery and broad multi-market catalogue scans are not part of the active trading workflow. The legacy catalogue endpoint is informational only and no longer drives trading assignments.

## Trade-history synchronization

`POST /api/bitget/sync` synchronizes fills only for `XAUUSDT`, `GBPUSDUSDT` and `EURUSDUSDT` in `usdt-futures`. Other market categories are refused by the sync endpoint. The three-symbol sync is idempotent and stores its cursor and fill history in `ETI_EXECUTION_LOG`.

- `GET /api/bitget/trades?market=usdt-futures` — stored fills for the active futures market.
- `GET /api/bitget/fills?market=usdt-futures&symbol=XAUUSDT` — current exchange fill history.
- `GET /api/bitget/positions?market=usdt-futures` — current futures positions.
- `GET /api/bitget/orders?market=usdt-futures&symbol=GBPUSDUSDT` — order history.
- `GET /api/bitget/status` — credential presence and storage readiness.

Private account and history routes require the ETI execution bearer token. Secret values are never returned.

## Live-order prerequisites

- Complete server-side Bitget API credentials with trade permission and withdrawals disabled.
- `ETI_BITGET_LIVE_ENABLED=true`.
- `ETI_BITGET_EGRESS_VERIFIED=true`, set only after private API connectivity is verified from the deployed Worker.
- `ETI_EXECUTION_LOG` bound for audit and idempotency.
- `ETI_KILL_SWITCH` inactive.
- Fresh market data, valid contract quantity/price filters, account and margin state, and an allowed leverage.
- Exchange-attached stop-loss and take-profit levels for every futures entry.
- Independent risk approval and registered agent identity.

Automated live execution is pinned to Bitget USDT futures. Other Bitget product categories are not available for new automated entries. The execution gateway rejects off-scope symbols before contacting the broker.

An HTTP acknowledgement is not a confirmed fill. The execution record remains pending until exchange order/fill reconciliation verifies the result. Ambiguous network outcomes remain reserved and must be reconciled before retrying.

## Security

Use trade/read permissions only; disable withdrawals and transfers. Keep credentials in Cloudflare Worker secrets, never in Android resources, browser JavaScript or source control. Do not enable the live egress flag until the exact private API route has been verified from the deployed Worker.
