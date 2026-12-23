# Sigmael Auto Trade — Android and Firebase

The Android client implementation is now native Kotlin/Jetpack Compose. The production Worker remains the trading authority. Firebase initialization is optional and currently used for app analytics only; Firebase Authentication and Firestore are not yet an authorization layer for trading. Do not enable private portfolio features until a native-compatible authentication contract, provider configuration, restrictive Firestore rules (if used), and backend authorization checks have been implemented and tested.
