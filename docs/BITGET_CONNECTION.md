# Bitget connection

| Setting | Value | Where |
|---|---|---|
| `BITGET_REGION` | `sa-east-1` (São Paulo) | `wrangler-market-gateway.jsonc` (`aws:sa-east-1`), `market-gateway/fly.toml` (`gru`) |
| `BITGET_BASE_URL` | `https://api.bitget.com` | `worker/config/defaults.ts`; a dashboard variable overrides it. Only Bitget hosts are accepted |
| `BITGET_ACCOUNT_MODE` | `uta` | `worker/config/defaults.ts`; `classic` restores the `/api/v2` account endpoints |

## Unified Trading Account

`worker/bitget/uta.ts` (and `BitgetUta.kt` on Android) translate account, order, position and TPSL calls to `/api/v3`.

- The API key needs UTA **management** (read and write: balances, settings, leverage) and UTA **trade** permission. No withdrawal permission.
- The trailing profit stop is a position stop on Bitget beyond breakeven plus charges, moved further into profit on each pass.
- UTA fill and order history reach back 30 days per request.

## Server location

The account holder is in Ghana. Bitget answers HTTP 403 to servers inside its
[Prohibited Jurisdictions](https://www.bitget.com/terms/legal/12560603875153). `GET /api/market/region` reports where the
gateway really runs (`gatewayEgress`), and the deploy fails if that country is prohibited (`worker/bitget/jurisdiction.ts`).

Cloudflare's outbound requests can appear as US whatever the placement. If they do, use the external relay in
`market-gateway/` (São Paulo): add the repository secrets `FLY_API_TOKEN` and `ETI_MARKET_GATEWAY_TOKEN`, run the
**Deploy Bitget relay** workflow, then set `ETI_MARKET_GATEWAY_URL`.

## Checking it

`GET /api/bitget/connection` (no balances, cached 60 s). The same text appears under "Live blocked" on the trade page and phone.

| Result | Meaning |
|---|---|
| `ok: true` | USDT futures account and positions are readable |
| `geo_or_ip_blocked` | Bitget refuses the server's address |
| `bitget_40014` | The API key lacks a UTA permission |
| `bitget_40018` | The API key has an IP whitelist; remove it |
| `bitget_40012` / `40009` | Wrong key, passphrase or secret |

## Open execution

Demo and live need no sign-in (`ETI_OPEN_TRADING`, `ETI_BITGET_LIVE_ENABLED`). Anyone who has the Worker URL can trade the
configured account. To close live trading, set `ETI_BITGET_LIVE_ENABLED=false` or `ETI_KILL_SWITCH=true`.
