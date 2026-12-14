package com.ks.streamflix.client.ui

import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import com.ks.streamflix.client.PlayRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.FlowRow
import com.ks.streamflix.client.playback.LocalPlayerJumps
import com.ks.streamflix.client.playback.PlayerJumps
import com.ks.streamflix.client.resources.client_search_title
import com.ks.streamflix.client.resources.client_series_episodes
import com.ks.streamflix.client.resources.client_series_season
import com.ks.streamflix.client.resources.client_library_unavailable
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.ProfilesApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import com.ks.streamflix.client.plugin.ImageCache
import org.jetbrains.compose.resources.decodeToImageBitmap
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.ks.streamflix.client.resources.client_item_watched
import com.ks.streamflix.client.resources.client_item_next_episode
import com.ks.streamflix.client.resources.client_item_previous_episode
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.Item
import com.ks.streamflix.client.breakableName
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.ProvideLanguage
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.allStringResources
import com.ks.streamflix.client.resources.client_connect_address
import com.ks.streamflix.client.resources.client_connect_address_hint
import com.ks.streamflix.client.resources.client_connect_found
import com.ks.streamflix.client.resources.client_connect_heading
import com.ks.streamflix.client.resources.client_connect_none
import com.ks.streamflix.client.resources.client_connect_search_again
import com.ks.streamflix.client.resources.client_connect_searching
import com.ks.streamflix.client.resources.client_connect_needs_local_network
import com.ks.streamflix.client.resources.client_connect_find_servers
import com.ks.streamflix.client.resources.client_connect_submit
import com.ks.streamflix.client.resources.client_field_name
import com.ks.streamflix.client.resources.client_field_password
import com.ks.streamflix.client.resources.client_home_empty
import com.ks.streamflix.client.resources.client_home_my_media
import com.ks.streamflix.client.resources.client_home_see_all
import com.ks.streamflix.client.resources.client_library_kind_documents
import com.ks.streamflix.client.resources.client_library_kind_movies
import com.ks.streamflix.client.resources.client_library_kind_music_videos
import com.ks.streamflix.client.resources.client_library_kind_photos
import com.ks.streamflix.client.resources.client_library_kind_shows
import com.ks.streamflix.client.resources.client_library_kind_songs
import com.ks.streamflix.client.resources.client_item_episode
import com.ks.streamflix.client.resources.client_item_open_file
import com.ks.streamflix.client.resources.client_item_play
import com.ks.streamflix.client.resources.client_item_resume
import com.ks.streamflix.client.resources.client_item_start_over
import com.ks.streamflix.client.resources.client_library_empty
import com.ks.streamflix.client.resources.client_settings_change_server
import com.ks.streamflix.client.resources.client_profiles_current
import com.ks.streamflix.client.resources.client_profiles_heading
import com.ks.streamflix.client.resources.client_profiles_locked
import com.ks.streamflix.client.resources.client_profiles_pin
import com.ks.streamflix.client.resources.client_profiles_submit
import com.ks.streamflix.client.resources.client_settings_language_system
import com.ks.streamflix.client.resources.client_settings_server_profile
import com.ks.streamflix.client.resources.client_profiles_watching
import com.ks.streamflix.client.resources.client_settings_device
import com.ks.streamflix.client.resources.client_settings_server
import com.ks.streamflix.client.resources.client_settings_sign_out
import com.ks.streamflix.client.resources.client_settings_user
import com.ks.streamflix.client.resources.client_settings_version
import com.ks.streamflix.client.resources.client_sign_in_heading
import com.ks.streamflix.client.resources.client_item_unavailable
import com.ks.streamflix.client.resources.client_item_drive_missing
import com.ks.streamflix.client.resources.client_pair_heading
import com.ks.streamflix.client.resources.client_pair_intro
import com.ks.streamflix.client.resources.client_pair_name
import com.ks.streamflix.client.resources.client_pair_pin
import com.ks.streamflix.client.resources.client_pair_submit
import com.ks.streamflix.client.resources.client_qr_address
import com.ks.streamflix.client.resources.client_qr_heading
import com.ks.streamflix.client.resources.client_qr_open
import com.ks.streamflix.client.resources.client_qr_paste
import com.ks.streamflix.client.resources.client_qr_paste_help
import com.ks.streamflix.client.resources.client_qr_server_id
import com.ks.streamflix.client.resources.client_qr_warning
import com.ks.streamflix.client.resources.common_cancel
import com.ks.streamflix.client.resources.common_remove
import com.ks.streamflix.client.resources.client_servers_add
import com.ks.streamflix.client.resources.client_servers_heading
import com.ks.streamflix.client.resources.client_server_offline
import com.ks.streamflix.client.resources.client_server_offline_yours
import com.ks.streamflix.client.resources.client_item_play_offline
import com.ks.streamflix.client.resources.client_servers_in_use
import com.ks.streamflix.client.resources.client_servers_use
import com.ks.streamflix.client.resources.client_servers_remove_help
import com.ks.streamflix.client.resources.client_servers_remove_question
import com.ks.streamflix.client.resources.client_servers_signed_out
import com.ks.streamflix.client.resources.client_sign_in_submit
import com.ks.streamflix.client.resources.common_back
import com.ks.streamflix.client.resources.client_settings_appearance
import com.ks.streamflix.client.resources.client_layout_grid
import com.ks.streamflix.client.resources.client_layout_list
import com.ks.streamflix.client.resources.client_layout_title
import com.ks.streamflix.client.resources.client_settings_playback
import com.ks.streamflix.client.resources.client_settings_rotation_follow
import com.ks.streamflix.client.resources.client_settings_rotation_hint
import com.ks.streamflix.client.resources.client_settings_rotation_landscape
import com.ks.streamflix.client.resources.client_settings_rotation_title
import com.ks.streamflix.client.resources.client_settings_rotation_upright
import com.ks.streamflix.client.settings.RotationChoices
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.resources.common_theme_dark
import com.ks.streamflix.client.resources.common_theme_light
import com.ks.streamflix.client.resources.common_theme_system
import com.ks.streamflix.client.resources.common_theme_title
import com.ks.streamflix.client.resources.common_language
import com.ks.streamflix.client.resources.common_language_english
import com.ks.streamflix.client.resources.common_language_hindi
import com.ks.streamflix.client.resources.common_language_system
import com.ks.streamflix.client.resources.client_server_looking
import com.ks.streamflix.client.resources.client_server_looking_yours
import com.ks.streamflix.client.resources.client_server_pair_again
import com.ks.streamflix.client.resources.client_server_identity_changed
import com.ks.streamflix.client.resources.client_server_unable
import com.ks.streamflix.client.resources.client_server_unable_yours
import com.ks.streamflix.client.resources.common_retry
import com.ks.streamflix.client.resources.common_settings
import com.ks.streamflix.client.settings.LanguageChoice
import com.ks.streamflix.client.settings.LayoutMode
import com.ks.utility.theme.ThemeMode
import com.ks.streamflix.client.settings.resolveLanguage
import org.jetbrains.compose.resources.stringResource

/** Loads the picture for an item's card at a width in pixels (from the plugins); null shows the initial. */
val LocalCardImage = staticCompositionLocalOf<suspend (Item, Int) -> ImageBitmap?> { { _, _ -> null } }

/** Loads a 16:9 still/backdrop for an episode card at a width in pixels (from the plugins); null falls back to [LocalCardImage]. */
val LocalCardBackdrop = staticCompositionLocalOf<suspend (Item, Int) -> ImageBitmap?> { { _, _ -> null } }

/** Loads a profile's uploaded avatar picture; null renders the profile's preset/initials circle. */
val LocalProfileAvatar = staticCompositionLocalOf<suspend (Profile) -> ImageBitmap?> { { null } }

/**
 * What the player is asked to play, as it changes. A player that goes on while the app is hidden
 * (songs on the phone) reads it here: the screen is not drawn again until the app is back.
 */
val LocalPlayRequests = staticCompositionLocalOf<Flow<PlayRequest>?> { null }

