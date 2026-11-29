import com.ks.streamflix.packaging.WithoutIntelLibraries
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// macOS entry point: the server with its window (shared/desktop). The installer comes in stage 6.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin { jvmToolchain(17) }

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
    implementation(project(":shared:plugins:playback-marks"))
    implementation(project(":shared:plugins:tmdb"))
    implementation(project(":shared:plugins:media-info"))
    implementation(project(":shared:plugins:subtitles"))
    implementation(project(":shared:plugins:transcode"))
    implementation(project(":shared:plugins:users"))
    implementation(project(":shared:plugins:folder-watch"))
    runtimeOnly(libs.slf4j.simple)
    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":shared:ffmpeg")))
}

tasks.test { useJUnitPlatform() }

// FFmpeg (LGPL), built from its source and bundled in the app (gradle/bundled-ffmpeg.gradle.kts).
apply(from = rootProject.file("gradle/bundled-ffmpeg.gradle.kts"))

// jpackage needs MAJOR >= 1; untagged development builds package as 1.0.0.
val versionName = (rootProject.extra["appVersionName.mac"] as String).substringBefore('-')
val installerVersion = versionName.takeIf { (it.substringBefore('.').toIntOrNull() ?: 0) >= 1 } ?: "1.0.0"

// The DEV variant (specs/dev-variant.md): its own name, identity and icon.
val dev = rootProject.extra["ksDev"] as Boolean

compose.desktop {
    application {
        mainClass = "com.ks.streamflix.mac.MainKt"
        jvmArgs += listOf("-Dstreamflix.version=${rootProject.extra["appReportedVersion.mac"]}", "-Dstreamflix.variant=${if (dev) "dev" else "prod"}", "-Dapple.awt.application.appearance=system")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = if (dev) "KS StreamFlix DEV" else "KS StreamFlix"
            packageVersion = installerVersion
            description = "KS StreamFlix, a home media server"
            vendor = "KS-Suite"
            // The Java modules the server and its window use (checked with suggestRuntimeModules).
            modules(*desktopModules.toTypedArray())
            // build/ffmpeg-resources/<os>/ffmpeg: ffmpeg, ffprobe and their libraries.
            appResourcesRootDir.set(layout.buildDirectory.dir("ffmpeg-resources"))
            macOS {
                bundleID = if (dev) "com.ks.streamflix.dev" else "com.ks.streamflix"
                appCategory = "public.app-category.video"
                iconFile.set(project.file(if (dev) "packaging/icon-dev.icns" else "packaging/icon.icns"))
                // What macOS shows when it asks to let the server open a media folder.
                infoPlist {
                    extraKeysRawXml = listOf("Desktop", "Documents", "Downloads", "RemovableVolumes", "NetworkVolumes").joinToString("\n") {
                        val key = if (it.endsWith("Volumes")) "NS${it}UsageDescription" else "NS${it}FolderUsageDescription"
                        "<key>$key</key><string>StreamFlix needs this to scan and play the media folders you add as libraries.</string>"
                    }
                }
            }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

// ---- Apple silicon only ----------------------------------------------------------------------
// Intel code is removed from the jars the app is packaged from (buildSrc), and the finished app is
// checked; the .dmg is made only when it holds none.
val withoutIntel = Attribute.of("com.ks.streamflix.appleSiliconOnly", Boolean::class.javaObjectType)
val artifactType = Attribute.of("artifactType", String::class.java)
dependencies {
    attributesSchema { attribute(withoutIntel) }
    artifactTypes.maybeCreate("jar").attributes.attribute(withoutIntel, false)
    registerTransform(WithoutIntelLibraries::class.java) {
        from.attribute(withoutIntel, false).attribute(artifactType, "jar")
        to.attribute(withoutIntel, true).attribute(artifactType, "jar")
    }
}
configurations.matching { it.name == "runtimeClasspath" }.configureEach { attributes.attribute(withoutIntel, true) }

// The finished app, jars included, must hold no Intel code; the .dmg is made only when it does not.
for (type in listOf("", "Release")) {
    val appDir = layout.buildDirectory.dir(if (type == "") "compose/binaries/main/app" else "compose/binaries/main-release/app").get().asFile
    val check = tasks.register("checkAppleSiliconOnly$type") {
        description = "Fails if the ${type.ifEmpty { "debug" }} macOS app contains Intel code."
        dependsOn("create${type}Distributable")
        doLast {
            val files = appDir.walkTopDown().filter { it.isFile }.toList()
            check(files.isNotEmpty()) { "no app to check in $appDir" }
            val found = files.flatMap { file -> WithoutIntelLibraries.intelCodeIn(file).map { "${file.relativeTo(appDir).path} $it" } }
            check(found.isEmpty()) { "Intel code in the macOS app:\n" + found.joinToString("\n") }
            logger.lifecycle("Apple silicon only: ${files.size} files checked in ${appDir.name}")
        }
    }
    tasks.matching { it.name == "package${type}Dmg" || it.name == "package${type}DistributionForCurrentOS" }.configureEach { dependsOn(check) }
}
