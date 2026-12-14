// Plugins are declared once here and applied in the modules that use them.
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// ---- SQLite's native libraries: only the ones for the OS an app is built for ---------------------
// sqlite-jdbc carries its native library for every OS (about 11 MB). An artifact transform copies
// the jar without the others for the macOS and Windows apps (and for measuring their size).
abstract class KeepSqliteNatives : TransformAction<KeepSqliteNatives.Params> {
    interface Params : TransformParameters {
        @get:Input val keep: ListProperty<String>
    }

    @get:InputArtifact abstract val input: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val file = input.get().asFile
        if (!file.name.startsWith("sqlite-jdbc")) {
            outputs.file(input)
            return
        }
        val keep = parameters.keep.get().map { "org/sqlite/native/$it/" }
        val out = outputs.file(file.nameWithoutExtension + "-" + parameters.keep.get().joinToString("-") { it.replace('/', '_') } + ".jar")
        java.util.zip.ZipFile(file).use { zip ->
            java.util.zip.ZipOutputStream(out.outputStream()).use { zos ->
                zip.entries().asSequence()
                    .filter { e -> !e.name.startsWith("org/sqlite/native/") || keep.any { e.name.startsWith(it) || it.startsWith(e.name) } }
                    .forEach { e ->
                        zos.putNextEntry(java.util.zip.ZipEntry(e.name))
                        if (!e.isDirectory) zip.getInputStream(e).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
            }
        }
    }
}

val sqliteTrimmed: Attribute<Boolean> = Attribute.of("ks.sqliteTrimmed", Boolean::class.javaObjectType)

/** Resolves [configuration] of [project] with SQLite's natives for [keep] (`Mac/aarch64`) only. */
fun trimSqlite(project: Project, configuration: String, keep: List<String>) = with(project) {
    dependencies.attributesSchema { attribute(sqliteTrimmed) }
    dependencies.artifactTypes.maybeCreate("jar").attributes.attribute(sqliteTrimmed, false)
    dependencies.registerTransform(KeepSqliteNatives::class) {
        from.attribute(sqliteTrimmed, false).attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
        to.attribute(sqliteTrimmed, true).attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
        parameters.keep.set(keep)
    }
    configurations.matching { it.name == configuration }.configureEach { attributes.attribute(sqliteTrimmed, true) }
}
val macNatives = listOf("Mac/aarch64", "Mac/x86_64")
val windowsNatives = listOf("Windows/x86_64", "Windows/aarch64")
project(":desktop:mac") { pluginManager.withPlugin("org.jetbrains.kotlin.jvm") { trimSqlite(this@project, "runtimeClasspath", macNatives) } }
project(":desktop:windows") { pluginManager.withPlugin("org.jetbrains.kotlin.jvm") { trimSqlite(this@project, "runtimeClasspath", windowsNatives) } }

// ---- The two Android apps: phone (mobile/android) and Google TV (tv/google-tv) ---------------------
// Separate APKs and AABs with the same package name, version and keystore, so each updates over
// itself. Google Play needs a different versionCode for every bundle of one app: the TV app adds
// TV_CODE_OFFSET, which also stops the phone build being installed over the TV build.
val TV_CODE_OFFSET = 1_000_000_000

// ---- DEV and production side by side (specs/dev-variant.md) ----------------------------------------
// -PksVariant=dev (the release workflow's manual run) builds the DEV variant, which installs next to
// the production app and shares nothing with it; -PksDevVersion=X.Y.Z-dev+<commit> is its version.
val devVariant = providers.gradleProperty("ksVariant").orNull == "dev"
extra["ksDev"] = devVariant

// Phase 2, train A (the same property as :shared:api's generated Trains).
extra["ksTrainA"] = providers.gradleProperty("streamflix.trains").orElse("").get().split(',').any { it.trim().equals("A", ignoreCase = true) }

// Phase 2, train A: the desktop client exists (settings.gradle.kts).
val desktopClient = findProject(":shared:desktop-client") != null

