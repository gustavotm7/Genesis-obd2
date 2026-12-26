// AGP 9 compiles Kotlin itself (built-in Kotlin), so only the Compose compiler plugin is applied.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The version code comes from the CI run number so every APK installs over the last one.
val ciRun = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "io.github.gustavotm7.obd"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.gustavotm7.obd"
        minSdk = 26
        targetSdk = 37
        versionCode = ciRun
        versionName = "0.1.$ciRun"
    }

    signingConfigs {
        // Fixed debug key committed to the repo (debug builds only), so updates install in place.
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // The release key is never in the repo: CI writes it from a secret and passes the path
        // and passwords in environment variables. Without them the release build is unsigned.
        val releaseStore = System.getenv("RELEASE_KEYSTORE")
        if (releaseStore != null && file(releaseStore).exists()) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // R8: removes unused code and resources, so the APK is smaller and faster to start.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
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
    // The real-car fixtures in /testdata are bundled so they can be replayed in the app.
    sourceSets {
        getByName("main") {
            assets.directories.add("../../testdata/fixtures")
        }
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    // Screen smoke tests run on the JVM with Robolectric (no emulator).
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // A test can write its output (e.g. the PDF report) where it is easy to look at.
        unitTests.all { t ->
            // Test classes in parallel, leaving half the cores free: several tests check timing.
            t.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
            System.getenv("PDF_OUT")?.let { t.systemProperty("pdf.out", it) }
            // The log says why a test failed, not only that it did.
            t.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.kotlinx.coroutines.android)
    // VIN scanning: camera preview + on-device text and barcode recognition. The models come from
    // Google Play services (downloaded once, then offline) instead of ~60 MB of native code in the APK.
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.mlkit.text)
    implementation(libs.mlkit.barcode)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
