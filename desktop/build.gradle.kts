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

// The database driver brings its library for 20 kinds of computer, 12 MB in all; a package runs on one kind, so only this computer's goes in.
val driver by configurations.creating
val slimDriver by tasks.registering(Jar::class) {
    val os = System.getProperty("os.name"); val here = if (os.startsWith("Windows")) "Windows" else if (os.startsWith("Mac")) "Mac" else "Linux"
    val chip = if (System.getProperty("os.arch") in listOf("aarch64", "arm64")) "aarch64" else "x86_64"
    archiveBaseName = "sqlite-jdbc-$here-$chip"; destinationDirectory = layout.buildDirectory.dir("driver")
    from({ driver.map(::zipTree) }) { eachFile { if (path.startsWith("org/sqlite/native/") && !path.startsWith("org/sqlite/native/$here/$chip/")) exclude() }; includeEmptyDirs = false }
    manifest { attributes("Multi-Release" to "true") }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
    driver("org.xerial:sqlite-jdbc:3.55.0.0") { isTransitive = false }; implementation(files(slimDriver))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")          // the window's thread as the main one; Android brings its own
    implementation("org.tukaani:xz:1.10")
    testImplementation(kotlin("test"))
}

// The tests' own temporary files go in one folder, emptied before and after every run: left in the system's, they once filled it.
val testTemp = File(System.getProperty("java.io.tmpdir"), "barnwx-tests-" + rootDir.path.hashCode().toUInt())
tasks.test { doFirst { testTemp.deleteRecursively(); testTemp.mkdirs() }; systemProperty("java.io.tmpdir", testTemp.path) }
val clearTestTemp by tasks.registering { doLast { testTemp.deleteRecursively() } }
tasks.test { finalizedBy(clearTestTemp) }

tasks.test { useJUnitPlatform(); systemProperty("user.timezone", "America/Chicago"); testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }

// Only a copy built for a release or the alpha knows its version, and so looks for newer ones (see Updates). The name is the phone app's.
val version = Regex("versionName = \"([\\d.]+)\"").find(rootProject.file("app/build.gradle.kts").readText())!!.groupValues[1]
val alpha = System.getenv("ALPHA_BUILD")?.toIntOrNull(); val released = System.getenv("RELEASE_BUILD") == "yes"

compose.desktop.application {
    mainClass = "app.barnwx.MainKt"
    if (alpha != null) jvmArgs("-Dbarnwx.version=$version-next", "-Dbarnwx.alpha=${1000 + alpha}") else if (released) jvmArgs("-Dbarnwx.version=$version")
    nativeDistributions {
        packageName = "BarnWX"          // below: installers want a first number above 0, and Windows replaces a copy only with a higher one
        packageVersion = version.split('.').map { it.toInt() }.let { n -> if (alpha != null) "1.0.${1000 + alpha}" else "${n[0] + 1}.${n[1]}.${n[2] * 10 + n.getOrElse(3) { 0 }}" }
        description = "Your Ambient Weather station's readings, graphs and records"; licenseFile.set(rootProject.file("LICENSE"))
        modules("java.sql", "java.naming", "jdk.unsupported")
        targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Exe)
        linux { iconFile.set(file("src/main/resources/icon.png")) }
        windows { iconFile.set(rootProject.file("art/icon.ico")); menu = true; shortcut = true; perUserInstall = true; upgradeUuid = "6f0c1a52-8d3b-4c57-9b1e-2a7d5e94c3f8" }
    }
    // leaves out the parts of the libraries that nothing uses; names and code stay as they are. What is looked up by name is kept in proguard.pro, and the packages are tried out: see SelfCheck.kt
    buildTypes.release.proguard { version.set("7.10.0"); isEnabled.set(true); optimize.set(false); obfuscate.set(false); configurationFiles.from(file("proguard.pro")) }
}

// only when run from here: where prep_db.py writes. A packaged copy starts empty and must not carry this computer's paths. BARNWX_SEED overrides it.
tasks.withType<JavaExec>().configureEach { systemProperty("barnwx.seed", rootProject.file("app/src/main/assets/seed.db").path) }