/** The whole app, for every platform. [header] is shown above the screens (the desktop's server card). */
@Composable
fun StreamflixApp(vm: AppViewModel, header: @Composable () -> Unit = {}) {
    val state by vm.state.collectAsState()
    val host = vm.host
    ProvideLanguage(resolveLanguage(state.language, host.preferredLanguages)) {
        val cardImage: suspend (Item, Int) -> ImageBitmap? = { item, width ->
            val c = vm.client
            if (c == null) null else vm.plugins.cardImages.firstNotNullOfOrNull { runCatching { it(c, item, width) }.getOrNull() }
        }
        val cardBackdrop: suspend (Item, Int) -> ImageBitmap? = { item, width ->
            val c = vm.client
            if (c == null) null else vm.plugins.cardBackdrops.firstNotNullOfOrNull { runCatching { it(c, item, width) }.getOrNull() }
        }
        val profileAvatar: suspend (Profile) -> ImageBitmap? = { profile ->
            val c = vm.client
            val av = profile.avatar
            if (c == null || av == null || av.startsWith("preset:")) null
            else ImageCache.get("${c.cacheKey}|avatar|${profile.id}|$av") {
                runCatching { c.profileAvatar(profile.id, av)?.decodeToImageBitmap() }.getOrNull()
            }
        }
        CompositionLocalProvider(
            LocalCardImage provides cardImage,
            LocalCardBackdrop provides cardBackdrop,
            LocalProfileAvatar provides profileAvatar,
            LocalAppLanguage provides resolveLanguage(state.language, host.preferredLanguages),
        ) {
        StreamflixTheme(host.isTv, state.theme) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val screen = state.screen
                if (screen is Screen.Playing) {
                    // A new request (another episode, or the conversion after a failure) gets a new player,
                    // unless the host’s player stays and opens it itself.
                    key(if (host.keepsPlayer) Unit else screen.request) {
                        val jumps = PlayerJumps { to, p, d, watched -> vm.skipTo(screen.item, to, p, d, watched) }
                        val requests = remember(vm) { vm.state.mapNotNull { (it.screen as? Screen.Playing)?.request }.distinctUntilChanged() }
                        CompositionLocalProvider(LocalPlayerJumps provides jumps, LocalPlayRequests provides requests) {
                            host.Player(
                                screen.request,
                                onProgress = { p, d -> vm.playbackProgress(screen.item, p, d) },
                                onExit = { p, d -> vm.playbackStopped(screen.item, p, d) },
                                onFailure = { problem, p -> vm.playbackFailed(screen.item, p, problem) },
                                onNext = { d, viewer -> vm.playNext(screen.item, d, viewer) },
                            )
                        }
                    }
                    return@Surface
                }
                if (screen is Screen.Page && screen.page.fullScreen) {
                    key(screen.page) { screen.page.Content(vm, state) }
                    return@Surface
                }
                if (screen is Screen.Photo) {
                    PhotoScreen(vm, screen)
                    return@Surface
                }
                // Overscan-safe margins on a TV: 48 dp sideways, 27 dp top and bottom.
                val padding = if (host.isTv) PaddingValues(horizontal = 48.dp, vertical = 27.dp) else PaddingValues(16.dp)
                Column(Modifier.fillMaxSize().padding(padding)) {
                    header()
                    ServerSearch(vm, state)
                    when (screen) {
                        Screen.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        Screen.Connect -> ConnectScreen(vm, state)
                        Screen.SignIn -> SignInScreen(vm, state)
                        Screen.Pair -> PairScreen(vm, state)
                        is Screen.PairLink -> PairLinkScreen(vm, state, screen.link)
                        Screen.Profiles -> ProfilesScreen(vm, state)
                        Screen.Home -> HomeScreen(vm, state)
                        is Screen.LibraryPage -> LibraryScreen(vm, state, screen)
                        is Screen.Series -> SeriesScreen(vm, state, screen)
                        is Screen.Detail -> DetailScreen(vm, state, screen.item)
                        is Screen.Document -> DocumentScreen(vm, state, screen)
                        Screen.Settings -> SettingsScreen(vm, state)
                        Screen.Servers -> ServersScreen(vm, state)
                        is Screen.Page -> key(screen.page) { screen.page.Content(vm, state) }
                        is Screen.Playing, is Screen.Photo -> Unit
                    }
                }
            }
        }
        }
    }
}

// Screens move the focus only on a TV, where the remote needs a starting point.

// ---- Connect and sign in ------------------------------------------------------------------------

@Composable
internal fun ConnectScreen(vm: AppViewModel, state: UiState) {
    var address by rememberSaveable { mutableStateOf("") }
    val first = remember { FocusRequester() }
    // Always scrolls (specs/responsive-ui.md): a low window, a large font or the explanation of the
    // local network question must never push the address field or Connect out of reach.
    val scroll = rememberScrollState()
    // SF-065: keep compact spacing so the Connect button fits cleanly without scrolling at 125% / 150% in small desktop windows.
    Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading(stringResource(Res.string.client_connect_heading))
        Muted(stringResource(Res.string.client_connect_found))
        when {
            state.searching -> Muted(stringResource(Res.string.client_connect_searching))
            state.searchNeedsAsking -> Muted(stringResource(Res.string.client_connect_needs_local_network))
            state.found.isEmpty() -> Muted(stringResource(Res.string.client_connect_none))
        }
        state.found.forEachIndexed { i, server ->
            ListRow(server.name, server.address, Modifier.then(if (i == 0) Modifier.focusRequester(first) else Modifier)) { vm.connect(server.address) }
        }
        OutlinedButton(onClick = { vm.discover(userAsked = true) }, modifier = Modifier.focusRing(PillShape), enabled = !state.searching) {
            Text(stringResource(if (state.searchNeedsAsking) Res.string.client_connect_find_servers else Res.string.client_connect_search_again))
        }
        OutlinedTextField(
            value = address, onValueChange = { address = it },
            label = { Text(stringResource(Res.string.client_connect_address)) },
            placeholder = { Text(stringResource(Res.string.client_connect_address_hint, "192.168.1.20:8742")) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { vm.connect(address) }),
            modifier = Modifier.fillMaxWidth().then(if (state.found.isEmpty()) Modifier.focusRequester(first) else Modifier),
        )
        ErrorText(state.error)
        PrimaryButton(stringResource(Res.string.client_connect_submit), busy = state.busy) { vm.connect(address) }
        if (vm.pairsByLink) PasteLink(vm)
        // A window has no Back key: from the saved servers, a way back to them.
        if (vm.keepsSeveralServers && !vm.host.isTv && vm.client != null) {
            TextButton(onClick = { vm.back() }, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.common_back)) }
        }
    }
    LaunchedEffect(state.found.isEmpty()) { if (vm.host.focusesFirstField) runCatching { first.requestFocus() } }
}

@Composable
private fun PairScreen(vm: AppViewModel, state: UiState) {
    var pin by remember { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf(vm.deviceName) }
    val first = remember { FocusRequester() }
    // Scrolls: a phone held sideways is too low for all of it, and Change server is at the end.
    Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading(stringResource(Res.string.client_pair_heading, state.serverName ?: state.server.orEmpty()))
        Text(stringResource(Res.string.client_pair_intro))
        // Above the fields, where the keyboard that opens on a TV does not cover it.
        ErrorText(state.error)
        OutlinedTextField(
            name, { name = it.take(64) }, label = { Text(stringResource(Res.string.client_pair_name)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().leaveWithUpDown(),
        )
        OutlinedTextField(
            pin, { v -> pin = v.filter { it in '0'..'9' }.take(4) }, label = { Text(stringResource(Res.string.client_pair_pin)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { vm.pair(pin, name) }),
            modifier = Modifier.fillMaxWidth().focusRequester(first).leaveWithUpDown(),
        )
        PrimaryButton(stringResource(Res.string.client_pair_submit), busy = state.busy) { vm.pair(pin, name) }
        if (vm.pairsByLink) PasteLink(vm)
        TextButton(onClick = vm::changeServer, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.client_settings_change_server)) }
    }
    LaunchedEffect(Unit) { if (vm.host.focusesFirstField) runCatching { first.requestFocus() } }
}

/** The field for a pairing link copied from the server's dashboard (phase 2, train B). */
@Composable
private fun PasteLink(vm: AppViewModel) {
    // Not saved with the screen's state: the link holds a secret.
    var link by remember { mutableStateOf("") }
    Spacer(Modifier.height(8.dp))
    Muted(stringResource(Res.string.client_qr_paste_help))
    OutlinedTextField(
        link, { link = it }, label = { Text(stringResource(Res.string.client_qr_paste)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { vm.openPairingLink(link) }),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedButton(onClick = { vm.openPairingLink(link) }, modifier = Modifier.focusRing(PillShape), enabled = link.isNotBlank()) {
        Text(stringResource(Res.string.client_qr_open))
    }
}

/** Confirms pairing with the server a QR code or link names; nothing is sent before. */
@Composable
private fun PairLinkScreen(vm: AppViewModel, state: UiState, link: PairingLink) {
    var name by rememberSaveable { mutableStateOf(vm.deviceName) }
    Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading(stringResource(Res.string.client_qr_heading))
        Text(stringResource(Res.string.client_qr_warning))
        Muted(stringResource(Res.string.client_qr_address, link.addresses.joinToString(", ")))
        Muted(stringResource(Res.string.client_qr_server_id, link.serverId.take(16)))
        ErrorText(state.error)
        OutlinedTextField(
            name, { name = it.take(64) }, label = { Text(stringResource(Res.string.client_pair_name)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { vm.pairByLink(name) }),
            modifier = Modifier.fillMaxWidth(),
        )
        PrimaryButton(stringResource(Res.string.client_pair_submit), busy = state.busy) { vm.pairByLink(name) }
        TextButton(onClick = { vm.back() }, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.common_cancel)) }
    }
}

