import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.io.File
import java.time.LocalDate

plugins {
    kotlin("jvm") version "2.3.20"
    kotlin("plugin.compose") version "2.3.20"
    kotlin("plugin.serialization") version "2.3.20"
    id("org.jetbrains.compose") version "1.10.0"
}

group = "com.kino.desktop"
version = "1.2.1"

fun resolveGitShortSha(): String = runCatching {
    val proc = ProcessBuilder("git", "rev-parse", "--short", "HEAD")
        .directory(rootProject.projectDir)
        .redirectErrorStream(true)
        .start()
    val out = proc.inputStream.bufferedReader().readText().trim()
    if (proc.waitFor() == 0 && out.matches(Regex("^[0-9a-fA-F]{6,12}$"))) out else "dev"
}.getOrDefault("dev")

val kinoGitSha = resolveGitShortSha()
val kinoBuildDate = LocalDate.now().toString()

// Keep build directory outside OneDrive to avoid file-lock and sync thrashing.
val externalBuildRoot = System.getenv("LOCALAPPDATA")
    ?.let { File(it, "kino-desktop-build") }
    ?: File(System.getProperty("java.io.tmpdir"), "kino-desktop-build")
layout.buildDirectory.set(externalBuildRoot)

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(compose.animation)
    implementation(compose.foundation)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    implementation("com.github.albfernandez:juniversalchardet:2.5.2")
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-windows:2.1.0-39")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

kotlin {
    jvmToolchain(21)
}

val generateBuildInfo by tasks.registering {
    val outDir = layout.buildDirectory.dir("generated/kino-build-info")
    outputs.dir(outDir)
    inputs.property("version", project.version.toString())
    inputs.property("gitSha", kinoGitSha)
    inputs.property("buildDate", kinoBuildDate)
    doLast {
        val f = outDir.get().file("kino-build-info.properties").asFile
        f.parentFile.mkdirs()
        f.writeText("version=${project.version}\ngitSha=$kinoGitSha\nbuildDate=$kinoBuildDate\n")
    }
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(generateBuildInfo)
    from(layout.buildDirectory.dir("generated/kino-build-info"))
}

tasks.withType<Test> {
    useJUnit()
}

compose.desktop {
    application {
        mainClass = "com.kino.desktop.MainKt"
        jvmArgs(
            "-Dsun.java2d.uiScale.enabled=true"
        )
        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "Kino"
            packageVersion = project.version.toString()
            description = "Kino — Offline Video Player"
            vendor = "Kino"
            copyright = "GPLv3"
            modules("java.base", "java.desktop", "java.sql", "java.naming", "java.logging", "java.net.http", "jdk.crypto.ec", "jdk.unsupported")
            windows {
                iconFile.set(project.file("src/main/resources/icons/kino.ico"))
                menuGroup = "Kino"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "b9e24c6f-5c9b-4e82-9a3e-7f61c2c8e144"
            }
        }
    }
}
