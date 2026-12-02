plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

import java.util.Properties

// Signing secrets must never sit inside the checkout. Preferred location is outside the
// repo, pointed at by STARCHIVE_KEYSTORE_PROPERTIES; a local keystore.properties in the
// project root still works for anyone who keeps it there.
val keystoreProperties = rootProject.file("keystore.properties").takeIf { it.isFile }
    ?: System.getenv("STARCHIVE_KEYSTORE_PROPERTIES")?.let { file(it) }?.takeIf { it.isFile }
    ?: rootProject.file("keystore.properties")

android {
    namespace = "com.starchive.player"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.starchive.player"
        minSdk = 26
        targetSdk = 36
        versionCode = 30
        versionName = "1.6.10"
        vectorDrawables { useSupportLibrary = true }
    }

    val releaseSigning = if (keystoreProperties.exists()) {
        val props = Properties().apply { keystoreProperties.inputStream().use { load(it) } }
        // storeFile is resolved next to the properties file, so the keystore can live
        // outside the checkout alongside its properties file.
        val resolvedStoreFile = keystoreProperties.parentFile.resolve(props["storeFile"] as String)
        signingConfigs.create("release") {
            storeFile = resolvedStoreFile
            storePassword = props["storePassword"] as String
            keyAlias = props["keyAlias"] as String
            keyPassword = props["keyPassword"] as String
        }
    } else null

    buildTypes {
        release {
            // Play requires R8 code optimisation and obfuscation (the "DEX code
            // optimization" vitals check); with minify off the app reports 0% obfuscation.
            isMinifyEnabled = true
            isShrinkResources = true
            // Never fall back to the debug key here: a clean checkout or CI runner
            // would silently ship a "release" APK signed with the public debug key.
            // Without keystore.properties the release build stays unsigned, which
            // fails loudly at install/upload time instead of shipping broken.
            signingConfig = releaseSigning
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Auto-name the output APK as STArchivePlayer-<versionName>-<buildType>.apk
    // (debug vs release acts as the variant suffix; keeps the single-APK setup).
    applicationVariants.all {
        val variant = this
        variant.outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output.outputFileName = "STArchivePlayer-${variant.versionName}-${variant.buildType.name}.apk"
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    // Unit tests (JVM only — the car search ranking is pure Kotlin and covered here)
    testImplementation("junit:junit:4.13.2")

    // Core / lifecycle
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")

    // AppCompat (needed by MediaRouteButton / Cast chooser dialog)
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Compose
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.1")

    // Media3 (ExoPlayer + MediaLibrarySession for background playback & Android Auto)
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-common:1.11.1")

    // Google Cast (PHONE ONLY — nothing here is exposed to Android Auto)
    // media3-cast 1.11.1 POM declares play-services-cast-framework 22.3.1.
    implementation("androidx.media3:media3-cast:1.11.1")
    implementation("com.google.android.gms:play-services-cast-framework:22.3.1")

    // No coroutines-guava: the MediaLibrarySession callbacks bridge to ListenableFuture
    // with a small listening executor, so no extra dependency is needed.

    // Networking + HTML parsing (Apache autoindex scraping)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.1")

    // Image loading (thumbnails)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // DataStore for favorites / preferences
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Background polling for "favorite DJ is live" notifications.
    // WorkManager enforces a minimum periodic interval of 15 minutes.
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