/** Up and Down on a remote leave a one-line text field, which would otherwise keep them. */
@Composable
private fun Modifier.leaveWithUpDown(): Modifier {
    val focus = LocalFocusManager.current
    return onPreviewKeyEvent { e ->
        val to = when (e.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> null
        }
        to != null && e.type == KeyEventType.KeyDown && focus.moveFocus(to)
    }
}

/** Who is watching (phase 2, train B): a profile, then its PIN if it has one. */
@Composable
internal fun ProfilesScreen(vm: AppViewModel, state: UiState) {
    val asked = state.pinFor
    if (asked != null) return ProfilePin(vm, state, asked)
    // The focus starts on the profile chosen last (or just left at its PIN), else the first.
    val focused = (state.lastFocused["profiles"] ?: vm.lastProfile)?.takeIf { id -> state.profiles.any { it.id == id } }
        ?: state.profiles.firstOrNull()?.id
    val cardWidth = if (vm.host.isTv) 172.dp else 142.dp
    val avatarSize = if (vm.host.isTv) 96.dp else 80.dp
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Heading(stringResource(Res.string.client_profiles_heading))
        if (state.profiles.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxWidth().padding(4.dp),
            ) {
                state.profiles.forEach { profile ->
                    key(profile.id) {
                        ProfileCard(
                            profile = profile,
                            avatarSize = avatarSize,
                            isTv = vm.host.isTv,
                            focus = vm.host.isTv && profile.id == focused,
                            modifier = Modifier.width(cardWidth),
                        ) { vm.chooseProfile(profile) }
                    }
                }
            }
        }
        if (state.busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        ErrorText(state.error)
        // Nothing to choose, or the list could not be read: another try.
        if (state.profiles.isEmpty() && !state.busy) {
            OutlinedButton(onClick = vm::onForeground, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.common_retry)) }
        }
        TextButton(onClick = vm::changeServer, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.client_settings_change_server)) }
    }
}

@Composable
private fun ProfileCard(
    profile: Profile,
    avatarSize: androidx.compose.ui.unit.Dp,
    isTv: Boolean,
    focus: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    val scale = if (isTv && isFocused) 1.04f else 1f
    Column(
        modifier
            .graphicsLayer(scaleX = scale, scaleY = scale)
            .focusRequester(requester)
            .onFocusChanged { isFocused = it.isFocused }
            .border(if (isFocused) 2.dp else 1.dp, if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, PosterShape)
            .background(MaterialTheme.colorScheme.surfaceVariant, PosterShape)
            .clip(PosterShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            ProfileAvatar(profile, avatarSize)
            if (profile.pin) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("🔒", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Text(
            profile.shownName(LocalAppLanguage.current),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (profile.pin) {
            Text(
                stringResource(Res.string.client_profiles_locked),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
    LaunchedEffect(focus) { if (focus) runCatching { requester.requestFocus() } }
}

/** Circular profile picture loaded from the server, or colored initials when using a preset or default. */
@Composable
internal fun ProfileAvatar(profile: Profile, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val loader = LocalProfileAvatar.current
    val av = profile.avatar
    val bitmap by produceState<ImageBitmap?>(null, profile.id, av) {
        value = if (av != null && !av.startsWith("preset:")) loader(profile) else null
    }
    // The colour stays with the main name; the initials follow the name shown in the app's language (specs/settings-page.md).
    val rgb = ProfilesApi.avatarColor(av, profile.id, profile.name)
    val bg = Color(0xFF000000L or rgb.toLong())
    val shown = profile.shownName(LocalAppLanguage.current)
    val initials = remember(shown) { avatarInitials(shown) }
    Box(
        modifier.size(size).clip(CircleShape).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        val img = bitmap
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            val textStyle = when {
                size >= 80.dp -> MaterialTheme.typography.headlineMedium
                size >= 40.dp -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.labelSmall
            }
            Text(initials, style = textStyle, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
        }
    }
}

/**
 * One letter for a one-word name, the first and last word's first letters otherwise; "?" for a blank name. A Devanagari name gets its
 * first letter only, with its vowel sign (आरव शाह: आ), since two such letters read as a word.
 */
internal fun avatarInitials(name: String): String {
    val parts = name.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 || parts[0][0] in '\u0900'..'\u097F' -> parts[0].firstLetter().uppercase()
        else -> (parts.first().firstLetter() + parts.last().firstLetter()).uppercase()
    }
}

/** The first letter as it is seen: a Devanagari consonant keeps its vowel sign or virama (आ, कि), and a surrogate pair stays whole. */
private fun String.firstLetter(): String {
    if (isEmpty()) return this
    var end = if (this[0].isHighSurrogate() && length > 1) 2 else 1
    while (end < length && (this[end].category == CharCategory.NON_SPACING_MARK || this[end].category == CharCategory.COMBINING_SPACING_MARK)) end++
    return substring(0, end)
}

@Composable
private fun ProfilePin(vm: AppViewModel, state: UiState, profile: Profile) {
    var pin by remember(profile.id) { mutableStateOf("") }
    val first = remember { FocusRequester() }
    Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BackRow(vm, "")
            ProfileAvatar(profile, 44.dp)
            Heading(profile.shownName(LocalAppLanguage.current), maxLines = 1)
        }
        // Above the field, where the keyboard that opens on a TV does not cover it.
        ErrorText(state.error)
        OutlinedTextField(
            pin, { v -> pin = v.filter { it in '0'..'9' }.take(ProfilesApi.PIN_MAX) },
            label = { Text(stringResource(Res.string.client_profiles_pin)) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { vm.enterPin(pin) }),
            modifier = Modifier.fillMaxWidth().focusRequester(first).leaveWithUpDown(),
        )
        PrimaryButton(stringResource(Res.string.client_profiles_submit), busy = state.busy) { vm.enterPin(pin) }
    }
    LaunchedEffect(profile.id) { if (vm.host.focusesFirstField) runCatching { first.requestFocus() } }
}

@Composable
private fun SignInScreen(vm: AppViewModel, state: UiState) {
    var name by rememberSaveable { mutableStateOf(state.user.orEmpty()) }
    var password by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    Column(Modifier.widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading(stringResource(Res.string.client_sign_in_heading, state.serverName ?: state.server.orEmpty()))
        OutlinedTextField(
            name, { name = it }, label = { Text(stringResource(Res.string.client_field_name)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().focusRequester(first),
        )
        OutlinedTextField(
            password, { password = it }, label = { Text(stringResource(Res.string.client_field_password)) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { vm.signIn(name, password) }),
            modifier = Modifier.fillMaxWidth(),
        )
        ErrorText(state.error)
        PrimaryButton(stringResource(Res.string.client_sign_in_submit), busy = state.busy) { vm.signIn(name, password) }
        TextButton(onClick = vm::changeServer, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.client_settings_change_server)) }
    }
    LaunchedEffect(Unit) { if (vm.host.focusesFirstField) runCatching { first.requestFocus() } }
}

// ---- Browsing -----------------------------------------------------------------------------------

@Composable
internal fun HomeScreen(vm: AppViewModel, state: UiState) {
    // Focus returns to the last opened item; the first time, it starts on the first card on screen
    // (the plugins' sections come first, then the libraries). Once a card has the focus, the screen
    // never moves it by itself: rows that load later must not take it, or OK opens another film
    // than the one shown focused. (Only with a remote: on a phone, focus would only show rings.)
    // The first card is known only once every section has loaded (the libraries often arrive first).
    var focusTaken by remember { mutableStateOf(false) }
    var sectionsLoaded by remember(state.homeVersion) { mutableStateOf(0) }
    val initialRow = when {
        sectionsLoaded < vm.plugins.homeSections.size -> null
        vm.plugins.homeSections.any { it.items.isNotEmpty() } -> vm.plugins.homeSections.indexOfFirst { it.items.isNotEmpty() }.toLong()
        state.rows.isNotEmpty() -> MY_MEDIA_ROW
        else -> null
    }
    val initialCard = when {
        initialRow == null -> null
        initialRow == MY_MEDIA_ROW -> state.rows.firstOrNull()?.library?.id
        else -> vm.plugins.homeSections[initialRow.toInt()].items.firstOrNull()?.id
    }
    // An item can be in two rows (Continue watching and its library), so the row is remembered too.
    val lastRow = state.lastFocused[HOME_ROW]
    fun restoreIn(row: Long): Long? = when {
        !vm.host.isTv || focusTaken -> null
        lastRow != null -> if (lastRow == row) state.lastFocused["home"] else null
        else -> if (initialRow == row) initialCard else null
    }
    fun open(row: Long, item: Item) {
        vm.rememberFocus("home", item.id)
        vm.rememberFocus(HOME_ROW, row)
        vm.openItem(item)
    }
    val onFocused = { focusTaken = true }
    val list = rememberLazyListState()
    // Back on this screen, the row left behind is scrolled to: a row off screen cannot take the focus.
    LaunchedEffect(state.rows.size, sectionsLoaded) {
        if (!vm.host.isTv || focusTaken || lastRow == null) return@LaunchedEffect
        val myMediaOffset = if (state.rows.isNotEmpty()) 1 else 0
        val sections = vm.plugins.homeSections.size
        // Items before the library rows: the heading, My Media (when libraries exist), and the plugin sections.
        val index = when {
            lastRow == MY_MEDIA_ROW -> 1
            lastRow < LIBRARY_ROWS -> 1 + myMediaOffset + lastRow.toInt()
            else -> {
                val at = state.rows.indexOfFirst { LIBRARY_ROWS + it.library.id == lastRow }
                if (at < 0) return@LaunchedEffect
                1 + myMediaOffset + sections + at
            }
        }
        if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
    }
    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item {
            // A narrow screen (a phone) puts the buttons under the name: beside it the name was squeezed to one letter per line (SF-030).
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Large text needs the room too: at font scale 2 the buttons alone fill 600 dp.
                val narrow = maxWidth < 720.dp * maxOf(1f, androidx.compose.ui.platform.LocalDensity.current.fontScale)
                val buttons: @Composable () -> Unit = {
                    state.profile?.let { name ->
                        val active = state.activeProfile ?: Profile(0L, name)
                        OutlinedButton(onClick = vm::switchProfile, modifier = Modifier.padding(end = 8.dp).focusRing(PillShape)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ProfileAvatar(active, 24.dp)
                                Text(stringResource(Res.string.client_profiles_current, active.shownName(LocalAppLanguage.current)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (vm.plugins.searchPage != null) {
                        OutlinedButton(onClick = vm::openSearch, modifier = Modifier.padding(end = 8.dp).focusRing(PillShape)) { Text(stringResource(Res.string.client_search_title)) }
                    }
                    OutlinedButton(onClick = vm::openSettings, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.common_settings)) }
                }
                if (narrow) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Heading(state.serverName ?: "KS StreamFlix", maxLines = 1)
                        FlowRow(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Heading(state.serverName ?: "KS StreamFlix", Modifier.weight(1f), maxLines = 1)
                        buttons()
                    }
                }
            }
        }
        if (state.rows.isNotEmpty()) {
            item(key = "my-media") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.client_home_my_media), style = MaterialTheme.typography.titleMedium)
                    MyMediaRow(state.rows, restoreIn(MY_MEDIA_ROW), onFocused) { library ->
                        vm.rememberFocus("home", library.id)
                        vm.rememberFocus(HOME_ROW, MY_MEDIA_ROW)
                        vm.openLibrary(library)
                    }
                }
            }
        }
        items(vm.plugins.homeSections.size) { i ->
            val section = vm.plugins.homeSections[i]
            LaunchedEffect(state.homeVersion) {
                vm.client?.let { runCatching { section.refresh(it) } }
                sectionsLoaded++
            }
            section.Content(open = { open(i.toLong(), it) }, focusId = restoreIn(i.toLong()), onFocused = onFocused)
        }
        // While the server is searched for, or was given up, the top of the screen says so.
        if (state.rows.isEmpty() && !state.busy && state.link == ServerLink.OK) item {
            // Nothing could be read (the server is off, or the network is): offered again, still paired.
            if (state.error != null) {
                val retry = remember { FocusRequester() }
                if (vm.host.isTv) LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
                OutlinedButton(onClick = vm::retry, modifier = Modifier.focusRequester(retry).focusRing(PillShape)) { Text(stringResource(Res.string.common_retry)) }
            } else Muted(stringResource(Res.string.client_home_empty))
        }
        items(state.rows, key = { it.library.id }) { row ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val rowKey = LIBRARY_ROWS + row.library.id
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(libraryTitle(row.library), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    val seeAll = remember { FocusRequester() }
                    if (restoreIn(rowKey) == SEE_ALL) LaunchedEffect(Unit) { runCatching { seeAll.requestFocus() } }
                    TextButton(
                        onClick = {
                            vm.rememberFocus("home", SEE_ALL)
                            vm.rememberFocus(HOME_ROW, rowKey)
                            vm.openLibrary(row.library)
                        },
                        modifier = Modifier.focusRequester(seeAll).onFocusChanged { if (it.isFocused) onFocused() }.focusRing(PillShape),
                    ) {
                        Text(stringResource(Res.string.client_home_see_all))
                    }
                }
                if (row.items.isEmpty()) {
                    Muted(stringResource(if (row.unavailable > 0) Res.string.client_library_unavailable else Res.string.client_library_empty))
                }
                if (row.library.kind == LibraryKind.SHOWS) {
                    SeriesRow(groupSeries(row.items).take(30), restoreIn(rowKey), onFocused) { series ->
                        vm.rememberFocus("home", series.episodes.first().id)
                        vm.rememberFocus(HOME_ROW, rowKey)
                        vm.openSeries(row.library, series.name)
                    }
                } else {
                    ItemRow(row.items.take(30), restoreIn(rowKey), onFocused) { open(rowKey, it) }
                }
            }
        }
        item { ErrorText(state.error) }
    }
}

