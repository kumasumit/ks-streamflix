// Apple silicon only, for the macOS apps (desktop/mac and desktop/mac/client):
// Intel code is removed from the jars the app is packaged from (buildSrc), and the finished app is
// checked; the .dmg is made only when it holds none.
import com.ks.streamflix.packaging.WithoutIntelLibraries

val withoutIntel = Attribute.of("com.ks.streamflix.appleSiliconOnly", Boolean::class.javaObjectType)
val artifactType = Attribute.of("artifactType", String::class.java)
dependencies.apply {
    attributesSchema.attribute(withoutIntel)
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
