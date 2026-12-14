package com.ks.streamflix.client.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.ks.streamflix.client.document.PdfPageResult
import com.ks.streamflix.client.document.PdfProblem
import com.ks.streamflix.client.document.PdfSession
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_document_broken
import com.ks.streamflix.client.resources.client_document_go
import com.ks.streamflix.client.resources.client_document_go_to_page
import com.ks.streamflix.client.resources.client_document_next_page
import com.ks.streamflix.client.resources.client_document_page
import com.ks.streamflix.client.resources.client_document_page_failed
import com.ks.streamflix.client.resources.client_document_page_number
import com.ks.streamflix.client.resources.client_document_pdf_password
import com.ks.streamflix.client.resources.client_document_pdf_timeout
import com.ks.streamflix.client.resources.client_document_pdf_too_large
import com.ks.streamflix.client.resources.client_document_pdf_unavailable
import com.ks.streamflix.client.resources.client_document_previous_page
import com.ks.streamflix.client.resources.client_document_zoom_in
import com.ks.streamflix.client.resources.client_document_zoom_out
import com.ks.streamflix.client.resources.common_cancel
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The zoom steps of the buttons, keys and the remote; a pinch goes anywhere between the ends. */
internal val PDF_ZOOM_STEPS = listOf(1f, 1.25f, 1.5f, 2f, 3f, 4f)

/** Pages fill the width up to this, so lines stay readable on a wide window. */
private val PDF_PAGE_MAX = 1000.dp

/** Widest page picture rendered: a TV keeps its pictures near its screen size (low RAM). */
private const val PDF_RENDER_MAX_TV = 2048
private const val PDF_RENDER_MAX = 4096

internal fun nextZoom(zoom: Float, up: Boolean): Float =
    if (up) PDF_ZOOM_STEPS.firstOrNull { it > zoom + 0.01f } ?: PDF_ZOOM_STEPS.last()
    else PDF_ZOOM_STEPS.lastOrNull { it < zoom - 0.01f } ?: PDF_ZOOM_STEPS.first()

/**
 * The pixel width a page is rendered at: the shown width at the zoom step at or above [zoom]
 * (a pinch does not render every frame), rounded up to 64 pixels, capped by [max].
 */
internal fun pdfRenderWidth(shownPx: Float, zoom: Float, max: Int): Int {
    val step = PDF_ZOOM_STEPS.firstOrNull { it >= zoom - 0.01f } ?: PDF_ZOOM_STEPS.last()
    val px = (shownPx * step).roundToInt().coerceAtLeast(64)
    return (((px + 63) / 64) * 64).coerceAtMost(max)
}

/** What the viewer says for a PDF it could not open. */
internal fun pdfProblemText(problem: PdfProblem): StringResource = when (problem) {
    PdfProblem.PASSWORD -> Res.string.client_document_pdf_password
    PdfProblem.TOO_LARGE -> Res.string.client_document_pdf_too_large
    PdfProblem.BROKEN -> Res.string.client_document_broken
    PdfProblem.UNAVAILABLE -> Res.string.client_document_pdf_unavailable
    PdfProblem.TIMEOUT -> Res.string.client_document_pdf_timeout
}

/**
 * A PDF (specs/plan-homehub.md, section 2): the pages one below the other, each rendered only when
 * it comes into view, at the width it is shown. Page indicator and jump, zoom by buttons, pinch,
 * Ctrl (⌘) with + / - / 0 or the scroll wheel; on the pages, Up and Down (Page Up and Page Down)
 * step a page, so the TV remote reads it page by page. Pages stay white in Dark, like paper.
 */
