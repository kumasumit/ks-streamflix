// Plugin `photos`: the pictures of a photo library, upright, as its items' images; the timeline and
// albums, in its own database.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
}

kotlin { jvmToolchain(17) }

// The same exclusions as shared/server (see there).
configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath") }.configureEach {
    listOf("ktor-client-core", "ktor-client-core-jvm").forEach { exclude(group = "io.ktor", module = it) }
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
}

dependencies {
    implementation(project(":shared:server"))
    implementation(project(":shared:ffmpeg"))
    implementation(libs.sqldelight.sqlite.driver)
    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":shared:server")))
    testImplementation(project(":shared:plugins:users"))
}

tasks.test { useJUnitPlatform() }

sqldelight {
    databases {
        create("PhotosDb") {
            packageName.set("com.ks.streamflix.plugins.photos")
            schemaOutputDirectory.set(file("src/main/sqldelight/databases"))
            verifyMigrations.set(true)
        }
    }
}

// Language files, packed at lang/photos (the plugin's id) and checked like the core's.
val langTool = rootProject.file("ks-utility/typescript/tools/lang.mjs")
val langDir = layout.projectDirectory.dir("src/main/lang")
tasks.processResources { from(langDir) { into("lang/photos") } }
val checkLanguageFiles = tasks.register<Exec>("checkLanguageFiles") {
    description = "Checks the language files with the KS-Suite language-file check."
    inputs.dir(langDir)
    commandLine("node", langTool.path, "check", langDir.asFile.path, rootProject.file("shared/api/lang").path)
}
tasks.named("check") { dependsOn(checkLanguageFiles) }
