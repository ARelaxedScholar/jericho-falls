plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.jerichofalls.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jerichofalls.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 19
        versionName = "0.4.7"

        ndk {
            // Release Gate 1 targets modern 64-bit ARM + x86_64 emulator.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        val isFdroidBuild = providers.gradleProperty("fdroidBuild").orNull?.toBoolean() == true
        buildConfigField("boolean", "ENABLE_UPDATE_CHECK", (!isFdroidBuild).toString())
    }

    val keystorePath = System.getenv("JERICHO_KEYSTORE_PATH")
    val keystorePassword = System.getenv("JERICHO_KEYSTORE_PASSWORD")
    val keyAliasName = System.getenv("JERICHO_KEY_ALIAS")
    val keyPasswordValue = System.getenv("JERICHO_KEY_PASSWORD")
    val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
        !keystorePassword.isNullOrBlank() &&
        !keyAliasName.isNullOrBlank() &&
        !keyPasswordValue.isNullOrBlank() &&
        file(keystorePath).exists()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storeType = "PKCS12"
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            // SPEC §3.3 — enforce < 5 MB base APK ceiling via R8 + resource shrinking.
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            isMinifyEnabled = false
            // Sign debug APKs with the same stable key as release when the keystore
            // secrets are present, so `app-debug.apk` installs *over* the previous
            // release instead of failing with "package conflicts with an existing
            // package" (each CI runner otherwise auto-generates a fresh debug key).
            if (hasReleaseSigning) {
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
        buildConfig = true
    }

    dependenciesInfo {
        // Strip Google Play Signing dependency metadata block for F-Droid scanner & Reproducible Builds.
        includeInApk = false
        includeInBundle = false
    }

    testOptions {
        unitTests.all {
            it.systemProperty(
                "jna.library.path",
                rootProject.file("../target/debug").absolutePath,
            )
        }
    }

    packaging {
        // Required for 16 KB ELF page-size alignment on Android 15+.
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")

    // Jetpack Compose Material 3 (BOM keeps versions aligned and lean under R8).
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")

    // JNA runtime required by UniFFI Kotlin bindings (`com.jerichofalls.core`).
    implementation("net.java.dev.jna:jna:5.16.0@aar")

    // Pure Kotlin + AIDL client bridge to standalone free `Jericho Falls AI` APK (zero AI .so in base APK).
    implementation(project(":feature-edgeai"))

    // JVM unit tests (0 bytes in APK) — verifies live UniFFI checksums & FFI smoke paths in CI.
    testImplementation("junit:junit:4.13.2")
    testImplementation("net.java.dev.jna:jna:5.16.0")
}
