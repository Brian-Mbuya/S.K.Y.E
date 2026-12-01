plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val releaseStoreFile = providers.environmentVariable("ANDROID_KEYSTORE_FILE").orNull
val releaseStorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull

android {
    namespace = "com.jarvis.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvis.app"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.environmentVariable("JARVIS_VERSION_CODE").orNull?.toIntOrNull() ?: 1
        versionName = providers.environmentVariable("JARVIS_VERSION_NAME").orNull ?: "0.1.0"
        // Which commit this build is, so "is the installed app the one tested" has an answer (2026-10-27).
        buildConfigField("String", "GIT_SHA", "\"" + (providers.environmentVariable("JARVIS_GIT_SHA").orNull ?: "unknown") + "\"")
        // His home server (the Dell over Tailscale) for his own builds; empty in a public build (2026-12-01).
        buildConfigField("String", "SERVER_URL", "\"" + (providers.environmentVariable("JARVIS_SERVER_URL").orNull ?: "") + "\"")
        // The device checks (src/androidTest): run on the phone with `connectedDebugAndroidTest`,
        // against the debug app (com.jarvis.app.debug), never his installed Jarvis.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (
            !releaseStoreFile.isNullOrBlank() &&
                !releaseStorePassword.isNullOrBlank() &&
                !releaseKeyAlias.isNullOrBlank() &&
                !releaseKeyPassword.isNullOrBlank()
        ) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // A distinct package so a debug build can never collide with the
            // release one. They are signed by different keys, so installing one
            // over the other fails with Android's opaque "package conflicts
            // with an existing package". Separate ids let both sit on the phone.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // His phone is arm64; the brain's native library for x86_64 (the emulator) would add 25 MB to every OTA.
            ndk { abiFilters += "arm64-v8a" }
            // Shrunk (2026-12-01, a smaller first download): unused library code and resources go; nothing is renamed.
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The screen renderings (src/test/.../screens) run Compose under Robolectric and
    // need the app's resources — the bundled fonts above all.
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    // Room's MigrationTestHelper reads the exported schemas as assets (v10, 2026-09-28): the
    // debug build carries them so the Robolectric migration test checks each step against them.
    sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")
    // On the phone the helper reads them from the test APK's own assets.
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
    // One golden message set for both brains (2026-10-09): the scorer is shared by the JVM rules floor and
    // the device test, and the device test reads the very file the Dell's eval reads — not a copy.
    sourceSets.getByName("test").java.srcDir("src/sharedTest/java")
    sourceSets.getByName("androidTest").java.srcDir("src/sharedTest/java")
    sourceSets.getByName("androidTest").assets.srcDir("$rootDir/../shared/evals/messages")
    // The prototype's item list (v3 A3): the parity test reads the kit's own prototype_items.json, never a copy.
    sourceSets.getByName("test").resources.srcDir("$rootDir/../docs/design/prototype-v3")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Room writes each version's schema here (app/schemas/<db>/<version>.json), kept in the
// repo: the shape every migration is written against and tested from.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// The screen renderings are pictures, not checks: they run only when asked
// (`-Pscreens`, the Screens workflow), so the ordinary test run stays quick.
tasks.withType<Test>().configureEach {
    if (!project.hasProperty("screens")) exclude("com/jarvis/app/screens/**")
}

dependencies {
    // JVM unit tests. The update decision is plain Kotlin precisely so it
    // can be proved here rather than on a device.
    testImplementation(libs.junit)
    // Render the launcher's screens on the JVM (the Screens workflow): Robolectric runs
    // Android there, Compose's test rule draws and captures, its manifest hosts the activity.
    testImplementation(libs.robolectric)
    // MigrationTestHelper: each Room migration is run and validated against the exported schemas.
    testImplementation(libs.androidx.room.testing)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // Device checks (src/androidTest): AndroidJUnitRunner runs them on the phone; ext-junit is
    // its JUnit4 runner; room-testing runs the migration on the phone's own SQLite.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.room.testing)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.coroutines.android)
    // WorkManager keeps the on-device reminder window fresh (ADR 0005).
    implementation(libs.androidx.work.runtime)
    // Reads the Oraimo watch's sleep/HR/steps that oraimo health writes to
    // Health Connect — real rhythm for RhythmAnalytics, no BLE reverse-engineering.
    implementation(libs.androidx.health.connect)
    // Activity Recognition (still/walking/vehicle) so movement is OBSERVED, not
    // inferred (§25). Guarded — the app still runs where Play Services is absent.
    implementation(libs.play.services.location)
    // The on-phone brain (2026-10-07): LiteRT-LM runs a small language model on the phone itself,
    // so Jarvis can talk and act with no Dell and no internet. Nothing else here can run a model.
    implementation(libs.litertlm.android)
}
