package com.ks.streamflix.client

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.client.ui.displayTitle
import kotlin.test.Test
import kotlin.test.assertEquals

class DisplayTitleTest {
    private fun episode(season: Int?, episode: Int?) =
        Item(1, 1, ItemKind.EPISODE, "Good Taste", series = "The Gilded Age", season = season, episode = episode, size = 1, container = "mkv")

    @Test fun anEpisodeShowsItsNumbers() = assertEquals("S4 E4 · Good Taste", displayTitle(episode(4, 4)))

    @Test fun aSpecialIsSeasonZeroNotMissing() = assertEquals("S0 E1 · Good Taste", displayTitle(episode(0, 1)))

    // issue: SF-022
    @Test fun aFileWithNoNumbersShowsItsTitleAlone() = assertEquals("Good Taste", displayTitle(episode(null, null)))

    @Test fun oneMissingNumberIsLeftOut() {
        assertEquals("S2 · Good Taste", displayTitle(episode(2, null)))
        assertEquals("E7 · Good Taste", displayTitle(episode(null, 7)))
    }
}
