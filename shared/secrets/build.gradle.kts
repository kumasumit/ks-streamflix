// Keys and credentials in the operating system's secure store (phase 2, train B;
// specs/secure-storage.md): the macOS Keychain and Windows DPAPI through the tools each system
// brings, used by the server, the server app's window and the desktop client. JDK only.
plugins {
    alias(libs.plugins.kotlin.jvm)
    // The fake store, for the tests of every module that has secrets.
    `java-test-fixtures`
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
