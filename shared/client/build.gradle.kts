import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The apps' shared code: the API client, state (ViewModel + StateFlow), the client plugin API and
// the Compose Multiplatform screens, used by macOS, Windows, Android and Google TV. Platform
// folders hold only entry points and packaging.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

// SF-034: automatic pairing exists only in a DEV build; production compiles an empty function (owner rule, 2026-12-06).
val devBuild = providers.gradleProperty("ksVariant").orNull == "dev"

kotlin {
    jvmToolchain(17)

    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    android {
        namespace = "com.ks.streamflix.client"
        compileSdk = libs.versions.androidCompileSdk.get().toInt()
        minSdk = libs.versions.androidMinSdk.get().toInt()
        androidResources { enable = true }
        // What the Android apps feed ks-utility’s player screen, tested on this machine.
        withHostTest {}
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        commonMain.get().kotlin.srcDir(if (devBuild) "src/devPairMain/kotlin" else "src/prodPairMain/kotlin")
        commonMain.dependencies {
            api(project(":shared:api"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.compose.resources)
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.kotlinx.coroutines.core)
            // ks-utility's theme choice (System, Light, Dark): the mode only, the colours are the app's.
            implementation(libs.ks.utility)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        // JVM code shared by desktop and Android: HTTP and discovery on java.net (no HTTP library).
        val jvmSharedMain = create("jvmSharedMain") {
            dependsOn(commonMain.get())
            // ks-utility's app-update rules (JVM only, so not in commonMain).
            dependencies {
                implementation(libs.ks.utility)
                implementation(libs.ks.file.engine)
            }
        }
        val desktopMain = getByName("desktopMain") {
            dependsOn(jvmSharedMain)
            dependencies {
                implementation(libs.kotlinx.coroutines.swing)
                // Credentials in the system's secure store (phase 2, train B).
                api(project(":shared:secrets"))
            }
        }
        getByName("androidHostTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
                // ks-utility’s checks of an app’s episode list and marks.
                implementation("com.ks:playback-ui-testkit")
            }
        }
        val desktopTest = getByName("desktopTest") {
            if (devBuild) kotlin.srcDir("src/devPairTest/kotlin")
            dependencies {
                // Size tests of the screens (specs/responsive-ui.md): Compose's own UI test, test code only.
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
                implementation(libs.kotlinx.coroutines.test)
                implementation(project.dependencies.testFixtures(project(":shared:secrets")))
                implementation(project(":shared:plugins:watch-state"))
                implementation(project(":shared:plugins:local-metadata"))
                implementation(project(":shared:plugins:subtitles"))
                implementation(project(":shared:plugins:transcode"))
                implementation(project(":shared:plugins:photos"))
                implementation(project(":shared:plugins:songs"))
                implementation(project(":shared:plugins:playback-marks"))
                implementation(project(":shared:plugins:users"))
                // A server moved to another computer (phase 2, train C).
                implementation(project(":shared:plugins:backup"))
                // Finding the server at home or away (phase 2, train D).
                implementation(project(":shared:plugins:remote-access"))
                // Pairing by QR code or link: the plugin and the device's side of the protocol.
                implementation(project(":shared:plugins:qr-pairing"))
                implementation(project(":shared:pairing"))
                implementation(project(":shared:ffmpeg"))
            }
        }
        androidMain.get().dependsOn(jvmSharedMain)
        // Code of the apps with their own player and PIN pairing: Android, Google TV and the desktop
        // client (shared/desktop-client compiles it too). The server app does not carry it.
        androidMain.get().kotlin.srcDir("src/playingMain/kotlin")
        androidMain.dependencies {
            // The player engine: KS JaiPlayer's playback module (specs/playback-engine.md).
            // It brings Media3, HLS for the server's remux and transcode streams (plugin `transcode`), and its FFmpeg decoder.
            implementation(libs.ks.playback.engine)
            // The player’s screen, shared with KS JaiPlayer.
            implementation(libs.ks.playback.ui)
            // Device pairing (J-PAKE), the same code as on the server.
            implementation(project(":shared:pairing"))
            implementation(libs.androidx.activity.compose)
            // The activity of both apps lives here; app updates use ks-utility's rules.
            implementation(libs.ks.utility)
            implementation(libs.kotlinx.coroutines.android)
            // PDFs in the Documents viewer: Android's own renderer (ks-utility's file-engine-android).
            implementation(libs.ks.file.engine.android)
        }
    }
}

dependencies {
    // The client is tested against the real server (TestServer).
    "desktopTestImplementation"(testFixtures(project(":shared:server")))
    // Decoding images on desktop needs Compose's native graphics for this OS (the apps have it already).
    "desktopTestImplementation"(compose.desktop.currentOs)
}

// Tests run the real server; it leaves out the same unused parts as the apps.
configurations.matching { it.name == "desktopTestRuntimeClasspath" || it.name == "desktopTestCompileClasspath" }.configureEach {
    listOf("ktor-client-core", "ktor-client-core-jvm").forEach { exclude(group = "io.ktor", module = it) }
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
}

// ---- Interface text: ks-utility language files → Compose resources ------------------------------
// The app's en.json / hi.json and ks-utility's shared catalogue become strings.xml escaped for
// Compose Multiplatform resources (`lang.mjs compose`), read on every platform. Needs Node 23.6+.
val langTool = rootProject.file("ks-utility/typescript/tools/lang.mjs")
val langDir = layout.projectDirectory.dir("src/commonMain/lang")
// The API's error texts, shared with the server.
val apiLangDir = rootProject.layout.projectDirectory.dir("shared/api/lang")
val sharedLangDir = rootProject.layout.projectDirectory.dir("ks-utility/lang/common")
val langResources = layout.buildDirectory.dir("generated/lang/composeResources")

val languageResources = tasks.register<Exec>("languageResources") {
    description = "Converts the language files into Compose string resources."
    inputs.dir(langDir)
    inputs.dir(apiLangDir)
    inputs.dir(sharedLangDir)
    outputs.dir(langResources)
    val out = langResources.get().asFile
    commandLine("node", langTool.path, "compose", langDir.asFile.path, apiLangDir.asFile.path, "--out", out.path)
}

val checkLanguageFiles = tasks.register<Exec>("checkLanguageFiles") {
    description = "Checks the language files with the KS-Suite language-file check."
    inputs.dir(langDir)
    inputs.dir(sharedLangDir)
    commandLine("node", langTool.path, "check", langDir.asFile.path, apiLangDir.asFile.path)
}

tasks.named("check") { dependsOn(checkLanguageFiles) }

// A failure on a CI runner says what it saw.
tasks.withType<Test>().configureEach {
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    systemProperty("streamflix.test.devBuild", devBuild.toString())
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.ks.streamflix.client.resources"
    generateResClass = always
    customDirectory(
        sourceSetName = "commonMain",
        directoryProvider = languageResources.map { langResources.get() },
    )
}
