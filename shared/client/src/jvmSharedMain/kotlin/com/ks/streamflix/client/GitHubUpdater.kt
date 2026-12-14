package com.ks.streamflix.client

import com.ks.streamflix.client.plugin.AppUpdater
import com.ks.streamflix.client.plugin.OpenedOn
import com.ks.streamflix.client.plugin.UpdateFailure
import com.ks.streamflix.client.plugin.UpdateStatus
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.utility.appupdate.AppUpdate
import com.ks.utility.appupdate.GitHubRepo
import com.ks.utility.appupdate.Release
import com.ks.utility.appupdate.ReleaseAsset
import com.ks.utility.appupdate.Sha256
import com.ks.utility.appupdate.UpdateOutcome
import com.ks.utility.appupdate.UpdatePlatform
import com.ks.utility.appupdate.UpdateSignature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** A release's `SHA256SUMS` and, when it is signed, the signature over it (ks-utility's signed updates). */
class SignedSums(val sums: ByteArray, val signature: String?)

/** The update was refused: it could not be verified as the app's own newer version. Nothing was changed. */
class UpdateRefused(reason: String) : SecurityException(reason)

/** The platform's part of an update: where downloads go, checks of the file, and the installer. */
interface UpdateInstaller {
    /** A folder of the app's own, emptied before each download. */
    fun downloadDir(): File

    /** True when the system lets this app install the file (Android's "install unknown apps"). */
    fun canInstall(): Boolean = true

    /** Extra checks of the downloaded file (Android: same package and signer); a reason when it fails. */
    fun verify(file: File): String? = null

    /** Hands the verified file to the system. */
    fun open(file: File): OpenedOn

    /** True where an update is checked against the release's signature, and may install itself ([install]). */
    val checksSignature: Boolean get() = false

    /** [open], or with [signed] sums the update put in place of the app itself (macOS). Throws [UpdateRefused]. */
    fun install(file: File, signed: SignedSums): OpenedOn = open(file)

    fun openPermissionSettings() {}
}

/**
 * The app's updates from GitHub, by ks-utility's rules (its `specs/app-update.md`): one GET of the
 * latest release with no account, at most once a day by itself (10 s after start, then hourly if
 * due), never by itself for a build from source; the file is used only when its SHA-256 matches
 * GitHub's and the platform's checks pass.
 */
