// Plugin `browser-remote` (phase 2, train D; specs/browser-remote.md): browsing and playing in a
// browser outside the home, with a publicly trusted certificate from an ACME authority. The only
// module with the ACME library; it exists only when train D is on (settings.gradle.kts).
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
    // The watch page's player.
    implementation(project(":shared:plugins:web"))
    // The listener that answers the certificate authority's check.
    implementation(libs.ktor.server.netty)
    implementation(libs.acme4j.client) {
        // The server's own Bouncy Castle (the catalog's version) is used.
        exclude(group = "org.bouncycastle")
    }
    implementation(libs.bouncycastle.pkix)
    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":shared:server")))
    testImplementation(testFixtures(project(":shared:secrets")))
    // What answers on the browser listener, and what must not, is checked against the real plugins.
    listOf("users", "watch-state", "subtitles", "transcode", "photos", "network-admin", "qr-pairing", "remote-access").forEach {
        testImplementation(project(":shared:plugins:$it"))
    }
    testImplementation(project(":shared:ffmpeg"))
    testImplementation(testFixtures(project(":shared:ffmpeg")))
}

tasks.test {
    useJUnitPlatform()
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// Language files, packed at lang/browser-remote (the plugin's id) and checked.
val langTool = rootProject.file("ks-utility/typescript/tools/lang.mjs")
val langDir = layout.projectDirectory.dir("src/main/lang")
tasks.processResources { from(langDir) { into("lang/browser-remote") } }
val checkLanguageFiles = tasks.register<Exec>("checkLanguageFiles") {
    description = "Checks the language files with the KS-Suite language-file check."
    inputs.dir(langDir)
    commandLine("node", langTool.path, "check", langDir.asFile.path, rootProject.file("shared/api/lang").path)
}
tasks.named("check") { dependsOn(checkLanguageFiles) }
