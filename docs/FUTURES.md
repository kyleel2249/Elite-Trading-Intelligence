# Legacy Binance USD-M futures gateway

The separate Binance testnet Futures agent is retired. The old Futures dashboard, analysis endpoint and execute endpoint return HTTP 410. Binance testnet is not an active trading venue.

## Remaining support

The legacy gateway remains available only to inspect and close existing testnet positions:

- `GET /api/futures/status` — secret-free legacy gateway status.
- `GET /api/futures/positions` — authenticated position snapshot.
- `GET /api/futures/reconcile` — authenticated positions/open-orders reconciliation.
- `POST /api/futures/orders` — reduce-only close orders only. New entries are rejected regardless of `ETI_FUTURES_ENABLED`, caps or the caller's requested symbol.
- `GET /api/futures/monitor` and `POST /api/futures/monitor/run` — authenticated legacy protective-order monitoring.

Reduce-only closes remain available during the kill switch and do not depend on entry leverage/notional caps. Existing off-scope testnet positions may be closed, but no new exposure can be created.

## Active trading

All new autonomous entries use the six registered agents and Bitget USDT futures:

| Portfolio | Contract | Strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | Intraday | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | Swing | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | Position | LONG · 15m | SHORT · 1m |

See [Agent assignments](AGENTS.md), [Bitget integration](BITGET.md) and [Live execution policy](LIVE_TRADING.md).