@Composable
internal fun PdfViewer(session: PdfSession, isTv: Boolean, focusPages: Boolean = isTv) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = session.lastPage.coerceIn(0, (session.pageCount - 1).coerceAtLeast(0)))
    val scope = rememberCoroutineScope()
    var zoom by remember { mutableFloatStateOf(1f) }
    // SF-087: the page that fills most of the viewport, not the first one that shows a sliver.
    val current by remember { derivedStateOf { mostVisiblePage(list) } }
    LaunchedEffect(list) { snapshotFlow { mostVisiblePage(list) }.collect { session.lastPage = it } }
    fun goTo(page: Int) = scope.launch { list.scrollToItem(page.coerceIn(0, session.pageCount - 1)) }
    fun zoomBy(up: Boolean) { zoom = nextZoom(zoom, up) }
    val pages = remember { FocusRequester() }
    var pagesFocused by remember { mutableStateOf(false) }
    // SF-084: a TV has no typing field in the toolbar (it took the arrows and opened the keyboard): "Go to page" opens a picker of buttons.
    var picking by remember { mutableStateOf(false) }
    val pickButton = remember { FocusRequester() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
    // SF-086: a phone (a narrow or a short window) gets small buttons that wrap, so no control is cut off and the page keeps the screen.
    val compact = !isTv && (maxWidth < 720.dp || maxHeight < 480.dp)
    var jumping by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            Modifier.fillMaxWidth().testTag("pdfToolbar"),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val previous = stringResource(Res.string.client_document_previous_page)
            val next = stringResource(Res.string.client_document_next_page)
            val zoomOut = stringResource(Res.string.client_document_zoom_out)
            val zoomIn = stringResource(Res.string.client_document_zoom_in)
            val indicator = stringResource(Res.string.client_document_page, (current + 1).toString(), session.pageCount.toString())
            OutlinedButton(
                onClick = { goTo(current - 1) }, enabled = current > 0,
                modifier = Modifier.focusRing(PillShape).then(if (compact) Modifier.compactButton(previous) else Modifier).testTag("pdfPrevious"),
                contentPadding = if (compact) CompactPadding else ButtonDefaults.ContentPadding,
            ) { Text(if (compact) "‹" else previous) }
            if (compact) {
                // The page number opens "Go to page" (a phone's own field).
                OutlinedButton(
                    onClick = { jumping = !jumping }, modifier = Modifier.focusRing(PillShape).testTag("pdfPageIndicator"),
                    contentPadding = CompactPadding,
                ) { Text(indicator, style = MaterialTheme.typography.titleSmall) }
            } else {
                Text(indicator, Modifier.testTag("pdfPageIndicator"), style = MaterialTheme.typography.titleSmall)
            }
            OutlinedButton(
                onClick = { goTo(current + 1) }, enabled = current < session.pageCount - 1,
                modifier = Modifier.focusRing(PillShape).then(if (compact) Modifier.compactButton(next) else Modifier).testTag("pdfNext"),
                contentPadding = if (compact) CompactPadding else ButtonDefaults.ContentPadding,
            ) { Text(if (compact) "›" else next) }
            if (isTv) {
                OutlinedButton(onClick = { picking = !picking }, modifier = Modifier.focusRequester(pickButton).focusRing(PillShape).testTag("pdfGoToPage")) {
                    Text(stringResource(Res.string.client_document_go_to_page))
                }
            } else if (!compact) {
                PageJump(session.pageCount) { goTo(it - 1) }
            }
            OutlinedButton(
                onClick = { zoomBy(false) }, enabled = zoom > PDF_ZOOM_STEPS.first() + 0.01f,
                modifier = Modifier.focusRing(PillShape).then(if (compact) Modifier.compactButton(zoomOut) else Modifier).testTag("pdfZoomOut"),
                contentPadding = if (compact) CompactPadding else ButtonDefaults.ContentPadding,
            ) { Text(if (compact) "−" else "−  $zoomOut") }
            Text("${(zoom * 100).roundToInt()}%", Modifier.testTag("pdfZoom"), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(
                onClick = { zoomBy(true) }, enabled = zoom < PDF_ZOOM_STEPS.last() - 0.01f,
                modifier = Modifier.focusRing(PillShape).then(if (compact) Modifier.compactButton(zoomIn) else Modifier).testTag("pdfZoomIn"),
                contentPadding = if (compact) CompactPadding else ButtonDefaults.ContentPadding,
            ) { Text(if (compact) "+" else "+  $zoomIn") }
        }
        if (compact && jumping) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                PageJump(session.pageCount, focusField = true) { goTo(it - 1); jumping = false }
            }
        }
        if (isTv && picking) {
            PagePicker(
                start = current + 1, count = session.pageCount,
                onGo = { page -> picking = false; goTo(page - 1); runCatching { pickButton.requestFocus() } },
                onCancel = { picking = false; runCatching { pickButton.requestFocus() } },
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val full = maxWidth
            val fit: Dp = min(full, PDF_PAGE_MAX)
            val shown = fit * zoom
            val renderPx = pdfRenderWidth(with(LocalDensity.current) { fit.toPx() }, zoom, if (isTv) PDF_RENDER_MAX_TV else PDF_RENDER_MAX)
            val sideways = rememberScrollState()
            // A remote or keyboard starts on the pages (a touch screen shows no focus ring). SF-085: asked here, where the pages
            // are composed (this box is composed in the layout pass, after the viewer's own effects ran, which found nothing to focus).
            LaunchedEffect(Unit) { if (focusPages) runCatching { pages.requestFocus() } }
            Box(
                Modifier.fillMaxSize()
                    .transformable(rememberTransformableState { change, _, _ -> zoom = (zoom * change).coerceIn(PDF_ZOOM_STEPS.first(), PDF_ZOOM_STEPS.last()) }, canPan = { false })
                    .pointerInput(Unit) {
                        // Ctrl (⌘ on a Mac) and the scroll wheel zoom; the wheel alone scrolls.
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val mods = event.keyboardModifiers
                                if (event.type == PointerEventType.Scroll && (mods.isCtrlPressed || mods.isMetaPressed)) {
                                    val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                    if (dy != 0f) zoom = nextZoom(zoom, dy < 0)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                    .horizontalScroll(sideways, enabled = zoom > 1.01f),
            ) {
                LazyColumn(
                    state = list,
                    modifier = Modifier.width(if (shown > full) shown else full).fillMaxHeight()
                        .focusRequester(pages)
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            val command = e.isCtrlPressed || e.isMetaPressed
                            when {
                                command && (e.key == Key.Equals || e.key == Key.Plus || e.key == Key.NumPadAdd) -> { zoomBy(true); true }
                                command && (e.key == Key.Minus || e.key == Key.NumPadSubtract) -> { zoomBy(false); true }
                                command && e.key == Key.Zero -> { zoom = 1f; true }
                                e.key == Key.DirectionDown || e.key == Key.PageDown -> if (current < session.pageCount - 1) { goTo(current + 1); true } else false
                                // On the first page Up leaves the pages for the buttons above.
                                e.key == Key.DirectionUp || e.key == Key.PageUp -> if (current > 0) { goTo(current - 1); true } else false
                                e.key == Key.MoveHome -> { goTo(0); true }
                                e.key == Key.MoveEnd -> { goTo(session.pageCount - 1); true }
                                zoom > 1.01f && (e.key == Key.DirectionRight || e.key == Key.DirectionLeft) -> {
                                    val by = (sideways.maxValue / 4).coerceAtLeast(1) * if (e.key == Key.DirectionRight) 1 else -1
                                    scope.launch { sideways.animateScrollTo((sideways.value + by).coerceIn(0, sideways.maxValue)) }
                                    true
                                }
                                else -> false
                            }
                        }
                        .onFocusChanged { pagesFocused = it.isFocused }
                        .focusable()
                        .testTag("pdfPages"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(session.pageCount, key = { it }) { index ->
                        PdfPage(session, index, renderPx, shown)
                    }
                }
            }
            // SF-085: the pages are white and fill the width, so a ring on the list's own edge was lost; this one sits over the area, 4 dp, inside it.
            if (pagesFocused) Box(Modifier.fillMaxSize().border(4.dp, MaterialTheme.colorScheme.primary, CardShape).testTag("pdfPagesFocus"))
        }
    }
    }
}

