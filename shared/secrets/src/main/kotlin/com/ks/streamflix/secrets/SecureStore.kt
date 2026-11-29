package com.ks.streamflix.secrets

import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The operating system's secure store, for the signed-in user. */
interface SecureStore {
    /** Puts [value] away and returns the reference to keep on disk (never the value itself). */
    fun protect(value: ByteArray): String

    /** The value behind [reference]. */
    fun reveal(reference: String): ByteArray

    /** Removes what [reference] points to, if the store keeps anything. */
    fun forget(reference: String)

    companion object {
        /** This computer's store; [service] names the app's entries in it. Never null: without one, every use fails. */
        fun system(service: String, os: String = System.getProperty("os.name")): SecureStore = when {
            os.startsWith("Mac") -> KeychainStore(service)
            os.startsWith("Windows") -> DpapiStore()
            else -> NoSecureStore
        }
    }
}

/** The store refused, is locked or is not there. The message never holds a secret. */
class SecureStoreException(message: String) : Exception(message)

/** A system without a store this app knows. */
object NoSecureStore : SecureStore {
    override fun protect(value: ByteArray): String = throw SecureStoreException("This system has no secure store")
    override fun reveal(reference: String): ByteArray = throw SecureStoreException("This system has no secure store")
    override fun forget(reference: String) = Unit
}

/** Runs [command] with [input] on its standard input and returns its output; the secret is only ever in these two. */
fun interface ToolRunner {
    fun run(command: List<String>, input: String?): String

    companion object {
        /** A locked store may wait for the person at a dialog: not for ever. */
        private const val TIMEOUT_SECONDS = 20L

        val system = ToolRunner { command, input ->
            val process = try {
                ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            } catch (_: java.io.IOException) {
                throw SecureStoreException("The system's tool could not be started")
            }
            // Read beside the wait, so a tool that fills the pipe cannot stall it.
            val output = java.util.concurrent.CompletableFuture<String>()
            Thread { output.complete(runCatching { process.inputStream.readBytes().decodeToString() }.getOrDefault("")) }
                .apply { isDaemon = true }.start()
            try {
                runCatching { process.outputStream.use { stream -> input?.let { stream.write(it.toByteArray()) } } }
                if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) throw SecureStoreException("The secure store did not answer")
                if (process.exitValue() != 0) throw SecureStoreException("The secure store refused (${process.exitValue()})")
                output.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
    }
}

/**
 * The login Keychain through `/usr/bin/security`. A new item's value goes to `security -i` on its
 * standard input, never into a process's arguments. The reference is the item's account name.
 */
class KeychainStore(private val service: String, private val runner: ToolRunner = ToolRunner.system) : SecureStore {
    init {
        require(service.matches(Regex("[A-Za-z0-9._-]+"))) { "Not a service name: $service" }
    }

    override fun protect(value: ByteArray): String {
        val account = UUID.randomUUID().toString()
        val encoded = Base64.getEncoder().encodeToString(value)
        // security reads a command line of at most 4 KiB.
        if (encoded.length > MAX_VALUE) throw SecureStoreException("Too long for the Keychain tool")
        runner.run(listOf(TOOL, "-i"), "add-generic-password -a $account -s $service -l $service -w \"$encoded\"\n")
        return account
    }

    override fun reveal(reference: String): ByteArray {
        val encoded = runner.run(listOf(TOOL, "find-generic-password", "-a", account(reference), "-s", service, "-w"), null).trim()
        return runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: throw SecureStoreException("The Keychain gave no value")
    }

    override fun forget(reference: String) {
        runner.run(listOf(TOOL, "delete-generic-password", "-a", account(reference), "-s", service), null)
    }

    private fun account(reference: String): String =
        runCatching { UUID.fromString(reference).toString() }.getOrElse { throw SecureStoreException("Not a Keychain reference") }

    private companion object {
        const val TOOL = "/usr/bin/security"
        const val MAX_VALUE = 3000
    }
}

/**
 * Windows data protection (DPAPI, this user) through Windows PowerShell, which every supported
 * Windows has. The value goes in and comes out on the process's pipes; its arguments hold only the
 * fixed script. The reference is the protected blob itself, which only this user can open.
 */
class DpapiStore(private val runner: ToolRunner = ToolRunner.system) : SecureStore {
    override fun protect(value: ByteArray): String =
        call("Protect", Base64.getEncoder().encodeToString(value))

    override fun reveal(reference: String): ByteArray =
        runCatching { Base64.getDecoder().decode(call("Unprotect", reference)) }.getOrElse {
            throw it as? SecureStoreException ?: SecureStoreException("Windows gave no value")
        }

    override fun forget(reference: String) = Unit

    private fun call(operation: String, input: String): String {
        // No double quotes: the script is passed as one argument.
        val script = "\$ErrorActionPreference='Stop';" +
            // No module's command: PowerShell 7's module path, if inherited, cannot break it.
            "[void][Reflection.Assembly]::LoadWithPartialName('System.Security');" +
            "\$given=[Convert]::FromBase64String([Console]::In.ReadToEnd().Trim());" +
            "\$made=[Security.Cryptography.ProtectedData]::$operation(\$given,\$null,'CurrentUser');" +
            "[Console]::Out.Write([Convert]::ToBase64String(\$made))"
        val root = System.getenv("SystemRoot") ?: "C:\\Windows"
        val tool = "$root\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"
        return runner.run(listOf(tool, "-NoProfile", "-NonInteractive", "-Command", script), input).trim()
            .ifEmpty { throw SecureStoreException("Windows gave no value") }
    }
}
