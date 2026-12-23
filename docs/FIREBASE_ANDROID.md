# Native Android and Firebase

## Android application

- Package / namespace: `com.sigmael.bot`
- UI: native Kotlin, Jetpack Compose and Material 3.
- Shared deterministic trading calculations: `:core:trading` Kotlin/JVM module.
- Minimum Android API: 26.
- Compile / target SDK: 36.
- JDK: 17.
- Gradle wrapper/runtime used by CI: 8.14.3.

The app does not embed the trading dashboard in a WebView. The native client calls the Cloudflare Worker over HTTPS for public, read-only market and agent data.

## Firebase project

- Firebase project: `sigmael-auto-trade`
- Google Services Gradle plugin: 4.6.0.
- Firebase BoM: 35.3.0.
- Included SDKs: Analytics, Authentication and Firestore.

Firebase initialization is optional/failure-tolerant so a Firebase configuration issue does not prevent the native UI from starting. At present, Analytics records app-open events. Firebase Authentication and Firestore are included as dependencies but are not yet a trading authorization layer or a source of portfolio truth.

Before enabling Firebase-backed user data:
1. Configure and verify the intended Firebase Authentication providers.
2. Apply restrictive Firestore security rules; deny-by-default is preferred.
3. Implement backend token verification and authorization for every private resource.
4. Add native sign-in, sign-out, token refresh and account-recovery flows.
5. Test revoked, expired, cross-user and insufficient-scope sessions.

## Worker API

The Worker base URL is configured by Gradle property `sigmaelWebUrl`. The current default is:

`https://sigmael-auto-trade.cintexatechnologies.workers.dev/`

The native read-only client currently requests:
- `GET /api/market/ticker` for a public Bybit perpetual quote.
- `GET /api/market/klines` for public OHLCV candles.
- `GET /api/market/providers` for the exchange adapter registry.
- `GET /api/agents` for the agent roster.

The app refreshes these public snapshots while the activity is in the foreground. Public market data does not authenticate the user and must not be treated as proof of account ownership or execution permission.

## Security boundary

- No Bitget/Bybit private API key, passphrase, master execution token or signing secret is packaged in the APK.
- The Worker remains the authoritative trading and execution service.
- The current Worker auth API issues HttpOnly same-origin cookies and is not yet a supported native-app authentication contract.
- The live order route remains disabled in this deployment.
- Do not enable private positions, balances, order history, P/L or order entry until a native-compatible authentication/session contract and backend authorization checks have been implemented and tested.
- Never substitute locally generated or cached values for missing server account data.