/** A toolbar button of a phone: small, named for a screen reader. */
private fun Modifier.compactButton(name: String): Modifier = defaultMinSize(minWidth = 44.dp, minHeight = 40.dp).semantics { contentDescription = name }

private val CompactPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)

/** The page of [list] with the most of its height inside the viewport (the first on a tie). */
internal fun mostVisiblePage(list: LazyListState): Int {
    val info = list.layoutInfo
    val shown = info.visibleItemsInfo
    if (shown.isEmpty()) return list.firstVisibleItemIndex
    return shown.maxBy { minOf(it.offset + it.size, info.viewportEndOffset) - maxOf(it.offset, info.viewportStartOffset) }.index
}

/** The TV's page picker (SF-084): buttons only, so the remote never needs the keyboard. */
@Composable
private fun PagePicker(start: Int, count: Int, onGo: (Int) -> Unit, onCancel: () -> Unit) {
    var target by remember { mutableIntStateOf(start.coerceIn(1, count)) }
    val go = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { go.requestFocus() } }
    fun step(by: Int) { target = (target + by).coerceIn(1, count) }
    Row(Modifier.horizontalScroll(rememberScrollState()).testTag("pdfPicker"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { step(-10) }, modifier = Modifier.focusRing(PillShape).testTag("pdfPickMinus10")) { Text("−10") }
        OutlinedButton(onClick = { step(-1) }, modifier = Modifier.focusRing(PillShape).testTag("pdfPickMinus1")) { Text("−1") }
        Text(stringResource(Res.string.client_document_page, target.toString(), count.toString()), Modifier.testTag("pdfPickTarget"), style = MaterialTheme.typography.titleSmall)
        OutlinedButton(onClick = { step(1) }, modifier = Modifier.focusRing(PillShape).testTag("pdfPickPlus1")) { Text("+1") }
        OutlinedButton(onClick = { step(10) }, modifier = Modifier.focusRing(PillShape).testTag("pdfPickPlus10")) { Text("+10") }
        OutlinedButton(onClick = { onGo(target) }, modifier = Modifier.focusRequester(go).focusRing(PillShape).testTag("pdfPickGo")) { Text(stringResource(Res.string.client_document_go)) }
        OutlinedButton(onClick = onCancel, modifier = Modifier.focusRing(PillShape).testTag("pdfPickCancel")) { Text(stringResource(Res.string.common_cancel)) }
    }
}