class GitHubUpdater(
    repo: String,
    override val currentVersion: String,
    private val platform: UpdatePlatform,
    private val settings: SettingsStore,
    private val installer: UpdateInstaller,
    private val fetch: (GitHubRepo) -> String = ::fetchReleases,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /**
     * The name of this app's own release file, where a release holds more than one for the platform
     * (the desktop server and client); null: ks-utility's choice for the platform.
     */
    private val file: Regex? = null,
    /** Downloads a release file; tests give their own. */
    private val fetchFile: (url: String, to: File, maxBytes: Long) -> Unit = GitHubUpdater::download,
    private val clock: () -> Long = System::currentTimeMillis,
) : AppUpdater {
    private val repo = requireNotNull(GitHubRepo.parse(repo)) { "Not owner/name: $repo" }
    /** A DEV build (`X.Y.Z-dev+commit`) or a build from source: it never looks for production versions (SF-028). */
    private val devBuild = AppUpdate.isDevBuild(currentVersion)
    override val shownVersion = currentVersion.takeUnless { AppUpdate.isDevVersion(it) }
    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    override val status: StateFlow<UpdateStatus> = _status
    private val _auto = MutableStateFlow(settings.getString(AUTO) != "false")
    override val autoCheck: StateFlow<Boolean> = _auto
    private var found: Pair<String, ReleaseAsset>? = null
    /** The release [found] belongs to: its checksums and their signature are read from it. */
    private var foundIn: Release? = null
    private var job: Job? = null
    private var periodicJob: Job? = null
    private var closed = false
    private val jobLock = Any()

    /**
     * Deletes the installers of this version and older from the download folder (ks-utility KU-037,
     * SF-026): the last one stays on disk otherwise. A newer one (handed over, not yet run) stays.
     */
    fun cleanUp(): Int = runCatching { AppUpdate.removeInstalledDownloads(installer.downloadDir(), currentVersion) }.getOrDefault(0)

    fun start() {
        synchronized(jobLock) {
            if (closed || periodicJob?.isActive == true) return
            periodicJob = scope.launch {
                cleanUp()
                delay(AppUpdate.STARTUP_DELAY_MS)
                while (isActive && !closed) {
                    checkIfDue()
                    delay(AppUpdate.RECHECK_EVERY_MS)
                }
            }
        }
    }

    /** Android and TV: also when the app comes back to the foreground. */
    override fun onForeground() {
        checkIfDue()
    }

    private fun checkIfDue() {
        synchronized(jobLock) {
            val last = settings.getString(LAST_CHECK)?.toLongOrNull()
            val now = clock()
            // An automatic attempt that failed (no network yet) is tried again after ATTEMPT_BACKOFF_MS, not after a day (SF-103).
            val attempt = settings.getString(LAST_ATTEMPT)?.toLongOrNull()
            val backingOff = attempt != null && now >= attempt && now - attempt < ATTEMPT_BACKOFF_MS
            if (closed || devBuild || job?.isActive == true || backingOff || !AppUpdate.isCheckDue(_auto.value, currentVersion, last, now)) return
            job = scope.launch { check(silent = true) }
        }
    }

    override fun setAutoCheck(enabled: Boolean) {
        settings.putString(AUTO, enabled.toString())
        _auto.value = enabled
    }

    override fun checkNow() {
        synchronized(jobLock) {
            if (closed || devBuild || job?.isActive == true) return
            job = scope.launch { check(silent = false) }
        }
    }

    override fun close() {
        synchronized(jobLock) {
            closed = true
            periodicJob?.cancel()
            periodicJob = null
            job?.cancel()
            job = null
        }
    }

    /** One check; [silent] (the automatic one) shows only a newer version, never errors. */
    fun check(silent: Boolean) {
        if (!silent) _status.value = UpdateStatus.Checking
        // The attempt of an automatic check is written first, so resumes do not repeat it at once (SF-099); a manual check is the
        // person's own and never delays the automatic ones. The daily time (LAST_CHECK) is written only when a check got an answer (SF-103).
        if (silent) settings.putString(LAST_ATTEMPT, clock().toString())
        val body = try {
            fetch(repo)
        } catch (e: IOException) {
            if (!silent) _status.value = UpdateStatus.Failed(UpdateFailure.Check, e.message ?: e.javaClass.simpleName)
            return
        }
        settings.putString(LAST_CHECK, clock().toString())
        when (val outcome = evaluate(body)) {
            null -> if (!silent) _status.value = UpdateStatus.Failed(UpdateFailure.Unreadable)
            is UpdateOutcome.UpToDate -> if (!silent) _status.value = UpdateStatus.UpToDate(outcome.version)
            is UpdateOutcome.NoInstaller -> if (!silent) _status.value = UpdateStatus.NoInstaller(outcome.version)
            is UpdateOutcome.Available -> {
                found = outcome.version to outcome.asset
                foundIn = AppUpdate.parseReleases(body, repo, platform)?.takeIf { it.version == outcome.version }
                _status.value = UpdateStatus.Available(outcome.version, outcome.asset.size)
            }
        }
    }

    private fun evaluate(body: String): UpdateOutcome? {
        val own = file ?: return AppUpdate.evaluateReleases(body, repo, currentVersion, platform)
        val release = AppUpdate.parseReleases(body, repo, platform) ?: return null
        return AppUpdate.decide(release, currentVersion, release.find(own::matches))
    }

    override fun install() {
        val (version, asset) = found ?: return
        if (!installer.canInstall()) {
            _status.value = UpdateStatus.NeedsPermission
            return
        }
        synchronized(jobLock) {
            if (closed || job?.isActive == true) return
            job = scope.launch {
            _status.value = UpdateStatus.Downloading(version)
            val dir = installer.downloadDir().apply { deleteRecursively(); mkdirs() }
            val file = File(dir, asset.name.substringAfterLast('/'))
            try {
                fetchFile(asset.url, file, asset.size)
            } catch (e: IOException) {
                file.delete()
                _status.value = UpdateStatus.Failed(UpdateFailure.Download, e.message ?: e.javaClass.simpleName)
                return@launch
            }
            if (file.length() != asset.size || !Sha256.matches(Sha256.hex(file), asset.sha256)) {
                file.delete()
                _status.value = UpdateStatus.Failed(UpdateFailure.Damaged)
                return@launch
            }
            installer.verify(file)?.let { reason ->
                file.delete()
                _status.value = UpdateStatus.Failed(UpdateFailure.Install, reason)
                return@launch
            }
            val signed = try {
                if (installer.checksSignature) signedSums(dir) else null
            } catch (e: IOException) {
                file.delete()
                _status.value = UpdateStatus.Failed(UpdateFailure.Download, e.message ?: e.javaClass.simpleName)
                return@launch
            }
            _status.value = try {
                UpdateStatus.Opened(if (signed == null) installer.open(file) else installer.install(file, signed))
            } catch (e: UpdateRefused) {
                file.delete()
                UpdateStatus.Failed(UpdateFailure.Refused)
            } catch (e: Exception) {
                UpdateStatus.Failed(UpdateFailure.Open, e.message ?: e.javaClass.simpleName)
            }
            }
        }
    }

    /** The release's checksums and signature, downloaded into [dir]; null for a release without checksums. */
    private fun signedSums(dir: File): SignedSums? {
        fun read(name: String): ByteArray? {
            val asset = foundIn?.find { it == name } ?: return null
            if (asset.size > MAX_RESPONSE) throw IOException("larger than expected")
            val to = File(dir, name)
            fetchFile(asset.url, to, asset.size)
            if (to.length() != asset.size || !Sha256.matches(Sha256.hex(to), asset.sha256)) throw IOException("$name is damaged")
            return to.readBytes()
        }
        val sums = read(UpdateSignature.SUMS_NAME) ?: return null
        return SignedSums(sums, read(UpdateSignature.SIGNATURE_NAME)?.decodeToString())
    }

    override fun openInstallPermissionSettings() = installer.openPermissionSettings()

    companion object {
        const val REPO = "kumasumit/ks-streamflix"
        private const val AUTO = "update.auto"
        private const val LAST_CHECK = "update.lastCheck"
        private const val LAST_ATTEMPT = "update.lastAttempt"
        /** After a failed automatic check the next one waits this long (the hourly loop and each resume are throttled by it). */
        private const val ATTEMPT_BACKOFF_MS = 60L * 60 * 1000
        private const val MAX_RESPONSE = 1 shl 20

        /**
         * The release list's JSON, with ks-utility's headers only. A platform release
         * (`android-v…`) is not marked latest, so the list is read, not `releases/latest`.
         */
        fun fetchReleases(repo: GitHubRepo): String {
            val c = URI(repo.releasesApiUrl).toURL().openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000
                c.readTimeout = 15_000
                repo.requestHeaders.forEach(c::setRequestProperty)
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                return c.inputStream.use { it.readNBytes(MAX_RESPONSE).decodeToString() }
            } finally {
                c.disconnect()
            }
        }

        /** Downloads over HTTPS, following GitHub's redirects to its file host (HTTPS only), up to [maxBytes]. */
        fun download(url: String, to: File, maxBytes: Long) {
            var current = URI(url)
            repeat(5) {
                if (current.scheme != "https") throw IOException("Refused ${current.scheme}")
                val c = current.toURL().openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 15_000
                    c.readTimeout = 60_000
                    c.setRequestProperty("User-Agent", "ks-streamflix")
                    when (val code = c.responseCode) {
                        200 -> {
                            c.inputStream.use { input -> to.outputStream().use { out ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    total += n
                                    if (total > maxBytes) throw IOException("larger than announced")
                                    out.write(buffer, 0, n)
                                }
                            } }
                            return
                        }
                        301, 302, 303, 307, 308 -> current = current.resolve(c.getHeaderField("Location") ?: throw IOException("HTTP $code"))
                        else -> throw IOException("HTTP $code")
                    }
                } finally {
                    c.disconnect()
                }
            }
            throw IOException("Too many redirects")
        }
    }
}
