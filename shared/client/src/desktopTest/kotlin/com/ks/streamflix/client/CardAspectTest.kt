package com.ks.streamflix.client

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.client.ui.CARD_WIDTH
import com.ks.streamflix.client.ui.EPISODE_CARD_WIDTH
import com.ks.streamflix.client.ui.ItemCard
import com.ks.streamflix.client.ui.LocalCardBackdrop
import com.ks.streamflix.client.ui.LocalCardImage
import com.ks.streamflix.client.ui.StreamflixTheme
import kotlin.test.Test
import kotlin.test.assertTrue

/** SF-071: movie/series cards keep 2:3 poster proportions and episode cards use 16:9 episode stills. */
@OptIn(ExperimentalTestApi::class)
class CardAspectTest {
    private val movie = Item(1, 1, ItemKind.MOVIE, "Slow Film", 2024, null, null, null, 1000, "mkv")
    private val episode = Item(2, 2, ItemKind.EPISODE, "Last Stop", null, "Slow Horses", 2, 1, 1000, "mkv")

    // issue: SF-071
    @Test fun movieCardsUsePosterShapeAndEpisodeCardsPreferBackdropInLandscapeShape() {
        var movieUsedPoster = false
        var movieUsedBackdrop = false
        var episodeUsedBackdrop = false

        runDesktopComposeUiTest(800, 800) {
            setContent {
                val posterLoader: suspend (Item, Int) -> ImageBitmap? = { item, _ ->
                    if (item.id == movie.id) movieUsedPoster = true
                    null
                }
                val backdropLoader: suspend (Item, Int) -> ImageBitmap? = { item, _ ->
                    if (item.id == movie.id) movieUsedBackdrop = true
                    if (item.id == episode.id) episodeUsedBackdrop = true
                    null
                }
                CompositionLocalProvider(LocalCardImage provides posterLoader, LocalCardBackdrop provides backdropLoader) {
                    ProvideLanguage("en") {
                        StreamflixTheme(isTv = true) {
                            ItemCard(movie, Modifier.width(CARD_WIDTH)) {}
                        }
                    }
                }
            }
            waitForIdle()
            val movieBounds = onNodeWithText("Slow Film", useUnmergedTree = true).getBoundsInRoot()
            // Picture sits above the title: for 168dp card width (144dp picture) at 2:3, picture height is 216dp,
            // so the title starts well below 200dp (not ~160dp as in the old 144dp square card).
            assertTrue(movieBounds.top > 200.dp, "movie poster box should be 2:3 portrait, title top was ${movieBounds.top}")
            assertTrue(movieUsedPoster, "movie card should load poster")
            assertTrue(!movieUsedBackdrop, "movie card should not load backdrop")
        }

        runDesktopComposeUiTest(800, 800) {
            setContent {
                val posterLoader: suspend (Item, Int) -> ImageBitmap? = { _, _ -> null }
                val backdropLoader: suspend (Item, Int) -> ImageBitmap? = { item, _ ->
                    if (item.id == episode.id) episodeUsedBackdrop = true
                    null
                }
                CompositionLocalProvider(LocalCardImage provides posterLoader, LocalCardBackdrop provides backdropLoader) {
                    ProvideLanguage("en") {
                        StreamflixTheme(isTv = true) {
                            ItemCard(episode, Modifier.width(EPISODE_CARD_WIDTH)) {}
                        }
                    }
                }
            }
            waitForIdle()
            val epBounds = onNodeWithText("S2 E1 · Last Stop", useUnmergedTree = true).getBoundsInRoot()
            // For 240dp card width (216dp picture) at 16:9, picture height is ~121.5dp, so title sits near ~140dp.
            assertTrue(epBounds.top in 120.dp..170.dp, "episode still box should be 16:9 landscape, title top was ${epBounds.top}")
            assertTrue(episodeUsedBackdrop, "episode card should request backdrop still first")
        }
    }
}
