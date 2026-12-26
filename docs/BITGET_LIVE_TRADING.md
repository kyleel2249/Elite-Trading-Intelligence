# Bitget live trading

Bitget USDT-margined futures is the active live execution venue for the six registered portfolio agents. New exposure is restricted to:

| Portfolio | Contract | Strategy | Day trader | Scalper |
|---|---|---|---|---|
| Gold | `XAUUSDT` | Intraday | LONG · 15m | SHORT · 1m |
| GBP | `GBPUSDUSDT` | Swing | LONG · 15m | SHORT · 1m |
| EUR | `EURUSDUSDT` | Position | LONG · 15m | SHORT · 1m |

The pair-to-strategy assignments and direction are fixed in code. No user-supplied pair, strategy or agent identity can expand the trading universe. Other exchange adapters and legacy testnet gateways cannot open autonomous positions.

## Credentials and permissions

## Credential-free in-app Demo

The in-app Demo venue is an internal futures simulator. It does not connect to Bitget's Demo API and does not require, read, store, or transmit a Bitget API key, secret, or passphrase. It consumes the same public market data and deterministic agent decisions as the trading pipeline, then simulates fills, fees, slippage and isolated Demo positions in the execution KV. Demo order records are marked `simulated: true`, `exchangeOrderPlaced: false`, and `brokerContacted: false`. The kill switch and duplicate-order protections remain active. Positions can be closed fully or partly (`POST /api/demo/close`), exit automatically at their stop or take profit (checked every minute), and the account can be reset (`POST /api/demo/reset`). `GET /api/demo/state` returns balance, open positions and closed trades. This is separate from Bitget's exchange-hosted Demo account, which is not used by the app.

Configure Cloudflare Worker secrets:

- `BITGET_API_KEY`
- `BITGET_API_SECRET`
- `BITGET_API_PASSPHRASE`
- `ETI_EXECUTION_TOKEN`

Use read/trade permissions only; disable withdrawals and transfers. Keep credentials out of Wrangler vars, Android resources, browser JavaScript and source control.

## Live execution gates

New live orders require all of the following:

- `ETI_BITGET_LIVE_ENABLED=true`
- `ETI_BITGET_EGRESS_VERIFIED=true` after the deployed Worker successfully verifies private API connectivity
- Complete Bitget credentials and supported account mode
- `ETI_AGENT_DB` for durable decision/outcome audit and `ETI_EXECUTION_LOG` for idempotency and execution audit
- A registered portfolio agent or authenticated manual operator
- Fresh market/account state, exchange contract filters and approved margin/leverage
- Protective stop/take-profit levels, risk approval and an inactive kill switch

The day-trader profile may use internal paper or gated Bitget live execution. The short-only scalpers require live futures; the internal-paper ledger does not open short positions.

An accepted order is not necessarily filled. Ambiguous responses remain reserved until exchange order/fill reconciliation determines the outcome. No withdrawal, transfer or funding route is exposed.

## Verification

`GET /api/bitget/verify` performs signed, read-only checks from the deployed Worker. It does not enable trading or prove that an order will fill. The actual order path remains independently gated. For complete details see [Bitget integration](BITGET.md) and [Live execution policy](LIVE_TRADING.md).