subprojects {
    plugins.withId("com.android.application") {
        val tv = path == ":tv:google-tv"
        val keystoreProperties = java.util.Properties().apply {
            val file = rootProject.file("keystore.properties")
            if (file.exists()) file.inputStream().use(::load)
        }
        // Blank counts as missing: GitHub Actions passes an unset secret as an empty string.
        fun signingValue(env: String, key: String): String? =
            providers.environmentVariable(env).orNull?.takeIf { it.isNotBlank() }
                ?: keystoreProperties.getProperty(key)?.takeIf { it.isNotBlank() }
        val catalog = rootProject.extensions.getByType<VersionCatalogsExtension>().named("libs")
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            compileSdk = catalog.findVersion("androidCompileSdk").get().requiredVersion.toInt()
            // JaiPlayer's playback module carries FFmpeg's native decoder; this NDK strips it.
            ndkVersion = catalog.findVersion("androidNdk").get().requiredVersion
            defaultConfig {
                applicationId = "com.ks.streamflix"
                minSdk = catalog.findVersion("androidMinSdk").get().requiredVersion.toInt()
                targetSdk = catalog.findVersion("androidTargetSdk").get().requiredVersion.toInt()
                versionCode = (rootProject.extra["appVersionCode"] as Int) + if (tv) TV_CODE_OFFSET else 0
                versionName = rootProject.extra["appReportedVersion.${if (tv) "google-tv" else "android"}"] as String
                if (devVariant) applicationIdSuffix = ".dev"
                // The input tests that run on the phone and the TV (shared/android-test): connectedAndroidTest, DEV build only.
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                // The pairing link's scheme (phase 2, train B; PairingLink.scheme in :shared:api).
                manifestPlaceholders["pairScheme"] = if (devVariant) "ksstreamflix-dev-pair" else "ksstreamflix-pair"
                manifestPlaceholders["appLabel"] = if (devVariant) "KS StreamFlix DEV" else "KS StreamFlix"
                manifestPlaceholders["tvBanner"] = if (devVariant) "@drawable/tv_banner_dev" else "@drawable/tv_banner"
                // The banner as a bitmap: Google TV does not draw a vector in its Watch Next row.
                manifestPlaceholders["tvWatchNextArt"] = if (devVariant) "@drawable/tv_watch_next_dev" else "@drawable/tv_watch_next"
            }
            // The DEV icon colours and TV banner; app resources win over :shared:client's.
            if (devVariant) sourceSets.getByName("main").res.srcDir(rootProject.file("shared/android-dev/res"))
            // The same input tests on the phone and the TV (the screens are the same code).
            sourceSets.getByName("androidTest").kotlin.srcDir(rootProject.file("shared/android-test/kotlin"))
            signingValue("SIGNING_STORE_FILE", "storeFile")?.let { storePath ->
                signingConfigs.create("release") {
                    storeFile = file(storePath)
                    storePassword = signingValue("SIGNING_STORE_PASSWORD", "storePassword")
                    keyAlias = signingValue("SIGNING_KEY_ALIAS", "keyAlias")
                    keyPassword = signingValue("SIGNING_KEY_PASSWORD", "keyPassword")
                }
            }
            buildTypes.getByName("release") {
                // R8 keeps each APK small.
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), rootProject.file("shared/client/proguard-rules.pro"))
                signingConfig = signingConfigs.findByName("release")
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            androidResources { localeFilters += listOf("en", "hi") }
            // file-engine's macOS PDF helper, archive-engine's RAR libraries for every desktop OS
            // (macOS, Linux and Windows, built on whichever machine runs the build) and the Windows
            // PDF script are unused on Android: left out of the APK (owner decision, 2026-12-14,
            // ks-utility specs/file-engine.md; checked by verifyNoDesktopNatives*).
            // issue: SF-081 (a Linux CI build put natives/linux-x64/… in the APK)
            packaging {
                resources {
                    excludes += "natives/**"
                    excludes += "com/ks/utility/file/pdf/ks-pdf-windows.ps1"
                }
            }
            // The only notification is the player's, tied to its media session (phase 2, train A),
            // which Android shows without POST_NOTIFICATIONS; lint cannot tell.
            lint { disable += "NotificationPermission" }
        }
        // Manifest entries of phase 2's train A (src/trainA) exist only in a build that switches it on.
        val trains = providers.gradleProperty("streamflix.trains").orElse("").get()
        if (trains.split(',').any { it.trim().equals("A", ignoreCase = true) }) {
            extensions.configure<com.android.build.api.variant.ApplicationAndroidComponentsExtension> {
                onVariants { it.sources.manifests.addStaticManifestFile("src/trainA/AndroidManifest.xml") }
            }
        }
        // QR pairing (train B, behind its own flag): the phone opens pairing links from its camera app
        // (src/qr). A TV pairs by PIN.
        val qr = providers.gradleProperty("streamflix.flags").orElse("").get().split(',').any { it.trim().equals("QR", ignoreCase = true) }
        if (!tv && qr && trains.split(',').any { it.trim().equals("B", ignoreCase = true) }) {
            extensions.configure<com.android.build.api.variant.ApplicationAndroidComponentsExtension> {
                onVariants { it.sources.manifests.addStaticManifestFile("src/qr/AndroidManifest.xml") }
            }
        }
        dependencies.add("implementation", project(":shared:client"))
        // Test code only: Compose's UI test on the device, and the test runner.
        listOf("androidx.compose.ui:ui-test-junit4:1.9.4", "androidx.test.ext:junit:1.3.0", "androidx.test:runner:1.7.0", "androidx.test.espresso:espresso-core:3.7.0", "org.jetbrains.compose.components:components-resources:1.12.2", "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2").forEach { dependencies.add("androidTestImplementation", it) }
        dependencies.add("debugImplementation", "androidx.compose.ui:ui-test-manifest:1.9.4")
    }
}

