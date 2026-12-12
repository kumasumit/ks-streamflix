package com.ks.streamflix.server

import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.domain.NameParser
import com.ks.streamflix.server.domain.ParsedName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NameParserTest {
    private fun movie(vararg path: String) = NameParser.parse(path.toList(), LibraryKind.MOVIES)
    private fun show(vararg path: String) = NameParser.parse(path.toList(), LibraryKind.SHOWS)

    @Test fun filmWithYearInBrackets() =
        assertEquals(ParsedName(ItemKind.MOVIE, "The Long Road", 2019), movie("The Long Road (2019).mkv"))

    @Test fun filmWithDotsAndReleaseTags() =
        assertEquals(ParsedName(ItemKind.MOVIE, "The Long Road", 2019), movie("The.Long.Road.2019.1080p.BluRay.x264.mkv"))

    @Test fun filmNamedByItsFolder() =
        assertEquals(ParsedName(ItemKind.MOVIE, "Quiet Hills", 2008), movie("Quiet Hills (2008)", "qh-1080p.mp4"))

    @Test fun titleThatIsAYearKeepsIt() =
        assertEquals(ParsedName(ItemKind.MOVIE, "2001 A Space Trip", 1968), movie("2001 A Space Trip (1968).mkv"))

    @Test fun titleStartingWithATagWord() =
        assertEquals(ParsedName(ItemKind.MOVIE, "DTS Test", 2025), movie("DTS Test (2025)", "DTS Test (2025).mkv"))

    @Test fun filmWithoutYear() =
        assertEquals(ParsedName(ItemKind.MOVIE, "Home Video"), movie("Home_Video.mp4"))

    @Test fun episodeInSeasonFolder() = assertEquals(
        ParsedName(ItemKind.EPISODE, "The Pilot", null, "Night Shift", 1, 2),
        show("Night Shift", "Season 01", "Night Shift S01E02 The Pilot.mkv"),
    )

    @Test fun episodeWithDotsAndTags() = assertEquals(
        ParsedName(ItemKind.EPISODE, "Night Shift S03E10", null, "Night Shift", 3, 10),
        show("Night.Shift.S03E10.720p.WEB-DL.mkv"),
    )

    @Test fun episodeCrossFormat() = assertEquals(
        ParsedName(ItemKind.EPISODE, "Rain", null, "Garden Tales", 2, 5),
        show("Garden Tales (2015)", "2x05 - Rain.mp4"),
    )

    // issue: SF-069
    @Test fun episodesWithSpacedEpFinaleAndSeriesFoldersGroupUnderOneSeries() {
        assertEquals(
            ParsedName(ItemKind.EPISODE, "Jaali Note - Ft. Shrikant Verma, Garima Vikrant Singh", null, "Family Kirana Store", 1, 1),
            show("Family Kirana Store S1 - EP01 - Jaali Note - Ft. Shrikant Verma, Garima Vikrant Singh.mkv"),
        )
        assertEquals(
            ParsedName(ItemKind.EPISODE, "Mohalle Ki Shaadi - Ft. Shrikant Verma, Garima, Hemant - TVF", null, "Family Kirana Store", 2, 5),
            show("Family Kirana Store S2 Finale - EP05 - Mohalle Ki Shaadi - Ft. Shrikant Verma, Garima, Hemant - TVF.mkv"),
        )
        assertEquals(
            ParsedName(ItemKind.EPISODE, "Mohalle Ki Diwali - Ft. Shrikant Verma, Garima, Hemant - TVF", null, "Family Kirana Store", 3, 5),
            show("Family Kirana Store", "Family Kirana Store S3 Finale - EP05 - Mohalle Ki Diwali - Ft. Shrikant Verma, Garima, Hemant - TVF.mkv"),
        )
        assertEquals(
            ParsedName(ItemKind.EPISODE, "Digital Scam", null, "Family Kirana Store", 2, 3),
            show("Family Kirana Store Season 2 Episode 3 - Digital Scam.mkv"),
        )
        assertEquals(
            ParsedName(ItemKind.EPISODE, "Digital Scam", null, "Family Kirana Store", 2, 3),
            show("Family Kirana Store", "Season 02", "EP03 - Digital Scam.mkv"),
        )
        // Even an unnumbered video inside a series folder stays under that series.
        assertEquals(
            ParsedName(ItemKind.EPISODE, "Behind The Scenes", null, "Family Kirana Store", 2, null),
            show("Family Kirana Store", "Season 2", "Behind The Scenes.mkv"),
        )
    }

    @Test fun aTmdbIdInANameIsNoPartOfTheTitle() {
        assertEquals(ParsedName(ItemKind.MOVIE, "Quiet Hills", 2008), movie("Quiet Hills (2008) [tmdbid-12345]", "film.mkv"))
        assertEquals("Night Shift", show("Night Shift {tmdb-77}", "Season 01", "Night Shift S01E02.mkv").series)
        assertEquals(12345L, NameParser.tmdbId(listOf("Quiet Hills [tmdbid=12345]", "film.mkv")))
        // The part nearest the file wins.
        assertEquals(2L, NameParser.tmdbId(listOf("Box [tmdbid-1]", "Film (tmdb-2).mkv")))
        assertEquals(null, NameParser.tmdbId(listOf("Film 12345.mkv")))
    }

    @Test fun aSeriesYearComesFromItsFolderOrTheNameBeforeTheEpisode() {
        assertEquals(2015, NameParser.seriesYear(listOf("Garden Tales (2015)", "Season 02", "2x05.mp4")))
        assertEquals(2020, NameParser.seriesYear(listOf("Love [2020]", "Love S01E01.mkv")))
        assertEquals(2020, NameParser.seriesYear(listOf("Love (2020) S01E01.mkv")))
        assertEquals(null, NameParser.seriesYear(listOf("Love", "Season 1", "Love S01E01 (1999).mkv")))
    }

    @Test fun anEpisodeInAFilmLibraryIsNoticed() {
        assertTrue(NameParser.looksLikeEpisode(movie("Night.Shift.S03E10.720p.mkv").title))
        assertFalse(NameParser.looksLikeEpisode(movie("Seven Samurai (1954).mkv").title))
    }

    @Test fun videoAndExtras() {
        assertTrue(NameParser.isVideo("a.MKV"))
        assertFalse(NameParser.isVideo("a.srt"))
        assertFalse(NameParser.isVideo("._a.mkv"))
        assertTrue(NameParser.isExtra(listOf("Film (2019)", "Sample", "f.mkv")))
        assertTrue(NameParser.isExtra(listOf("film-sample.mkv")))
        assertFalse(NameParser.isExtra(listOf("Sampled Lives (2020).mkv")))
    }
}
