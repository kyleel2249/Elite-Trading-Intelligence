# Native Kotlin migration and unauthenticated product boundary

## Product requirement

The Android application intentionally has **no login, password, MFA, session or authentication UI**. Do not add a login flow or make the public experience depend on one.

No-login does not mean public access to private exchange accounts. The native application must never return account balances, open positions, personal order history, API keys, broker credentials or private P/L from an unauthenticated endpoint. Live order submission and cancellation must remain disabled in the no-login client. The server-side execution authority and its safety controls must not be bypassed.

## Current native implementation

- Native Jetpack Compose Android application with Home, Trade, Agents and Reports destinations.
- Typed Worker API client for public ticker, OHLCV candles, provider registry and agent roster.
- Native chart sparkline and informational technical assessment.
- Shared `:core:trading` Kotlin/JVM module with validated market models, indicators, technical assessment, deterministic EMA strategy evaluation and a research-only historical backtest engine.
- Backtest uses completed-candle signals and next-candle-open entries, with configurable fee and slippage assumptions. It reports trades, return, drawdown, win rate and profit factor. It is not an execution engine.
- No broker secret, execution token or private exchange credential is stored in the APK.

## Architecture boundary

- Android/Kotlin owns the native user interface, lifecycle, public API client, DTOs and portable deterministic research calculations.
- Cloudflare/TypeScript remains the production edge runtime, public API gateway, scheduled event runtime and production execution authority.
- Existing Python services remain in place until each dependency is mapped, ported and proven equivalent. Kotlin/JVM cannot be deployed as a Cloudflare Worker.
- Public market data and public agent metadata are informational. They do not prove account ownership or authorize trading.

## Remaining work

1. Extend the Kotlin strategy catalogue and add deterministic fixtures for each strategy before considering it equivalent to the server implementation.
2. Add multi-timeframe and regime-aware strategy evaluation, including explicit missing/stale-data outcomes.
3. Add walk-forward/out-of-sample evaluation, funding/spread/market-impact assumptions, and benchmark parity tests before relying on any backtest result.
4. Port agent orchestration as a read-only decision/research service and compare outputs with the existing server.
5. Port risk analytics as informational analysis. The server remains the only authority for execution controls.
6. Map the Python and Worker dependency graph, then port one bounded service at a time with contract and shadow tests.
7. Add native UI integration, accessibility, offline, lifecycle and device tests.

## Explicitly unavailable in the no-login client

- Private balances, positions, personal order history and private P/L.
- Authenticated broker account discovery or credential management.
- Live order placement, amendment or cancellation.
- Any feature that would require exposing a master execution token or exchange secret to the APK.

These are intentionally excluded rather than simulated or exposed without authorization.
