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
        "-target=android/arm64",
        "-androidapi", "30",
        // Without this, every LOAD segment comes out 4KB-aligned (confirmed via readelf -l) --
        // real Pixel Watch 3 hardware enforces 16KB memory pages and its dynamic linker can't
        // map a 4KB-aligned library at all, surfacing as a plain
        // `UnsatisfiedLinkError: dlopen failed: library "libgojni.so" not found` with nothing
        // more specific, which is easy to mistake for a packaging problem instead of this.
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

        // arm64-v8a only. A real device crashed on every "Test now" tap with
        // UnsatisfiedLinkError: dlopen failed: library "libgojni.so" not found, despite the APK
        // genuinely containing lib/arm64-v8a/libgojni.so -- `pm dump` on the device showed
        // `primaryCpuAbi=armeabi-v7a`: Wear OS runs many apps' processes 32-bit by default for
        // memory efficiency, even on 64-bit-capable hardware, and the bindGomobileAar task only
        // ever builds a 64-bit libgojni.so (gomobile bind -target=android/arm64). A 32-bit
        // process has no matching library to load at all -- "not found" was accurate, not a red
        // herring. Restricting to arm64-v8a here removes every 32-bit native library from the
        // APK (ours and small transitive ones like androidx.graphics.path), leaving the
        // installer no 32-bit option to default to, so it has to pick arm64-v8a as primary --
        // confirmed via `pm dump`'s primaryCpuAbi after this change. The alternative (also
        // cross-compiling libgojni.so for android/arm) was rejected: it would roughly double an
        // already-large (~65-75MB) APK for a 32-bit copy of the same huge Go binary, just to
        // satisfy an ABI preference this is a cleaner way to override outright.
        ndk {
            abiFilters += "arm64-v8a"
        }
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
