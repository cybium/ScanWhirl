// Standalone build for the physical-device touch driver. It is NOT part of the :app build and is
// never included by the repository's settings.gradle.kts: run it with
//   ./gradlew -p tools/touchdriver :assembleDebug
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // Maven Central answers 429 under many parallel lanes; the gate's scripts use this mirror.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
    }
}

rootProject.name = "touchdriver"
