// com.scanwhirl.touchdriver: a self-instrumenting APK that injects multi-touch gestures on a
// physical phone through UiAutomation.injectInputEvent (adb `input` is single-pointer only).
//
// It is a separate build from :app (own settings.gradle.kts/build.gradle.kts) and a separate
// package, so it needs no app signing material and cannot disturb the app build.
plugins {
    id("com.android.application") version "8.11.1"
}

android {
    namespace = "com.scanwhirl.touchdriver"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.scanwhirl.touchdriver"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        getByName("debug") {
            // Debug-signed by AGP's default debug keystore: the phone installs it with `adb install`.
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // A lab tool: no lint gate, no unit tests, no test APK. Instrumentation lives in src/main.
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
