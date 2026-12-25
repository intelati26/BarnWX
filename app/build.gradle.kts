import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.barnwx"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.barnwx"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }
    buildFeatures { compose = true }
    // An update installs over the app only when it is signed with the same key, so that key lives outside the repo (see README).
    // Without it the build falls back to this computer's debug key.
    val keys = file(System.getenv("BARNWX_SIGNING") ?: "${System.getProperty("user.home")}/.barnwx/signing.properties")
    if (keys.exists()) signingConfigs.create("barnwx") {
        val p = Properties().apply { keys.inputStream().use { load(it) } }
        storeFile = keys.parentFile.resolve(p.getProperty("storeFile"))
        storePassword = p.getProperty("storePassword")
        keyAlias = p.getProperty("keyAlias")
        keyPassword = p.getProperty("keyPassword")
    }
    val signing = signingConfigs.findByName("barnwx") ?: signingConfigs.getByName("debug")
    buildTypes {
        debug { signingConfig = signing }
        release { signingConfig = signing; isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].kotlin.srcDir("../shared/kotlin")          // the screens and the maths, also compiled by :desktop
    androidResources { noCompress += "db" }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    // the newest compose (1.13) wants compileSdk 37.1; 37.0 is what is installed, so these are the versions already in the Gradle cache
    implementation("androidx.compose.ui:ui:1.12.1")
    implementation("androidx.compose.foundation:foundation:1.12.1")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.tukaani:xz:1.10")          // LZMA2 for backups, the same compression 7-Zip uses
}
