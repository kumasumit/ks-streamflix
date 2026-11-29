package com.ks.streamflix.client.plugin.photos

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import com.ks.streamflix.client.resources.client_photos_video
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.plugin.ImageCache
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_photos_empty
import com.ks.streamflix.client.resources.common_retry
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.ErrorText
import com.ks.streamflix.client.ui.Muted
import com.ks.streamflix.client.ui.PillShape
import com.ks.streamflix.client.ui.focusRing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource

/** Where a grid of photos is: its scroll, and the photo to show and focus next. */
class GridMemory {
    val scroll = LazyGridState()
    /** The item to scroll to and (on a TV) focus, once; [FIRST] is the first photo; null: leave both alone. */
    var target by mutableStateOf<Long?>(FIRST)
    /** The video being played from the grid: the one to come back to. */
    var away: Long? = null

    companion object { const val FIRST = -1L }
}

private val CellShape = RoundedCornerShape(6.dp)
private const val PHOTO_TV_COLUMNS = 5
private val WIDE = 600.dp
/** The next page is asked for when a photo this near the end is shown. */
private const val PREFETCH = 30

private const val COLUMNS_SETTING = "photoColumns"
private const val DEFAULT_COLUMNS = 3
val PHOTO_COLUMNS = 2..6

/** The grid's columns on a phone held upright, as last chosen by pinching. */
fun savedColumns(settings: SettingsStore): Int = settings.getString(COLUMNS_SETTING)?.toIntOrNull()?.coerceIn(PHOTO_COLUMNS) ?: DEFAULT_COLUMNS

/** Fingers apart (a [zoom] above 1) show fewer, larger photos; together, more. Remembered. */
fun pinchColumns(settings: SettingsStore, zoom: Float): Int {
    val now = savedColumns(settings)
    val next = (if (zoom > 1f) now - 1 else now + 1).coerceIn(PHOTO_COLUMNS)
    settings.putString(COLUMNS_SETTING, next.toString())
    return next
}

