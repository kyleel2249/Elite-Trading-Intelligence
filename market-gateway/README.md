# Sigmael Bitget market gateway

A read-only public market-data relay for the fixed Gold, GBP and EUR portfolios. It accepts only GET requests for an allowlist of Bitget public market endpoints and the symbols `XAUUSDT`, `GBPUSDUSDT`, and `EURUSDUSDT`. It never accepts account, order, position, or withdrawal endpoints.

## Run

- `npm test`
- `npm start`

Health: `/health`.
Proxy: `/proxy/api/v3/market/candles?...` or the corresponding allowlisted Bitget market path.

Optional `ETI_MARKET_GATEWAY_TOKEN` enables shared-secret authentication through `x-eti-market-gateway-auth`. Without a token, the service remains read-only and rate-limited per client IP. Deploy from this directory using the included Dockerfile. Set `PORT` from the platform.

The Cloudflare Worker can use `ETI_MARKET_GATEWAY_URL` to route Bitget requests through this service when the hosting provider's egress is accepted by Bitget. The Worker falls back to its service-binding gateway when the relay is unreachable or returns 401, 403, 404, 429 or 5xx. The relay only receives `ETI_MARKET_GATEWAY_TOKEN`, never `ETI_EXECUTION_TOKEN`, so set the same `ETI_MARKET_GATEWAY_TOKEN` value on both sides.
