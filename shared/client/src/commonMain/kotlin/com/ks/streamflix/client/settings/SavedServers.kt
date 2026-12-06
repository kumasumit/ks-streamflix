package com.ks.streamflix.client.settings

/**
 * One server this app keeps (phase 2, train B). [key] is the app's own short name for it: it may
 * leave the app (the TV's Watch Next row), unlike its address, its ID or its credential.
 */
data class SavedServer(
    val key: String,
    /** The pinned key's hash: nothing else is trusted for this server. */
    val serverId: String,
    /** Where it answers (`https://host:port`), the one in use first. */
    val addresses: List<String>,
    val name: String?,
    val user: String?,
    /** The viewing profile chosen last on it. */
    val profile: Long?,
) {
    val address: String get() = addresses.first()
}

/** Where each saved server's device credential is kept, so secure storage can take its place. */
interface ServerCredentials {
    fun read(server: String): String?
    fun write(server: String, credential: String?)
}

/** Credentials in the platform's settings, which protect them as they do the single server's ([SettingKeys.isCredential]). */
class SettingsCredentials(private val settings: SettingsStore) : ServerCredentials {
    override fun read(server: String) = settings.getString(SettingKeys.credential(server))
    override fun write(server: String, credential: String?) = settings.putString(SettingKeys.credential(server), credential)
}

/**
 * The servers an app is paired with, and the one in use (specs/several-servers.md).
 *
 * The single-server settings ([SettingKeys.SERVER], [SettingKeys.SERVER_ID], [SettingKeys.TOKEN],
 * [SettingKeys.USER], [SettingKeys.PROFILE]) always hold the server in use, so a build without
 * several servers finds it. [sync] takes in what such a build changed there.
 */
class SavedServers(private val settings: SettingsStore, private val credentials: ServerCredentials = SettingsCredentials(settings)) {

    /** The key of the server in use. */
    val current: String? get() = settings.getString(CURRENT)

    fun all(): List<SavedServer> = keys().mapNotNull(::get)

    fun get(key: String): SavedServer? {
        if (key !in keys()) return null
        val serverId = settings.getString(field(key, ID)) ?: return null
        val addresses = settings.getString(field(key, ADDRESSES))?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
        if (addresses.isEmpty()) return null
        return SavedServer(
            key, serverId, addresses, settings.getString(field(key, NAME)), settings.getString(field(key, USER)),
            settings.getString(field(key, PROFILE))?.toLongOrNull(),
        )
    }

    fun byServerId(serverId: String): SavedServer? = all().firstOrNull { it.serverId == serverId }

    /** The device credential for the server [key]; null when signed out or revoked there. */
    fun credential(key: String): String? = credentials.read(key)

    /**
     * Brings the list in line with the single-server settings: the one server of a build without
     * the list becomes its first entry, and what such a build did since (paired, signed out, chose
     * a profile) is taken over. Safe to repeat.
     */
    fun sync() {
        // A switch that did not finish: the list is right, the single-server settings are half written.
        settings.getString(WRITING)?.let { key ->
            if (get(key) != null) use(key) else settings.putString(WRITING, null)
            return
        }
        // Nothing paired there (a server only chosen has no ID yet).
        val serverId = settings.getString(SettingKeys.SERVER_ID) ?: return
        val address = settings.getString(SettingKeys.SERVER) ?: return
        val token = settings.getString(SettingKeys.TOKEN)
        val known = byServerId(serverId)
        // Another server's credential is never taken for this one.
        if (token != null && keys().any { it != known?.key && credentials.read(it) == token }) {
            known?.let { use(it.key) }
            return
        }
        val key = known?.key ?: add(serverId, address)
        putAddresses(key, listOf(address))
        settings.putString(field(key, USER), settings.getString(SettingKeys.USER))
        settings.putString(field(key, PROFILE), settings.getString(SettingKeys.PROFILE))
        if (credentials.read(key) != token) credentials.write(key, token)
        settings.putString(CURRENT, key)
    }

    /**
     * Keeps a server just paired with (a new entry, or the one with the same key, with its new
     * credential) and makes it the one in use. [others] are further addresses it may answer on.
     */
    fun save(serverId: String, address: String, name: String?, credential: String, others: List<String> = emptyList()): SavedServer {
        val key = byServerId(serverId)?.key ?: add(serverId, address)
        // SF-037: an entry of another ID at this address is the same server before its key changed (a new data folder, a reinstall): it goes, so the list never shows it twice.
        all().filter { it.key != key && address in it.addresses }.forEach { remove(it.key) }
        putAddresses(key, listOf(address) + others)
        settings.putString(field(key, NAME), name)
        // A new pairing is a new device there.
        settings.putString(field(key, ENDPOINTS), null)
        settings.putString(field(key, USER), null)
        settings.putString(field(key, PROFILE), null)
        credentials.write(key, credential)
        use(key)
        return get(key)!!
    }