// ---- Versioning (never hardcoded) ----------------------------------------------------------------
// Each platform has its own version (specs/plan-per-platform.md): a tag <platform>-vX.Y.Z releases
// that platform, a plain vX.Y.Z every platform. Priority: -PversionName / -PversionCode (the release
// workflow passes them from the tag), then the higher of the platform's latest own tag and the latest
// plain tag, then a development fallback. The modules read appVersionName.<platform> and appVersionCode.
fun git(vararg args: String): String? = runCatching {
    val result = providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }
    if (result.result.get().exitValue == 0) result.standardOutput.asText.get().trim().ifEmpty { null } else null
}.getOrNull()

fun versionParts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
fun higherVersion(a: String, b: String): String {
    val x = versionParts(a)
    val y = versionParts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return if (d > 0) a else b
    }
    return a
}
val plainTagVersion: String? = git("describe", "--tags", "--abbrev=0", "--match", "v[0-9]*")?.removePrefix("v")

// A production build on a release tag takes its version from that tag only (v1.5.0, android-v1.5.0, …);
// -PversionName must agree with it. KS JaiPlayer 1.12.0 shipped calling itself 1.12.0-dev+<commit>
// and so never found its updates: a production version never contains "-dev".
val releaseTagVersion: String? = providers.environmentVariable("GITHUB_REF_TYPE").orNull?.takeIf { it == "tag" }
    ?.let { providers.environmentVariable("GITHUB_REF_NAME").orNull }
    ?.let { Regex("""(?:^|-)v(\d+\.\d+\.\d+)$""").find(it)?.groupValues?.get(1) }

/** Platforms: android, google-tv, mac, windows (the tag prefixes). */
fun appVersionNameOf(platform: String): String {
    val requested = providers.gradleProperty("versionName").orNull
    if (devVariant) return requested ?: fallbackVersionOf(platform)
    if (releaseTagVersion != null && requested != null && requested != releaseTagVersion) {
        throw GradleException("Production version $requested differs from the release tag's $releaseTagVersion.")
    }
    val version = releaseTagVersion ?: requested ?: fallbackVersionOf(platform)
    if (!Regex("""\d+\.\d+\.\d+""").matches(version) || version.contains("-dev")) {
        throw GradleException("A production build needs a release version X.Y.Z, not \"$version\" (a DEV version needs -PksVariant=dev).")
    }
    return version
}

