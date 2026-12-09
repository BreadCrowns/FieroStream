plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.fierostream.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fierostream.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 16
        versionName = "0.1.15"

        ndk {
            // Pixel 10 Pro XL is 64-bit arm64-v8a
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.11.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // RTMP / RTMPS client & FLV/MediaCodec helpers
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")

    // Multi-UVC USB camera support (Maven Central)
    implementation("com.herohan:UVCAndroid:1.0.13")

    // WebSocket client for Remote Director & Cloudflare Worker HTTP
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // USB Serial for DIY Microcontroller instrument-panel ingestion
    implementation("com.github.mik3y:usb-serial-for-android:3.8.0")
}
