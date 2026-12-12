package com.ks.streamflix.plugins.frameposters

import com.ks.streamflix.ffmpeg.Ffmpeg
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class FramePostersPluginTest {
    /** Runs only where FFmpeg is installed (the owner's Mac, CI with FFmpeg). */
    @Test fun aPosterIsTakenFromABrightFrameAndKept() = runBlocking {
        val ff = Ffmpeg.locate()
        if (ff.ffmpeg == null) return@runBlocking
        val dir = Files.createTempDirectory("sf-frames")
        val video = dir.resolve("v.mp4")
        // 25 seconds: black for the first 18, then a bright test picture.
        ff.ffmpegOutput(
            listOf(
                "-f", "lavfi", "-i", "color=black:size=320x180:rate=5:duration=18", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=5:duration=7",
                "-filter_complex", "[0:v][1:v]concat=n=2:v=1[v]", "-map", "[v]", "-pix_fmt", "yuv420p", "-y", video.toString(),
            ),
        )
        if (!Files.isRegularFile(video)) return@runBlocking // an FFmpeg without these filters cannot make the sample
        val plugin = FramePostersPlugin(ff)
        val poster = assertNotNull(plugin.poster(video, dir.resolve("data")))
        val image = ImageIO.read(poster.toFile())
        assertEquals(120 to 180, image.width to image.height, "poster shaped, 2:3 from the middle")
        val centre = image.getRGB(60, 90)
        assertTrue(((centre shr 16) and 255) + ((centre shr 8) and 255) + (centre and 255) > 60 || image.getRGB(20, 20) != -16777216, "not the black leader")
        val made = Files.getLastModifiedTime(poster)
        assertEquals(poster, plugin.poster(video, dir.resolve("data")))
        assertEquals(made, Files.getLastModifiedTime(poster), "kept, not made again")

        // issue: SF-071
        val still = assertNotNull(plugin.still(video, dir.resolve("data")))
        val stillImg = ImageIO.read(still.toFile())
        assertEquals(320 to 180, stillImg.width to stillImg.height, "episode still shaped 16:9")
    }

    @Test fun aFileThatIsNoVideoHasNoPoster() = runBlocking {
        val dir = Files.createTempDirectory("sf-frames-none")
        val file = Files.write(dir.resolve("broken.mkv"), ByteArray(1000))
        assertNull(FramePostersPlugin().poster(file, dir.resolve("data")))
    }
}
