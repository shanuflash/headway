import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.flash.headway"
    // Material3 1.5 (Expressive) needs compileSdk 37; targetSdk stays 36, so runtime behaviour is unchanged.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.flash.headway"
        minSdk = 26
        targetSdk = 36
        // CI run number, so each build is a newer version than the last.
        // 2.0 (the Material 3 Expressive redesign) numbers builds from 2000 + the CI run, above every
        // 1.x build and the 2.0 test builds (1.0.200). The name's last part is the versionCode, which is
        // all the in-app updater compares.
        // CI picks VERSION_CODE so it stays above every published release (see android.yml).
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(2000) ?: 1
        versionName = "2.0.$versionCode"
    }

    // One fixed key, committed on purpose: CI otherwise signs every build with a fresh random
    // key, and Android refuses to update an app whose signature changed. Release builds use it
    // too, so they install over the earlier debug builds without losing saved routes.
    signingConfigs {
        getByName("debug") {
            storeFile = file("headway-debug.keystore")
            storePassword = "android"
            keyAlias = "headway"
            keyPassword = "android"
        }
    }

    buildTypes {
        // What CI ships: not debuggable and shrunk by R8, so Compose runs at full speed.
        release {
            // R8 is off for now: 2.0.2095, the first release built with AGP 9.5 and Compose 1.12
            // shrunk, crashed on launch while the same code unshrunk ran. Back on once the crash
            // log (CrashLog) shows what R8 removed.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions.unitTests {
        isIncludeAndroidResources = true
        all { it.maxHeapSize = "3g" }
    }

    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
}


kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")

    implementation("androidx.compose.ui:ui:1.12.0")
    implementation("androidx.compose.ui:ui-tooling-preview:1.12.0")
    implementation("androidx.compose.foundation:foundation:1.12.0")
    implementation("androidx.compose.animation:animation:1.12.0")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.material3:material3:1.5.0")
    debugImplementation("androidx.compose.ui:ui-tooling:1.12.0")

    implementation("androidx.datastore:datastore-preferences:1.2.1")
    // Refreshes the advisory feed in the background, so the widget and countdown stay current.
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    // Google code scanner: scans the card's QR in a Play services UI, no camera permission.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    testImplementation("junit:junit:4.13.2")
    // LayoutTest runs the real app at phone sizes off-device, to catch text that wraps or is cut.
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4:1.12.0")
}
