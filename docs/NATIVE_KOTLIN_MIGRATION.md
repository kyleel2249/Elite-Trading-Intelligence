# Native Kotlin application migration

## Target architecture

The Android application is a native Kotlin/Jetpack Compose client. It must not embed the production trading website in a WebView. Cloudflare remains the public edge and JavaScript/TypeScript remains the Worker runtime and web client language. Kotlin owns Android UI, Android lifecycle, client state, presentation models, local non-secret preferences, and progressively migrated portable domain logic.

### Ownership boundaries

- **Android/Kotlin:** Jetpack Compose UI, navigation, lifecycle-aware state, network client, typed DTOs, local presentation/cache, notifications, and Android integrations.
- **Cloudflare/TypeScript:** Worker entrypoint, HTTP routing, scheduled events, D1/KV bindings, browser-facing web application, and Cloudflare-specific APIs.
- **Server trading authority:** authenticated identity, market-data validation, agent orchestration, strategy evaluation, risk approval, order execution, exchange credentials, idempotency, audit, reconciliation, and kill switch. Android must never bypass this authority.
- **Persistence:** existing D1/KV and existing server schemas remain authoritative during migration. Do not create a second client-side trading ledger.

## Implemented foundation

- Replaced the Android WebView wrapper with a native Jetpack Compose application shell.
- Added native Home, Trade, Agents, and Reports destinations with responsive Material 3 layouts and a dark trading-terminal visual system.
- Added a read-only Worker provider endpoint connectivity check. It sends no broker credentials and does not submit orders.
- Kept Firebase initialization optional/failure-tolerant so a Firebase configuration issue does not prevent the native shell from starting.
- Kept Worker execution gates and exchange credentials outside the APK.

## Migration sequence

1. Establish the native Compose build and navigation foundation.
2. Add typed Kotlin API contracts and repositories for public/read-only endpoints.
3. Add authenticated session handling using the server's supported identity contract; never place execution secrets in the APK.
4. Migrate dashboard, market data, agent roster, decisions, portfolio, positions, orders, and reports one API contract at a time.
5. Move reusable deterministic domain calculations into Kotlin modules and validate parity against the existing TypeScript implementation using identical fixtures.
6. Keep Cloudflare-specific Worker routing, cron, bindings, and edge adapters in TypeScript.
7. Shadow-test any proposed server-side Kotlin replacement against the current Worker before routing traffic to it.
8. Migrate order-related screens only after authenticated APIs, server-side risk controls, audit, idempotency, reconciliation, and failure handling have parity tests.
9. Add Android UI, accessibility, lifecycle, offline, security, and integration tests.
10. Retire legacy code only after parity, production telemetry, rollback, and deployment checks pass.

## Production constraints

- A Kotlin/JVM application cannot be deployed directly as a Cloudflare Worker. The Worker runtime is JavaScript/WebAssembly; Kotlin/JS or Kotlin/Wasm is a separate compatibility and bundle-validation project, not a drop-in JVM runtime.
- No production order endpoint is exposed by this native shell. The current repository's portfolio route documents that its live ledger is disabled; the client must not infer that live trading is enabled.
- Do not fabricate balances, positions, prices, P/L, agent decisions, or report results when authenticated data is unavailable.
- Keep the old Worker as the execution authority until a separately deployed Kotlin service has passed parity and security validation.

## Completion status

This commit establishes the native Android UI foundation, not a full translation of the repository's hundreds of TypeScript/Python files. Remaining migration work is explicitly tracked above and must be completed module-by-module; claiming a full language rewrite before parity testing would be unsafe.