fun fallbackVersionOf(platform: String): String =
    listOfNotNull(
            plainTagVersion,
            git("describe", "--tags", "--abbrev=0", "--match", "$platform-v[0-9]*")?.removePrefix("$platform-v"),
        ).reduceOrNull(::higherVersion)
        ?: "0.0.0" // A build from source: no version.

val appVersionCode: Int =
    providers.gradleProperty("versionCode").orNull?.toIntOrNull()
        ?: git("rev-list", "--count", "HEAD")?.toIntOrNull()
        ?: 1

// appVersionName.<platform> is X.Y.Z (the installers need it); appReportedVersion.<platform> is what
// the app calls itself: the DEV version in a DEV build.
for (platform in listOf("android", "google-tv", "mac", "windows")) {
    val version = appVersionNameOf(platform)
    extra["appVersionName.$platform"] = version
    extra["appReportedVersion.$platform"] =
        if (!devVariant) version
        else providers.gradleProperty("ksDevVersion").orNull?.takeIf { it.isNotBlank() } ?: "${version.substringBefore('-')}-dev"
}
extra["appVersionCode"] = appVersionCode

// ---- Release version check: before anything is published ------------------------------------------
// After a production build's release packaging (APK, AAB, .dmg, .msi), every built file is read for
// the version it reports; "-dev" or any other version than the build's own fails the build, so the
// release workflow stops before its publish job.
abstract class VerifyReleaseVersions : DefaultTask() {
    @get:InputFiles abstract val built: ConfigurableFileCollection
    @get:Input abstract val expected: Property<String>
    @get:Input @get:Optional abstract val aapt2: Property<String>

    @TaskAction
    fun verify() {
        val want = expected.get()
        // A build from source (CI without tags) has no release version: nothing to check, nothing is published.
        if (want == "0.0.0") { logger.lifecycle("A build from source (version 0.0.0): release versions not checked."); return }
        // The file each packaging task just wrote: the newest of each kind in each folder (older builds stay behind).
        val fresh = built.files.filter { it.isFile }.groupBy { it.parentFile to it.extension }.values.map { group -> group.maxBy { it.lastModified() } }
        val rows = fresh.sortedBy { it.name }.map { file -> file to reportedVersion(file) }
        if (rows.isEmpty()) throw GradleException("No release files to check.")
        rows.forEach { (file, version) -> logger.lifecycle("  ${version ?: "?"}  ${file.name}") }
        val wrong = rows.filter { (_, v) -> v == null || v.contains("-dev") || v != want }
        if (wrong.isNotEmpty()) throw GradleException("Release files that do not report $want: " + wrong.joinToString { "${it.first.name} (${it.second})" })
        logger.lifecycle("All ${rows.size} release files report $want.")
    }

    private fun reportedVersion(file: File): String? = when {
        file.name.endsWith(".apk") -> {
            val out = ProcessBuilder(aapt2.get(), "dump", "badging", file.path).redirectErrorStream(true).start().inputStream.bufferedReader().readText()
            Regex("""versionName='([^']*)'""").find(out)?.groupValues?.get(1)
        }
        // The bundle's manifest is a protocol buffer: its strings are plain UTF-8.
        file.name.endsWith(".aab") -> java.util.zip.ZipFile(file).use { zip ->
            val manifest = zip.getInputStream(zip.getEntry("base/manifest/AndroidManifest.xml")).readBytes().toString(Charsets.ISO_8859_1)
            Regex("""\d+\.\d+\.\d+(?:-dev[+\w.]*)?""").findAll(manifest).map { it.value }.firstOrNull { it == expected.get() || it.contains("-dev") }
        }
        file.name == "Info.plist" -> Regex("""<key>CFBundleShortVersionString</key>\s*<string>([^<]*)</string>""").find(file.readText())?.groupValues?.get(1)
        file.name.endsWith(".cfg") -> Regex("""-Dstreamflix\.version=(\S+)""").find(file.readText())?.groupValues?.get(1)
        else -> Regex("""(\d+\.\d+\.\d+[^-_ ]*?)\.(dmg|msi)$""").find(file.name)?.groupValues?.get(1)
    }
}

