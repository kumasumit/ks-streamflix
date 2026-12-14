package com.ks.streamflix.plugins.users

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.DeviceProfiles
import com.ks.streamflix.api.NewUser
import com.ks.streamflix.api.ProfileList
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.UserList
import com.ks.streamflix.api.UserSettings
import com.ks.streamflix.api.UsersApi
import com.ks.streamflix.server.TestServer
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileAvatarsTest {
    private inline fun <reified T> String.decode(): T = ApiV1.json.decodeFromString(this)
    private inline fun <reified T> T.json(): String = ApiV1.json.encodeToString(this)

    private fun pngBytes(width: Int, height: Int, color: Color = Color.BLUE): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.color = color
        g.fillRect(0, 0, width, height)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    /** Creates a JPEG with an injected APP1 EXIF Orientation tag (1..8) and a marker comment. */
    private fun jpegWithExifOrientation(width: Int, height: Int, orientation: Int): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        // Top half red, bottom half green so rotation is verifiable by pixel color!
        g.color = Color.RED
        g.fillRect(0, 0, width, height / 2)
        g.color = Color.GREEN
        g.fillRect(0, height / 2, width, height - height / 2)
        g.dispose()
        val raw = ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
        // Build minimal little-endian TIFF APP1 Exif segment with IFD0 tag 0x0112 = orientation.
        val exif = ByteArrayOutputStream().apply {
            write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0)) // TIFF header, IFD0 @ 8
            write(byteArrayOf(1, 0)) // 1 entry
            write(byteArrayOf(0x12, 0x01)) // Tag 0x0112 (Orientation)
            write(byteArrayOf(3, 0)) // Type SHORT
            write(byteArrayOf(1, 0, 0, 0)) // Count 1
            write(byteArrayOf(orientation.toByte(), 0, 0, 0)) // Value
            write(byteArrayOf(0, 0, 0, 0)) // Next IFD = 0
        }.toByteArray()
        val segLen = exif.size + 2
        return ByteArrayOutputStream().apply {
            write(raw, 0, 2) // SOI FF D8
            write(0xFF); write(0xE1) // APP1
            write((segLen ushr 8) and 0xFF); write(segLen and 0xFF)
            write(exif)
            write(raw, 2, raw.size - 2)
        }.toByteArray()
    }

    private fun multipart(boundary: String, csrf: String, id: Long, filename: String, contentType: String, fileBytes: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            fun field(name: String, value: String) {
                write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
            }
            field("csrf", csrf)
            field("id", id.toString())
            write("--$boundary\r\nContent-Disposition: form-data; name=\"avatar\"; filename=\"$filename\"\r\nContent-Type: $contentType\r\n\r\n".toByteArray())
            write(fileBytes)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()

    @Test fun uploadOrientsCropsStripsExifAndServesWithEtagAndRemoteAllowlist() {
        lateinit var core: Core
        val probe = object : ServerPlugin {
            override val id = "avatar-probe"
            override fun install(context: PluginContext) { core = context.core }
        }
        val data = Files.createTempDirectory("sf-avatars")
        val plugin = UsersPlugin(profiles = true, pinIterations = 1_000)
        TestServer(data, listOf(plugin, probe)).use { s ->
            s.setupOwner()
            // Remote access allowlist must include GET .../avatar (and never PUT/DELETE).
            assertTrue(core.allowsRemote("GET", ProfilesApi.avatar(1)), "GET avatar must be open to remote")
            assertFalse(core.allowsRemote("PUT", ProfilesApi.avatar(1)), "PUT avatar must not be open to remote")
            assertFalse(core.allowsRemote("DELETE", ProfilesApi.avatar(1)), "DELETE avatar must not be open to remote")

            val ownerId = s.send(UsersApi.BASE).body().decode<UserList>().users.single().id
            val guestId = s.send(UsersApi.BASE, "POST", NewUser("Guest", "").json()).body().decode<UserSettings>().id

            // Upload a rectangular 120×60 JPEG with EXIF Orientation 6 (90° CW):
            // top half red, bottom half green -> rotated 90° CW puts red on right, green on left!
            val exifJpeg = jpegWithExifOrientation(120, 60, orientation = 6)
            assertEquals(6, Avatars.jpegExifOrientation(exifJpeg))
            val putReq = HttpRequest.newBuilder(URI("${s.base}${ProfilesApi.avatar(ownerId)}"))
                .header("Authorization", "Bearer ${s.token}")
                .header("Content-Type", "image/jpeg")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(exifJpeg)).build()
            val putRes = s.http.send(putReq, HttpResponse.BodyHandlers.ofString())
            assertEquals(200, putRes.statusCode(), putRes.body())
            val version = putRes.body().decode<UserSettings>().avatar
            assertNotNull(version)
            assertTrue(version.startsWith("img-"), version)

            // Paired device allowed only ownerId (not guestId) fetches owner's avatar BEFORE choosing any profile!
            val (devId, cred) = runBlocking { s.server.auth.addDevice(ownerId, "Living Room TV") }
            val devClient = s.pinnedClient()
            val profiles = devClient.send(
                HttpRequest.newBuilder(URI("${s.networkBase}${ProfilesApi.BASE}")).header("Authorization", "Bearer $cred").build(),
                HttpResponse.BodyHandlers.ofString(),
            ).body().decode<ProfileList>().profiles
            assertEquals(version, profiles.single { it.id == ownerId }.avatar)

            val imgRes = devClient.send(
                HttpRequest.newBuilder(URI("${s.networkBase}${ProfilesApi.avatar(ownerId)}?v=$version")).header("Authorization", "Bearer $cred").build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )
            assertEquals(200, imgRes.statusCode())
            assertEquals("\"$version\"", imgRes.headers().firstValue("ETag").orElse(""))
            assertContains(imgRes.headers().firstValue("Cache-Control").orElse(""), "immutable")
            val servedBytes = imgRes.body()
            // EXIF stripped, square 256×256, rotated upright (left pixel green, right pixel red).
            assertEquals(1, Avatars.jpegExifOrientation(servedBytes), "EXIF orientation should be stripped")
            assertFalse("Exif" in String(servedBytes, Charsets.ISO_8859_1), "no Exif segment in stored avatar")
            val decoded = ImageIO.read(ByteArrayInputStream(servedBytes))
            assertEquals(256, decoded.width)
            assertEquals(256, decoded.height)
            val leftPixel = Color(decoded.getRGB(32, 128))
            val rightPixel = Color(decoded.getRGB(224, 128))
            assertTrue(leftPixel.green > leftPixel.red + 80, "left should be green after 90° CW rotation: $leftPixel")
            assertTrue(rightPixel.red > rightPixel.green + 80, "right should be red after 90° CW rotation: $rightPixel")

            // If-None-Match returns 304 Not Modified.
            val notMod = devClient.send(
                HttpRequest.newBuilder(URI("${s.networkBase}${ProfilesApi.avatar(ownerId)}"))
                    .header("Authorization", "Bearer $cred")
                    .header("If-None-Match", "\"$version\"").build(),
                HttpResponse.BodyHandlers.discarding(),
            )
            assertEquals(304, notMod.statusCode())

            // Set preset on guest; device without access to guest gets 404 (no leak).
            val presetReq = HttpRequest.newBuilder(URI("${s.base}${ProfilesApi.avatar(guestId)}"))
                .header("Authorization", "Bearer ${s.token}")
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("""{"preset":"preset:indigo"}""")).build()
            assertEquals(200, s.http.send(presetReq, HttpResponse.BodyHandlers.ofString()).statusCode())
            assertEquals(
                404,
                devClient.send(
                    HttpRequest.newBuilder(URI("${s.networkBase}${ProfilesApi.avatar(guestId)}")).header("Authorization", "Bearer $cred").build(),
                    HttpResponse.BodyHandlers.discarding(),
                ).statusCode(),
            )
            // Once allowed, device gets 256×256 PNG for the preset.
            assertEquals(204, s.send(ProfilesApi.device(devId), "PUT", DeviceProfiles(listOf(guestId)).json()).statusCode())
            val presetImg = devClient.send(
                HttpRequest.newBuilder(URI("${s.networkBase}${ProfilesApi.avatar(guestId)}")).header("Authorization", "Bearer $cred").build(),
                HttpResponse.BodyHandlers.ofByteArray(),
            )
            assertEquals(200, presetImg.statusCode())
            assertEquals("image/png", presetImg.headers().firstValue("Content-Type").orElse(""))
            val presetBmp = ImageIO.read(ByteArrayInputStream(presetImg.body()))
            assertEquals(256 to 256, presetBmp.width to presetBmp.height)

            // Reject invalid format and > 5 MB uploads.
            val badFmt = HttpRequest.newBuilder(URI("${s.base}${ProfilesApi.avatar(ownerId)}"))
                .header("Authorization", "Bearer ${s.token}")
                .PUT(HttpRequest.BodyPublishers.ofByteArray("not an image".toByteArray())).build()
            assertEquals(400, s.http.send(badFmt, HttpResponse.BodyHandlers.ofString()).statusCode())
            val tooBig = HttpRequest.newBuilder(URI("${s.base}${ProfilesApi.avatar(ownerId)}"))
                .header("Authorization", "Bearer ${s.token}")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(ByteArray(Avatars.MAX_BYTES + 10))).build()
            assertEquals(400, s.http.send(tooBig, HttpResponse.BodyHandlers.ofString()).statusCode())

            // Backup inclusion: storedData exports avatars.json with embedded Base64 and restores cleanly on a fresh dir.
            val usersDir = data.resolve("plugins/users")
            val stored = plugin.storedData(usersDir, null)
            assertTrue(stored.settings.any { it.file == "avatars.json" })
            assertTrue("avatars" in stored.replaced)
            val exported = stored.settings.first { it.file == "avatars.json" }.read(false)
            assertNotNull(exported)
            assertContains(exported.decodeToString(), "imageBase64")

            val restoredDir = Files.createTempDirectory("sf-avatars-restored")
            Files.write(restoredDir.resolve("avatars.json"), exported)
            val restored = Avatars(core, restoredDir)
            val restoredImg = runBlocking { restored.read(ownerId) }
            assertNotNull(restoredImg)
            assertEquals(version, restoredImg.version)
            assertTrue(Files.isRegularFile(restoredDir.resolve("avatars/$ownerId-$version.jpg")))

            // Delete avatar -> 404 and file removed.
            assertEquals(204, s.send(ProfilesApi.avatar(ownerId), "DELETE").statusCode())
            assertEquals(404, s.bytes(ProfilesApi.avatar(ownerId)).statusCode())
            assertFalse(Files.exists(usersDir.resolve("avatars/$ownerId-$version.jpg")))
        }
    }

    // issue: SF-093
    @Test fun aWebpAvatarIsConvertedWithAnEncoderTheBundledFfmpegHas() {
        // The desktop apps' bundled FFmpeg writes MJPEG only (no PNG encoder): the command must ask for nothing else.
        val cmd = Avatars.webpToJpegCommand("ffmpeg", "in.webp", "out.jpg")
        assertTrue(cmd.windowed(2).any { it == listOf("-c:v", "mjpeg") }, "writes MJPEG: $cmd")
        assertEquals("out.jpg", cmd.last())
        assertFalse(cmd.any { it.contains("png", ignoreCase = true) }, "no PNG anywhere: $cmd")
        // With a real FFmpeg on the test machine, a 64x48 WebP becomes a 256x256 JPEG avatar.
        if (com.ks.streamflix.ffmpeg.Ffmpeg.locate().ffmpeg == null) return
        val webp = java.util.Base64.getDecoder().decode(WEBP_64X48)
        val img = ImageIO.read(ByteArrayInputStream(Avatars.processUpload(webp)))
        assertEquals(256, img.width)
        assertEquals(256, img.height)
    }

    @Test fun deletedProfileAvatarIsRemovedAndNeverInheritedByReusedId() = TestServer(plugins = listOf(UsersPlugin(true, pinIterations = 1_000))).use { s ->
        s.setupOwner()
        val guestId = s.send(UsersApi.BASE, "POST", NewUser("Guest", "").json()).body().decode<UserSettings>().id
        val putReq = HttpRequest.newBuilder(URI("${s.base}${ProfilesApi.avatar(guestId)}"))
            .header("Authorization", "Bearer ${s.token}")
            .header("Content-Type", "image/png")
            .PUT(HttpRequest.BodyPublishers.ofByteArray(pngBytes(80, 80, Color.MAGENTA))).build()
        val version = s.http.send(putReq, HttpResponse.BodyHandlers.ofString()).body().decode<UserSettings>().avatar
        assertNotNull(version)
        assertEquals(200, s.bytes(ProfilesApi.avatar(guestId)).statusCode())

        assertEquals(204, s.send(UsersApi.user(guestId), "DELETE").statusCode())
        Thread.sleep(5)
        val reused = s.send(UsersApi.BASE, "POST", NewUser("Newcomer", "").json()).body().decode<UserSettings>()
        assertEquals(guestId, reused.id, "SQLite reuses the freed rowid")
        assertNull(reused.avatar, "new profile must never inherit previous user's avatar")
        assertEquals(404, s.bytes(ProfilesApi.avatar(reused.id)).statusCode())
    }

    @Test fun dashboardUploadCsrfCspConfirmAndUxElements() = TestServer(plugins = listOf(UsersPlugin(true, pinIterations = 1_000))).use { s ->
        s.setupOwner()
        val ownerId = s.send(UsersApi.BASE).body().decode<UserList>().users.single().id
        val guestId = s.send(UsersApi.BASE, "POST", NewUser("Kid", "").json()).body().decode<UserSettings>().id
        val csrf = "abcdefghijklmnopqrstuvwx"
        val cookies = "sf_session=${s.token}; sf_csrf=$csrf"

        // Check CSP, expandable cards, theme sync, delete confirm, and "All libraries" sync script.
        val pageRes = s.send("/plugins/users", headers = mapOf("Cookie" to cookies))
        assertEquals(200, pageRes.statusCode())
        val csp = pageRes.headers().firstValue("Content-Security-Policy").orElse("")
        assertContains(csp, "img-src 'self'")
        assertContains(csp, "frame-ancestors 'none'")
        val html = pageRes.body()
        assertContains(html, "<details class=card>")
        assertContains(html, "localStorage.getItem('theme')")
        assertContains(html, "data-libs")
        assertContains(html, "onsubmit=\"return confirm(")
        assertContains(html, "preset:indigo")

        // Multipart upload with wrong CSRF token -> 403.
        val boundary = "----sfTestBoundary"
        val badCsrfBody = multipart(boundary, "wrong-csrf-token", ownerId, "pic.png", "image/png", pngBytes(64, 64))
        val badRes = s.http.send(
            HttpRequest.newBuilder(URI("${s.base}/plugins/users/avatar"))
                .header("Cookie", cookies)
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(badCsrfBody)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(403, badRes.statusCode())

        // Multipart upload with foreign Origin -> 403.
        val validBody = multipart(boundary, csrf, ownerId, "pic.png", "image/png", pngBytes(64, 64))
        val badOriginRes = s.http.send(
            HttpRequest.newBuilder(URI("${s.base}/plugins/users/avatar"))
                .header("Cookie", cookies)
                .header("Origin", "https://evil.example")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(validBody)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(403, badOriginRes.statusCode())

        // Valid multipart upload -> 302 to ?saved=avatar and confirmation banner shown.
        val okRes = s.http.send(
            HttpRequest.newBuilder(URI("${s.base}/plugins/users/avatar"))
                .header("Cookie", cookies)
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(validBody)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(302, okRes.statusCode())
        assertEquals("/plugins/users?saved=avatar", okRes.headers().firstValue("Location").orElse(""))
        val savedPage = s.send("/plugins/users?saved=avatar", headers = mapOf("Cookie" to cookies)).body()
        assertContains(savedPage, "Picture updated.")
        assertContains(savedPage, "${ProfilesApi.avatar(ownerId)}?v=img-")

        // Preset form post & Hindi rendering.
        val presetForm = "csrf=$csrf&id=$guestId&preset=${URLEncoder.encode("preset:coral", Charsets.UTF_8)}"
        val presetRes = s.http.send(
            HttpRequest.newBuilder(URI("${s.base}/plugins/users/avatar"))
                .header("Cookie", cookies)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(presetForm)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(302, presetRes.statusCode())
        assertEquals("/plugins/users?saved=avatar", presetRes.headers().firstValue("Location").orElse(""))
        val hiPage = s.send("/plugins/users?saved=avatar", headers = mapOf("Cookie" to cookies, "Accept-Language" to "hi")).body()
        assertContains(hiPage, "तस्वीर अपडेट हो गई।")
        assertContains(hiPage, "तस्वीर हटाएं")
    }

    private companion object {
        /** A 64x48 WebP test picture (made with cwebp from an FFmpeg test source). */
        const val WEBP_64X48 = "UklGRsADAABXRUJQVlA4ILQDAAAwFwCdASpAADAAPpFAmkmlo6KhKqgAsBIJbACdMoRwN7N5jFP/q/4D3HE0nXH+085f+A9jv/g9QD/R9AD9gPUB+pv+3/wHui/2z9XvcB5rv9J9U7+4exf+rvsS/rl6SP7M/Bb+5f7ge1FmgH9N6sfQHofzAHeA2di5iZNJQ/9APTZ/xv7Z+Lvt3+ffYI/Tjq9CURzj7ldqSUJqTzocbFX285hY51kiPbdz+nIrXXe0/QrHYa5mbuLveyN36tc/w49oeAD8z2lMtqoBw2QtSxrJusIWMT4UiVGEQRXblBgyqZ+Xuwb1eqBM4PpaAf4f96nToyGg54Bc1bOsXMUq59yczp9cffYqg0AK+ZvxU2dckT7/xJrZYhW8Szom4nihqlBWu58V9xyQmfmfTh/KkYXFLiP6+HYVH21omL00igZTRTPsNPLrk0rJwPGmVd6KQsSz3f7woBw1o/B1IJXQP/HxUlnEkI6QYr8HEOK+g/GZBg8k0t0j0rWWIAdtDaN5TEUVN552lSD0de+SC1T7+98EWu34vm7zfMdQrL21FlqFJP0yL0mr+kGfYJzZ+0CEOOycRz0h8QUzg3mc4WoV0fT9lukiXkD4iRzVB6Qr8QOJCPrp2V85rPng5FLaKqCi7b+MuosQjUMYOHfnxPAjtOJecFaf92vl7Tte+IlGvEg76rDkay736vvpfxNQpDVJ8LFQsg+4yGfSbBVnnvMpOBEvXA7s2VXB5ErCGBhvj5SYtgThRQaHGP1h9jwb2gONpTqk6pPCiJkmb5Bapeu/CWl/3IGsH/cH8N3DcDF1ftqfODGwcju6PUExzGtCT6trkLPoNFO+QYaDFMS+wAVcunl5pBvBy2m4KkJ9cWOT117QPN3pxYZugD+FfT9oy50obNbLM6VfN2RCzVnskWCxFV2IyIufloShn7JPTY5wAhd4CTGBDQPedIG/C6XR/56PMTqJvlE7/AaYDpA1/oAn0HuD0t00XjvM2ue7QI0OWb+Hd24+uySPtmo/bDLlCqBrj198P2iwuAuGwXmjShttc0RYxMXG7bh66wCfkOBxQG+C5vPGz/hMk4GG/hFBn2hmhX+UQSlV2jJSKT6SUKveanScUYuTB1K4VBNNSaRcBSkCpsUXRL5jn/gCUMJBPjmP1Gd4D9fwxIhtzP8+0JLIe+Ab2aRrMjgc5PUUsRXp4cx3aXF1lHr96BedTi/6FCpO6ZZMJUmFOMSlEwTxSbVRpSDbXlLUBfJqvCT4HpfyPLwzVz3v+AA="
    }
}
