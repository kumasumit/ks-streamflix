package com.ks.streamflix.client.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_search_failed
import com.ks.streamflix.client.resources.client_search_hint
import com.ks.streamflix.client.resources.client_search_none
import com.ks.streamflix.client.resources.client_search_title
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.BackRow
import com.ks.streamflix.client.ui.CARD_WIDTH
import com.ks.streamflix.client.ui.ItemCard
import com.ks.streamflix.client.ui.Muted
import com.ks.streamflix.client.ui.UiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The most results shown: more than this is narrowed by typing on. */
private const val MAX_RESULTS = 60

/**
 * The videos matching [query]: every word of it is in the title, the series name or the year.
 * Title order, the episodes of a series in theirs. An empty query finds nothing.
 */
fun searchItems(items: List<Item>, query: String): List<Item> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    return items.filter { item ->
        val text = listOfNotNull(item.title, item.series, item.year?.toString()).joinToString(" ").lowercase()
        item.kind != ItemKind.PHOTO && words.all { it in text }
    }.sortedWith(compareBy({ (it.series ?: it.title).lowercase() }, { it.season ?: 0 }, { it.episode ?: 0 }, { it.title.lowercase() }))
        .take(MAX_RESULTS)
}

/** Search by name over every library the viewer sees. The lists are read once, when the page opens. */
class SearchPage : PluginPage {
    var query by mutableStateOf("")
    /** Null while they are being read. */
    var items by mutableStateOf<List<Item>?>(null)
        private set
    private var failed by mutableStateOf(false)
    private var opened: Long? = null

    override fun onOpen(vm: AppViewModel) = load(vm)

    override fun onForeground(vm: AppViewModel) = load(vm)

    private fun load(vm: AppViewModel) {
        val client = vm.client ?: return
        vm.viewModelScope.launch {
            try {
                items = client.libraries().flatMap { client.items(it.id) }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
            }
        }
    }

    @Composable
    override fun Content(vm: AppViewModel, state: UiState) {
        val field = remember { FocusRequester() }
        val focus = LocalFocusManager.current
        // The remote starts on the box, or back on the result last opened.
        val last = opened
        if (vm.host.isTv && last == null) LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BackRow(vm, stringResource(Res.string.client_search_title))
            OutlinedTextField(
                query, { query = it.take(100); opened = null },
                placeholder = { Text(stringResource(Res.string.client_search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // The results are already there: the focus goes down to them, which closes the keyboard.
                keyboardActions = KeyboardActions(onSearch = { if (!focus.moveFocus(FocusDirection.Down)) focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().focusRequester(field),
            )
            val all = items
            val found = remember(all, query) { searchItems(all.orEmpty(), query) }
            if (failed) Muted(stringResource(Res.string.client_search_failed))
            else if (all != null && query.isNotBlank() && found.isEmpty()) Muted(stringResource(Res.string.client_search_none))
            LazyVerticalGrid(GridCells.Adaptive(CARD_WIDTH), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(2.dp)) {
                items(found, key = { it.id }) { item ->
                    ItemCard(item, focus = vm.host.isTv && item.id == last) { opened = item.id; vm.openItem(item) }
                }
            }
        }
    }
}

class SearchPlugin : ClientPlugin {
    override val id = "search"

    override fun install(context: ClientPluginContext) {
        context.setSearchPage { SearchPage() }
    }
}