/** Calls [step] each time two fingers have moved apart or together far enough; the grid does not scroll meanwhile. */
private fun Modifier.pinchSteps(step: (Float) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var zoom = 1f
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } > 1) {
                zoom *= event.calculateZoom()
                if (zoom > 1.25f || zoom < 0.8f) {
                    step(zoom)
                    zoom = 1f
                }
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

/**
 * The photos of [list] as a grid under month headings, newest first, loading further pages while
 * scrolling. [header] items scroll with it.
 */
@Composable
fun PhotoGrid(vm: AppViewModel, list: PhotoList, memory: GridMemory, open: (index: Int) -> Unit, refused: (ApiException) -> Boolean = { false }) {
    val tv = vm.host.isTv
    var chosen by remember { mutableIntStateOf(savedColumns(vm.host.settings)) }
    val cells = remember(list.entries) { groupByMonth(list.entries) }
    LaunchedEffect(list) { if (list.entries.isEmpty()) list.more(vm, refused) }
    // The player takes the grid's place only once the server answers, so the place is set on leaving.
    DisposableEffect(memory) { onDispose { memory.away?.let { memory.target = it; memory.away = null } } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        list.error?.let {
            ErrorText(it)
            OutlinedButton(onClick = { list.more(vm, refused) }, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.common_retry)) }
        }
        if (list.entries.isEmpty()) {
            if (list.done) Muted(stringResource(Res.string.client_photos_empty))
            else if (list.error == null) CircularProgressIndicator()
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxSize().then(if (tv) Modifier else Modifier.pinchSteps { chosen = pinchColumns(vm.host.settings, it) })) {
            val columns = when {
                tv -> PHOTO_TV_COLUMNS
                maxWidth > WIDE -> chosen * 2
                else -> chosen
            }
            val gap = if (tv) 8.dp else 3.dp
            // Each picture is asked for at the width it is shown at.
            val widthPx = with(LocalDensity.current) { ((maxWidth - gap * (columns - 1)) / columns).roundToPx() }.coerceAtLeast(1)
            LazyVerticalGrid(
                GridCells.Fixed(columns), state = memory.scroll, modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap), contentPadding = PaddingValues(2.dp),
            ) {
                items(
                    cells,
                    key = { cell -> when (cell) { is PhotoCell.Month -> "month-${cell.month}"; is PhotoCell.Photo -> cell.entry.item.id } },
                    span = { cell -> GridItemSpan(if (cell is PhotoCell.Month) maxLineSpan else 1) },
                    contentType = { cell -> cell is PhotoCell.Month },
                ) { cell ->
                    when (cell) {
                        is PhotoCell.Month -> Text(monthName(cell.month), style = MaterialTheme.typography.titleMedium)
                        is PhotoCell.Photo -> {
                            if (cell.index >= list.entries.size - PREFETCH && !list.done && list.error == null) {
                                LaunchedEffect(list.entries.size) { list.more(vm, refused) }
                            }
                            val id = cell.entry.item.id
                            val wanted = memory.target == id || (memory.target == GridMemory.FIRST && cell.index == 0)
                            val focus = remember { FocusRequester() }
                            val video = cell.entry.isVideo
                            Box(
                                Modifier.aspectRatio(1f).focusRequester(focus).focusRing(CellShape).clip(CellShape).clickable {
                                    if (video) {
                                        memory.away = id
                                        vm.play(cell.entry.item)
                                    } else {
                                        memory.target = id
                                        open(cell.index)
                                    }
                                },
                            ) {
                                Thumbnail(vm, id, widthPx, cell.entry.item.title, Modifier.fillMaxSize())
                                if (video) {
                                    val label = stringResource(Res.string.client_photos_video)
                                    Text(
                                        "▶", color = Color.White, style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                                            .background(Color.Black.copy(alpha = 0.6f), CellShape).padding(horizontal = 6.dp, vertical = 2.dp)
                                            .semantics { contentDescription = label },
                                    )
                                }
                            }
                            if (wanted) LaunchedEffect(Unit) {
                                if (tv) runCatching { focus.requestFocus() }
                                memory.target = null
                            }
                        }
                    }
                }
            }
            // Brings the wanted photo on screen (back from the viewer, or a month jumped to).
            LaunchedEffect(memory.target, cells.size) {
                val target = memory.target ?: return@LaunchedEffect
                val at = cells.indexOfFirst { it is PhotoCell.Photo && (it.entry.item.id == target || (target == GridMemory.FIRST && it.index == 0)) }
                if (at < 0 || memory.scroll.layoutInfo.visibleItemsInfo.any { it.index == at }) return@LaunchedEffect
                // A month's first photo is shown with its heading.
                memory.scroll.scrollToItem(if (cells.getOrNull(at - 1) is PhotoCell.Month) at - 1 else at)
            }
        }
    }
}

private const val THUMBNAIL_RETRY_MILLIS = 8_000L

/** A photo's picture cut to fill its place, from the image cache the cards use. */
@Composable
fun Thumbnail(vm: AppViewModel, itemId: Long?, widthPx: Int, title: String, modifier: Modifier = Modifier) {
    val picture by produceState<ImageBitmap?>(null, itemId, widthPx) {
        suspend fun load(): ImageBitmap? {
            val client = vm.client ?: return null
            if (itemId == null) return null
            return runCatching {
                ImageCache.get("${client.cacheKey}|$itemId|poster|$widthPx") {
                    client.image(itemId, ImageKind.POSTER, widthPx)?.let { withContext(Dispatchers.Default) { runCatching { it.decodeToImageBitmap() }.getOrNull() } }
                }
            }.getOrNull()
        }
        value = load()
        // Asked once more: a first picture can take the server longer than a request waits.
        if (value == null && itemId != null) { delay(THUMBNAIL_RETRY_MILLIS); value = load() }
    }
    Box(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        picture?.let { Image(it, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}
