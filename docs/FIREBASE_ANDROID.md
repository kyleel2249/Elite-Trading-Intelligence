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
- Included SDK: Firebase Analytics only. Authentication and Firestore SDKs are intentionally excluded because this application has no login or user-account feature.

Firebase initialization is optional/failure-tolerant so a Firebase configuration issue does not prevent the native UI from starting. Analytics records app-open events only. No Firebase Authentication, Firestore user profile, sign-in, sign-out, account recovery, or user-session flow is part of this app.

The no-login product boundary is intentional. Do not add Firebase Authentication, Firestore user profiles, or sign-in flows as part of native parity work. Private account data and trading remain outside this public client.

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
- The current Worker auth API is not used by the native client.
- The live order route remains disabled for the native client.
- Do not add login/authentication to the native app. Keep private account data and order entry unavailable rather than weakening backend authorization or embedding shared credentials.
- Never substitute locally generated or cached values for missing server account data.
