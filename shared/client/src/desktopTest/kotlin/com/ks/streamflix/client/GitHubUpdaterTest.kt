package com.ks.streamflix.client

import com.ks.streamflix.client.plugin.OpenedOn
import com.ks.streamflix.client.plugin.UpdateStatus
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.utility.appupdate.UpdatePlatform
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GitHubUpdaterTest {
    private val sha = "a".repeat(64)
    /** One release as the GitHub API lists it; a platform release has only its platform's file. */
    private fun entry(version: String, tag: String = "v$version", mac: Boolean = true): String {
        val base = "https://github.com/kumasumit/ks-streamflix/releases/download/$tag"
        val apk = """{"name":"ks-streamflix-v$version.apk","size":1900000,"browser_download_url":"$base/ks-streamflix-v$version.apk","digest":"sha256:$sha"}"""
        val dmg = """{"name":"ks-streamflix-v$version-macos-arm64.dmg","size":76000000,"browser_download_url":"$base/ks-streamflix-v$version-macos-arm64.dmg","digest":"sha256:$sha"}"""
        return """{"tag_name":"$tag","draft":false,"prerelease":false,"html_url":"https://github.com/kumasumit/ks-streamflix/releases/tag/$tag",
            "assets":[${listOfNotNull(apk, dmg.takeIf { mac }).joinToString(",")}]}"""
    }

    /** The release list (newest first), as [GitHubRepo.releasesApiUrl] returns it. */
    private fun release(version: String) = "[${entry(version)}]"

    private val installer = object : UpdateInstaller {
        override fun downloadDir(): File = Files.createTempDirectory("upd").toFile()
        override fun open(file: File) = OpenedOn.Android
    }

    private fun updater(version: String, platform: UpdatePlatform, body: () -> String, settings: MemorySettings = MemorySettings()) =
        GitHubUpdater(GitHubUpdater.REPO, version, platform, settings, installer, fetch = { body() })

    @Test fun findsANewerVersionForThisPlatform() {
        val u = updater("1.0.0", UpdatePlatform.ANDROID, { release("1.1.0") })
        u.check(silent = false)
        assertEquals(UpdateStatus.Available("1.1.0", 1_900_000), u.status.value)
        val mac = updater("1.0.0", UpdatePlatform.MACOS_ARM64, { release("1.1.0") })
        mac.check(silent = false)
        assertEquals(UpdateStatus.Available("1.1.0", 76_000_000), mac.status.value)
    }

    @Test fun aPlatformReleaseIsOnlyForItsPlatform() {
        // android-v1.3.0 is newest but has only the APK; v1.2.0 (every platform) comes before it.
        val list = "[${entry("1.3.0", tag = "android-v1.3.0", mac = false)},${entry("1.2.0")}]"
        val phone = updater("1.2.0", UpdatePlatform.ANDROID, { list })
        phone.check(silent = false)
        assertEquals(UpdateStatus.Available("1.3.0", 1_900_000), phone.status.value)
        val mac = updater("1.1.0", UpdatePlatform.MACOS_ARM64, { list })
        mac.check(silent = false)
        assertEquals(UpdateStatus.Available("1.2.0", 76_000_000), mac.status.value, "the Mac skips the Android release")
    }

    @Test fun upToDateAndFailures() {
        val same = updater("1.1.0", UpdatePlatform.ANDROID, { release("1.1.0") })
        same.check(silent = false)
        assertEquals(UpdateStatus.UpToDate("1.1.0"), same.status.value)
        val offline = updater("1.0.0", UpdatePlatform.ANDROID, { throw IOException("offline") })
        offline.check(silent = true)
        assertEquals(UpdateStatus.Idle, offline.status.value, "the automatic check never shows an error")
        offline.check(silent = false)
        assertTrue(offline.status.value is UpdateStatus.Failed)
    }

    @Test fun aSourceBuildAndTheSwitch() {
        val settings = MemorySettings()
        val dev = updater("0.0.0", UpdatePlatform.ANDROID, { release("1.1.0") }, settings)
        assertNull(dev.shownVersion, "a build from source has no version")
        dev.setAutoCheck(false)
        assertFalse(updater("1.0.0", UpdatePlatform.ANDROID, { "" }, settings).autoCheck.value, "the switch is remembered")
    }

    @Test fun aDevBuildIsNeverOfferedARelease() {
        val u = updater("1.4.0-dev+abc1234", UpdatePlatform.MACOS_ARM64, { release("9.0.0") })
        u.check(silent = false)
        assertIs<UpdateStatus.UpToDate>(u.status.value)
    }

    // issue: SF-028
    @Test fun aDevBuildNeverChecksByItselfNorOnRequest() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val u = GitHubUpdater(GitHubUpdater.REPO, "1.8.0-dev+4ffa447", UpdatePlatform.WINDOWS_X64, MemorySettings(), installer, fetch = { asked.incrementAndGet(); release("9.0.0") })
        u.checkNow()
        u.start()
        Thread.sleep(300)
        assertEquals(0, asked.get(), "no GitHub request from a DEV build")
        assertEquals(UpdateStatus.Idle, u.status.value)
    }

    @Test fun productionAndDevBuildsShowTheirVersion() {
        for (version in listOf("1.4.1", "1.4.1-dev+abc1234")) {
            for (platform in listOf(UpdatePlatform.ANDROID, UpdatePlatform.MACOS_ARM64)) {
                assertEquals(version, updater(version, platform, { release("9.0.0") }).shownVersion)
            }
        }
    }

    /** The installer is given the release's checksums and signature, and a refusal is said as one. */
    @Test fun theSignedSumsReachTheInstallerAndARefusalIsSaid() {
        val files = mapOf("app.dmg" to "disk image", "SHA256SUMS" to "sums", "SHA256SUMS.sig" to "signature")
        val base = "https://github.com/kumasumit/ks-streamflix/releases/download/v2.0.0"
        val names = mapOf("app.dmg" to "ks-streamflix-v2.0.0-macos-arm64.dmg", "SHA256SUMS" to "SHA256SUMS", "SHA256SUMS.sig" to "SHA256SUMS.sig")
        val assets = files.entries.joinToString(",") { (key, content) ->
            val file = Files.createTempFile("asset", "").toFile().apply { writeText(content) }
            val name = names.getValue(key)
            """{"name":"$name","size":${content.length},"browser_download_url":"$base/$name","digest":"sha256:${com.ks.utility.appupdate.Sha256.hex(file)}"}"""
        }
        val body = """[{"tag_name":"v2.0.0","draft":false,"prerelease":false,"assets":[$assets]}]"""
        var given: SignedSums? = null
        var refuse = false
        val signing = object : UpdateInstaller {
            override fun downloadDir(): File = Files.createTempDirectory("upd").toFile()
            override fun open(file: File) = OpenedOn.Mac
            override val checksSignature = true
            override fun install(file: File, signed: SignedSums): OpenedOn {
                if (refuse) throw UpdateRefused("SIGNATURE")
                given = signed
                return OpenedOn.MacInstalling
            }
        }
        val u = GitHubUpdater(
            GitHubUpdater.REPO, "1.0.0", UpdatePlatform.MACOS_ARM64, MemorySettings(), signing, fetch = { body },
            fetchFile = { url, to, _ -> to.writeText(files.getValue(names.entries.single { url.endsWith("/" + it.value) }.key)) },
        )
        fun installed(): UpdateStatus {
            u.check(silent = false)
            u.install()
            val end = System.currentTimeMillis() + 10_000
            while (u.status.value.let { it is UpdateStatus.Available || it is UpdateStatus.Downloading }) {
                check(System.currentTimeMillis() < end) { "no end: ${u.status.value}" }
                Thread.sleep(20)
            }
            return u.status.value
        }
        assertEquals(UpdateStatus.Opened(OpenedOn.MacInstalling), installed())
        assertEquals("sums" to "signature", given!!.sums.decodeToString() to given!!.signature)
        refuse = true
        assertEquals(UpdateStatus.Failed(com.ks.streamflix.client.plugin.UpdateFailure.Refused), installed())
    }

    @Test fun downloadsOnlyOverHttps() {
        assertFailsWith<IOException> { GitHubUpdater.download("http://example.invalid/x.apk", File.createTempFile("update", ".apk"), 10) }
    }

    // issue: SF-099
    @Test fun concurrentForegroundAndManualChecksNeverOverlapAndFailedSilentCheckIsThrottled() {
        val active = java.util.concurrent.atomic.AtomicInteger(0)
        val maxActive = java.util.concurrent.atomic.AtomicInteger(0)
        val fetchCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var now = 1_000_000L
        var fail = true
        val settings = MemorySettings()

        val u = GitHubUpdater(
            GitHubUpdater.REPO,
            "1.0.0",
            UpdatePlatform.ANDROID,
            settings,
            installer,
            fetch = {
                val cur = active.incrementAndGet()
                maxActive.updateAndGet { maxOf(it, cur) }
                fetchCalls.incrementAndGet()
                started.countDown()
                try {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    if (fail) throw IOException("offline")
                    release("1.0.0")
                } finally {
                    active.decrementAndGet()
                }
            },
            clock = { now },
        )
        try {
            u.onForeground()
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Concurrent checkNow and onForeground must not launch overlapping checks.
            u.checkNow()
            u.onForeground()
            release.countDown()
            val deadline = System.currentTimeMillis() + 5_000
            while (active.get() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            Thread.sleep(50)
            assertEquals(1, maxActive.get(), "checks must not overlap")
            assertEquals(1, fetchCalls.get())

            // Immediate subsequent resume within the daily interval is throttled despite the IOException.
            now += 60_000L
            u.onForeground()
            Thread.sleep(80)
            assertEquals(1, fetchCalls.get(), "a failed automatic check backs off for an hour")
        } finally {
            u.close()
        }
    }

    // issue: SF-103
    @Test fun aFailedAutomaticCheckIsTriedAgainAfterAnHourAndTheDailyTimeIsKeptForSuccess() {
        var now = 1_000_000_000L
        var fail = true
        var calls = 0
        val settings = MemorySettings()
        val u = GitHubUpdater(
            GitHubUpdater.REPO, "1.0.0", UpdatePlatform.ANDROID, settings, installer,
            fetch = { calls++; if (fail) throw IOException("offline"); release("1.0.0") },
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            clock = { now },
        )
        try {
            u.onForeground()
            assertEquals(1, calls)
            assertEquals(null, settings.getString("update.lastCheck"), "a failed attempt is not a check")
            now += 60_000L
            u.onForeground()
            assertEquals(1, calls, "no new attempt a minute after the failure")
            now += 61 * 60_000L
            u.onForeground()
            assertEquals(2, calls, "tried again after the backoff, not a day later")
            fail = false
            now += 61 * 60_000L
            u.onForeground()
            assertEquals(3, calls)
            assertTrue(settings.getString("update.lastCheck") != null, "a check that got an answer is recorded")
            now += 2 * 60 * 60_000L
            u.onForeground()
            assertEquals(3, calls, "once a day after a success")
            now += 24 * 60 * 60_000L
            u.onForeground()
            assertEquals(4, calls)
        } finally {
            u.close()
        }
    }

    // issue: SF-103
    @Test fun aFailedManualCheckDoesNotHoldBackTheAutomaticOnes() {
        var fail = true
        var calls = 0
        val settings = MemorySettings()
        val u = GitHubUpdater(
            GitHubUpdater.REPO, "1.0.0", UpdatePlatform.ANDROID, settings, installer,
            fetch = { calls++; if (fail) throw IOException("offline"); release("1.0.0") },
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            clock = { 1_000_000_000L },
        )
        try {
            u.checkNow()
            assertEquals(1, calls)
            u.onForeground()
            assertEquals(2, calls, "the person's own failed check does not suppress the automatic one")
        } finally {
            u.close()
        }
    }
}
