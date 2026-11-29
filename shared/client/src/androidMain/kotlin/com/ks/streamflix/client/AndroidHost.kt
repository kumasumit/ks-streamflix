package com.ks.streamflix.client

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import android.media.MediaCodecList
import android.media.MediaFormat
import android.view.WindowManager
import com.ks.streamflix.api.DeviceProfile
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.api.Trains
import com.ks.utility.playbackengine.android.ExoPlayerEngine
import com.ks.streamflix.api.DiscoveryApi
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import java.util.Locale

@Composable
actual fun ProvideLanguage(language: String, content: @Composable () -> Unit) {
    // Compose resources (1.12) read the JVM's default locale on Android too, so it is set for this
    // app's process (the system setting is not changed) and key() looks every text up again.
    // LocalConfiguration follows, for anything that reads the configuration.
    val base = LocalConfiguration.current
    val configuration = remember(base, language) {
        Locale.setDefault(Locale.forLanguageTag(language))
        Configuration(base).apply { setLocale(Locale.forLanguageTag(language)) }
    }
    CompositionLocalProvider(LocalConfiguration provides configuration) { key(language) { content() } }
}

class AndroidSettings(context: Context) : SettingsStore {
    private val prefs = context.getSharedPreferences("streamflix", Context.MODE_PRIVATE)
    override fun getString(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        if (!SettingKeys.isCredential(key)) return stored
        if (Trains.B) sealPlain(key, stored)
        return CredentialBox.open(stored)
    }

    /** A credential saved plain (before the Keystore, or when it failed) is sealed, once the sealed copy reads back. */
    private fun sealPlain(key: String, stored: String) {
        if (CredentialBox.isSealed(stored)) return
        val sealed = CredentialBox.seal(stored)
        if (CredentialBox.isSealed(sealed) && CredentialBox.open(sealed) == stored) prefs.edit().putString(key, sealed).apply()
    }
    override fun putString(key: String, value: String?) {
        val stored = if (SettingKeys.isCredential(key) && value != null) CredentialBox.seal(value) else value
        prefs.edit().apply { if (stored == null) remove(key) else putString(key, stored) }.apply()
    }
}

/**
 * The device credential at rest (specs/plan-phase1-security.md): AES-GCM under a key kept in the
 * Android Keystore, which never leaves it. A value saved before this (plain) is still read.
 */
private object CredentialBox {
    private const val ALIAS = "streamflix-credential"
    private const val PREFIX = "k1:"

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        val generator = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            android.security.keystore.KeyGenParameterSpec.Builder(ALIAS, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    fun isSealed(stored: String) = stored.startsWith(PREFIX)

    fun seal(value: String): String = runCatching {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, key()) }
        PREFIX + android.util.Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), android.util.Base64.NO_WRAP)
    }.getOrElse {
        // Never the value: only that the Keystore failed.
        android.util.Log.w("StreamFlix", "The Android Keystore refused; the credential stays in the app's private settings")
        value
    }

    fun open(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return stored
        return runCatching {
            val bytes = android.util.Base64.decode(stored.removePrefix(PREFIX), android.util.Base64.NO_WRAP)
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, bytes, 0, 12))
            String(cipher.doFinal(bytes, 12, bytes.size - 12))
        }.getOrNull()
    }
}

/** KS JaiPlayer through its `ACTION_VIEW` hand-off (specs/cross-repo.md in KS-Suite). */
object AndroidJaiPlayer {
    const val PACKAGE = "com.ks.jaiplayer"

    private fun intent(url: String, title: String) = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(Uri.parse(url), "video/*")
        setPackage(PACKAGE)
        putExtra(Intent.EXTRA_TITLE, title)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** True when JaiPlayer is installed and accepts a stream URL. */
    fun canOpen(context: Context): Boolean =
        context.packageManager.queryIntentActivities(intent("http://localhost/x", ""), 0).isNotEmpty()