// ---- No desktop natives in the Android apps (ks-utility specs/file-engine.md, owner decision 3) -----
// After each APK is assembled, its entries are read: a macOS helper (natives/…) or the Windows PDF
// script fails the build, so the packaging exclude above can never silently stop working.
abstract class VerifyNoDesktopNatives : DefaultTask() {
    @get:InputFiles abstract val built: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        val apks = built.files.filter { it.isFile }
        if (apks.isEmpty()) throw GradleException("No APK to check.")
        val found = apks.flatMap { apk ->
            java.util.zip.ZipFile(apk).use { zip ->
                zip.entries().asSequence().map { it.name }.filter { it.startsWith("natives/") || it.endsWith(".ps1") }.map { "${apk.name}: $it" }.toList()
            }
        }
        if (found.isNotEmpty()) throw GradleException("Desktop-only files in the APK: " + found.joinToString())
        logger.lifecycle("No desktop natives in ${apks.joinToString { it.name }}.")
    }
}
for (path in listOf(":mobile:android", ":tv:google-tv")) project(path) {
    for (type in listOf("debug", "release")) {
        val assemble = "assemble${type.replaceFirstChar(Char::uppercase)}"
        val verify = tasks.register<VerifyNoDesktopNatives>("verifyNoDesktopNatives${type.replaceFirstChar(Char::uppercase)}") {
            group = "verification"
            description = "Fails when the $type APK carries desktop-only natives or scripts."
            built.from(fileTree(layout.buildDirectory.dir("outputs/apk/$type")) { include("*.apk") })
            mustRunAfter(assemble)
        }
        tasks.matching { it.name == assemble }.configureEach { finalizedBy(verify) }
    }
}

if (!devVariant) {
    val sdkDir = providers.environmentVariable("ANDROID_HOME").orNull
        ?: rootProject.file("local.properties").takeIf { it.exists() }?.readLines()?.firstOrNull { it.startsWith("sdk.dir=") }?.substringAfter('=')
    val aapt2Path = sdkDir?.let { File(it, "build-tools").listFiles()?.filter { d -> File(d, "aapt2").exists() }?.maxByOrNull { d -> d.name }?.let { d -> File(d, "aapt2").path } }
    /** After [packaging] (a task name), checks the files [pattern] selects under [dir] in the build folder. */
    fun Project.verifyAfter(platform: String, packaging: String, dir: String, vararg pattern: String) {
        val verify = tasks.register<VerifyReleaseVersions>("verifyVersions${packaging.replaceFirstChar(Char::uppercase)}") {
            group = "verification"
            description = "Fails when a file $packaging built reports another version than this build's."
            built.from(fileTree(layout.buildDirectory.dir(dir)) { include(*pattern) })
            expected.set(rootProject.extra["appVersionName.$platform"] as String)
            aapt2Path?.let(aapt2::set)
            mustRunAfter(packaging)
        }
        tasks.matching { it.name == packaging }.configureEach { finalizedBy(verify) }
    }
    for ((path, platform) in listOf(":mobile:android" to "android", ":tv:google-tv" to "google-tv")) project(path) {
        verifyAfter(platform, "assembleRelease", "outputs/apk/release", "*.apk")
        verifyAfter(platform, "bundleRelease", "outputs/bundle/release", "*.aab")
    }
    project(":desktop:mac") { verifyAfter("mac", "packageReleaseDmg", "compose/binaries/main-release", "dmg/*.dmg", "app/*.app/Contents/Info.plist", "app/*.app/Contents/app/*.cfg") }
    project(":desktop:windows") { verifyAfter("windows", "packageReleaseMsi", "compose/binaries/main-release", "msi/*.msi", "app/*/app/*.cfg") }
    if (desktopClient) {
        project(":desktop:mac:client") { verifyAfter("mac", "packageReleaseDmg", "compose/binaries/main-release", "dmg/*.dmg", "app/*.app/Contents/Info.plist", "app/*.app/Contents/app/*.cfg") }
        project(":desktop:windows:client") { verifyAfter("windows", "packageReleaseMsi", "compose/binaries/main-release", "msi/*.msi", "app/*/app/*.cfg") }
    }
}

