plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
}

android {
    namespace = "dm32.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dm32.tools"
        minSdk = 26
        targetSdk = 35
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("versionName") as String?) ?: "0.1.0"
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }

    // The demo radio uses the synthetic (fictional) codeplug shared with the tests; nothing personal is bundled.
    val demoAssets = layout.buildDirectory.dir("demo-assets")
    val copyDemo = tasks.register<Copy>("copyDemoAssets") {
        from(rootProject.file("../vectors")) { include("synthetic.img", "manifest.json") }
        into(demoAssets)
    }
    sourceSets.getByName("main").assets.srcDir(demoAssets)
    tasks.named("preBuild") { dependsOn(copyDemo) }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = true }
}
