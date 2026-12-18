plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.kagglemonitor"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.kagglemonitor"
        minSdk = 26            // Android 8.0
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false }
}

// No libraries on purpose: plain Android framework + Kotlin, so it builds from the offline cache.
dependencies {
    testImplementation("junit:junit:4.13.2")
}
