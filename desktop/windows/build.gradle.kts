import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Windows entry point: the server with its window (shared/desktop). The installer comes in stage 6.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin { jvmToolchain(17) }

// Browser remote access (specs/browser-remote.md) exists only when phase 2 train D is on: without
// it this app compiles an empty list and carries no ACME library.
val browserRemote = findProject(":shared:plugins:browser-remote") != null
sourceSets.main { kotlin.srcDir(rootProject.file("shared/browser-remote-wiring/" + if (browserRemote) "on" else "off")) }

val desktopModules = listOf("java.desktop", "java.instrument", "java.management", "java.net.http", "java.prefs", "java.sql", "java.xml", "jdk.unsupported", "jdk.crypto.ec")

// The same exclusions as shared/server (see there).
configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath") }.configureEach {
    listOf("ktor-client-core", "ktor-client-core-jvm").forEach { exclude(group = "io.ktor", module = it) }
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    // Compose Desktop brings Material 2; the apps use Material 3 only.
    exclude(group = "org.jetbrains.compose.material", module = "material")
    exclude(group = "org.jetbrains.compose.material", module = "material-desktop")
}

dependencies {
    implementation(project(":shared:desktop"))
    implementation(compose.desktop.currentOs)
    // The plugins this app includes (specs/media-server-plan.md); each one left out is left out of the app.
    implementation(project(":shared:plugins:web"))
    implementation(project(":shared:plugins:watch-state"))
    implementation(project(":shared:plugins:discovery"))
    implementation(project(":shared:plugins:local-metadata"))
    implementation(project(":shared:plugins:frame-posters"))
    implementation(project(":shared:plugins:photos"))
    implementation(project(":shared:plugins:songs"))
    implementation(project(":shared:plugins:documents"))
    implementation(project(":shared:plugins:playback-marks"))
    implementation(project(":shared:plugins:tmdb"))
    implementation(project(":shared:plugins:media-info"))
    implementation(project(":shared:plugins:subtitles"))
    implementation(project(":shared:plugins:transcode"))
    implementation(project(":shared:plugins:users"))
    implementation(project(":shared:plugins:qr-pairing"))
    implementation(project(":shared:plugins:network-admin"))
    implementation(project(":shared:plugins:backup"))
    implementation(project(":shared:plugins:remote-access"))
    implementation(project(":shared:plugins:folder-watch"))
    if (browserRemote) implementation(project(":shared:plugins:browser-remote"))
    runtimeOnly(libs.slf4j.simple)
    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":shared:ffmpeg")))
    testImplementation(testFixtures(project(":shared:server")))
}

tasks.test { useJUnitPlatform() }

// The firewall plugin's language files, packed at lang/windows-firewall (its id) and checked.
val langTool = rootProject.file("ks-utility/typescript/tools/lang.mjs")
val langDir = layout.projectDirectory.dir("src/main/lang")
tasks.processResources { from(langDir) { into("lang/windows-firewall") } }
val checkLanguageFiles = tasks.register<Exec>("checkLanguageFiles") {
    description = "Checks the language files with the KS-Suite language-file check."
    inputs.dir(langDir)
    commandLine("node", langTool.path, "check", langDir.asFile.path, rootProject.file("shared/api/lang").path)
}
tasks.named("check") { dependsOn(checkLanguageFiles) }

// FFmpeg (LGPL), built from its source and bundled in the app (gradle/bundled-ffmpeg.gradle.kts).
apply(from = rootProject.file("gradle/bundled-ffmpeg.gradle.kts"))

// The MSI version needs MAJOR >= 1; untagged development builds package as 1.0.0.
val versionName = (rootProject.extra["appVersionName.windows"] as String).substringBefore('-')
val installerVersion = versionName.takeIf { (it.substringBefore('.').toIntOrNull() ?: 0) >= 1 } ?: "1.0.0"

// The DEV variant (specs/dev-variant.md): its own name, identity and icon.
val dev = rootProject.extra["ksDev"] as Boolean

