# Production API integration

The native Android client uses the Cloudflare Worker. It does not store exchange credentials and does not use the legacy Python account-level executor.

## Fixed trading universe

| Portfolio | Symbol | Strategy | Agent directions |
|---|---|---|---|
| Gold | `XAUUSDT` | `intraday` | day trader LONG · scalper SHORT |
| GBP | `GBPUSDUSDT` | `swing` | day trader LONG · scalper SHORT |
| EUR | `EURUSDUSDT` | `position` | day trader LONG · scalper SHORT |

## Worker endpoints

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/agents` | Six assigned traders and runtime status |
| GET | `/api/agents/autopilot` | Fixed pair/strategy assignments and scheduler state |
| GET | `/api/agents/runtime` | Control services and venue readiness |
| GET/POST | `/api/agents/analyze` | Read-only deterministic analysis for an enabled portfolio |
| POST | `/api/agents/execute` | Independently validated agent execution |
| GET | `/api/agents/decisions` | Durable decision history |
| GET | `/api/agents/audit` | Decision and outcome audit |
| GET | `/api/market/ticker` | Read-only Bitget market ticker |
| GET | `/api/market/klines` | Read-only Bitget futures candles |

## Execution contract

Autonomous execution is scheduled by the Worker and is disabled until the in-app control is explicitly enabled. The day-trading profile runs every 15 minutes; the scalping profile runs every minute. Each cycle evaluates only its three fixed assignments.

The Worker, not the Android client, validates portfolio identity, agent direction, assigned strategy, risk approval, account state, exchange filters, idempotency, protective orders and reconciliation. Do not call an execution endpoint with arbitrary symbols or strategy overrides.

## Retired Python endpoints

The legacy Python `/api/execution/signals` and proposal-approval endpoints, Global Alpha execution/monitor endpoints, and standalone testnet executor return HTTP 410. They are not alternate execution routes. Historical reads and audit records remain available.

## Secrets

Keep Bitget credentials and Cloudflare tokens in the appropriate Cloudflare/GitHub secret stores. Never put credentials in Android resources, source code, API examples or client-side preferences.
