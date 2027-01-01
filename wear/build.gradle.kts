plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Builds the embedded Go binding (/gomobile at the repo root: tsnet + an MQTT client, exposed as
// one gomobile-bound function -- see AGENTS.md) into an .aar this module depends on as a plain
// local file. Declaring real inputs/outputs (not just `doLast`) lets Gradle skip re-running
// `gomobile bind` -- a non-trivial cross-compile, not a fast step -- when the Go sources haven't
// changed. Needs `go`, `gomobile` (via `go install golang.org/x/mobile/cmd/gomobile@latest`), and
// ANDROID_NDK_HOME on PATH/the environment; see AGENTS.md for exact setup (including the NixOS-
// only NDK patching this needs locally, which CI does not need).
val gomobileDir = rootProject.layout.projectDirectory.dir("gomobile")
val gomobileAar = layout.buildDirectory.file("generated/gomobile/mqtt2wear.aar")

val bindGomobileAar = tasks.register<Exec>("bindGomobileAar") {
    inputs.files(
        fileTree(gomobileDir) {
            include("**/*.go", "go.mod", "go.sum")
        },
    )
    outputs.file(gomobileAar)

    doFirst { gomobileAar.get().asFile.parentFile.mkdirs() }

    workingDir = gomobileDir.asFile
    commandLine(
        "gomobile", "bind",
        // Both ABIs: a real Pixel Watch 3 unit's build declares itself armeabi-v7a-only --
        // `adb install` of an arm64-v8a-only APK failed outright with
        // INSTALL_FAILED_NO_MATCHING_ABIS, not merely "ran as 32-bit despite 64-bit hardware" as
        // AGENTS.md's trail up to that point had concluded. See AGENTS.md for the full,
        // deliberately-not-rewritten history of getting this wrong twice before landing here.
        "-target=android/arm64,android/arm",
        "-androidapi", "30",
        // Harmless insurance for some future 16KB-page-enforcing device; confirmed NOT the fix
        // for the armeabi-v7a issue above (see AGENTS.md) but doesn't hurt to keep.
        "-ldflags=-extldflags=-Wl,-z,max-page-size=16384",
        "-o", gomobileAar.get().asFile.absolutePath,
        ".",
    )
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
        // No abiFilters restriction: a real Pixel Watch 3 unit's build declares itself
        // armeabi-v7a-only (`pm dump`'s primaryCpuAbi, and `adb install` of an arm64-v8a-only
        // APK failed outright with INSTALL_FAILED_NO_MATCHING_ABIS) despite 64-bit-capable
        // silicon -- not just "runs 32-bit by default," genuinely has no 64-bit userspace
        // available at all on that unit's build. bindGomobileAar builds both android/arm64 and
        // android/arm for exactly this reason; restricting ABIs here would make the APK
        // uninstallable on that device again. See AGENTS.md for the full history -- this was
        // gotten wrong twice (first blamed on 16KB page alignment, then blamed on arm64-v8a
        // merely being de-prioritized rather than absent) before landing here.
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
    implementation(files(gomobileAar))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.wear:wear-input:1.2.0")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.wear.compose:compose-material:1.4.0")
    implementation("androidx.wear.compose:compose-foundation:1.4.0")

    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}

tasks.named("preBuild") { dependsOn(bindGomobileAar) }