    fun open(context: Context, url: String, title: String): Boolean = try {
        context.startActivity(intent(url, title))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

private const val SOUND_SETTING = "playerSound"

/** The Android and Google TV app: the built-in player on KS JaiPlayer's playback module. */
class AndroidHost(
    private val context: Context,
    override val isTv: Boolean,
    override val appVersion: String,
    private val trainA: Boolean = Trains.A,
) : PlatformHost {
    override val settings: SettingsStore = AndroidSettings(context)
    override val transport: HttpTransport = UrlConnectionTransport()
    override val preferredLanguages: List<String> = LocaleList.getDefault().toLanguageTags().split(',')
    override val hasPlayer = true
    // Pairing by PIN, TLS with the server's pinned key (specs/plan-phase1-security.md).
    // The name the owner gave the device ("Living Room TV"), else its maker and model.
    override val pairing: DevicePairing = PinPairing(
        (android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.trim()?.ifEmpty { null }
            ?: listOfNotNull(android.os.Build.MANUFACTURER?.replaceFirstChar(Char::uppercase), android.os.Build.MODEL).distinct().joinToString(" ")).take(64),
        PinnedTls,
    )
    // Phase 2, train A: the playback module checks the server's key and sends the sign-in header
    // itself. Without that it gets no headers and plays a stream link.
    override val pinnedPlayback = Trains.A
    override val playerSendsHeaders = Trains.A
    override val isDev = context.packageName.endsWith(".dev")

    override suspend fun allowLocalNetwork() = LocalNetworkPermission.ensure(context.applicationContext)

    override suspend fun discover() = discoverServers(port = if (isDev) DiscoveryApi.DEV_PORT else DiscoveryApi.PORT)

    @Composable
    override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, Viewer) -> Unit) =
        PlayerScreen(
            request, isTv, { JaiPlayerEngine(context) }, onProgress, onExit,
            // The chosen sound is remembered for the next video.
            sound = Sound.entries.firstOrNull { it.name == settings.getString(SOUND_SETTING) } ?: Sound.Original,
            onSound = { settings.putString(SOUND_SETTING, it.name) },
            onFailure = onFailure,
            onNext = onNext,
            system = trainA,
        )

    @Composable
    override fun KeepScreenOn() {
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }

    override fun openExternally(url: String): Boolean = AndroidJaiPlayer.open(context, url, "")

    /** What this device decodes (its codecs) and shows (its display), for the server's decision. */
    // Read on the main thread, at the first play.
    override val deviceProfile: DeviceProfile by lazy { if (Trains.A) engineProfile(context) else androidProfile(context) }
}

/** What the playback module says it plays here, in the server's (ffprobe's) names. */
fun engineProfile(context: Context): DeviceProfile {
    val engine = ExoPlayerEngine(context)
    val can = try { engine.capabilities() } finally { engine.release() }
    return deviceProfileOf(can, maxHeight = screenHeight(context), maxBitrate = 80_000_000)
}

private fun screenHeight(context: Context): Int {
    @Suppress("DEPRECATION")
    val display = context.getSystemService(WindowManager::class.java)?.defaultDisplay
    return (display?.supportedModes?.maxOfOrNull { minOf(it.physicalWidth, it.physicalHeight) } ?: 1080).coerceAtLeast(720)
}

/** The containers Media3 opens, and the codecs this device has decoders for. */
fun androidProfile(context: Context): DeviceProfile {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
    fun has(mime: String) = mime in decoders
    val video = buildList {
        if (has(MediaFormat.MIMETYPE_VIDEO_AVC)) add("h264")
        if (has(MediaFormat.MIMETYPE_VIDEO_HEVC)) add("hevc")
        if (has(MediaFormat.MIMETYPE_VIDEO_VP9)) add("vp9")
        if (has(MediaFormat.MIMETYPE_VIDEO_AV1)) add("av1")
        if (has(MediaFormat.MIMETYPE_VIDEO_MPEG4)) add("mpeg4")
        if (has(MediaFormat.MIMETYPE_VIDEO_MPEG2)) add("mpeg2video")
    }
    val audio = buildList {
        add("aac"); add("mp3"); add("opus"); add("vorbis"); add("flac") // Media3 and Android always decode these
        if (has(MediaFormat.MIMETYPE_AUDIO_AC3)) add("ac3")
        if (has(MediaFormat.MIMETYPE_AUDIO_EAC3)) add("eac3")
    }
    return DeviceProfile(
        containers = listOf("mp4", "m4v", "mkv", "webm", "mov", "ts", "m2ts", "3gp"),
        videoCodecs = video, audioCodecs = audio,
        maxHeight = screenHeight(context), maxBitrate = 80_000_000,
    )
}
