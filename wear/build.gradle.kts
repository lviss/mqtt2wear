plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Same stable keystore used for CI release/debug builds (see AGENTS.md); only set when its env
// vars are present (CI, via secrets) so a contributor's local build -- which has none of these --
// is untouched.
val stableKeystorePath = System.getenv("ANDROID_DEBUG_KEYSTORE_PATH")
val stableKeystorePassword = System.getenv("ANDROID_DEBUG_KEYSTORE_PASSWORD")
val stableKeyAlias = System.getenv("ANDROID_DEBUG_KEY_ALIAS")
val stableKeyPassword = System.getenv("ANDROID_DEBUG_KEY_PASSWORD")
val hasStableKeystore = !stableKeystorePath.isNullOrBlank() &&
    !stableKeystorePassword.isNullOrBlank() &&
    !stableKeyAlias.isNullOrBlank() &&
    !stableKeyPassword.isNullOrBlank()

android {
    namespace = "org.mqtt2wear.wear"
    compileSdk = 35

    signingConfigs {
        // AGP pre-populates "debug" with the auto-generated local debug key
        // (~/.android/debug.keystore). Only override it when the stable keystore's env vars are
        // actually set (CI, via secrets) so unset vars leave every contributor's local
        // `assembleDebug` untouched.
        getByName("debug") {
            if (hasStableKeystore) {
                storeFile = file(stableKeystorePath!!)
                storePassword = stableKeystorePassword
                keyAlias = stableKeyAlias
                keyPassword = stableKeyPassword
            }
        }
        // Reuses the same stable keystore as "debug" above (this app isn't Play-Store-distributed,
        // so there's no separate release-signing identity to protect) so every release APK
        // upgrades in place over whatever's already installed instead of needing an uninstall.
        // Only created when the keystore env vars are present; a local `assembleRelease` without
        // them still produces an unsigned APK, same as before this config existed.
        if (hasStableKeystore) {
            create("release") {
                storeFile = file(stableKeystorePath!!)
                storePassword = stableKeystorePassword
                keyAlias = stableKeyAlias
                keyPassword = stableKeyPassword
            }
        }
    }

    defaultConfig {
        applicationId = "org.mqtt2wear.wear"
        // Wear OS 3+ (API 30) only: this targets a Pixel Watch 3, and the complications-data-source
        // ktx artifact used below already requires it.
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasStableKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":common"))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.wear.compose:compose-material:1.4.0")
    implementation("androidx.wear.compose:compose-foundation:1.4.0")

    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
