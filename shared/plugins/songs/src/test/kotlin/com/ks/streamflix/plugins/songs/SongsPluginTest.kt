package com.ks.streamflix.plugins.songs

import com.ks.streamflix.api.AlbumSongs
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.DetailsApi
import com.ks.streamflix.api.ItemDetails
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.PlaylistList
import com.ks.streamflix.api.PlaylistSongs
import com.ks.streamflix.api.Session
import com.ks.streamflix.api.SongAlbumList
import com.ks.streamflix.api.SongArtistList
import com.ks.streamflix.api.SongEntry
import com.ks.streamflix.api.SongFolderList
import com.ks.streamflix.api.SongPage
import com.ks.streamflix.api.SongsApi
import com.ks.streamflix.ffmpeg.Ffmpeg
import com.ks.streamflix.server.TestServer
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString

/** The API against a real server and real, tiny music files (skipped without FFmpeg). */
class SongsPluginTest {
    private val ffmpeg = Ffmpeg.locate()

    private inline fun <reified T> TestServer.read(path: String): T {
        val r = send(path)
        assertEquals(200, r.statusCode(), "$path: ${r.body()}")
        return ApiV1.json.decodeFromString<T>(r.body())
    }

    /** A second of silence with tags; with [cover], an M4A or MP3 carries that picture. */
    private fun song(file: Path, tags: Map<String, String>, cover: Path? = null) {
        Files.createDirectories(file.parent)
        val args = mutableListOf("-f", "lavfi", "-i", "anullsrc=r=22050:cl=mono")
        if (cover != null) args += listOf("-i", cover.toString(), "-map", "0:a", "-map", "1:v", "-c:v", "mjpeg", "-disposition:v", "attached_pic")
        args += listOf("-t", "1")
        tags.forEach { (k, v) -> args += listOf("-metadata", "$k=$v") }
        args += listOf("-y", file.toString())
        runBlocking { ffmpeg.ffmpegOutput(args, timeoutSeconds = 60) }
        check(Files.size(file) > 0) { "no $file" }
    }

    private fun picture(file: Path): Path {
        Files.createDirectories(file.parent)
        runBlocking { ffmpeg.ffmpegOutput(listOf("-f", "lavfi", "-i", "color=c=red:s=64x64", "-frames:v", "1", "-update", "1", "-y", file.toString()), timeoutSeconds = 60) }
        return file
    }

