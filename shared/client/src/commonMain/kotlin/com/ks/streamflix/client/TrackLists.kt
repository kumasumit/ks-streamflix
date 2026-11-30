package com.ks.streamflix.client

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_subtitles_heading
import com.ks.streamflix.client.resources.client_subtitles_off
import com.ks.streamflix.client.resources.client_tracks_audio_heading
import com.ks.streamflix.client.ui.ChoiceButton
import org.jetbrains.compose.resources.stringResource

/** A track as a list offers it: the app's name for it, its language code, and the name shown. */
data class TrackChoice(val id: String, val language: String?, val name: String)

/**
 * The list an item's page opens to choose audio or subtitles, shown over the page until a choice
 * or Back ([onClose]). The phone and TV apps show ks-utility's lists, the same as in the player.
 */
interface TrackLists {
    @Composable
    fun Audio(tracks: List<TrackChoice>, selected: String?, onSelect: (String) -> Unit, onClose: () -> Unit)

    /** [selected] and the choice are null for Off. */
    @Composable
    fun Subtitles(tracks: List<TrackChoice>, selected: String?, onSelect: (String?) -> Unit, onClose: () -> Unit)
}

/** A plain list, for an app without ks-utility's player screen (the computer's window). */
object PlainTrackLists : TrackLists {
    @Composable
    override fun Audio(tracks: List<TrackChoice>, selected: String?, onSelect: (String) -> Unit, onClose: () -> Unit) =
        PlainList(stringResource(Res.string.client_tracks_audio_heading), tracks.map { it.id to it.name }, selected, { onSelect(it!!) }, onClose)

    @Composable
    override fun Subtitles(tracks: List<TrackChoice>, selected: String?, onSelect: (String?) -> Unit, onClose: () -> Unit) =
        PlainList(
            stringResource(Res.string.client_subtitles_heading),
            listOf<Pair<String?, String>>(null to stringResource(Res.string.client_subtitles_off)) + tracks.map { it.id to it.name },
            selected, onSelect, onClose,
        )

    @Composable
    private fun PlainList(title: String, lines: List<Pair<String?, String>>, selected: String?, onSelect: (String?) -> Unit, onClose: () -> Unit) {
        Dialog(onDismissRequest = onClose) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.background) {
                Column(
                    Modifier.heightIn(max = 520.dp).padding(20.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    lines.forEach { (id, name) -> ChoiceButton(name, id == selected) { onSelect(id) } }
                }
            }
        }
    }
}
