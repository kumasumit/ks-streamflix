package com.ks.streamflix.client.desktop

import com.ks.streamflix.client.ProtectedSettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.secrets.SecureStore
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/**
 * The client's settings: [plain] for everything but the device credentials, which go into files
 * only this user can read: [credential] for the server in use, and one beside it for each saved
 * server. [clientSettings] adds the system's secure store.
 */
class ClientSettings(private val plain: SettingsStore, private val credential: PrivateFile) : SettingsStore {
    override fun getString(key: String): String? = if (SettingKeys.isCredential(key)) file(key).read() else plain.getString(key)

    override fun putString(key: String, value: String?) {
        if (SettingKeys.isCredential(key)) file(key).write(value) else plain.putString(key, value)
    }

    private fun file(key: String) = if (key == SettingKeys.TOKEN) credential else credential.beside(key.substringAfter('.'))
}

/** The client's settings in [dataDir]; with [store], the credentials are also kept there (specs/secure-storage.md). */
fun clientSettings(plain: SettingsStore, dataDir: Path, store: SecureStore?): SettingsStore {
    val files = ClientSettings(plain, PrivateFile(dataDir.resolve("credential")))
    return if (store == null) files else ProtectedSettings(files, ProtectedSecrets(store, dataDir), dataDir.resolve("sealed"))
}

/** A small file only its owner can read: mode 0600 in a 0700 folder, on Windows an owner-only access list. */
class PrivateFile(private val file: Path) {
    /** The file of the same kind for [suffix], a number, in the same folder. */
    fun beside(suffix: String): PrivateFile {
        require(suffix.isNotEmpty() && suffix.all { it in '0'..'9' }) { "Not a server's number: $suffix" }
        return PrivateFile(file.resolveSibling("${file.fileName}-$suffix"))
    }

    fun read(): String? = runCatching { Files.readString(file).ifEmpty { null } }.getOrNull()

    /** Replaces the content at once ([value] null: removes the file). */
    fun write(value: String?) {
        if (value == null) {
            Files.deleteIfExists(file)
            return
        }
        val folder = file.toAbsolutePath().parent
        Files.createDirectories(folder)
        val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()
        if (posix) Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
        // Restricted before the secret is written into it.
        val temp = if (posix) {
            Files.createTempFile(folder, "private", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createTempFile(folder, "private", ".tmp").also(::ownerOnly)
        }
        try {
            Files.writeString(temp, value)
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun ownerOnly(path: Path) {
        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return
        val entry = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(view.owner)
            .setPermissions(AclEntryPermission.entries.toSet()).build()
        view.acl = listOf(entry)
    }
}
