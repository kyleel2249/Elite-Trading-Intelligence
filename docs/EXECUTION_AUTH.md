# Execution authority and environment scopes

## Production authority

The Cloudflare Worker is the sole production order-submission authority. It accepts new autonomous entries only from the six registered agents assigned to Gold, GBP and EUR. The only enabled live venue is Bitget USDT-margined futures.

| Portfolio | Symbol | Long-only day trader | Short-only scalper | Strategy |
|---|---|---|---|---|
| Gold | `XAUUSDT` | `gold_day_long` | `gold_scalper_short` | `intraday` |
| GBP | `GBPUSDUSDT` | `gbp_day_long` | `gbp_scalper_short` | `swing` |
| EUR | `EURUSDUSDT` | `eur_day_long` | `eur_scalper_short` | `position` |

## Internal paper mode

Internal paper execution is simulated and does not contact an exchange. It is restricted to the three assigned long-only day traders. The internal paper ledger does not open short positions; short-only scalpers skip entries in paper mode.

## Live authorization

A live selection in the Android Trade Desk requires an explicit typed confirmation. It is not sufficient by itself to place an order. The Worker independently requires:

- Bitget live execution explicitly enabled.
- Verified private Worker egress and complete server-side API credentials.
- Execution audit storage and a functioning portfolio/agent database.
- Kill switch inactive.
- Fresh market data and valid contract/account state.
- Correct agent, symbol, assigned strategy, direction and timeframe.
- Exchange quantity, precision, leverage, margin and notional validation.
- Position/order reconciliation and verified protective orders.

The Android package contains no exchange credentials. The app cannot override Worker policy.

## Retired endpoints

The legacy Global Alpha execute and monitor routes, generic Python `/api/execution/signals` and proposal approval, and standalone testnet executor return HTTP 410. Legacy account-level autonomous execution is disabled. Historical records remain readable for audit; they do not confer trading authority.

## Incident response

Use the Worker kill switch to stop new entries. Reconcile uncertain submissions against Bitget before retrying. A timeout or acknowledgement is not proof of a fill. Do not delete historical order, fill or audit records as part of a scope change.
