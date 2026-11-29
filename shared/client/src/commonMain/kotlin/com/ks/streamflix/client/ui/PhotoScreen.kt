package com.ks.streamflix.client.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.ImageKind
import org.jetbrains.compose.resources.decodeToImageBitmap

/** The width a photo is asked for: enough for a TV screen; the server makes it. */
private const val PHOTO_WIDTH = 1920

/**
 * One photo on the whole screen. Left and Right on a remote or keyboard, or a tap on either half,
 * show the one before or after; Back returns to the grid. One picture is held at a time.
 */
@Composable
fun PhotoScreen(vm: AppViewModel, screen: Screen.Photo) {
    val item = screen.photos[screen.index]
    val picture by produceState<Pair<Long, ImageBitmap?>?>(null, item.id) {
        value = null
        value = item.id to runCatching { vm.client?.image(item.id, ImageKind.POSTER, PHOTO_WIDTH)?.decodeToImageBitmap() }.getOrNull()
    }
    val focus = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(focus)
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> { vm.stepPhoto(-1); true }
                    Key.DirectionRight, Key.DirectionCenter, Key.Enter -> { vm.stepPhoto(1); true }
                    else -> false
                }
            }
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        val shown = picture?.takeIf { it.first == item.id }
        when {
            shown == null -> CircularProgressIndicator()
            shown.second == null -> ErrorText("common.error.generic")
            else -> Image(shown.second!!, contentDescription = item.title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
        Row(Modifier.fillMaxSize()) {
            for (step in listOf(-1, 1)) {
                Box(Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, indication = null) { vm.stepPhoto(step) })
            }
        }
        Text(
            "${item.title} · ${screen.index + 1}/${screen.photos.size}", color = Color.White, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