/** Which home row a card was opened from: My Media, plugins' sections by index, libraries after [LIBRARY_ROWS]. */
private const val HOME_ROW = "home-row"
private const val MY_MEDIA_ROW = -1L
private const val LIBRARY_ROWS = 1_000_000L
/** In place of an item's ID: the row's "See all" had the focus. */
private const val SEE_ALL = -1L

/**
 * A horizontal row of item cards; [restoreId] gets the focus (back after returning to this screen),
 * and [onFocused] is called whenever one of its cards gets the focus.
 */
@Composable
fun ItemRow(items: List<Item>, restoreId: Long?, onFocused: () -> Unit = {}, open: (Item) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(2.dp)) {
        items(items, key = { it.id }) { item ->
            val width = if (item.kind == ItemKind.EPISODE) EPISODE_CARD_WIDTH else CARD_WIDTH
            ItemCard(item, Modifier.width(width), focus = item.id == restoreId, onFocused = onFocused) { open(item) }
        }
    }
}

@Composable
internal fun LibraryScreen(vm: AppViewModel, state: UiState, screen: Screen.LibraryPage) {
    val key = "library-${screen.library.id}"
    var layoutSwitched by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackRowWithActions(vm, libraryTitle(screen.library)) {
            LayoutSwitcher(state.layout) { layoutSwitched = true; vm.chooseLayout(it) }
        }
        if (state.libraryItems.isEmpty() && !state.busy) Muted(stringResource(Res.string.client_library_empty))
        val restore = if (vm.host.isTv && !layoutSwitched) state.lastFocused[key] else null
        // SF-083: the list opens at the item last opened (a phone has no focus to restore, but the place is kept too); further down than
        // the first screen that item is not composed, so nothing could take the focus.
        val placed = if (layoutSwitched) null else state.lastFocused[key]
        val restoreIndex = remember(state.libraryItems, placed) {
            if (placed == null) 0 else (if (screen.library.kind == LibraryKind.SHOWS) groupSeries(state.libraryItems).map { it.episodes.first().id } else state.libraryItems.map { it.id })
                .indexOf(placed).coerceAtLeast(0)
        }
        // SF-095: the list comes back exactly where it was left (the first item in view and how far into it), not with the item opened at the top.
        val place = remember(key, layoutSwitched) { if (layoutSwitched) null else vm.scrollPlace(key) }
        val listState = rememberLazyListState(place?.first ?: restoreIndex, place?.second ?: 0)
        val gridState = rememberLazyGridState(place?.first ?: restoreIndex, place?.second ?: 0)
        val loaded = state.libraryItems.isNotEmpty()
        LaunchedEffect(loaded, state.layout) {
            if (!loaded) return@LaunchedEffect
            // The items come after the screen: the place is set again once they are there, then followed.
            val index = place?.first ?: restoreIndex
            val offset = place?.second ?: 0
            if (index > 0 || offset > 0) { if (state.layout == LayoutMode.List) listState.scrollToItem(index, offset) else gridState.scrollToItem(index, offset) }
            if (state.layout == LayoutMode.List) snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }.collect { vm.rememberScroll(key, it.first, it.second) }
            else snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }.collect { vm.rememberScroll(key, it.first, it.second) }
        }
        if (state.layout == LayoutMode.List) {
            LazyColumn(state = listState, modifier = Modifier.testTag("libraryList"), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(2.dp)) {
                if (screen.library.kind == LibraryKind.SHOWS) {
                    items(groupSeries(state.libraryItems), key = { it.episodes.first().id }) { series ->
                        val id = series.episodes.first().id
                        SeriesListRow(series, focus = id == restore) { vm.rememberFocus(key, id); vm.openSeries(screen.library, series.name) }
                    }
                } else {
                    items(state.libraryItems, key = { it.id }) { item ->
                        ItemListRow(item, focus = item.id == restore) { vm.rememberFocus(key, item.id); vm.openItem(item) }
                    }
                }
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(CARD_WIDTH), state = gridState, modifier = Modifier.testTag("libraryGrid"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(2.dp)) {
                if (screen.library.kind == LibraryKind.SHOWS) {
                    items(groupSeries(state.libraryItems), key = { it.episodes.first().id }) { series ->
                        val id = series.episodes.first().id
                        SeriesCard(series, focus = id == restore) { vm.rememberFocus(key, id); vm.openSeries(screen.library, series.name) }
                    }
                } else {
                    items(state.libraryItems, key = { it.id }) { item ->
                        ItemCard(item, focus = item.id == restore) { vm.rememberFocus(key, item.id); vm.openItem(item) }
                    }
                }
            }
        }
        ErrorText(state.error)
    }
}

