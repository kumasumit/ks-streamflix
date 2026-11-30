package com.ks.streamflix.client

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ks.utility.playbackui.PlayerFormFactor
import com.ks.utility.playbackui.PlayerTheme
import com.ks.utility.playbackui.ui.ListedTrack
import com.ks.utility.playbackui.ui.PlayerAudioList
import com.ks.utility.playbackui.ui.PlayerSubtitleList

/** ks-utility's audio and subtitle lists on an item's page: at the right on a TV, in the middle on a phone. */
internal class SharedTrackLists(private val isTv: Boolean) : TrackLists {
    @Composable
    override fun Audio(tracks: List<TrackChoice>, selected: String?, onSelect: (String) -> Unit, onClose: () -> Unit) =
        Panel(onClose) { modifier, theme -> PlayerAudioList(tracks.map(::listed), selected, onSelect, form, modifier, theme) }

    @Composable
    override fun Subtitles(tracks: List<TrackChoice>, selected: String?, onSelect: (String?) -> Unit, onClose: () -> Unit) =
        Panel(onClose) { modifier, theme -> PlayerSubtitleList(tracks.map(::listed), selected, onSelect, form, modifier, theme = theme) }

    private val form get() = if (isTv) PlayerFormFactor.Tv else PlayerFormFactor.Phone

    private fun listed(track: TrackChoice) = ListedTrack(track.id, track.language)

    @Composable
    private fun Panel(onClose: () -> Unit, list: @Composable (Modifier, PlayerTheme) -> Unit) {
        val theme = PlayerTheme(MaterialTheme.colorScheme, MaterialTheme.typography)
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize(), contentAlignment = if (isTv) Alignment.CenterEnd else Alignment.Center) {
                val size = if (isTv) Modifier.padding(horizontal = 48.dp, vertical = 27.dp).fillMaxWidth(0.42f)
                else Modifier.padding(16.dp).widthIn(max = 420.dp).fillMaxWidth()
                list(size.fillMaxHeight(), theme)
            }
        }
    }
}
