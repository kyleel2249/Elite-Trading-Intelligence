# Native Kotlin migration and unauthenticated product boundary

## Product requirement

The Android application intentionally has **no login, password, MFA, session or authentication UI**. Do not add a login flow or make the public experience depend on one.

No-login does not mean public access to private exchange accounts. The native application must never return account balances, open positions, personal order history, API keys, broker credentials or private P/L from an unauthenticated endpoint. Live order submission, amendment and cancellation remain disabled in the no-login client. The server-side execution authority and its safety controls must not be bypassed.

## Current native implementation

- Native Jetpack Compose Android application with Home, Trade, Agents and Reports destinations.
- Typed Worker API client for public ticker, OHLCV candles, provider registry and agent roster.
- Public candle collection includes H4, H1, M5 and extended 15-minute history for local research. Data is validated, sorted, deduplicated and freshness checked.
- Native chart sparkline and informational technical assessment.
- Shared `:core:trading` Kotlin/JVM module with validated market models and SMA, EMA, RSI and ATR indicators.
- Read-only EMA trend strategy plus a research strategy catalogue containing EMA trend, RSI mean-reversion and Donchian breakout.
- Fail-closed H4/H1/M5 multi-timeframe confirmation. Stale, missing, mismatched-symbol, mismatched-provider and wrong-timeframe inputs cannot produce a directional result.
- Deterministic agent-vote consensus with distinct-agent, freshness, confidence, quorum and explicit risk-veto handling. This aggregates supplied votes; it does not run the server's agent LLMs or fetch private agent context.
- Historical backtesting uses completed-candle signals and next-candle-open entries, with configurable fee and slippage assumptions.
- Chronological walk-forward evaluation with non-overlapping test windows and fixed parameters. Training windows provide warm-up context; there is no in-sample parameter optimization.
- Research trade-risk metrics include expectancy, win rate, average win/loss and consecutive-loss streak.
- Reports displays local backtest, multi-timeframe, walk-forward and research risk results where enough fresh public data is available.
- No broker secret, execution token or private exchange credential is stored in the APK.

## Architecture boundary

- Android/Kotlin owns the native user interface, lifecycle, public API client, DTOs and portable deterministic research calculations.
- Cloudflare/TypeScript remains the production edge runtime, public API gateway, scheduled event runtime and production execution authority.
- Existing Python services remain in place until each dependency is mapped, ported and proven equivalent. Kotlin/JVM cannot be deployed as a Cloudflare Worker.
- Public market data and public agent metadata are informational. They do not prove account ownership or authorize trading.
- The native agent consensus engine is not a replacement for the production Commander, specialist agents, persistent memory, orchestration queues or model integrations.
- Native risk analytics are descriptive research statistics, not portfolio-level risk approval or order guards.

## Remaining migration work

1. Port the production agent orchestration and specialist reasoning only after defining public, non-sensitive input/output contracts; compare native deterministic aggregation with server decisions.
2. Add strategy-by-strategy golden fixtures and parity tests against the current Python/Worker implementations. The native catalogue is a bounded research set, not a complete copy of every server strategy.
3. Extend backtest realism with funding, spread, market impact, partial fills, latency and instrument-specific contract rules; verify results against independent fixtures.
4. Add regime-aware strategy selection and a larger set of documented strategy implementations.
5. Map the Python and Worker dependency graph and port bounded pure-domain services incrementally. Do not attempt to run Kotlin/JVM inside Cloudflare Workers.
6. Keep production risk controls, exchange validation, credentials, order lifecycle, audit and reconciliation server-side. Do not port an execution client into the unauthenticated APK.
7. Add native UI accessibility, offline/cache behavior, lifecycle, network-failure and device/emulator tests.

## Explicitly unavailable in the no-login client

- Private balances, positions, personal order history and private P/L.
- Exchange account discovery, API credential management and account-linked analytics.
- Live order placement, amendment or cancellation.
- Any feature that would require exposing a master execution token or exchange secret to the APK.

These are intentionally excluded rather than simulated or exposed without authorization.
