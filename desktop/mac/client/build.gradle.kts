import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// macOS entry point and installer of the desktop client (shared/desktop-client; phase 2, train A,
// specs/desktop-client.md). Apple silicon only. No server code, no FFmpeg.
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

// The engine's video layer (Apple frameworks only), built into the app's macOS resources.
val videoLayer = tasks.register<Exec>("buildVideoLayer") {
    description = "Builds the macOS video layer (libjaivideolayer.dylib) into the app's resources."
    val source = rootProject.file("ks-utility/kotlin/playback-engine/native/JaiVideoLayer.m")
    val out = layout.buildDirectory.file("vlc-resources/macos/libjaivideolayer.dylib").get().asFile
    onlyIf { System.getProperty("os.name").startsWith("Mac") }
    inputs.file(source)
    outputs.file(out)
    doFirst { out.parentFile.mkdirs() }
    commandLine(
        "xcrun", "clang", "-fobjc-arc", "-O2", "-Wall", "-dynamiclib", "-arch", "arm64", "-mmacosx-version-min=11.0",
        "-framework", "AppKit", "-framework", "AVFoundation", "-framework", "AVKit", "-framework", "CoreMedia",
        "-framework", "CoreVideo", "-framework", "QuartzCore", "-o", out.path, source.path,
    )
    mustRunAfter(tasks.matching { it.name == "bundleVlc" })
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(videoLayer) }
// Compose's app image task does not notice changed resources by itself.
tasks.matching { it.name == "createDistributable" || it.name == "createReleaseDistributable" }
    .configureEach { inputs.files(videoLayer.map { it.outputs.files }) }

// jpackage needs MAJOR >= 1; untagged development builds package as 1.0.0.
val versionName = (rootProject.extra["appVersionName.mac"] as String).substringBefore('-')
val installerVersion = versionName.takeIf { (it.substringBefore('.').toIntOrNull() ?: 0) >= 1 } ?: "1.0.0"

// The DEV variant (specs/dev-variant.md): its own name, identity and icon.
val dev = rootProject.extra["ksDev"] as Boolean

compose.desktop {
    application {
        mainClass = "com.ks.streamflix.client.mac.MainKt"
        jvmArgs += listOf("-Dstreamflix.version=${rootProject.extra["appReportedVersion.mac"]}", "-Dstreamflix.variant=${if (dev) "dev" else "prod"}", "-Dapple.awt.application.appearance=system")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = if (dev) "KS StreamFlix DEV" else "KS StreamFlix"
            packageVersion = installerVersion
            description = "KS StreamFlix, the player for your KS StreamFlix server"
            vendor = "KS-Suite"
            modules(*desktopModules.toTypedArray())
            // libVLC (common/vlc) and the video layer (macos/).
            appResourcesRootDir.set(layout.buildDirectory.dir("vlc-resources"))
            macOS {
                bundleID = if (dev) "com.ks.streamflix.client.dev" else "com.ks.streamflix.client"
                appCategory = "public.app-category.video"
                iconFile.set(project.file(if (dev) "packaging/icon-dev.icns" else "packaging/icon.icns"))
            }
        }
        // As the server app: no shrinking (libVLC is called through JNA by name).
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

// Apple silicon only: no Intel code in the app.
apply(from = rootProject.file("gradle/apple-silicon-only.gradle.kts"))
