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
- Native research backtests model configurable fees, slippage, spread, market impact, flat funding reserves and assumed partial-fill exposure. Walk-forward compounding respects partial-fill exposure; the funding reserve is an estimate, not historical exchange funding.
- The native client reads a public-safe, aggregate-only 30-day agent-memory summary from `GET /api/agents/insights`. Raw decision snapshots, agent messages and private fields are not exposed by this endpoint.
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

1. Add an optional, server-only language-model reasoning provider with bounded prompts, strict schema validation, timeouts, cost controls, redaction and deterministic fallback. The current twelve-agent council remains deterministic; no LLM provider is configured or active.
2. Extend persistent memory beyond append-only decision snapshots and aggregate-only public insights: add outcome resolution, strategy/regime learning, decay/retention and evidence-quality controls. The current public insights endpoint is descriptive, not a learned model.
3. Add strategy-by-strategy golden fixtures and parity tests against the current Python/Worker implementations. The native catalogue is a bounded research set, not a complete copy of every server strategy.
4. Backtest cost modeling now includes estimated funding, spread, market impact and assumed partial fills. Still outstanding: historical funding series, latency, queue position, actual partial-fill paths, slippage calibration and instrument-specific contract rules; verify against independent exchange fixtures.
5. Add regime-aware strategy selection and a larger set of documented strategy implementations.
6. Map the Python and Worker dependency graph and port bounded pure-domain services incrementally. Do not attempt to run Kotlin/JVM inside Cloudflare Workers.
7. Keep production risk controls, exchange validation, credentials, order lifecycle, audit and reconciliation server-side. Do not port an execution client into the unauthenticated APK.
8. Add native UI accessibility, offline/cache behavior, lifecycle, network-failure and device/emulator tests.

## Explicitly unavailable in the no-login client

- Private balances, positions, personal order history and private P/L.
- Exchange account discovery, API credential management and account-linked analytics.
- Live order placement, amendment or cancellation.
- Any feature that would require exposing a master execution token or exchange secret to the APK.

These are intentionally excluded rather than simulated or exposed without authorization.