// ---- Measurements (specs/quality-budgets.md): reported, never failing the build ------------------
// Tests (Measurement.record) and the size reports write one file per value into this folder; the
// `measurements` task prints them all, and adds them to the run's summary on GitHub Actions.
val measurementsDir = layout.buildDirectory.dir("measurements")
val measurements = tasks.register("measurements") {
    group = "verification"
    description = "Prints the measured sizes and speeds."
    val dir = measurementsDir
    val summary = providers.environmentVariable("GITHUB_STEP_SUMMARY")
    val os = providers.systemProperty("os.name")
    doLast {
        val lines = dir.get().asFile.listFiles().orEmpty().sortedBy { it.name }
            .map { "${it.nameWithoutExtension}: ${it.readText()}" }
        if (lines.isEmpty()) return@doLast
        println("Measurements (${os.get()}):")
        lines.forEach { println("  $it") }
        summary.orNull?.let { path ->
            File(path).appendText("### Measurements (${os.get()})\n\n" + lines.joinToString("") { "- $it\n" } + "\n")
        }
    }
}
subprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("measurements.dir", measurementsDir.get().asFile.path)
        finalizedBy(measurements)
    }
}
// An object, not a function of this script, so the tasks work with the configuration cache.
object SizeFiles {
    fun write(dir: File, name: String, bytes: Long) {
        dir.mkdirs()
        dir.resolve("$name.txt").writeText("%.1f MB".format(java.util.Locale.ROOT, bytes / 1_048_576.0))
    }
}

// size.server: the server alone (core and server plugins, as --headless runs it).
// size.desktop: the whole macOS app (server, window, Compose for this OS).
fun Configuration.jvmRuntime() {
    isCanBeConsumed = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute, org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm)
    }
    listOf("ktor-client-core", "ktor-client-core-jvm").forEach { exclude(group = "io.ktor", module = it) }
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    exclude(group = "org.jetbrains.compose.material", module = "material")
    exclude(group = "org.jetbrains.compose.material", module = "material-desktop")
}
val serverRuntime: Configuration = configurations.create("serverRuntime") { jvmRuntime() }
val desktopRuntime: Configuration = configurations.create("desktopRuntime") { jvmRuntime() }
trimSqlite(project, "desktopRuntime", macNatives)
trimSqlite(project, "serverRuntime", macNatives)
dependencies {
    desktopRuntime(project(":desktop:mac"))
    listOf(":shared:server", ":shared:plugins:web", ":shared:plugins:watch-state", ":shared:plugins:discovery", ":shared:plugins:media-info", ":shared:plugins:subtitles", ":shared:plugins:local-metadata", ":shared:plugins:tmdb", ":shared:plugins:transcode", ":shared:plugins:users", ":shared:plugins:folder-watch", ":shared:plugins:qr-pairing", ":shared:plugins:network-admin").forEach {
        serverRuntime(project(it))
    }
    serverRuntime(libs.slf4j.simple)
}

