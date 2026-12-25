# Adaptive Edge — research module, not an autonomous trader

The Python Adaptive Edge background job is not started by the production FastAPI lifespan. It does not autonomously discover, promote or execute new trading strategies. Its API and historical research records may remain available for read-only diagnostics or explicit operator-initiated analysis.

The production trading system has three fixed portfolios and six assigned agents. Pair-to-strategy assignments cannot be changed by Adaptive Edge:

| Portfolio | Contract | Assigned strategy |
|---|---|---|
| Gold | `XAUUSDT` | Intraday |
| GBP | `GBPUSDUSDT` | Swing |
| EUR | `EURUSDUSDT` | Position |

Only the six registered agents can open autonomous positions. Shared risk, market-data integrity, audit and reconciliation controls remain mandatory. No Adaptive Edge process can authorize a new live order.

The `adaptive_edge_job` is disabled at startup to avoid unnecessary scheduled database work. Existing endpoints do not bypass the three-symbol execution allowlist.
