package com.ks.streamflix.client.plugin.photos

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.PhotoEntry
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.plugin.PluginPage
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_photos_details
import com.ks.streamflix.client.resources.client_photos_play_video
import com.ks.streamflix.client.resources.client_photos_size
import com.ks.streamflix.client.resources.client_photos_slideshow
import com.ks.streamflix.client.resources.client_photos_taken
import com.ks.streamflix.client.resources.client_photos_tv_hint
import com.ks.streamflix.client.resources.client_photos_tv_zoom_hint
import com.ks.streamflix.client.resources.common_back
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.ErrorText
import com.ks.streamflix.client.ui.PillShape
import com.ks.streamflix.client.ui.UiState
import com.ks.streamflix.client.ui.formatSize
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource

/** The width a photo is asked for: enough for a TV screen; the server makes it. */
private const val FULL_WIDTH = 1920
private const val SLIDE_MILLIS = 5_000L
private const val HINT_MILLIS = 4_000L
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f
/** The zooms OK goes through on a remote. */
private val TV_ZOOMS = listOf(1f, 2f, 4f)
/** How near the end of the loaded photos the next page is asked for. */
private const val AHEAD = 3

/**
 * How far a picture of [image] size, fitted into [view] and zoomed by [zoom], may be moved from the
 * centre: not past its own edges.
 */
fun panLimit(view: Size, image: Size, zoom: Float): Offset {
    if (view.width <= 0 || view.height <= 0 || image.width <= 0 || image.height <= 0) return Offset.Zero
    val fit = minOf(view.width / image.width, view.height / image.height)
    return Offset(
        ((image.width * fit * zoom - view.width) / 2).coerceAtLeast(0f),
        ((image.height * fit * zoom - view.height) / 2).coerceAtLeast(0f),
    )
}

/**
 * One photo of [photos] on the whole screen, with the ones before and after it.
 *
 * Phone: swipe for the next or the one before, pinch or double-tap to zoom, drag to move, tap for
 * the buttons. Remote: Left and Right step, OK zooms (the arrows then move the picture), Up shows
 * the details, Down or Play starts the slideshow. Any key or tap stops a slideshow.
 *
 * A video shows its picture with a play button: OK, Play or the button plays it in the app's player,
 * and Back returns here. The slideshow passes over videos.
 */
