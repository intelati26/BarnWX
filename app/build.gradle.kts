import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Worked out from the name, so that every release is above the last: 0.1.0 is 100,990 and a hotfix 0.1.0.1 is 100,991. Updates.code does the same sum.
fun codeOf(name: String) = name.split('.').map { it.toInt() }.let { n -> (n[0] * 1_000_000 + n[1] * 10_000 + n[2] * 100 + 99) * 10 + n.getOrElse(3) { 0 } }

android {
    namespace = "app.barnwx"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.barnwx"
        minSdk = 26
        targetSdk = 36
        versionName = "0.1.0"
        versionCode = codeOf(versionName!!)
        manifestPlaceholders["appName"] = "BarnWX"
        // the alpha is a separate app beside the released one, so neither replaces the other; its build number is the workflow's run number above 1,000
        System.getenv("ALPHA_BUILD")?.toIntOrNull()?.let {
            applicationIdSuffix = ".alpha"; versionCode = 1000 + it; versionNameSuffix = "-next"; manifestPlaceholders["appName"] = "BarnWX alpha"
        }
        // the test build can be of any branch (test-apk.yml), so it is a third app and never in the way of the other two
        System.getenv("TEST_BUILD")?.toIntOrNull()?.let {
            applicationIdSuffix = ".test"; versionCode = 1000 + it; versionNameSuffix = "-test"; manifestPlaceholders["appName"] = "BarnWX test"
        }
    }
    buildFeatures { compose = true }
    // An update installs over the app only when it is signed with the same key, so that key lives outside the repo (see README).
    // Without it the build falls back to this computer's debug key.
    val keys = file(System.getenv("BARNWX_SIGNING") ?: "${System.getProperty("user.home")}/.barnwx/signing.properties")
    val ci = System.getenv("RELEASE_KEYSTORE")?.let(::file)?.takeIf { it.exists() }          // GitHub: the release workflow restores it from its secrets
    if (ci != null) signingConfigs.create("barnwx") {
        storeFile = ci; keyAlias = "barnwx"
        storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD"); keyPassword = storePassword
    } else if (keys.exists()) signingConfigs.create("barnwx") {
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
    sourceSets["main"].resources.srcDir("../shared/resources")
    sourceSets["main"].kotlin.srcDir("../shared/kotlin")          // the screens and the maths, also compiled by :desktop
    // -Ppublic: for other people, without the packaged readings of this computer's station
    if (providers.gradleProperty("public").isPresent) sourceSets["main"].assets.setSrcDirs(emptyList<String>())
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
