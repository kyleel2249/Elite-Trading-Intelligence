# Sigmael Bitget market gateway

A Bitget relay for the fixed Gold, GBP and EUR portfolios. Public market data is limited to an allowlist and the symbols `XAUUSDT`, `GBPUSDUSDT` and `EURUSDUSDT`. Signed account and order calls (`/private/...`) require the token and follow the same allowlist as the Worker's gateway. Transfers and withdrawals are never accepted.

## Why it exists

Bitget blocks Cloudflare's outbound addresses, which appear as US (a prohibited country). The account holder is in Ghana, so the relay runs in São Paulo (`sa-east-1`, Fly.io `gru`).

## Bitget settings

The Worker defaults are `BITGET_REGION=sa-east-1`, `BITGET_BASE_URL=https://api.bitget.com` and `BITGET_ACCOUNT_MODE=uta` (see `docs/BITGET_CONNECTION.md`).

## Setup (one time)

1. Create a Fly.io account (paid; needs a card) and a deploy token.
2. In GitHub, Settings > Secrets and variables > Actions, add secrets `FLY_API_TOKEN` and `ETI_MARKET_GATEWAY_TOKEN` (32+ random characters).
3. Run the **Deploy Bitget relay** workflow. If the app name is taken, set the variable `FLY_APP_NAME`.
4. Add the variable `ETI_MARKET_GATEWAY_URL` with the address the workflow prints, then run **Deploy ETI to Cloudflare Workers**.

## Run

- `npm test`
- `npm start`

Health: `/health`.
Proxy: `/proxy/api/v3/market/candles?...` or the corresponding allowlisted Bitget market path.

Optional `ETI_MARKET_GATEWAY_TOKEN` enables shared-secret authentication through `x-eti-market-gateway-auth`. Without a token, the service remains read-only and rate-limited per client IP. Deploy from this directory using the included Dockerfile. Set `PORT` from the platform.

The Cloudflare Worker can use `ETI_MARKET_GATEWAY_URL` to route Bitget requests through this service when the hosting provider's egress is accepted by Bitget. The Worker falls back to its service-binding gateway when the relay is unreachable or returns 401, 403, 404, 429 or 5xx. Signed calls also go through it, and an order is never sent twice. The relay only receives `ETI_MARKET_GATEWAY_TOKEN`, never `ETI_EXECUTION_TOKEN`, so set the same `ETI_MARKET_GATEWAY_TOKEN` value on both sides.