class PhotoViewerPage(
    val photos: PhotoList,
    start: Int,
    private val grid: GridMemory? = null,
    /** Plays the video at [start] as soon as the page opens. */
    private val playFirst: Boolean = false,
) : PluginPage {
    override val fullScreen = true

    var index by mutableIntStateOf(start)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    /** Where the zoomed picture's centre is, in pixels from the screen's. */
    var offset by mutableStateOf(Offset.Zero)
        private set
    var playing by mutableStateOf(false)
        private set
    var details by mutableStateOf(false)
        private set
    private var controls by mutableStateOf(false)
    private var view = Size.Zero
    private var picture = Size.Zero
    /** Set while a step waits for the next page, so one press is one step. */
    private var waiting = false

    val entry: PhotoEntry? get() = photos.entries.getOrNull(index)

    override fun onOpen(vm: AppViewModel) {
        prefetch(vm)
        if (playFirst) playVideo(vm)
    }

    /** Plays the shown video; false when a photo is shown. */
    fun playVideo(vm: AppViewModel): Boolean {
        val video = entry?.takeIf { it.isVideo } ?: return false
        vm.play(video.item)
        return true
    }

    /** Back stops a slideshow, then undoes the zoom, then closes the details; after that it leaves. */
    override fun onBack(): Boolean = when {
        playing -> { playing = false; true }
        zoom > 1f -> { resetZoom(); true }
        details -> { details = false; true }
        else -> false
    }

    private fun prefetch(vm: AppViewModel) {
        if (index >= photos.entries.size - AHEAD) photos.more(vm)
    }

    private fun show(vm: AppViewModel, next: Int) {
        index = next
        resetZoom()
        // The grid behind comes back at the photo last looked at.
        entry?.let { grid?.target = it.item.id }
        prefetch(vm)
        if (playing) passVideo(vm)
    }

    /** In a slideshow, goes on from a video to the next photo; stops when there are only videos. */
    private fun passVideo(vm: AppViewModel) {
        if (entry?.isVideo != true) return
        if (photos.done && photos.entries.all { it.isVideo }) playing = false else step(vm, 1)
    }

    /**
     * The photo [by] places on, asking for the next page at the end of the loaded ones. With every
     * page in, it goes around from the last to the first.
     */
    fun step(vm: AppViewModel, by: Int) {
        if (waiting) return
        val count = photos.entries.size
        val next = index + by
        when {
            next in 0 until count -> show(vm, next)
            photos.done -> if (count > 0) show(vm, next.mod(count))
            by > 0 -> {
                val page = photos.more(vm) ?: return
                waiting = true
                vm.viewModelScope.launch {
                    try {
                        page.join()
                    } finally {
                        waiting = false
                    }
                    // An empty or failed last page: nothing to go to (a failed one stops the slideshow).
                    when {
                        next < photos.entries.size -> show(vm, next)
                        photos.done -> show(vm, 0)
                        else -> playing = false
                    }
                }
            }
        }
    }

    fun resetZoom() {
        zoom = 1f
        offset = Offset.Zero
    }

    /** The screen's and the shown picture's sizes, which bound how far it moves. */
    fun measured(view: Size = this.view, picture: Size = this.picture) {
        this.view = view
        this.picture = picture
    }

    fun move(by: Offset) {
        val limit = panLimit(view, picture, zoom)
        offset = Offset((offset.x + by.x).coerceIn(-limit.x, limit.x), (offset.y + by.y).coerceIn(-limit.y, limit.y))
    }

    /** Zooms to [to], keeping what is under [at] (the screen's centre by default) where it is. */
    fun zoomTo(to: Float, at: Offset = Offset(view.width / 2, view.height / 2)) {
        val next = to.coerceIn(1f, MAX_ZOOM)
        val from = at - Offset(view.width / 2, view.height / 2)
        val moved = from - (from - offset) * (next / zoom)
        zoom = next
        offset = Offset.Zero
        move(moved)
    }

    fun startSlideshow(vm: AppViewModel) {
        resetZoom()
        details = false
        controls = false
        playing = true
        passVideo(vm)
    }

    /** A remote's or keyboard's key; true when used. Back is left to [onBack]. */
    fun key(vm: AppViewModel, key: Key): Boolean {
        if (key == Key.Back || key == Key.VolumeUp || key == Key.VolumeDown || key == Key.VolumeMute) return false
        if (playing) {
            playing = false
            return true
        }
        val zoomed = zoom > 1f
        val stepX = view.width / 4
        val stepY = view.height / 4
        when (key) {
            Key.DirectionLeft -> if (zoomed) move(Offset(stepX, 0f)) else step(vm, -1)
            Key.DirectionRight -> if (zoomed) move(Offset(-stepX, 0f)) else step(vm, 1)
            Key.DirectionUp -> if (zoomed) move(Offset(0f, stepY)) else details = !details
            Key.DirectionDown -> if (zoomed) move(Offset(0f, -stepY)) else startSlideshow(vm)
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (!playVideo(vm)) {
                val next = TV_ZOOMS.firstOrNull { it > zoom }
                if (next == null) resetZoom() else zoomTo(next)
            }
            Key.MediaPlayPause, Key.MediaPlay -> if (!playVideo(vm)) startSlideshow(vm)
            Key.MediaNext -> step(vm, 1)
            Key.MediaPrevious -> step(vm, -1)
            Key.Menu, Key.Info -> details = !details
            else -> return false
        }
        return true
    }

    @Composable
    override fun Content(vm: AppViewModel, state: UiState) {
        val tv = vm.host.isTv
        val shown = entry
        val id = shown?.item?.id
        // The one picture held at full size; the one before it is let go as the next is asked for.
        val loaded by produceState<Pair<Long, ImageBitmap?>?>(null, id) {
            value = null
            if (id == null) return@produceState
            val image = try {
                // Decoded off the main thread: a large picture must not hold up the remote.
                vm.client?.image(id, ImageKind.POSTER, FULL_WIDTH)?.let { withContext(Dispatchers.Default) { it.decodeToImageBitmap() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException) vm.pageFailed(e)
                null
            }
            value = id to image
        }
        val current = loaded?.takeIf { it.first == id }
        if (playing) {
            vm.host.KeepScreenOn()
            if (current != null) LaunchedEffect(id) { delay(SLIDE_MILLIS); step(vm, 1) }
        }
        var hint by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) { delay(HINT_MILLIS); hint = false }
        val focus = remember { FocusRequester() }
        Box(
            Modifier.fillMaxSize().background(Color.Black).clipToBounds()
                .onSizeChanged { measured(view = it.toSize()) }
                .focusRequester(focus)
                .onKeyEvent { e -> e.type == KeyEventType.KeyDown && key(vm, e.key) }
                .focusable(),
            contentAlignment = Alignment.Center,
        ) {
            when {
                current == null -> CircularProgressIndicator()
                // A video the server has no picture of keeps its play button.
                current.second == null -> if (shown?.isVideo != true) ErrorText("common.error.generic")
                else -> {
                    val image = current.second!!
                    measured(picture = Size(image.width.toFloat(), image.height.toFloat()))
                    Image(
                        image, contentDescription = shown?.item?.title, contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = zoom; scaleY = zoom; translationX = offset.x; translationY = offset.y
                        },
                    )
                }
            }
            // Touch (and a mouse): its own layer, under the buttons.
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = { at ->
                                if (playing) playing = false else if (zoom > 1f) resetZoom() else if (entry?.isVideo != true) zoomTo(DOUBLE_TAP_ZOOM, at)
                            },
                            onTap = { if (playing) playing = false else controls = !controls },
                        )
                    }
                    .pointerInput(Unit) {
                        val swipe = 64.dp.toPx()
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var travelled = Offset.Zero
                            var pinched = false
                            var dragging = false
                            do {
                                val event = awaitPointerEvent()
                                val fingers = event.changes.count { it.pressed }
                                val pan = event.calculatePan()
                                travelled += pan
                                if (fingers > 1) pinched = true
                                if (!dragging && (fingers > 1 || travelled.getDistance() > viewConfiguration.touchSlop)) {
                                    dragging = true
                                    playing = false
                                }
                                if (dragging && fingers > 0) {
                                    if (fingers > 1 && entry?.isVideo != true) zoomTo(zoom * event.calculateZoom(), event.calculateCentroid(useCurrent = false))
                                    if (zoom > 1f) move(pan)
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                            // A sideways swipe over the whole picture steps.
                            if (!pinched && zoom == 1f && kotlin.math.abs(travelled.x) > swipe && kotlin.math.abs(travelled.x) > kotlin.math.abs(travelled.y)) {
                                step(vm, if (travelled.x < 0) 1 else -1)
                            }
                        }
                    },
            )
            if (shown?.isVideo == true && !playing) {
                TextButton(onClick = { playVideo(vm) }, modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), PillShape)) {
                    Text("▶ " + stringResource(Res.string.client_photos_play_video), color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
                // An error from asking to play it.
                state.error?.let { Box(Modifier.align(Alignment.Center).padding(top = 96.dp)) { ErrorText(it) } }
            }
            // Overscan-safe margins on a TV: 48 dp sideways, 27 dp top and bottom.
            val margins = if (tv) PaddingValues(horizontal = 48.dp, vertical = 27.dp) else PaddingValues(12.dp)
            val shade = Modifier.background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 12.dp, vertical = 6.dp)
            Box(Modifier.fillMaxSize().padding(margins)) {
                if (!tv && controls && !playing) Row(Modifier.align(Alignment.TopCenter).then(shade), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { resetZoom(); details = false; vm.back() }) { Text("← " + stringResource(Res.string.common_back), color = Color.White) }
                    TextButton(onClick = { details = !details }) { Text(stringResource(Res.string.client_photos_details), color = Color.White) }
                    TextButton(onClick = { startSlideshow(vm) }) { Text(stringResource(Res.string.client_photos_slideshow), color = Color.White) }
                }
                if (details && shown != null) Column(
                    Modifier.align(Alignment.CenterEnd).widthIn(max = 360.dp).then(shade),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(shown.item.title, color = Color.White, style = MaterialTheme.typography.titleMedium)
                    takenText(shown.takenAt)?.let { Text(stringResource(Res.string.client_photos_taken, it), color = Color.White) }
                    val pixels = shown.width?.let { w -> shown.height?.let { h -> "$w×$h · " } }.orEmpty()
                    Text(stringResource(Res.string.client_photos_size, pixels + formatSize(shown.item.size)), color = Color.White)
                }
                val line = when {
                    playing -> null
                    tv && zoom > 1f -> stringResource(Res.string.client_photos_tv_zoom_hint)
                    tv && hint -> stringResource(Res.string.client_photos_tv_hint)
                    // How many there are is only known once every page is in.
                    !tv && controls && shown != null -> shown.item.title + if (photos.done) " · ${index + 1}/${photos.entries.size}" else ""
                    else -> null
                }
                if (line != null) Text(line, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.BottomCenter).then(shade))
                photos.error?.let { Box(Modifier.align(Alignment.TopStart).then(shade)) { ErrorText(it) } }
            }
        }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }
}
