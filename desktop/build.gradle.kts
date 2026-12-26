plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    sourceSets["main"].kotlin.srcDir("../shared/kotlin")
}
sourceSets["main"].resources.srcDir("../shared/resources")
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
    implementation("org.xerial:sqlite-jdbc:3.55.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")          // the window's thread as the main one; Android brings its own
    implementation("org.tukaani:xz:1.10")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform(); systemProperty("user.timezone", "America/Chicago"); testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }

compose.desktop.application {
    mainClass = "app.barnwx.MainKt"
    nativeDistributions {
        packageName = "BarnWX"; packageVersion = "1.0.0"          // installers want a first number above 0; the release's own number is in its name
        description = "Your Ambient Weather station's readings, graphs and records"; licenseFile.set(rootProject.file("LICENSE"))
        modules("java.sql", "java.naming", "jdk.unsupported")
        targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Exe)
        linux { iconFile.set(file("src/main/resources/icon.png")) }
        windows { iconFile.set(rootProject.file("art/icon.ico")); menu = true; shortcut = true; perUserInstall = true; upgradeUuid = "6f0c1a52-8d3b-4c57-9b1e-2a7d5e94c3f8" }
    }
    buildTypes.release.proguard { isEnabled.set(false) }          // it saves little here and can remove what the database driver looks up by name
}

// only when run from here: where prep_db.py writes. A packaged copy starts empty and must not carry this computer's paths. BARNWX_SEED overrides it.
tasks.withType<JavaExec>().configureEach { systemProperty("barnwx.seed", rootProject.file("app/src/main/assets/seed.db").path) }
