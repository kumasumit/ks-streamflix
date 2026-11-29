package com.ks.streamflix.client

import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.secrets.PlainCopy
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.secrets.SecretUnavailableException
import java.nio.file.Path

/**
 * [plain] with its credentials also in the system's secure store (phase 2, train B;
 * specs/secure-storage.md), their references in [folder]. A credential the store does not give
 * reads as none, and stays.
 */
class ProtectedSettings(private val plain: SettingsStore, private val secrets: ProtectedSecrets, private val folder: Path) : SettingsStore {
    override fun getString(key: String): String? {
        if (!SettingKeys.isCredential(key)) return plain.getString(key)
        return try {
            secret(key).read()?.decodeToString()
        } catch (_: SecretUnavailableException) {
            null
        }
    }

    override fun putString(key: String, value: String?) {
        when {
            !SettingKeys.isCredential(key) -> plain.putString(key, value)
            value == null -> secret(key).delete()
            else -> secret(key).write(value.toByteArray())
        }
    }

    private fun secret(key: String) = secrets.secret(
        "a device credential", folder.resolve("$key.sealed"),
        object : PlainCopy {
            override fun read() = plain.getString(key)?.toByteArray()
            override fun write(value: ByteArray?) = plain.putString(key, value?.decodeToString())
        },
        plainDeletable = true,
    )
}
