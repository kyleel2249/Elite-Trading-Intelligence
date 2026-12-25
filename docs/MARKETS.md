# Production trading markets

Sigmael Auto Trade has exactly three production portfolios. All new autonomous positions are routed through Bitget USDT-margined futures.

| Portfolio | Bitget contract | Strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | `intraday` | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | `swing` | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | `position` | LONG · 15m | SHORT · 1m |

## Trading boundary

- The Worker and Android client share the same fixed allowlist.
- Each pair has exactly two assigned trading agents and one strategy. Neither agent can select another pair or strategy.
- Only Bitget USDT futures is enabled for new live exposure.
- Unsupported symbols and legacy broker routes are refused before an order is submitted.
- Existing off-scope records are retained for audit and reconciliation; they are not eligible for new exposure.
- Shared risk, execution, security and audit controls are not additional trading agents.

## Market data

Bitget supplies the executable contract market data and exchange rules. The Worker validates fresh candles, ticker, order book, contract precision, quantity/notional limits and account state before any live order.

Optional external research feeds may be used for read-only context. They do not create additional tradable instruments, portfolios, agents or execution venues. A missing or stale feed reduces confidence or blocks a trade; it is never replaced with invented values.

## Retired trading paths

The old Global Alpha executor and monitor, generic Python account-level signal submission and proposal approval, and standalone Binance/Alpaca testnet executor are retired. Their historical research, order and audit records remain available for reference. The Cloudflare Worker Bitget gateway is the only production order-submission authority.

## Safety

Live execution requires explicit in-app live authorization, configured Bitget credentials, verified Worker egress, execution audit storage, a disabled kill switch, valid exchange/account state and protective-order verification. A venue acknowledgement is not treated as a confirmed fill; reconciliation establishes the final order and position state.

No strategy or session is assumed to be profitable. Confidence values are heuristic scores, not probabilities of profit.