compose.desktop {
    application {
        mainClass = "com.ks.streamflix.windows.MainKt"
        jvmArgs += listOf("-Dstreamflix.version=${rootProject.extra["appReportedVersion.windows"]}", "-Dstreamflix.variant=${if (dev) "dev" else "prod"}")
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            // With the desktop client a separate app (phase 2, train A) this one is the server; its identity stays.
            val product = if (rootProject.extra["ksTrainA"] as Boolean) "KS StreamFlix Server" else "KS StreamFlix"
            packageName = if (dev) "$product DEV" else product
            packageVersion = installerVersion
            description = "KS StreamFlix, a home media server"
            vendor = "KS-Suite"
            // The Java modules the server and its window use (checked with suggestRuntimeModules).
            modules(*desktopModules.toTypedArray())
            // build/ffmpeg-resources/<os>/ffmpeg: ffmpeg, ffprobe and their libraries.
            appResourcesRootDir.set(layout.buildDirectory.dir("ffmpeg-resources"))
            windows {
                menu = true
                menuGroup = "KS-Suite"
                shortcut = true
                dirChooser = true
                iconFile.set(project.file(if (dev) "packaging/icon-dev.ico" else "packaging/icon.ico"))
                // Fixed for the life of the app, so new versions upgrade the installed one. DEV has its
                // own, so installing or removing it never touches the production app.
                upgradeUuid = if (dev) "2f9c6a14-8d3b-4c71-a5e2-94b07d1c3e68" else "b7e3c2d1-5a64-4f0e-9d8b-3c2a1f6e4b57"
            }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

// The release check reads the app folder beside the installer (ks-utility's release-version), which
// packaging the installer alone does not write.
tasks.matching { it.name == "packageReleaseMsi" }.configureEach { dependsOn("createReleaseDistributable") }

// The installer opens the server's ports to the local network on every network profile (SF-033, specs/windows-firewall.md):
// jpackage has no firewall step, so the finished .msi gets its rows from scripts/msi-firewall.ps1, then is checked. Windows only.
val addFirewallRules = tasks.register<Exec>("addFirewallRulesToMsi") {
    description = "Adds the inbound firewall rules (TCP and UDP, all profiles, LocalSubnet) to the .msi and checks them."
    onlyIf { org.gradle.internal.os.OperatingSystem.current().isWindows }
    val script = rootProject.file("scripts/msi-firewall.ps1").absolutePath
    val binaries = layout.buildDirectory.dir("compose/binaries")
    commandLine("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command",
        "\$ErrorActionPreference='Stop'; Get-ChildItem -Recurse '${binaries.get().asFile}' -Filter *.msi | ForEach-Object { powershell -NoProfile -ExecutionPolicy Bypass -File '$script' -Msi \$_.FullName; if (\$LASTEXITCODE -ne 0) { exit 1 }; powershell -NoProfile -ExecutionPolicy Bypass -File '$script' -Msi \$_.FullName -Check; if (\$LASTEXITCODE -ne 0) { exit 1 } }")
}
// SF-039: DEV builds of one version install over each other (scripts/msi-dev-upgrade.ps1). Never for a production .msi.
val allowDevUpgrade = tasks.register<Exec>("allowDevUpgradeInMsi") {
    description = "DEV .msi: a build of the same version replaces the older one, instead of error 1638."
    val devBuild = dev   // a plain value: the task must not hold a reference to the script (configuration cache)
    onlyIf { devBuild && org.gradle.internal.os.OperatingSystem.current().isWindows }
    val script = rootProject.file("scripts/msi-dev-upgrade.ps1").absolutePath
    val binaries = layout.buildDirectory.dir("compose/binaries")
    commandLine("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command",
        "\$ErrorActionPreference='Stop'; Get-ChildItem -Recurse '${binaries.get().asFile}' -Filter *.msi | ForEach-Object { powershell -NoProfile -ExecutionPolicy Bypass -File '$script' -Msi \$_.FullName; if (\$LASTEXITCODE -ne 0) { exit 1 }; powershell -NoProfile -ExecutionPolicy Bypass -File '$script' -Msi \$_.FullName -Check; if (\$LASTEXITCODE -ne 0) { exit 1 } }")
}
tasks.matching { it.name == "packageReleaseMsi" || it.name == "packageMsi" }.configureEach { finalizedBy(addFirewallRules, allowDevUpgrade) }
// Both patch the same file: one after the other.
allowDevUpgrade.configure { mustRunAfter(addFirewallRules) }
