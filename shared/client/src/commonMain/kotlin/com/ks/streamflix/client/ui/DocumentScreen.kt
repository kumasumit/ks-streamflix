package com.ks.streamflix.client.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.Item
import com.ks.streamflix.client.document.DocBlock
import com.ks.streamflix.client.document.DocSheet
import com.ks.streamflix.client.document.DocumentView
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_document_broken
import com.ks.streamflix.client.resources.client_document_legacy
import com.ks.streamflix.client.resources.client_document_macros
import com.ks.streamflix.client.resources.client_document_open_elsewhere
import com.ks.streamflix.client.resources.client_document_too_large
import com.ks.streamflix.client.resources.client_document_truncated
import org.jetbrains.compose.resources.stringResource

/** Widest a table cell gets; a long cell wraps to three lines and ends with "…". */
private val CELL_WIDTH = 160.dp

/**
 * A document from a Documents library (specs/plan-homehub.md, section 2), read-only. Every block
 * takes focus in turn, so a TV remote scrolls through it like a phone's finger; Back returns to
 * the file's page. A PDF is [PdfViewer].
 */
@Composable
internal fun DocumentScreen(vm: AppViewModel, state: UiState, screen: Screen.Document) {
    // SF-086: in a short window (a phone on its side) the title shares the Back row, so the page keeps the screen.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    val short = maxHeight < 480.dp
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 12.dp)) {
        if (short) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackRow(vm, "")
                Text(displayTitle(screen.item), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        } else {
            BackRow(vm, "")
            Text(displayTitle(screen.item), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        }
        // SF-079: "Open in another app" with nothing to open it set the error, but this screen never showed it.
        ErrorText(state.error)
        when (val view = screen.view) {
            is DocumentView.Blocks -> {
                if (view.macrosIgnored) Muted(stringResource(Res.string.client_document_macros))
                // SF-085: a remote or keyboard starts on the text (the first block), with a ring showing where it is.
                val first = remember { FocusRequester() }
                LazyColumn(Modifier.widthIn(max = 860.dp).testTag("document"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(view.blocks) { index, block ->
                        // Asked here, where the block is composed (a lazy list composes its items in the layout pass).
                        if (index == 0) LaunchedEffect(Unit) { if (vm.host.focusesFirstField) runCatching { first.requestFocus() } }
                        Block(block, Modifier.then(if (index == 0) Modifier.focusRequester(first) else Modifier).focusRing().focusable().padding(4.dp))
                    }
                }
            }
            is DocumentView.Sheets -> Sheets(view.sheets, vm.host.focusesFirstField)
            DocumentView.Legacy -> Refused(vm, state, screen.item, stringResource(Res.string.client_document_legacy), vm.host.focusesFirstField)
            DocumentView.TooLarge -> Refused(vm, state, screen.item, stringResource(Res.string.client_document_too_large), vm.host.focusesFirstField)
            DocumentView.Broken -> Refused(vm, state, screen.item, stringResource(Res.string.client_document_broken), vm.host.focusesFirstField)
            is DocumentView.Pdf -> androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth()) { PdfViewer(view.session, vm.host.isTv, vm.host.focusesFirstField) }
            is DocumentView.PdfFailed -> Refused(vm, state, screen.item, stringResource(pdfProblemText(view.problem)), vm.host.focusesFirstField)
        }
    }
    }
}

@Composable
private fun Refused(vm: AppViewModel, state: UiState, item: Item, why: String, focusButton: Boolean) {
    // SF-085: the one thing to do here has the focus when the screen opens.
    val button = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusButton && !state.offline) runCatching { button.requestFocus() } }
    Text(why, modifier = Modifier.testTag("documentRefused"))
    OutlinedButton(onClick = { vm.openDocumentElsewhere(item) }, enabled = !state.offline, modifier = Modifier.focusRequester(button).focusRing(PillShape).testTag("documentOpenElsewhere")) {
        Text(stringResource(Res.string.client_document_open_elsewhere))
    }
}

@Composable
private fun Block(block: DocBlock, modifier: Modifier = Modifier) {
    when (block) {
        is DocBlock.Heading -> Text(
            block.text, modifier,
            style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall
                2 -> MaterialTheme.typography.titleLarge
                else -> MaterialTheme.typography.titleMedium
            },
            fontWeight = FontWeight.SemiBold,
        )
        is DocBlock.Paragraph -> Text(block.text, modifier, style = MaterialTheme.typography.bodyLarge)
        is DocBlock.Bullets -> Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.forEach { Text("•  $it", style = MaterialTheme.typography.bodyLarge) }
        }
        is DocBlock.Numbered -> Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.forEachIndexed { i, text -> Text("${block.start + i}.  $text", style = MaterialTheme.typography.bodyLarge) }
        }
        is DocBlock.Code -> Text(
            block.text, modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, softWrap = false,
        )
        is DocBlock.Quote -> Column(modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.blocks.forEach { Block(it) }
        }
        is DocBlock.Table -> Column(modifier.horizontalScroll(rememberScrollState())) {
            TableRow(block.headers, header = true)
            block.rows.forEach { TableRow(it, header = false) }
        }
        DocBlock.Rule -> HorizontalDivider(modifier)
    }
}

@Composable
private fun Sheets(sheets: List<DocSheet>, focusRows: Boolean) {
    var current by remember { mutableIntStateOf(0) }
    val sheet = sheets.getOrNull(current) ?: return
    // SF-085: a remote starts on the first row.
    val first = remember { FocusRequester() }
    if (sheets.size > 1) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sheets.forEachIndexed { i, s ->
                FilterChip(selected = i == current, onClick = { current = i }, label = { Text(s.name) }, modifier = Modifier.focusRing(PillShape))
            }
        }
    }
    if (sheet.truncated) Muted(stringResource(Res.string.client_document_truncated))
    // Wide sheets scroll sideways as one block; the rows below are only composed when seen.
    val columns = maxOf(sheet.headers.size, sheet.rows.maxOfOrNull { it.size } ?: 0)
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        LazyColumn(Modifier.width(CELL_WIDTH * columns.coerceAtLeast(1)).testTag("sheet")) {
            if (sheet.headers.isNotEmpty()) item { TableRow(sheet.headers, header = true) }
            itemsIndexed(sheet.rows) { index, row ->
                if (index == 0) LaunchedEffect(Unit) { if (focusRows) runCatching { first.requestFocus() } }
                TableRow(row, header = false, Modifier.then(if (index == 0) Modifier.focusRequester(first) else Modifier).focusRing().focusable().testTag("sheetRow"))
            }
        }
    }
}

@Composable
private fun TableRow(cells: List<String>, header: Boolean, modifier: Modifier = Modifier) {
    Row(modifier) {
        cells.forEach { cell ->
            Text(
                cell, Modifier.width(CELL_WIDTH).padding(horizontal = 6.dp, vertical = 4.dp),
                fontWeight = if (header) FontWeight.SemiBold else null,
                maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
