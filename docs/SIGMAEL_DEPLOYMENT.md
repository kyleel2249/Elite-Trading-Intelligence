# Sigmael Auto Trade production deployment variables

Keep credentials private. Do not commit .env files, keystores, exchange API keys or execution tokens. The Android APK must never contain exchange credentials or the master execution token.

## Cloudflare Worker secrets

Configure these under Workers & Pages → sigmael-auto-trade → Settings → Variables and Secrets:

- ETI_EXECUTION_TOKEN — long random master execution token. Never embed it in the phone app.
- BITGET_API_KEY
- BITGET_API_SECRET
- BITGET_API_PASSPHRASE
- ETI_SESSION_SECRET — long random signing secret for short-lived execution sessions.

The deployment workflow uses CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID as GitHub Actions secrets only (do not add these deployment credentials as Worker runtime secrets). The custom API token must be scoped to the target Cloudflare account and include Account Settings:Read, Workers Scripts:Edit, D1:Edit, and Cloudflare Pages:Edit. Pages:Edit is required because this workflow also updates the DataX Pages integration secret and retries its production deployment. No KV permission is required. The workflow preflights token validity, account access and D1 database access before applying migrations.

## Cloudflare bindings

The Worker uses ETI_PORTFOLIO_DB (D1) as its persistent store. The Cloudflare KV binding has been removed. Legacy KV-style consumers are routed through a D1-backed compatibility adapter (`eti_kv` table), so execution audit records, duplicate protection, scheduled-agent state, precision context and daily-report cache continue without a KV namespace. Ensure the existing D1 database is bound as ETI_PORTFOLIO_DB.

## Cloudflare non-secret variables

- ETI_BITGET_LIVE_ENABLED=true only after the Bitget trade-only key is configured and account access is verified.
- ETI_BITGET_EGRESS_VERIFIED=true only after private Bitget API egress has been tested from the deployed Worker.
- ETI_KILL_SWITCH=false for normal operation; true is the emergency halt.
- ETI_READINESS_GATE=advisory (or enforce if you intentionally want the readiness engine to block orders).
- ETI_AGENT_AUTOPILOT_ENABLED=false until its paper-only behavior is deliberately configured. This flag does not enable live autopilot.
- ETI_AGENT_AUTOPILOT_SYMBOLS, ETI_AGENT_AUTOPILOT_INTERVAL and ETI_AGENT_AUTOPILOT_STRATEGIES are optional settings for the existing internal-paper autopilot.

Wrangler secret commands (Windows CMD):

    npx wrangler secret put ETI_EXECUTION_TOKEN
    npx wrangler secret put BITGET_API_KEY
    npx wrangler secret put BITGET_API_SECRET
    npx wrangler secret put BITGET_API_PASSPHRASE
    npx wrangler secret put ETI_SESSION_SECRET

## GitHub Actions repository secrets

Required for Cloudflare deploy workflow:
- CLOUDFLARE_API_TOKEN
- CLOUDFLARE_ACCOUNT_ID

The deploy workflow also reads these optional Worker secrets when present:
- ETI_EXECUTION_TOKEN
- BITGET_API_KEY
- BITGET_API_SECRET
- BITGET_API_PASSPHRASE

Required for signed Android production APK:
- ANDROID_KEYSTORE_BASE64 — base64-encoded private signing keystore
- ANDROID_KEYSTORE_PASSWORD
- ANDROID_KEY_ALIAS
- ANDROID_KEY_PASSWORD

The Android workflow builds a debug APK on pushes that touch android sources. A signed release APK is produced only after all four signing secrets are configured. A manual workflow_dispatch publishes an APK GitHub Release.

## APK / Firebase production settings

- Android application ID: com.sigmael.bot
- Firebase google-services.json is already present in android/app.
- Firebase Android app initialization is present. Configure Firebase Authentication providers and restrictive Firestore security rules in Firebase Console before using Firebase for private account data or authorization.
- The Worker URL is a Gradle property named sigmaelWebUrl. The default is https://elite-trading-intelligence-eti.cintexatechnologies.workers.dev/. Override it at build time if the production Worker hostname differs.
- Keep the same signing keystore for every release. Android will reject in-place updates signed by a different key. Never commit or share the keystore.

## Mobile navigation, updates and execution

The Android shell has native Home, Trade, Agents, Reports and Command bottom navigation. The Check update button opens the latest GitHub Release page. It is a release-check shortcut, not silent background installation; Android requires user approval to install an APK from outside Google Play.

The mobile app loads the Worker terminal. Demo should use ETI Internal Paper. Live orders use the authenticated Bitget live route. Server-side live order checks require master authorization, ETI_BITGET_LIVE_ENABLED, ETI_BITGET_EGRESS_VERIFIED and valid Bitget credentials. Never bypass these controls or put the master token in the APK.

Important current boundary: the scheduled 12-agent autopilot in worker/agents/autopilot.ts remains internal-paper-only. The existing /api/orders/live route can execute a live Bitget order when correctly authorized, but this does not establish an autonomous live agent workflow or a Firebase-user-bound mobile live session. The current app initialization does not yet implement Firebase login, and Firebase Firestore is not an execution credential store.

## Build locally (Windows CMD)

    cd android
    gradle --no-daemon clean testDebugUnitTest assembleDebug
