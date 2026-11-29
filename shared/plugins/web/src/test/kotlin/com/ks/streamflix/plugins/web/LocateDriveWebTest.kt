package com.ks.streamflix.plugins.web

import com.ks.streamflix.server.ServerConfig
import com.ks.streamflix.server.StreamflixServer
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** "Locate Drive" and the network-share notes on the dashboard (phase 2, train C; specs/drives.md). */
class LocateDriveWebTest {
    private class Site(trainC: Boolean) : AutoCloseable {
        val server = StreamflixServer(
            ServerConfig(Files.createTempDirectory("sf-web"), port = 0, host = "127.0.0.1", name = "test", passwordIterations = 1_000),
            listOf(WebPlugin(trainC = trainC)),
        )
        private val base = "http://127.0.0.1:${server.start().local}"
        private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
        private val cookies = LinkedHashMap<String, String>()
        var csrf = ""

        private fun send(request: HttpRequest.Builder): HttpResponse<String> {
            if (cookies.isNotEmpty()) request.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
            response.headers().allValues("Set-Cookie").forEach { val pair = it.substringBefore(';'); cookies[pair.substringBefore('=')] = pair.substringAfter('=') }
            Regex("name=csrf value=\"([^\"]+)\"").find(response.body())?.let { csrf = it.groupValues[1] }
            return response
        }

        fun get(path: String) = send(HttpRequest.newBuilder(URI("$base$path")).header("Accept-Language", "en"))

        fun post(path: String, form: Map<String, String>) = send(
            HttpRequest.newBuilder(URI("$base$path")).header("Content-Type", "application/x-www-form-urlencoded").header("Accept-Language", "en")
                .POST(HttpRequest.BodyPublishers.ofString((form + ("csrf" to csrf)).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" })),
        )

        /** An owner, signed in, with one library of one film; returns the film's folder. */
        fun library(): Path {
            get("/setup")
            post("/setup", mapOf("name" to "owner", "password" to "secret-pass"))
            get("/")
            val folder = Files.createDirectory(Files.createTempDirectory("sf-media").resolve("Cinema"))
            Files.write(folder.resolve("The Long Road (2019).mp4"), ByteArray(1000) { 5 })
            post("/libraries", mapOf("name" to "Films", "kind" to "movies", "folder" to folder.toString()))
            return folder.toRealPath()
        }

        override fun close() = server.close()
    }

    @Test
    fun `without train C there is no Locate Drive and no note`() = Site(trainC = false).use { site ->
        val folder = site.library()
        Files.move(folder, folder.resolveSibling("Moved"))
        val home = site.get("/").body()
        assertFalse("locate" in home)
        assertFalse("share" in home)
        assertFalse("share" in site.get("/folders?path=").body())
        assertEquals(404, site.get("/libraries/1/locate?n=0").statusCode())
        assertEquals(404, site.post("/libraries/1/locate", mapOf("from" to folder.toString(), "folder" to folder.toString())).statusCode())
    }

    @Test
    fun `a missing folder is pointed at its new place from the dashboard`() = Site(trainC = true).use { site ->
        val folder = site.library()
        val present = site.get("/").body()
        assertContains(present, "Network shares (SMB, NFS and the like)")
        assertFalse("/locate?n=" in present, "nothing to locate")
        assertEquals(302, site.get("/libraries/1/locate?n=0").statusCode())
        assertFalse("\"share\"" in site.get("/folders?path=").body(), "the home folder is local")

        val moved = Files.move(folder, folder.resolveSibling("Moved"))
        assertContains(site.get("/").body(), "href=\"/libraries/1/locate?n=0\">Locate Drive…</a>")
        assertContains(site.get("/libraries/1/locate?n=0").body(), "name=from value=\"$folder\"")

        val wrong = Files.createTempDirectory("sf-wrong")
        val refused = site.post("/libraries/1/locate", mapOf("from" to folder.toString(), "folder" to wrong.toString()))
        assertEquals(409, refused.statusCode())
        assertContains(refused.body(), "Files not found: 1; found: 0.")
        assertContains(refused.body(), "The Long Road (2019).mp4")
        assertEquals(listOf(folder.toString()), kotlinx.coroutines.runBlocking { site.server.libraries.library(1).folders })

        val found = site.post("/libraries/1/locate", mapOf("from" to folder.toString(), "folder" to moved.toString()))
        assertContains(found.body(), "Folder found. Items kept: 1; under a new name: 0.")
        assertEquals(listOf(moved.toString()), kotlinx.coroutines.runBlocking { site.server.libraries.library(1).folders })
    }

    @Test
    fun `network shares are told apart as far as the JDK can`() {
        fun mac(type: String?) = isNetworkShare("/Volumes/x", windows = false) { type }
        assertEquals(listOf(true, true, false, false), listOf(mac("smbfs"), mac("nfs"), mac("apfs"), mac(null)))
        fun windows(path: String) = isNetworkShare(path, windows = true) { error("not asked") }
        assertEquals(true, windows("\\\\nas\\films"))
        assertEquals(true, windows("\\\\?\\UNC\\nas\\films"))
        assertEquals(false, windows("\\\\?\\C:\\films"))
        assertEquals(false, windows("Z:\\films"))
    }
}