/** One series: its episodes broken out by season, with season tabs when there is more than one season. */
@Composable
internal fun SeriesScreen(vm: AppViewModel, state: UiState, screen: Screen.Series) {
    val key = "series-${screen.library.id}-${screen.name}"
    var headerSwitched by remember { mutableStateOf(false) }
    val episodes = groupSeries(state.libraryItems.filter { it.libraryId == screen.library.id }).firstOrNull { it.name == screen.name }?.episodes.orEmpty()
    val bySeason = remember(episodes) {
        episodes.groupBy { it.season ?: 0 }.entries.sortedBy { it.key }
    }
    val rememberedSeason = remember(episodes, state.lastFocused[key]) {
        val lastId = state.lastFocused[key]
        episodes.firstOrNull { it.id == lastId }?.let { it.season ?: 0 } ?: bySeason.firstOrNull()?.key
    }
    var selectedSeason by remember(screen.library.id, screen.name, bySeason.map { it.key }) { mutableStateOf(rememberedSeason) }
    val activeSeason = bySeason.firstOrNull { it.key == selectedSeason } ?: bySeason.firstOrNull()
    val visibleEpisodes = activeSeason?.value.orEmpty()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackRowWithActions(vm, screen.name) {
            LayoutSwitcher(state.layout) { headerSwitched = true; vm.chooseLayout(it) }
        }
        if (bySeason.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(2.dp)) {
                items(bySeason, key = { it.key }) { (season, inSeason) ->
                    val label = if (season > 0) "${stringResource(Res.string.client_series_season, season.toString())} (${inSeason.size})" else "(${inSeason.size})"
                    ChoiceButton(label, season == activeSeason?.key) {
                        headerSwitched = true
                        selectedSeason = season
                    }
                }
            }
        } else if (activeSeason != null && activeSeason.key > 0) {
            Text(
                "${stringResource(Res.string.client_series_season, activeSeason.key.toString())} (${activeSeason.value.size})",
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (episodes.isEmpty() && !state.busy) Muted(stringResource(Res.string.client_library_empty))
        // The remote starts on the episode last opened, else the first one (unless the user just switched layout/season).
        val focused = if (vm.host.isTv && !headerSwitched) {
            state.lastFocused[key]?.takeIf { id -> visibleEpisodes.any { it.id == id } } ?: visibleEpisodes.firstOrNull()?.id
        } else null
        if (state.layout == LayoutMode.List) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(2.dp)) {
                items(visibleEpisodes, key = { it.id }) { item ->
                    ItemListRow(item, focus = item.id == focused) { vm.rememberFocus(key, item.id); vm.openItem(item) }
                }
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(EPISODE_CARD_WIDTH), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(2.dp)) {
                items(visibleEpisodes, key = { it.id }) { item ->
                    ItemCard(item, focus = item.id == focused) { vm.rememberFocus(key, item.id); vm.openItem(item) }
                }
            }
        }
        ErrorText(state.error)
    }
}

@Composable
internal fun DetailScreen(vm: AppViewModel, state: UiState, item: Item) {
    val play = remember { FocusRequester() }
    // Previous or Next was used: the remote stays on that button while the next page loads.
    var stepping by remember { mutableStateOf(false) }
    // The page scrolls: on a phone held sideways, or a TV with a long plot, its end is off the screen.
    // Wide enough for the whole row of buttons on a TV; the text sections keep to a readable width.
    Column(Modifier.widthIn(max = 860.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // A movie's title is the heading below; the bar names the series only for an episode (SF-032).
        BackRow(vm, if (item.kind == ItemKind.EPISODE) item.series ?: item.title else "")
        Text(displayTitle(item), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        when {
            item.kind == ItemKind.EPISODE -> Muted(stringResource(Res.string.client_item_episode, (item.season ?: 0).toString(), (item.episode ?: 0).toString()))
            item.year != null -> Muted(item.year.toString())
        }
        Muted("${item.container.uppercase()} · ${formatSize(item.size)}")
        if (!item.available) Text(stringResource(Res.string.client_item_drive_missing), color = MaterialTheme.colorScheme.error)
        // Play and Resume come first, so a long section below (subtitles, details) never hides them;
        // buttons that do not fit go to the next line: none is cut off at the side.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val resume = state.resumeMs
            if (item.kind == ItemKind.DOCUMENT) {
                PrimaryButton(stringResource(Res.string.client_item_open_file), Modifier.focusRequester(play), enabled = !state.offline) { vm.play(item, 0) }
            } else if (resume != null) {
                PrimaryButton(stringResource(Res.string.client_item_resume, formatTime(resume)), Modifier.focusRequester(play), enabled = !state.offline) { vm.play(item, resume) }
                OutlinedButton(onClick = { vm.play(item, 0) }, enabled = !state.offline, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.client_item_start_over)) }
            } else {
                PrimaryButton(stringResource(Res.string.client_item_play), Modifier.focusRequester(play), enabled = !state.offline) { vm.play(item, 0) }
            }
            if (state.offline) Muted(stringResource(Res.string.client_item_play_offline))
            if (item.kind == ItemKind.EPISODE) {
                EpisodeStep(stringResource(Res.string.client_item_previous_episode), state.previousEpisode) { stepping = true; vm.openEpisode(it) }
                EpisodeStep(stringResource(Res.string.client_item_next_episode), state.nextEpisode) { stepping = true; vm.openEpisode(it) }
            }
            if (item.kind != ItemKind.DOCUMENT) state.watched?.let { watched ->
                OutlinedButton(
                    onClick = { vm.setWatched(item, !watched) },
                    modifier = Modifier.focusRing(PillShape).semantics { role = Role.Checkbox; toggleableState = ToggleableState(watched) },
                ) { Text((if (watched) "☑ " else "☐ ") + stringResource(Res.string.client_item_watched)) }
            }
            vm.plugins.itemActions.forEachIndexed { i, action ->
                if (action.isAvailable()) OutlinedButton(onClick = { vm.runAction(i, item) }, modifier = Modifier.focusRing(PillShape)) { Text(action.label()) }
            }
        }
        vm.plugins.detailSections.forEach { it.Content(item) }
        ErrorText(state.error)
    }
    LaunchedEffect(state.resumeMs) { if (vm.host.isTv && !stepping) runCatching { play.requestFocus() } }
}

/** "Previous episode" or "Next episode": dimmed, and doing nothing, where there is none (it keeps its place for a remote). */
@Composable
private fun EpisodeStep(label: String, episode: Item?, open: (Item) -> Unit) {
    OutlinedButton(onClick = { episode?.let(open) }, modifier = Modifier.focusRing(PillShape).alpha(if (episode == null) 0.4f else 1f)) { Text(label) }
}