@Composable
private fun PageJump(count: Int, focusField: Boolean = false, onGo: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusField) runCatching { field.requestFocus() } }
    val page = text.toIntOrNull()?.takeIf { it in 1..count }
    fun go() { page?.let { onGo(it); text = "" } }
    OutlinedTextField(
        value = text,
        onValueChange = { v -> text = v.filter(Char::isDigit).take(6) },
        label = { Text(stringResource(Res.string.client_document_go_to_page)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { go() }),
        modifier = Modifier.width(150.dp).focusRequester(field).testTag("pdfJump"),
    )
    OutlinedButton(onClick = { go() }, enabled = page != null, modifier = Modifier.focusRing(PillShape).testTag("pdfGo")) {
        Text(stringResource(Res.string.client_document_go))
    }
}

/** One page: asked for only while it is composed (in view), at [renderPx]; white like paper. */
@Composable
private fun PdfPage(session: PdfSession, index: Int, renderPx: Int, shown: Dp) {
    val result by produceState<PdfPageResult?>(null, index, renderPx) { value = session.page(index, renderPx) }
    val label = stringResource(Res.string.client_document_page_number, (index + 1).toString())
    Box(
        Modifier.width(shown).aspectRatio(1f / session.aspect(index)).background(Color.White).testTag("pdfPage$index"),
        contentAlignment = Alignment.Center,
    ) {
        when (val r = result) {
            null -> CircularProgressIndicator(Modifier.size(32.dp))
            is PdfPageResult.Image -> Image(r.bitmap, label, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            is PdfPageResult.Failed -> Text(stringResource(Res.string.client_document_page_failed), Modifier.padding(16.dp), color = Color.DarkGray)
        }
    }
}
