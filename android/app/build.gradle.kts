plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.sigmael.bot"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.sigmael.bot"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
        val webUrl = providers.gradleProperty("sigmaelWebUrl").orElse("https://elite-trading-intelligence-eti.cintexatechnologies.workers.dev/").get()
        buildConfigField("String", "WEB_APP_URL", "\"$webUrl\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-analytics")
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
}