    /** Makes [key] the server in use. */
    fun use(key: String) {
        val server = get(key) ?: return
        settings.putString(WRITING, key)
        settings.putString(CURRENT, key)
        // The credential goes first and comes back last: it is never beside another server's key.
        settings.putString(SettingKeys.TOKEN, null)
        settings.putString(SettingKeys.SERVER_ID, server.serverId)
        settings.putString(SettingKeys.SERVER, server.address)
        settings.putString(SettingKeys.USER, server.user)
        settings.putString(SettingKeys.PROFILE, server.profile?.toString())
        settings.putString(SettingKeys.TOKEN, credentials.read(key))
        settings.putString(WRITING, null)
    }

    /** [address] answered for [key]: it is tried first from now on. */
    fun reached(key: String, address: String) {
        if (get(key) == null) return
        putAddresses(key, listOf(address))
        if (key == current) settings.putString(SettingKeys.SERVER, address)
    }

    /** The signed address list last kept for [key] (phase 2, train D), as the server sent it. */
    fun endpoints(key: String): String? = settings.getString(field(key, ENDPOINTS))

    fun putEndpoints(key: String, signed: String) {
        if (get(key) != null) settings.putString(field(key, ENDPOINTS), signed)
    }

    fun rename(key: String, name: String) {
        if (get(key) != null) settings.putString(field(key, NAME), name)
    }

    fun chooseProfile(key: String, profile: Long?) {
        if (get(key) == null) return
        settings.putString(field(key, PROFILE), profile?.toString())
        if (key == current) settings.putString(SettingKeys.PROFILE, profile?.toString())
    }

    /** Signed out of [key], or revoked there: the entry stays, to pair again or remove. */
    fun forgetCredential(key: String) {
        if (key == current) settings.putString(SettingKeys.TOKEN, null)
        credentials.write(key, null)
    }

    /** Forgets [key] with everything kept for it. When it was in use, another one (signed in, if any) takes its place. */
    fun remove(key: String) {
        if (key == current) {
            val others = all().filter { it.key != key }
            val next = others.firstOrNull { credentials.read(it.key) != null } ?: others.firstOrNull()
            if (next != null) use(next.key) else {
                listOf(SettingKeys.TOKEN, SettingKeys.SERVER_ID, SettingKeys.SERVER, SettingKeys.USER, SettingKeys.PROFILE, CURRENT)
                    .forEach { settings.putString(it, null) }
            }
        }
        credentials.write(key, null)
        settings.putString(LIST, (keys() - key).joinToString(",").ifEmpty { null })
        listOf(ID, ADDRESSES, NAME, USER, PROFILE, ENDPOINTS).forEach { settings.putString(field(key, it), null) }
    }

    private fun keys(): List<String> = settings.getString(LIST)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    private fun add(serverId: String, address: String): String {
        // Never used again, so nothing left outside the app falls to a later server.
        val number = settings.getString(NEXT)?.toLongOrNull() ?: 1
        settings.putString(NEXT, (number + 1).toString())
        val key = number.toString()
        settings.putString(field(key, ID), serverId)
        settings.putString(field(key, ADDRESSES), address)
        settings.putString(LIST, (keys() + key).joinToString(","))
        return key
    }

    private fun putAddresses(key: String, first: List<String>) {
        val kept = settings.getString(field(key, ADDRESSES))?.split(' ').orEmpty()
        val all = (first + kept).filter { it.isNotEmpty() }.distinct().take(MAX_ADDRESSES)
        settings.putString(field(key, ADDRESSES), all.joinToString(" "))
    }

    private fun field(key: String, name: String) = "server.$key.$name"

    private companion object {
        const val LIST = "servers"
        const val NEXT = "servers.next"
        const val CURRENT = "servers.current"
        /** The key being made current, until the single-server settings hold it. */
        const val WRITING = "servers.writing"
        const val ID = "id"
        const val ADDRESSES = "addresses"
        const val NAME = "name"
        const val USER = "user"
        const val PROFILE = "profile"
        const val ENDPOINTS = "endpoints"
        const val MAX_ADDRESSES = 6
    }
}
