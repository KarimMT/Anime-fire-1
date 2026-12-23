plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.animefire.km"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.animefire.km"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
        // Keep only the app's languages: drops the dozens of translations bundled by GMS/AppCompat/Material (smaller APK).
        resourceConfigurations += listOf("ar", "en")
        val dbUrl = System.getenv("AF_DB_URL")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: "https://your-project.invalid"
        buildConfigField("String", "DB_URL", "\"$dbUrl\"")
    }

    // Release signing: supply these via environment variables / CI secrets. Nothing is hardcoded.
    val ksPath = System.getenv("AF_KEYSTORE_PATH")
    signingConfigs {
        if (ksPath != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("AF_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("AF_KEY_ALIAS")
                keyPassword = System.getenv("AF_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isDebuggable = false
            // Size tuning: code shrinking is disabled in proguard-rules.pro (-dontshrink) and resources are kept,
            // so the release APK is larger and keeps every library class (safer than aggressive R8 shrinking).
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Always sign: with the permanent key if provided, otherwise with the debug key. An UNSIGNED release APK
            // is what triggers "App not installed as package appears to be invalid" (e.g. when an external CI
            // does not pass the AF_KEYSTORE_* variables).
            signingConfig = if (ksPath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.navigation:navigation-compose:2.8.2")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.17.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // LevelPlay mediation + Unity Ads adapter (the adapter bundles the Unity Ads SDK)
    implementation("com.unity3d.ads-mediation:mediation-sdk:9.6.1")
    implementation("com.unity3d.ads-mediation:unityads-adapter:5.17.0")
    implementation("com.google.android.gms:play-services-ads-identifier:18.1.0")
    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Chromecast (Default Media Receiver: no extra server or Cast console registration needed)
    implementation("androidx.media3:media3-cast:$media3")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("androidx.fragment:fragment-ktx:1.8.3")
}