    // issue: SF-020
    @Test fun albumsArtistsFoldersCoversAndPlaylists() {
        if (ffmpeg.ffmpeg == null) return println("skipped: no FFmpeg")
        val media = Files.createTempDirectory("sf-songs")
        val art = picture(Files.createTempDirectory("sf-art").resolve("art.jpg"))
        song(media.resolve("Asha/Morning/b.mp3"), mapOf("title" to "Dawn", "artist" to "Asha", "album" to "Morning", "track" to "2"))
        song(media.resolve("Asha/Morning/a.mp3"), mapOf("title" to "Wake", "artist" to "Asha", "album" to "Morning", "track" to "1"), cover = art)
        song(media.resolve("Ravi/rain.flac"), mapOf("title" to "Rain", "artist" to "Ravi"))
        picture(media.resolve("Ravi/Folder.jpg"))
        Files.write(media.resolve("Ravi/dance.mp4"), ByteArray(200))

        TestServer(plugins = listOf(SongsPlugin(ffmpeg))).use { s ->
            s.setupOwner()
            val library = runBlocking { s.server.ensureLibrary("Music", LibraryKind.SONGS, media.toString()).also { s.server.libraries.scan(it.id) } }

            // Only an app that asks is told of a songs library: an older one cannot read its kind.
            assertTrue(s.read<LibraryList>(ApiV1.LIBRARIES).libraries.isEmpty())
            assertTrue(s.read<LibraryList>("${ApiV1.LIBRARIES}?${ApiV1.WITH_PHOTOS}").libraries.isEmpty())
            assertEquals(1, s.read<LibraryList>("${ApiV1.LIBRARIES}?${ApiV1.WITH_PHOTOS}&${ApiV1.WITH_SONGS}").libraries.size)

            val end = System.currentTimeMillis() + 60_000
            while (s.read<SongPage>(SongsApi.SONGS).songs.size < 4) {
                check(System.currentTimeMillis() < end) { "not indexed" }
                Thread.sleep(50)
            }
            val songs = s.read<SongPage>(SongsApi.SONGS).songs
            assertEquals(listOf("dance", "Dawn", "Rain", "Wake"), songs.map { it.title })
            assertEquals(ItemKind.MUSIC_VIDEO, songs.first().item.kind)
            assertEquals(ItemKind.SONG, songs.last().item.kind)
            val first = s.read<SongPage>("${SongsApi.SONGS}?limit=3")
            assertEquals(3, first.nextOffset)
            assertEquals(listOf("Wake"), s.read<SongPage>("${SongsApi.SONGS}?limit=3&offset=3").songs.map { it.title })

            val albums = s.read<SongAlbumList>(SongsApi.ALBUMS).albums
            val morning = albums.single { it.title == "Morning" }
            assertEquals(listOf("Wake", "Dawn"), s.read<AlbumSongs>(SongsApi.album(morning.id)).songs.map { it.title })
            assertEquals("Asha", morning.artist)
            assertEquals(listOf("Asha", "Ravi"), s.read<SongArtistList>(SongsApi.ARTISTS).artists.map { it.name })
            assertEquals(1, s.read<SongAlbumList>("${SongsApi.ALBUMS}?artist=asha").albums.size)

            val folders = s.read<SongFolderList>(SongsApi.FOLDERS).folders
            assertEquals(listOf("Asha/Morning", "Ravi"), folders.map { it.folder })
            val ravi = URLEncoder.encode("Ravi", Charsets.UTF_8)
            assertEquals(listOf("dance", "Rain"), s.read<SongPage>("${SongsApi.SONGS}?library=${library.id}&folder=$ravi").songs.map { it.title })
            assertEquals(404, s.send("${SongsApi.SONGS}?library=${library.id}&folder=..").statusCode())

            // The cover inside the file, and the picture in the folder.
            val wake = songs.last().item.id
            val rain = songs.single { it.title == "Rain" }.item.id
            for (id in listOf(wake, rain)) assertEquals(200, s.bytes(DetailsApi.image(id, ImageKind.POSTER, 160)).statusCode(), "cover of $id")
            // The details name the song by its tag, not its file ("a.mp3"): home cards show that.
            assertEquals("Wake", s.read<ItemDetails>(DetailsApi.details(wake)).title)
            // One song by its item id, with its tags (a song opened from a card plays under these); an unknown id is not found.
            val one = s.read<SongEntry>(SongsApi.song(wake))
            assertEquals("Wake", one.title)
            assertEquals("Asha", one.artist)
            assertEquals("Morning", one.album)
            assertEquals(404, s.send(SongsApi.song(999_999)).statusCode())
            // The song's own file plays, with a sound type.
            assertEquals("audio/mpeg", s.bytes(ApiV1.stream(wake)).headers().firstValue("content-type").get())

            val made = s.send(SongsApi.PLAYLISTS, "POST", """{"name":" Road "}""")
            assertEquals(201, made.statusCode())
            val id = s.read<PlaylistList>(SongsApi.PLAYLISTS).playlists.single().id
            fun listed() = s.read<PlaylistSongs>(SongsApi.playlistSongs(id)).songs.map { it.item.id }
            s.send(SongsApi.playlistSongs(id), "POST", """{"itemIds":[$rain,$wake]}""")
            s.send(SongsApi.playlistSongs(id), "POST", """{"itemIds":[$wake]}""")
            assertEquals(listOf(rain, wake), listed())
            s.send(SongsApi.playlistSongs(id), "PUT", """{"itemIds":[$wake,$rain]}""")
            assertEquals(listOf(wake, rain), listed())
            assertEquals(204, s.send(SongsApi.playlistSong(id, wake), "DELETE").statusCode())
            assertEquals(listOf(rain), listed())
            assertEquals(404, s.send(SongsApi.playlistSongs(id), "POST", """{"itemIds":[999999]}""").statusCode())
            assertEquals(400, s.send(SongsApi.playlist(id), "PUT", """{"name":" "}""").statusCode())

            // A playlist is its user's own.
            runBlocking { s.server.auth.addUser("guest", "guest-pass-1") }
            val owner = s.token
            s.token = ApiV1.json.decodeFromString<Session>(
                s.send(ApiV1.LOGIN, "POST", ApiV1.json.encodeToString(Credentials("guest", "guest-pass-1"))).body(),
            ).token
            assertTrue(s.read<PlaylistList>(SongsApi.PLAYLISTS).playlists.isEmpty())
            assertEquals(404, s.send(SongsApi.playlistSongs(id)).statusCode())
            assertEquals(404, s.send(SongsApi.playlist(id), "DELETE").statusCode())
            s.token = owner
            assertEquals(204, s.send(SongsApi.playlist(id), "DELETE").statusCode())
        }
    }
}
