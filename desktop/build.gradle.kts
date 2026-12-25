plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    sourceSets["main"].kotlin.srcDir("../shared/kotlin")
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
    implementation("org.xerial:sqlite-jdbc:3.55.0.0")
    implementation("org.tukaani:xz:1.10")
}

compose.desktop.application {
    mainClass = "app.barnwx.MainKt"
    jvmArgs("-Dbarnwx.seed=${rootProject.file("app/src/main/assets/seed.db")}")      // where prep_db.py writes; BARNWX_SEED overrides it
}
