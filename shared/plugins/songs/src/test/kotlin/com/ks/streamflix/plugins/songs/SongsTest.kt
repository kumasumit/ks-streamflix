package com.ks.streamflix.plugins.songs

import com.ks.streamflix.server.domain.NameParser
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SongsTest {
    @Test fun tagsAreReadFromTheContainerWithACover() {
        val facts = songFacts(
            Path.of("/m/x.mp3"),
            """{"streams":[{"codec_type":"audio"},{"codec_type":"video","disposition":{"attached_pic":1}}],
               "format":{"duration":"201.5","tags":{"TITLE":"Dawn","artist":"Asha","album_artist":"Various","album":"Morning","track":"3/12","disc":"2/2","date":"2019-04-01"}}}""",
        )
        assertEquals(SongFacts("Dawn", "Asha", "Various", "Morning", 2, 3, 2019, 201_500, true), facts)
    }

    @Test fun oggKeepsItsTagsOnTheStream() {
        val facts = songFacts(Path.of("/m/x.opus"), """{"streams":[{"codec_type":"audio","tags":{"Title":"Rain","ARTIST":"Ravi","TRACKNUMBER":"7"}}],"format":{}}""")
        assertEquals("Rain", facts.title)
        assertEquals("Ravi", facts.albumArtist)
        assertEquals(7, facts.track)
        assertFalse(facts.hasCover)
    }

    @Test fun aFileWithoutTagsIsNamedByItsFile() {
        val facts = songFacts(Path.of("/m/Old Songs/04 - River Song.flac"), null)
        assertEquals("River Song", facts.title)
        assertEquals(4, facts.track)
        assertEquals(null, facts.album)
        assertTrue("flac" in NameParser.songExtensions)
    }

    private fun song(path: String, album: String? = null, artist: String? = null, disc: Int? = null, track: Int? = null) =
        SongFile(Path.of(path), SongFacts(path.substringAfterLast('/'), artist, artist, album, disc, track, null, null, false))

    @Test fun albumsPlayInDiscAndTrackOrder() {
        val albums = albumsOf(
            listOf(
                song("/m/a/c.mp3", "Morning", "Asha", disc = 2, track = 1),
                song("/m/a/b.mp3", "Morning", "Asha", disc = 1, track = 10),
                song("/m/a/a.mp3", "morning", "asha", disc = 1, track = 2),
                song("/m/a/z.mp3", "Morning", "Asha", disc = 1),
                // The same name by another artist is another album.
                song("/m/b/d.mp3", "Morning", "Ravi", track = 1),
                song("/m/Loose/two.mp3"),
                song("/m/Loose/one.mp3"),
            ),
        )
        assertEquals(listOf("Loose", "Morning", "Morning"), albums.map { it.title })
        assertEquals(listOf("one.mp3", "two.mp3"), albums[0].songs.map { it.facts.title })
        assertEquals(listOf("a.mp3", "b.mp3", "z.mp3", "c.mp3"), albums[1].songs.map { it.facts.title })
        assertEquals("Ravi", albums[2].artist)
    }
}
