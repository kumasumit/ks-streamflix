package com.ks.streamflix.client.desktop

import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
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
 * The client's settings: [plain] for everything but the device credential, which goes into a file
 * only this user can read ([credential]). Keychain and DPAPI are phase 2's train B.
 */
class ClientSettings(private val plain: SettingsStore, private val credential: PrivateFile) : SettingsStore {
    override fun getString(key: String): String? = if (key == SettingKeys.TOKEN) credential.read() else plain.getString(key)

    override fun putString(key: String, value: String?) {
        if (key == SettingKeys.TOKEN) credential.write(value) else plain.putString(key, value)
    }
}

/** A small file only its owner can read: mode 0600 in a 0700 folder, on Windows an owner-only access list. */
class PrivateFile(private val file: Path) {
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
