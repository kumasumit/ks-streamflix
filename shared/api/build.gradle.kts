// The API's wire models (/api/v1), shared by the server and every app. Kotlin Multiplatform: JVM
// (server, desktop) and Android.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kmp.library)
}

// Phase 2's build flags (specs/plan-phase2.md): `-Pstreamflix.trains=A,B` or gradle.properties.
abstract class TrainFlags : DefaultTask() {
    @get:Input abstract val trains: Property<String>
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction fun write() {
        val on = trains.get().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()
        require(on.all { it in listOf("A", "B", "C", "D", "E") }) { "streamflix.trains takes A to E, not $on" }
        val lines = listOf("A", "B", "C", "D", "E").joinToString("\n") { "    const val $it: Boolean = ${it in on}" }
        val file = out.get().file("com/ks/streamflix/api/Trains.kt").asFile.apply { parentFile.mkdirs() }
        file.writeText("package com.ks.streamflix.api\n\n/** Which phase 2 release trains this build switches on. Generated. */\nobject Trains {\n$lines\n}\n")
    }
}

val trainFlags = tasks.register<TrainFlags>("trainFlags") {
    trains.set(providers.gradleProperty("streamflix.trains").orElse(""))
    out.set(layout.buildDirectory.dir("generated/trains"))
}

kotlin {
    jvmToolchain(17)
    jvm()
    android {
        namespace = "com.ks.streamflix.api"
        compileSdk = libs.versions.androidCompileSdk.get().toInt()
        minSdk = libs.versions.androidMinSdk.get().toInt()
    }
    sourceSets {
        commonMain {
            kotlin.srcDir(trainFlags)
            dependencies { api(libs.kotlinx.serialization.json) }
        }
    }
}
