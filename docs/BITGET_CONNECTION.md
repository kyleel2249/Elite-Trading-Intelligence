# Bitget connection (no external relay)

Signed Bitget calls go from the main Worker through the `sigmael-market-gateway` service binding, placed in `aws:ap-northeast-1`. No Railway or other host is needed. Transfers and withdrawals are not on the gateway allowlist.

Check it: `GET /api/bitget/connection` (no balances, cached 60 s). The same problem text appears under "Live blocked" on the trade page and phone.

| Result | Meaning |
|---|---|
| `ok: true` | USDT futures account and positions are readable |
| `geo_or_ip_blocked` | Bitget still refuses Cloudflare's addresses |
| `bitget_40018` | The API key has an IP whitelist; remove it |
| `bitget_40012` / `40009` | Wrong key, passphrase or secret |

## Open execution

Demo and live need no sign-in (`ETI_OPEN_TRADING`, `ETI_BITGET_LIVE_ENABLED`). `ETI_BITGET_EGRESS_VERIFIED` is set so orders are attempted; it is not proof of connectivity, so use the check above. Anyone who has the Worker URL can trade the configured account.

To close live trading, set the dashboard variable `ETI_BITGET_LIVE_ENABLED=false` or `ETI_KILL_SWITCH=true`. Keep withdrawal permission off on the API key.

## Server location and account region

The account holder is in Ghana. Bitget answers HTTP 403 to servers inside its
[Prohibited Jurisdictions](https://www.bitget.com/terms/legal/12560603875153), so the private gateway is placed in
`aws:af-south-1` (`wrangler-market-gateway.jsonc`). `GET /api/market/region` reports where it really runs
(`gatewayEgress`), and the deploy fails if that country is prohibited. The list lives in `worker/bitget/jurisdiction.ts`.
The account's own country is set by identity verification at Bitget; code cannot change it.

Placement alone is not enough: Cloudflare's outbound requests appear as US. Signed and public Bitget calls therefore need
the external relay in `market-gateway/` (Johannesburg); see its README.
