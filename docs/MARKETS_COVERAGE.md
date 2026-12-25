# Market data and trading coverage

The production trading universe is fixed to three Bitget USDT-futures contracts:

| Portfolio | Contract | Strategy |
|---|---|---|
| Gold | `XAUUSDT` | Intraday |
| GBP | `GBPUSDUSDT` | Swing |
| EUR | `EURUSDUSDT` | Position |

Only the six assigned portfolio agents may open automated positions in these contracts. The server rejects new exposure outside this list across Worker and legacy Python execution paths.

## Symbol catalogue

Broad exchange symbol discovery and the one-minute catalogue refresh have been retired. `GET /api/market/symbols` returns the fixed three-contract portfolio list. `GET /api/market/symbols/sync-status` reports that catalogue sync is disabled.

This removes recurring provider calls, full exchange-list parsing and unnecessary SQL/catalogue writes. Historical catalogue records remain available in the isolated market database for audit/reference.

## Read-only market data

Public history, order-book, funding and market-data diagnostics may still be used for research or operational verification. They do not grant permission to trade any other symbol. Read-only provider coverage is not a tradable-universe declaration.

For active trading market data, the agents use the assigned Bitget USDT-futures contracts and must abstain when market data is stale, incomplete or inconsistent.
