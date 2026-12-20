pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
rootProject.name = "dm32-tools"
include(":core")
// The Android app module is only included when requested, so the JVM core builds and tests anywhere
// without the Android SDK:   ./gradlew -PwithApp :app:assembleDebug
if (providers.gradleProperty("withApp").isPresent) include(":app")
