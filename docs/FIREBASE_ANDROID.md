# Sigmael Auto Trade — Android and Firebase

The Android wrapper is in `android/`. It hosts the existing Cloudflare Worker application in a WebView so web and Android clients use the same trading API and execution authority. Broker credentials are never copied into the APK.

## Firebase integration

- Android package: `com.sigmael.bot`
- Firebase project: `sigmael-auto-trade`
- Google Services Gradle plugin: `4.6.0`
- Firebase BoM: `35.3.0`
- SDKs: Analytics, Authentication and Cloud Firestore.
- Android configuration: `android/app/google-services.json`

Firebase Analytics records app-open telemetry. Authentication and Firestore SDKs are initialized and ready for account/report-sync features; they are not yet an authorization layer for trading. Do not store exchange credentials or authorize orders from Firestore.

Before enabling Firebase Auth or Firestore-backed user data, configure Firebase Authentication providers and deploy restrictive Firestore Security Rules. The Android client config/API key is public project configuration, not a secret. Restrict the API key to this Android app and its required Firebase APIs in Google Cloud Console.

## Build

With JDK 17, Android SDK 36 and Gradle installed:

```bash
gradle -p android :app:assembleDebug
```

Override the Worker URL if your deployment uses a custom domain or different workers.dev subdomain:

```bash
gradle -p android -PsigmaelWebUrl=https://YOUR-WORKER-URL/ :app:assembleDebug
```

The default URL is retained as the existing Worker endpoint until the deployment's actual workers.dev hostname is confirmed. Firebase project settings do not deploy Cloudflare or Android builds automatically.
