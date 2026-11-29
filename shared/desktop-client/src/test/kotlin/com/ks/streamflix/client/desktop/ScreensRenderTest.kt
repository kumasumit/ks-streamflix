package com.ks.streamflix.client.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaySubtitle
import com.ks.streamflix.client.ProvideLanguage
import com.ks.streamflix.client.playback.PlayGuide
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.utility.playbackengine.player.Track
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Draws the player screen off screen (no window), in both languages and with each of its layers.
 * -Pstreamflix.screens=<folder> keeps the pictures.
 */
class ScreensRenderTest {
    private val before = Locale.getDefault()
    @AfterTest fun restore() = Locale.setDefault(before)

    private fun draw(name: String, language: String, guide: PlayGuide, position: Long, after: PlayerController.() -> Unit = {}) {
        val engine = FakeEngine()
        val request = PlayRequest(
            "https://server:8742/stream", emptyMap(), "Show · S1 E1", 0, serverPins = setOf("ab".repeat(32)), guide = guide,
            subtitles = listOf(PlaySubtitle("https://server:8742/s.vtt", "hin", "")),
        )
        val controller = PlayerController(engine, request, ClientScreen(), { _, _ -> }, { _, _ -> }, { _, _ -> false }, { _, _ -> })
        controller.start()
        engine.playing(position)
        engine.state.value = engine.state.value.copy(audioTracks = listOf(Track(1, "Main", "eng"), Track(2, "Commentary", "eng")), audioTrackId = 1)
        controller.tick()
        controller.after()
        val scene = ImageComposeScene(1120, 720, Density(1f)) {
            ProvideLanguage(language) { StreamflixTheme(false) { DesktopPlayerScreen(controller, engine) } }
        }
        try {
            var image = scene.render(0)
            repeat(5) { Thread.sleep(60); image = scene.render((it + 1) * 100_000_000L) }
            val png = image.encodeToData(EncodedImageFormat.PNG)!!.bytes
            assertTrue(png.size > 1_000)
            System.getProperty("streamflix.test.screens")?.let { File(it).apply { mkdirs() }.resolve("$name-$language.png").writeBytes(png) }
        } finally {
            scene.close()
        }
    }

    @Test fun thePlayerAndItsLayers() {
        val next = Item(id = 2, libraryId = 1, kind = ItemKind.EPISODE, title = "Two", series = "Show", season = 1, episode = 2, container = "mkv", size = 1)
        val marks = listOf(PlaybackMark(MarkKind.INTRO, 10_000, 90_000, MarkSource.CHAPTERS))
        for (language in listOf("en", "hi")) {
            draw("skip", language, PlayGuide(marks, next), 20_000)
            draw("next", language, PlayGuide(marks, next), 590_000)
            draw("menu", language, PlayGuide(marks, next), 120_000) { open(PlayerMenu.Subtitles) }
            draw("asking", language, PlayGuide(marks, next, askStillWatching = true), 0)
        }
    }
}
