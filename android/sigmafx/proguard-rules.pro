# Keep OkHttp / Okio warnings quiet in release builds
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
# Tink (used by androidx.security:security-crypto) optional annotations
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
