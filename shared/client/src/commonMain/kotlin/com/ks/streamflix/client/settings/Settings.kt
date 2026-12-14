package com.ks.streamflix.client.settings

/** Saved settings: SharedPreferences on Android, java.util.prefs on desktop. */
interface SettingsStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
}

/** An in-memory store, for tests. */
class MemorySettings : SettingsStore {
    private val map = mutableMapOf<String, String>()
    override fun getString(key: String) = map[key]
    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
}

/** The suite's language rule: follow the system, allow a choice, remember it. */
enum class LanguageChoice(val saved: String) {
    System("system"), English("en"), Hindi("hi");

    companion object {
        /** Anything unknown in the saved setting counts as "Same as the system". */
        fun parse(saved: String?): LanguageChoice = entries.firstOrNull { it.saved == saved } ?: System
    }
}

/** How libraries and series are shown: cards in a grid, or full-width rows in a list. */
enum class LayoutMode(val saved: String) {
    Grid("grid"), List("list");

    companion object {
        fun parse(saved: String?): LayoutMode = entries.firstOrNull { it.saved == saved } ?: Grid
    }
}

/** The language to show: the choice, else the first supported system language ([preferred], BCP 47), else English. */
fun resolveLanguage(choice: LanguageChoice, preferred: List<String>): String = when (choice) {
    LanguageChoice.English -> "en"
    LanguageChoice.Hindi -> "hi"
    LanguageChoice.System -> preferred.map { it.substringBefore('-').substringBefore('_').lowercase() }
        .firstOrNull { it == "en" || it == "hi" } ?: "en"
}

/** The phone player's rotation choices, in the order Settings shows them; the ids are ks-utility's `ScreenRotation.id`. */
object RotationChoices {
    const val FOLLOW = "follow"
    const val LANDSCAPE = "landscape"
    const val UPRIGHT = "upright"
    val ALL = listOf(FOLLOW, LANDSCAPE, UPRIGHT)

    /** The stored choice; the default for anything unknown, so an old or damaged value never breaks. */
    fun of(stored: String?): String = ALL.firstOrNull { it == stored } ?: FOLLOW
}

object SettingKeys {
    const val SERVER = "server"
    /** The paired server's name, to say which one is being looked for. */
    const val SERVER_NAME = "serverName"
    const val TOKEN = "token"
    /** The paired server's ID (its pinned key). */
    const val SERVER_ID = "serverId"
    const val USER = "user"
    /** The name typed for this device when pairing, if not its own. */
    const val DEVICE_NAME = "deviceName"
    /** The ID of the viewing profile chosen last on the paired server (the focus starts on it). */
    const val PROFILE = "profile"
    const val LANGUAGE = "language"
    /** The theme choice (ks-utility's `ThemeMode.storedValue`: system, light or dark). */
    const val THEME = "theme"
    /** Library and series layout (`grid` or `list`). */
    const val LAYOUT = "layout"
    const val AUTO_SKIP_INTRO = "skipIntroAutomatically"
    const val AUTO_PLAY_NEXT = "playNextAutomatically"
    /** How the phone's player turns: `follow` (default), `landscape` or `upright` (ks-utility's `ScreenRotation.id`). */
    const val SCREEN_ROTATION = "screenRotation"

    private const val CREDENTIAL = "$TOKEN."

    /** The device credential of the saved server [server] ([SavedServers]); [TOKEN] holds the one in use. */
    fun credential(server: String) = CREDENTIAL + server

    /** Whether [key] holds a credential, which each platform keeps apart from the other settings. */
    fun isCredential(key: String) = key == TOKEN || key.startsWith(CREDENTIAL)
}
