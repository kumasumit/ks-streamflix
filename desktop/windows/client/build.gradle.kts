import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Windows entry point and installer of the desktop client (shared/desktop-client; phase 2, train A,
// specs/desktop-client.md). No server code, no FFmpeg.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin { jvmToolchain(17) }

val desktopModules = listOf("java.desktop", "java.instrument", "java.management", "java.naming", "java.prefs", "java.sql", "java.xml", "jdk.unsupported", "jdk.crypto.ec")

configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    exclude(group = "org.jetbrains.compose.material", module = "material")
    exclude(group = "org.jetbrains.compose.material", module = "material-desktop")
}

dependencies {
    implementation(project(":shared:desktop-client"))
    implementation(compose.desktop.currentOs)
}

// libVLC and its LGPL plugins go into the installer (build/vlc-resources), as the playback engine
// provides them.
apply(from = rootProject.file("ks-utility/kotlin/playback-engine/bundled-vlc.gradle.kts"))

// The MSI version needs MAJOR >= 1; untagged development builds package as 1.0.0.
val versionName = (rootProject.extra["appVersionName.windows"] as String).substringBefore('-')
val installerVersion = versionName.takeIf { (it.substringBefore('.').toIntOrNull() ?: 0) >= 1 } ?: "1.0.0"

// The DEV variant (specs/dev-variant.md): its own name, identity and icon.
val dev = rootProject.extra["ksDev"] as Boolean

compose.desktop {
    application {
        mainClass = "com.ks.streamflix.client.windows.MainKt"
        jvmArgs += listOf("-Dstreamflix.version=${rootProject.extra["appReportedVersion.windows"]}", "-Dstreamflix.variant=${if (dev) "dev" else "prod"}")
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = if (dev) "KS StreamFlix DEV" else "KS StreamFlix"
            packageVersion = installerVersion
            description = "KS StreamFlix, the player for your KS StreamFlix server"
            vendor = "KS-Suite"
            modules(*desktopModules.toTypedArray())
            // libVLC (common/vlc).
            appResourcesRootDir.set(layout.buildDirectory.dir("vlc-resources"))
            windows {
                menu = true
                menuGroup = "KS-Suite"
                shortcut = true
                dirChooser = true
                // Per user, like KS JaiPlayer: no administrator prompt (the client has no earlier release to upgrade).
                perUserInstall = true
                // Not the default folder: before its rename the server app was installed in "KS StreamFlix".
                installationPath = if (dev) "KS StreamFlix Client DEV" else "KS StreamFlix Client"
                iconFile.set(project.file(if (dev) "packaging/icon-dev.ico" else "packaging/icon.ico"))
                // Fixed for the life of the app (specs/desktop-client.md), never the server app's.
                upgradeUuid = if (dev) "a1f16e81-0819-4ae3-a57f-f4f4412830c6" else "f2e638d9-310f-4d68-9e12-61ee0dbb62e1"
            }
        }
        // As the server app: no shrinking (libVLC is called through JNA by name).
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

// The release check reads the app folder beside the installer (ks-utility's release-version), which
// packaging the installer alone does not write.
tasks.matching { it.name == "packageReleaseMsi" }.configureEach { dependsOn("createReleaseDistributable") }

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
tasks.matching { it.name == "packageReleaseMsi" || it.name == "packageMsi" }.configureEach { finalizedBy(allowDevUpgrade) }