/** Empty space under the last section of a long page, so its end clears the window edge even when the window's measured height is off. */
internal val SCROLL_END_ROOM = 96.dp

@Composable
internal fun SettingsScreen(vm: AppViewModel, state: UiState) {
    // The D-pad focus starts on the Language drop-down. Choosing a language rebuilds the screen in it (ProvideLanguage), so this also
    // brings the focus back to that drop-down.
    val chosen = remember { FocusRequester() }
    val scroll = rememberScrollState()
    // SF-047: the menu's "Check for updates" shows App updates, the last section, whatever the window size; the result appears there a moment later.
    LaunchedEffect(state.settingsToUpdates) {
        if (state.settingsToUpdates > 0) kotlinx.coroutines.withTimeoutOrNull(20_000) { snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) } }
    }
    val language = LocalAppLanguage.current
    Column(Modifier.widthIn(max = 640.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackRow(vm, stringResource(Res.string.common_settings))
        // Every choice is a drop-down showing its value; actions stay buttons (specs/settings-page.md). Theme: Settings, then Appearance,
        // then Theme (suite rule), three choices, never a toggle.
        SettingsSectionTitle(stringResource(Res.string.client_settings_appearance))
        val languageName = stringResource(if (resolveLanguage(LanguageChoice.System, vm.host.preferredLanguages) == "hi") Res.string.common_language_hindi else Res.string.common_language_english)
        SettingRow(stringResource(Res.string.common_language)) {
            SettingDropDown(
                state.language,
                listOf(
                    DropDownOption(LanguageChoice.System, stringResource(Res.string.client_settings_language_system, languageName)),
                    DropDownOption(LanguageChoice.English, stringResource(Res.string.common_language_english)),
                    DropDownOption(LanguageChoice.Hindi, stringResource(Res.string.common_language_hindi)),
                ),
                vm::chooseLanguage, "settingLanguage", focus = chosen,
            )
        }
        SettingRow(stringResource(Res.string.common_theme_title)) {
            SettingDropDown(
                state.theme,
                listOf(
                    DropDownOption(ThemeMode.SYSTEM, stringResource(Res.string.common_theme_system)),
                    DropDownOption(ThemeMode.LIGHT, stringResource(Res.string.common_theme_light)),
                    DropDownOption(ThemeMode.DARK, stringResource(Res.string.common_theme_dark)),
                ),
                vm::chooseTheme, "settingTheme",
            )
        }
        SettingRow(stringResource(Res.string.client_layout_title)) {
            SettingDropDown(
                state.layout,
                listOf(
                    DropDownOption(LayoutMode.Grid, stringResource(Res.string.client_layout_grid)),
                    DropDownOption(LayoutMode.List, stringResource(Res.string.client_layout_list)),
                ),
                vm::chooseLayout, "settingLayout",
            )
        }
        SettingsSectionTitle(stringResource(Res.string.client_settings_server_profile))
        if (state.profile != null) ProfileDropDown(vm, state)
        Muted(stringResource(Res.string.client_settings_server, state.serverName?.let { "$it (${state.server})" } ?: state.server.orEmpty()))
        state.user?.let { Muted(stringResource(Res.string.client_settings_user, it)) }
        state.profile?.let { name ->
            state.device?.let { Muted(stringResource(Res.string.client_settings_device, it)) }
            Muted(stringResource(Res.string.client_profiles_watching, state.activeProfile?.shownName(language) ?: name))
        }
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::changeServer, modifier = Modifier.focusRing(PillShape)) {
                Text(stringResource(if (vm.keepsSeveralServers) Res.string.client_servers_heading else Res.string.client_settings_change_server))
            }
            OutlinedButton(onClick = vm::signOut, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.client_settings_sign_out)) }
        }
        if (vm.plugins.playbackSettings.isNotEmpty() || vm.host.turnsWithPhone) {
            SettingsSectionTitle(stringResource(Res.string.client_settings_playback))
            vm.plugins.playbackSettings.forEach { it() }
            if (vm.host.turnsWithPhone) ScreenRotationSetting(vm.host.settings)
        }
        // Once: the app updates section says it where there is one.
        if (!vm.plugins.showsVersion) Muted(stringResource(Res.string.client_settings_version, vm.host.appVersion))
        androidx.compose.runtime.CompositionLocalProvider(com.ks.streamflix.client.plugin.LocalDevUpdateChecked provides state.devUpdateChecked) {
            vm.plugins.settingsSections.forEach { it() }
        }
        // SF-049: room under the last section. A maximized or full-screen Windows window at 125% measured its content taller than what was
        // visible, so the end of the page stayed under the screen edge; with this room the last line (the update result) can always be scrolled clear.
        Spacer(Modifier.height(SCROLL_END_ROOM))
    }
    LaunchedEffect(Unit) {
        vm.refreshDeviceName()
        // The rows are laid out a frame later (each measures its width first).
        if (vm.host.isTv) focusWhenPlaced(chosen)
    }
}

/** Settings, Playback, Screen rotation (phone only): three choices, remembered per OS user, with the hint that the rotate button works while the system's auto-rotate is off. */
@Composable
private fun ScreenRotationSetting(settings: com.ks.streamflix.client.settings.SettingsStore) {
    var chosen by remember { mutableStateOf(RotationChoices.of(settings.getString(SettingKeys.SCREEN_ROTATION))) }
    SettingRow(stringResource(Res.string.client_settings_rotation_title)) {
        SettingDropDown(
            chosen,
            listOf(
                DropDownOption(RotationChoices.FOLLOW, stringResource(Res.string.client_settings_rotation_follow)),
                DropDownOption(RotationChoices.LANDSCAPE, stringResource(Res.string.client_settings_rotation_landscape)),
                DropDownOption(RotationChoices.UPRIGHT, stringResource(Res.string.client_settings_rotation_upright)),
            ),
            { id -> chosen = id; settings.putString(SettingKeys.SCREEN_ROTATION, id) }, "settingRotation",
        )
    }
    Muted(stringResource(Res.string.client_settings_rotation_hint))
}

// ---- Several servers (phase 2, train B) ----------------------------------------------------------

/** The saved servers: choose one to switch to it, remove one, or add another. */
@Composable
private fun ServersScreen(vm: AppViewModel, state: UiState) {
    val removing = state.removing
    if (removing != null) return RemoveServer(vm, removing)
    // The focus returns to where it was, else starts on the server in use.
    val focused = state.serverFocus?.takeIf { key -> key == ADD_SERVER || state.servers.any { it.key == key } }
        ?: (state.servers.firstOrNull { it.current } ?: state.servers.firstOrNull())?.key ?: ADD_SERVER
    Column(Modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackRow(vm, stringResource(Res.string.client_servers_heading))
        state.servers.forEach { server ->
            key(server.key) {
                val row = remember { FocusRequester() }
                val remove = remember { FocusRequester() }
                val status = when {
                    !server.signedIn -> stringResource(Res.string.client_servers_signed_out)
                    server.current -> stringResource(Res.string.client_servers_in_use)
                    else -> null
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ListRow(server.name, listOfNotNull(server.address, status).joinToString(" · "), Modifier.weight(1f).focusRequester(row)) {
                        vm.switchServer(server.key)
                    }
                    if (!server.current) {
                        OutlinedButton(onClick = { vm.switchServer(server.key) }, modifier = Modifier.focusRing(PillShape)) {
                            Text(stringResource(Res.string.client_servers_use))
                        }
                    }
                    OutlinedButton(onClick = { vm.askRemoveServer(server.key) }, modifier = Modifier.focusRequester(remove).focusRing(PillShape)) {
                        Text(stringResource(Res.string.common_remove))
                    }
                }
                if (vm.host.isTv && server.key == focused) {
                    LaunchedEffect(Unit) { runCatching { (if (state.focusRemove) remove else row).requestFocus() } }
                }
            }
        }
        val add = remember { FocusRequester() }
        OutlinedButton(onClick = vm::addServer, modifier = Modifier.focusRequester(add).focusRing(PillShape)) {
            Text(stringResource(Res.string.client_servers_add))
        }
        if (vm.host.isTv && focused == ADD_SERVER) LaunchedEffect(Unit) { runCatching { add.requestFocus() } }
        ErrorText(state.error)
    }
}

