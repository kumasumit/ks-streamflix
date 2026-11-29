// Device pairing (specs/plan-phase1-security.md): J-PAKE with the 4-digit PIN, the key derived from
// it and bound to the server's certificate, and the encrypted device credential. Plain Kotlin/JVM,
// used by the server and by the Android apps.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":shared:api"))
    implementation(libs.bouncycastle.prov)
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