val sizeReport = tasks.register("sizeReport") {
    description = "Measures the sizes of the apps."
    group = "verification"
    val serverJars: FileCollection = serverRuntime
    val desktopJars: FileCollection = desktopRuntime
    val apkDirs = listOf("android" to "mobile/android", "googleTv" to "tv/google-tv")
        .map { (name, folder) -> name to layout.projectDirectory.dir("$folder/build/outputs/apk/release") }
    dependsOn(":mobile:android:assembleRelease", ":tv:google-tv:assembleRelease")
    inputs.files(serverJars, desktopJars)
    val out = measurementsDir
    finalizedBy(measurements)
    doLast {
        val dir = out.get().asFile
        SizeFiles.write(dir, "size.server", serverJars.files.sumOf { it.length() })
        // Every jar the macOS app runs (Compose's native code for this OS is inside a jar).
        SizeFiles.write(dir, "size.desktop", desktopJars.files.sumOf { it.length() })
        // The release APKs, shrunk by R8 (unsigned here; signing adds a few KB).
        apkDirs.forEach { (name, apks) -> apks.asFile.listFiles().orEmpty().filter { it.extension == "apk" }.forEach { SizeFiles.write(dir, "size.apk.$name", it.length()) } }
    }
}
// The installers' sizes, after `packageReleaseDmg` or `packageReleaseMsi` (not part of `check`:
// packaging needs a non-Homebrew JDK, or -Pcompose.desktop.packaging.checkJdkVendor=false on the
// owner's Mac).
tasks.register("installerSizeReport") {
    group = "verification"
    description = "Measures the sizes of the installers that were built."
    mustRunAfter(":desktop:mac:packageReleaseDmg", ":desktop:windows:packageReleaseMsi")
    val installers = listOf("mac" to "dmg", "windows" to "msi")
        .map { (os, type) -> type to layout.projectDirectory.dir("desktop/$os/build/compose/binaries") }
    val clients = if (!desktopClient) emptyList() else {
        mustRunAfter(":desktop:mac:client:packageReleaseDmg", ":desktop:windows:client:packageReleaseMsi")
        listOf("mac" to "dmg", "windows" to "msi")
            .map { (os, type) -> type to layout.projectDirectory.dir("desktop/$os/client/build/compose/binaries") }
    }
    val out = measurementsDir
    finalizedBy(measurements)
    doLast {
        for ((suffix, built) in listOf("" to installers, ".client" to clients)) {
            built.forEach { (type, folder) ->
                folder.asFile.walkTopDown().firstOrNull { it.extension == type }?.let { SizeFiles.write(out.get().asFile, "size.installer.$type$suffix", it.length()) }
            }
        }
    }
}

// A server-only install carries no playback library (specs/plan-phase2.md, train 2A; validation V23).
val serverHasNoPlayer = listOf("mac", "windows").map { os ->
    tasks.register("${os}ServerHasNoPlayer") {
        group = "verification"
        val app = project(":desktop:$os")
        evaluationDependsOn(app.path)
        val libraries = app.configurations.named("runtimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent }
        doLast {
            val seen = mutableSetOf<String>()
            val todo = ArrayDeque(listOf(libraries.get()))
            while (todo.isNotEmpty()) {
                val component = todo.removeFirst()
                if (!seen.add(component.id.displayName)) continue
                component.dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>().forEach { todo.add(it.selected) }
            }
            check(seen.size > 10) { "The $os server's libraries were not read: $seen" }
            val players = seen.filter { name -> listOf("playback-engine", "playbackengine", "vlcj", "libvlc", "media3").any { it in name.lowercase() } }
            check(players.isEmpty()) { "The $os server app carries a playback library: $players" }
        }
    }
}

tasks.register("check") {
    group = "verification"
    description = "Runs every module's checks and reports the measurements."
    dependsOn(":shared:api:check", ":shared:server:check", ":shared:plugins:web:check", ":shared:plugins:watch-state:check", ":shared:plugins:discovery:check", ":shared:ffmpeg:check", ":shared:plugins:media-info:check", ":shared:plugins:subtitles:check", ":shared:plugins:local-metadata:check", ":shared:plugins:tmdb:check", ":shared:plugins:songs:check", ":shared:plugins:documents:check", ":shared:plugins:transcode:check", ":shared:plugins:users:check", ":shared:plugins:qr-pairing:check", ":shared:plugins:network-admin:check", ":shared:pairing:check", ":shared:plugins:folder-watch:check", ":shared:client:check", ":shared:desktop:check", ":mobile:android:check", ":tv:google-tv:check", ":desktop:mac:check", ":desktop:windows:check")
    if (findProject(":shared:plugins:browser-remote") != null) dependsOn(":shared:plugins:browser-remote:check")
    if (desktopClient) dependsOn(":shared:desktop-client:check", ":desktop:mac:client:check", ":desktop:windows:client:check")
    dependsOn(sizeReport)
    dependsOn(serverHasNoPlayer)
}