@Composable
private fun RemoveServer(vm: AppViewModel, server: ServerRow) {
    val cancel = remember { FocusRequester() }
    Column(Modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading(stringResource(Res.string.client_servers_remove_question, server.name))
        Muted(server.address)
        Text(stringResource(Res.string.client_servers_remove_help))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // The focus starts on the harmless one.
            OutlinedButton(onClick = vm::keepServer, modifier = Modifier.focusRequester(cancel).focusRing(PillShape)) { Text(stringResource(Res.string.common_cancel)) }
            OutlinedButton(onClick = vm::removeServer, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.common_remove)) }
        }
    }
    LaunchedEffect(server.key) { if (vm.host.isTv) runCatching { cancel.requestFocus() } }
}

// ---- Parts --------------------------------------------------------------------------------------

/**
 * One of several choices (language, subtitles). The same button whether chosen or not, only its
 * colours change, so the D-pad focus stays on it when it is chosen.
 */
@Composable
fun ChoiceButton(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = if (selected) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground,
    )
    Button(
        onClick = onClick, colors = colors, modifier = modifier.focusRing(PillShape),
        border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) { Text(label) }
}

/** A card whose picture did not come is asked again after each of these waits (SF-095). */
private val POSTER_RETRY_MILLIS = listOf(8_000L, 30_000L)

/** Poster cards (movies, series) use 2:3 portrait artwork; episode stills use 16:9; songs, photos and files use 1:1. */
internal val CARD_WIDTH = 168.dp
internal val EPISODE_CARD_WIDTH = 240.dp
internal val MY_MEDIA_CARD_WIDTH = 200.dp
private const val POSTER_ASPECT = 2f / 3f
private const val EPISODE_ASPECT = 16f / 9f
private const val SQUARE_ASPECT = 1f
private val CARD_PICTURE_WIDTH = 160.dp
private val EPISODE_PICTURE_WIDTH = 240.dp
private val PosterShape = RoundedCornerShape(20.dp)
private val PictureShape = RoundedCornerShape(14.dp)

@Composable
private fun MyMediaRow(rows: List<LibraryRow>, restoreId: Long?, onFocused: () -> Unit, open: (Library) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(2.dp)) {
        items(rows, key = { it.library.id }) { row ->
            MyMediaCard(row, Modifier.width(MY_MEDIA_CARD_WIDTH), focus = row.library.id == restoreId, onFocused = onFocused) { open(row.library) }
        }
    }
}

