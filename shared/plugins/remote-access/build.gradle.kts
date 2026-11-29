// Plugin `remote-access` (phase 2, train D; specs/remote-listener.md): turns the remote listener on
// and off from the server computer. No dependency of its own.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(17) }

// The same exclusions as shared/server (see there).
configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath") }.configureEach {
    listOf("ktor-client-core", "ktor-client-core-jvm").forEach { exclude(group = "io.ktor", module = it) }
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
}

dependencies {
    implementation(project(":shared:server"))
    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":shared:server")))
    // What answers on the remote listener, and what must not, is checked against the real plugins.
    listOf("web", "users", "watch-state", "discovery", "subtitles", "media-info", "transcode", "playback-marks", "photos", "network-admin", "qr-pairing").forEach {
        testImplementation(project(":shared:plugins:$it"))
    }
    testImplementation(project(":shared:ffmpeg"))
    testImplementation(project(":shared:pairing"))
}

tasks.test {
    useJUnitPlatform()
}

// Language files, packed at lang/remote-access (the plugin's id) and checked.
val langTool = rootProject.file("ks-utility/typescript/tools/lang.mjs")
val langDir = layout.projectDirectory.dir("src/main/lang")
tasks.processResources { from(langDir) { into("lang/remote-access") } }
val checkLanguageFiles = tasks.register<Exec>("checkLanguageFiles") {
    description = "Checks the language files with the KS-Suite language-file check."
    inputs.dir(langDir)
    commandLine("node", langTool.path, "check", langDir.asFile.path, rootProject.file("shared/api/lang").path)
}
tasks.named("check") { dependsOn(checkLanguageFiles) }
