// Plugin `documents` (specs/plan-homehub.md, section 2): a Documents library's names and contents
// searchable, and a first-page or text thumbnail for each document, in its own database.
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
    // Brings ks-utility's file-engine (text extraction, PDF page 1) as its API.
    implementation(project(":shared:server"))
    implementation(libs.sqldelight.sqlite.driver)
    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":shared:server")))
    testImplementation(project(":shared:plugins:users"))
}

tasks.test { useJUnitPlatform() }

sqldelight {
    databases {
        create("DocumentsDb") {
            packageName.set("com.ks.streamflix.plugins.documents")
            schemaOutputDirectory.set(file("src/main/sqldelight/databases"))
            verifyMigrations.set(true)
        }
    }
}