/** One library in "My Media": its name, its type, and a preview from its first item when it has one. */
@Composable
private fun MyMediaCard(row: LibraryRow, modifier: Modifier = Modifier, focus: Boolean = false, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val title = libraryTitle(row.library)
    val kindLabel = libraryKindLabel(row.library.kind)
    val preview = row.items.firstOrNull { it.kind != ItemKind.DOCUMENT }
    Column(
        modifier
            .focusRequester(requester)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
            .border(if (focused) 2.dp else 1.dp, if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, PosterShape)
            .background(MaterialTheme.colorScheme.surfaceVariant, PosterShape)
            .clip(PosterShape)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val loadPoster = LocalCardImage.current
        val loadBackdrop = LocalCardBackdrop.current
        val widthPx = with(LocalDensity.current) { EPISODE_PICTURE_WIDTH.roundToPx() }
        val image by produceState<ImageBitmap?>(null, preview?.id) {
            if (preview != null) {
                value = loadBackdrop(preview, widthPx) ?: loadPoster(preview, widthPx)
            }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(EPISODE_ASPECT).clip(PictureShape).background(MaterialTheme.colorScheme.secondary), contentAlignment = Alignment.Center) {
            val bitmap = image
            if (bitmap != null) Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(title.take(1).uppercase(), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(kindLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    LaunchedEffect(focus) { if (focus) runCatching { requester.requestFocus() } }
}

@Composable
fun ItemCard(item: Item, modifier: Modifier = Modifier, focus: Boolean = false, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val aspect = when (item.kind) {
        ItemKind.MOVIE -> POSTER_ASPECT
        ItemKind.EPISODE -> EPISODE_ASPECT
        ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT -> SQUARE_ASPECT
    }
    PosterCard(
        item, (item.series ?: item.title), displayTitle(item),
        if (item.available) subtitle(item) else stringResource(Res.string.client_item_unavailable),
        modifier, focus, onFocused, aspectRatio = aspect, preferBackdrop = item.kind == ItemKind.EPISODE, onClick = onClick,
    )
}

/** A series: its first episode's poster, its name and how many episodes it has. */
@Composable
private fun SeriesCard(series: SeriesGroup, modifier: Modifier = Modifier, focus: Boolean = false, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val count = series.episodes.size
    PosterCard(
        series.episodes.first(), series.name, series.name,
        pluralStringResource(Res.plurals.client_series_episodes, count, count.toString()),
        modifier, focus, onFocused, aspectRatio = POSTER_ASPECT, preferBackdrop = false, onClick = onClick,
    )
}

@Composable
private fun SeriesRow(series: List<SeriesGroup>, restoreId: Long?, onFocused: () -> Unit, open: (SeriesGroup) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(2.dp)) {
        items(series, key = { it.episodes.first().id }) { one ->
            SeriesCard(one, Modifier.width(CARD_WIDTH), focus = one.episodes.first().id == restoreId, onFocused = onFocused) { open(one) }
        }
    }
}

@Composable
private fun PosterCard(
    picture: Item,
    initial: String,
    title: String,
    detail: String,
    modifier: Modifier,
    focus: Boolean,
    onFocused: () -> Unit,
    aspectRatio: Float = POSTER_ASPECT,
    preferBackdrop: Boolean = false,
    onClick: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier
            .focusRequester(requester)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
            .border(if (focused) 2.dp else 1.dp, if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, PosterShape)
            .background(MaterialTheme.colorScheme.surfaceVariant, PosterShape)
            .clip(PosterShape)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // The poster (or episode still) from the metadata plugins, loaded at the card's size; the initial until then, or without one.
        val loadPoster = LocalCardImage.current
        val loadBackdrop = LocalCardBackdrop.current
        val widthPx = with(LocalDensity.current) { (if (preferBackdrop) EPISODE_PICTURE_WIDTH else CARD_PICTURE_WIDTH).roundToPx() }
        val poster by produceState<ImageBitmap?>(null, picture.id, preferBackdrop) {
            suspend fun fetch(): ImageBitmap? =
                if (preferBackdrop) loadBackdrop(picture, widthPx) ?: loadPoster(picture, widthPx) else loadPoster(picture, widthPx)
            value = fetch()
            // Asked again: a first picture can take the server longer than a request waits (and a thumbnail not there once may be later).
            for (wait in POSTER_RETRY_MILLIS) { if (value != null) break; delay(wait); value = fetch() }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(aspectRatio).clip(PictureShape).background(MaterialTheme.colorScheme.secondary), contentAlignment = Alignment.Center) {
            val image = poster
            if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(initial.take(1).uppercase(), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // A fixed two lines, ending in an ellipsis; a long dotted name wraps between its parts, not inside a word.
        Text(breakableName(title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    LaunchedEffect(focus) { if (focus) runCatching { requester.requestFocus() } }
}

@Composable
private fun LayoutSwitcher(current: LayoutMode, onChoose: (LayoutMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceButton(stringResource(Res.string.client_layout_grid), current == LayoutMode.Grid) { onChoose(LayoutMode.Grid) }
        ChoiceButton(stringResource(Res.string.client_layout_list), current == LayoutMode.List) { onChoose(LayoutMode.List) }
    }
}

@Composable
private fun BackRowWithActions(vm: AppViewModel, title: String, actions: @Composable () -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 600.dp * maxOf(1f, LocalDensity.current.fontScale)
        if (narrow) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackRow(vm, title)
                actions()
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.back() }, modifier = Modifier.focusRing(PillShape)) { Text("← " + stringResource(Res.string.common_back)) }
                    if (title.isNotEmpty()) Heading(title, maxLines = 1)
                }
                actions()
            }
        }
    }
}

@Composable
private fun SeriesListRow(series: SeriesGroup, modifier: Modifier = Modifier, focus: Boolean = false, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val count = series.episodes.size
    MediaListRow(
        picture = series.episodes.first(),
        initial = series.name,
        title = series.name,
        detail = pluralStringResource(Res.plurals.client_series_episodes, count, count.toString()),
        thumbWidth = 56.dp,
        aspectRatio = POSTER_ASPECT,
        preferBackdrop = false,
        modifier = modifier,
        focus = focus,
        onFocused = onFocused,
        onClick = onClick,
    )
}

@Composable
internal fun ItemListRow(item: Item, modifier: Modifier = Modifier, focus: Boolean = false, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val (thumbWidth, aspect) = when (item.kind) {
        ItemKind.MOVIE -> 56.dp to POSTER_ASPECT
        ItemKind.EPISODE -> 128.dp to EPISODE_ASPECT
        ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT -> 64.dp to SQUARE_ASPECT
    }
    val detail = if (!item.available) {
        stringResource(Res.string.client_item_unavailable)
    } else when (item.kind) {
        ItemKind.MOVIE -> listOfNotNull(item.year?.toString(), item.container.uppercase(), formatSize(item.size)).joinToString(" · ")
        ItemKind.EPISODE -> listOfNotNull(item.container.uppercase(), formatSize(item.size)).joinToString(" · ")
        ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT ->
            listOfNotNull(subtitle(item).ifEmpty { null }, formatSize(item.size)).joinToString(" · ")
    }
    MediaListRow(
        picture = item,
        initial = item.series ?: item.title,
        title = displayTitle(item),
        detail = detail,
        thumbWidth = thumbWidth,
        aspectRatio = aspect,
        preferBackdrop = item.kind == ItemKind.EPISODE,
        modifier = modifier,
        focus = focus,
        onFocused = onFocused,
        onClick = onClick,
    )
}

@Composable
private fun MediaListRow(
    picture: Item,
    initial: String,
    title: String,
    detail: String,
    thumbWidth: androidx.compose.ui.unit.Dp,
    aspectRatio: Float,
    preferBackdrop: Boolean,
    modifier: Modifier,
    focus: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .focusRequester(requester)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
            .border(if (focused) 2.dp else 1.dp, if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CardShape)
            .background(MaterialTheme.colorScheme.surfaceVariant, CardShape)
            .clip(CardShape)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val loadPoster = LocalCardImage.current
        val loadBackdrop = LocalCardBackdrop.current
        val widthPx = with(LocalDensity.current) { thumbWidth.roundToPx() }
        val poster by produceState<ImageBitmap?>(null, picture.id, preferBackdrop) {
            suspend fun fetch(): ImageBitmap? =
                if (preferBackdrop) loadBackdrop(picture, widthPx) ?: loadPoster(picture, widthPx) else loadPoster(picture, widthPx)
            value = fetch()
            for (wait in POSTER_RETRY_MILLIS) { if (value != null) break; delay(wait); value = fetch() }
        }
        Box(
            Modifier.width(thumbWidth).aspectRatio(aspectRatio).clip(PictureShape).background(MaterialTheme.colorScheme.secondary),
            contentAlignment = Alignment.Center,
        ) {
            val image = poster
            if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(initial.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(breakableName(title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    LaunchedEffect(focus) { if (focus) runCatching { requester.requestFocus() } }
}

@Composable
internal fun ListRow(title: String, detail: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier.fillMaxWidth().focusRing().border(1.dp, MaterialTheme.colorScheme.outline, CardShape).clickable(onClick = onClick).padding(12.dp),
    ) {
        Text(title, fontWeight = FontWeight.Medium)
        detail?.let { Muted(it) }
    }
}

@Composable
internal fun BackRow(vm: AppViewModel, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { vm.back() }, modifier = Modifier.focusRing(PillShape)) { Text("← " + stringResource(Res.string.common_back)) }
        if (title.isNotEmpty()) Heading(title)
    }
}

@Composable
private fun Heading(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) =
    Text(text, modifier, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

@Composable
internal fun Muted(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun PrimaryButton(text: String, modifier: Modifier = Modifier, busy: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled && !busy, modifier = modifier.focusRing(PillShape), colors = ButtonDefaults.buttonColors()) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text(text)
    }
}

/**
 * The search for the server (specs/reconnect.md): which one is being looked for, and once it was
 * not found, that with "Pair again with PIN".
 */
@Composable
private fun ServerSearch(vm: AppViewModel, state: UiState) {
    if (state.link == ServerLink.OK && state.offline) {
        Column(Modifier.widthIn(max = 520.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val name = state.serverName
            Text(
                if (name.isNullOrBlank()) stringResource(Res.string.client_server_offline_yours) else stringResource(Res.string.client_server_offline, name),
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(onClick = vm::changeServer, modifier = Modifier.focusRing(PillShape)) {
                Text(stringResource(if (vm.keepsSeveralServers) Res.string.client_servers_heading else Res.string.client_settings_change_server))
            }
        }
        return
    }
    if (state.link == ServerLink.OK) return
    Column(Modifier.widthIn(max = 520.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val name = state.serverName
        if (state.link == ServerLink.SEARCHING) {
            Muted(if (name.isNullOrBlank()) stringResource(Res.string.client_server_looking_yours) else stringResource(Res.string.client_server_looking, name))
        } else {
            val text = if (state.identityChanged) stringResource(Res.string.client_server_identity_changed) else if (name.isNullOrBlank()) stringResource(Res.string.client_server_unable_yours, state.server.orEmpty()) else stringResource(Res.string.client_server_unable, name, state.server.orEmpty())
            Text(text, color = MaterialTheme.colorScheme.error)
            val again = remember { FocusRequester() }
            OutlinedButton(onClick = vm::pairAgain, modifier = Modifier.focusRequester(again).focusRing(PillShape)) { Text(stringResource(Res.string.client_server_pair_again)) }
            if (vm.host.isTv) LaunchedEffect(Unit) { runCatching { again.requestFocus() } }
        }
        // The loading screen has no other way on.
        if (state.screen == Screen.Loading) {
            TextButton(onClick = vm::changeServer, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.client_settings_change_server)) }
        }
    }
}

/** An error from a language-file key (a server error code or `client.*`). */
@Composable
fun ErrorText(code: String?) {
    // A server not found is told at the top, with "Pair again with PIN".
    if (code == null || code == "client.server.unable") return
    val resource = Res.allStringResources[resourceName(code)] ?: Res.allStringResources["common_error_generic"]
    Text(resource?.let { stringResource(it) } ?: code, color = MaterialTheme.colorScheme.error)
}

/** `client.error.noPlayer` → `client_error_no_player`, as the language tool names Android resources. */
fun resourceName(key: String): String = buildString {
    key.forEach { c ->
        when {
            c == '.' -> append('_')
            c.isUpperCase() -> append('_').append(c.lowercaseChar())
            else -> append(c)
        }
    }
}

/** `S4 E4`, `S4` or `E4`; null when the file gives neither (it is then shown by its title alone, never as "S0 E0"). */
fun episodeLabel(season: Int?, episode: Int?): String? = listOfNotNull(season?.let { "S$it" }, episode?.let { "E$it" }).joinToString(" ").ifEmpty { null }

fun displayTitle(item: Item): String = when (item.kind) {
    ItemKind.MOVIE -> item.title
    ItemKind.EPISODE -> episodeLabel(item.season, item.episode)?.let { "$it · ${item.title}" } ?: item.title
    ItemKind.PHOTO, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO, ItemKind.DOCUMENT -> item.title
}

private fun subtitle(item: Item): String = when (item.kind) {
    ItemKind.MOVIE -> item.year?.toString() ?: item.container.uppercase()
    ItemKind.EPISODE -> item.series.orEmpty()
    ItemKind.PHOTO, ItemKind.SONG, ItemKind.DOCUMENT -> item.container.uppercase()
    ItemKind.VIDEO, ItemKind.MUSIC_VIDEO -> "▶ " + item.container.uppercase()
}

/** `1:02:03` or `2:03`. */
fun formatTime(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}" else "$m:${s.toString().padStart(2, '0')}"
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "${(bytes * 10 / (1L shl 30)) / 10.0} GB"
    bytes >= 1L shl 20 -> "${bytes / (1L shl 20)} MB"
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B" // SF-074: a small file is not "0 KB"
}


@Composable
internal fun libraryKindLabel(kind: LibraryKind): String = stringResource(
    when (kind) {
        LibraryKind.MOVIES -> Res.string.client_library_kind_movies
        LibraryKind.SHOWS -> Res.string.client_library_kind_shows
        LibraryKind.PHOTOS -> Res.string.client_library_kind_photos
        LibraryKind.SONGS -> Res.string.client_library_kind_songs
        LibraryKind.MUSIC_VIDEOS -> Res.string.client_library_kind_music_videos
        LibraryKind.DOCUMENTS -> Res.string.client_library_kind_documents
    },
)

/**
 * A library's title on the screen: the name the owner gave it on the server dashboard (shown as typed), else the default
 * name of its kind in the app's language: Movies, Series, Songs, Music Videos, Photos, Documents & Files (owner, 2026-12-14;
 * SF-028 for the language). Display only: the kind and the ID do not change.
 */
@Composable
internal fun libraryTitle(library: Library): String =
    library.displayName?.takeIf { it.isNotBlank() } ?: libraryKindLabel(library.kind)
