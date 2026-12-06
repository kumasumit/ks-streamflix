package com.ks.streamflix.desktop

import com.ks.streamflix.client.UpdateMenuBar
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as DrawPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import com.ks.streamflix.client.DesktopSystem
import com.ks.streamflix.client.DesktopSystemPlugin
import com.ks.streamflix.client.DesktopVariant
import com.ks.streamflix.client.ProvideLanguage
import com.ks.streamflix.client.resources.client_desktop_name
import com.ks.streamflix.client.resources.client_menu_check_updates
import com.ks.streamflix.client.resources.client_desktop_name_help
import com.ks.streamflix.client.resources.client_desktop_rename
import com.ks.streamflix.client.resources.client_desktop_tray_open
import com.ks.streamflix.client.resources.client_desktop_tray_quit
import com.ks.streamflix.client.resources.client_desktop_tray_running
import com.ks.streamflix.client.resources.client_desktop_tray_running_text
import com.ks.streamflix.client.resources.client_desktop_tray_stop_remote
import com.ks.streamflix.client.resources.client_desktop_tray_tooltip
import com.ks.streamflix.client.resources.common_cancel
import com.ks.streamflix.client.resources.common_save
import com.ks.streamflix.client.settings.resolveLanguage
import java.awt.desktop.AppReopenedListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.timerTask
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.ks.streamflix.client.DesktopHost
import com.ks.streamflix.client.PrefsSettings
import com.ks.streamflix.client.ProtectedSettings
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.client.applyStartAtLoginDefault
import com.ks.streamflix.client.plugin.ClientPlugin
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_desktop_addresses
import com.ks.streamflix.client.resources.client_desktop_keys_unprotected
import com.ks.streamflix.client.resources.client_desktop_tray_dashboard
import com.ks.streamflix.client.resources.client_desktop_open_browser
import com.ks.streamflix.client.resources.client_desktop_server_open
import com.ks.streamflix.client.resources.client_desktop_server_running
import com.ks.streamflix.api.Trains
import com.ks.streamflix.client.resources.client_desktop_server
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.CardShape
import com.ks.streamflix.client.ui.StreamflixApp
import com.ks.streamflix.client.ui.focusRing
import com.ks.streamflix.server.ServerMain
import com.ks.streamflix.server.plugin.ServerPlugin
import org.jetbrains.compose.resources.stringResource
import java.awt.Desktop
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.nio.file.Path
import androidx.compose.runtime.rememberCoroutineScope
import com.ks.streamflix.client.FirewallRule
import com.ks.streamflix.client.resources.client_desktop_firewall_add
import com.ks.streamflix.client.resources.client_desktop_firewall_added
import com.ks.streamflix.client.resources.client_desktop_firewall_no
import com.ks.streamflix.client.resources.client_desktop_firewall_not_added
import com.ks.streamflix.client.resources.client_desktop_firewall_question
import com.ks.streamflix.client.resources.client_desktop_firewall_waiting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The macOS and Windows app: starts the server, then opens the window with the server's address
 * and the shared app. `--headless` runs the server alone. The server runs until Quit: closing the
 * window leaves it in the menu bar (macOS) or the notification area (Windows), and `--background`
 * (a start at login) starts it there without the window. [system] is the platform's own part
 * (start at login, staying awake while someone watches; specs/plan-per-platform.md, step 3).
 */
fun runDesktopApp(args: Array<String>, dataDir: Path, serverPlugins: List<ServerPlugin>, clientPlugins: List<ClientPlugin>, system: DesktopSystem) {
    val background = DesktopSystem.BACKGROUND_FLAG in args
    val variant = DesktopVariant.current
    val options = ServerMain.parse(args.filter { it != DesktopSystem.BACKGROUND_FLAG }.toTypedArray(), dataDir, variant.dev)
    if (options.headless) return ServerMain.runHeadless(options, serverPlugins)
    val (server, ports) = ServerMain.start(options, serverPlugins)
    // The window talks to its own server on the loopback listener (plain HTTP, this computer only).
    val local = "http://localhost:${ports.local}"
    // The window's own credential (phase 2, train B) is kept as the server's keys are.
    val prefs = PrefsSettings()
    val settings = options.config.secureStore?.let { store ->
        ProtectedSettings(prefs, ProtectedSecrets(store), options.config.dataDir.resolve("window"))
    } ?: prefs
    // The first time, the app connects to this computer's own server; an address saved before 1.5
    // (the home-network port, now TLS only) moves to the loopback listener.
    val saved = settings.getString(SettingKeys.SERVER)
    if (saved == null || (saved.startsWith("http://localhost:") || saved.startsWith("http://127.0.0.1:")) && saved != local) {
        settings.putString(SettingKeys.SERVER, local)
        settings.putString(SettingKeys.TOKEN, null)
    }
    // The window runs on the server computer, so it opens the owner's session itself (no password typed).
    // A restore (train C) ends every sign-in, the window's own too.
    val kept = settings.getString(SettingKeys.TOKEN)
    if (kept == null || Trains.C && runBlocking { server.auth.userFor(kept) } == null) {
        server.ownerSession()?.let { settings.putString(SettingKeys.TOKEN, it) }
    }
    applyStartAtLoginDefault(system, settings, variant)
    // The computer stays awake while someone watches (checked every 20 s).
    val awakeTimer = Timer("keep-awake", true).apply {
        schedule(timerTask { runCatching { system.keepAwake(server.streaming.isActive) } }, 5_000, 20_000)
    }
    val stopped = AtomicBoolean(false)
    fun stopServer() {
        if (!stopped.compareAndSet(false, true)) return
        awakeTimer.cancel()
        runCatching { system.keepAwake(false) }
        server.close()
    }
    // App updates (the server is part of this app, so it updates with it).
    val updates = com.ks.streamflix.client.desktopUpdater(settings, options.config.version) { stopServer() }
    val plugins = clientPlugins + DesktopSystemPlugin(system) + listOfNotNull(updates?.let { com.ks.streamflix.client.plugin.AppUpdatePlugin(it) })
    val vm = AppViewModel(DesktopHost(options.config.version, settings), plugins)
    // What the window shows: the phone and TV apps find the server themselves and pair with a PIN.
    val addresses = lanAddresses().map { "$it:${ports.network}" }.ifEmpty { listOf(local) }
    val loopbackOnly = options.config.host.startsWith("127.") || options.config.host == "localhost"
    val desktop = if (Desktop.isDesktopSupported()) Desktop.getDesktop() else null
    // macOS: Quit from the app menu or the Dock stops the server cleanly.
    if (desktop?.isSupported(Desktop.Action.APP_QUIT_HANDLER) == true) {
        desktop.setQuitHandler { _, response -> stopServer(); response.performQuit() }
    }

    application {
        val tray = isTraySupported
        var visible by remember { mutableStateOf(!background || !tray) }
        fun quit() {
            stopServer()
            exitApplication()
        }
        // macOS: clicking the Dock icon opens the window again.
        DisposableEffect(Unit) {
            val reopen = AppReopenedListener { visible = true }
            if (desktop?.isSupported(Desktop.Action.APP_EVENT_REOPENED) == true) desktop.addAppEventListener(reopen)
            onDispose { if (desktop?.isSupported(Desktop.Action.APP_EVENT_REOPENED) == true) desktop.removeAppEventListener(reopen) }
        }
        val state by vm.state.collectAsState()
        val trayState = rememberTrayState()
        // "Stop remote access" (phase 2, train D): offered while it is on.
        val remote = server.remoteAccess
        var remoteOn by remember { mutableStateOf(false) }
        if (remote != null) {
            LaunchedEffect(Unit) {
                while (true) {
                    remoteOn = remote.isOn
                    delay(1_000)
                }
            }
        }
        ProvideLanguage(resolveLanguage(state.language, vm.host.preferredLanguages)) {
            val runningTitle = stringResource(if (Trains.A) Res.string.client_desktop_server_running else Res.string.client_desktop_tray_running)
            val runningText = stringResource(Res.string.client_desktop_tray_running_text)
            val stopRemote = stringResource(Res.string.client_desktop_tray_stop_remote)
            if (tray) {
                Tray(
                    icon = TrayIcon,
                    state = trayState,
                    tooltip = stringResource(Res.string.client_desktop_tray_tooltip) + if (variant.dev) " DEV" else "",
                    onAction = { visible = true },
                    menu = {
                        Item(stringResource(if (Trains.A) Res.string.client_desktop_server_open else Res.string.client_desktop_tray_open)) { visible = true }
                        // Administration in the browser, with a single-use token (specs/plan-phase1-security.md).
                        Item(stringResource(Res.string.client_desktop_tray_dashboard)) { openDashboard(desktop, server.dashboardLink()) }
                        // SF-048: the tray also offers "Check for updates" (suite rule), as the window's Help menu does.
                        Item(stringResource(Res.string.client_menu_check_updates)) {
                            visible = true
                            vm.openSettingsAtUpdates()
                            if (!vm.host.isDev) updates?.checkNow()
                        }
                        if (remote != null) {
                            // Off the window's thread: closing the port takes a moment.
                            Item(stopRemote, enabled = remoteOn) {
                                remoteOn = false
                                thread(name = "streamflix-stop-remote") { remote.turnOff() }
                            }
                        }
                        Item(stringResource(Res.string.client_desktop_tray_quit)) { quit() }
                    },
                )
            }
            val windowState = rememberWindowState(size = DpSize(1100.dp, 760.dp))
            var fullScreen by remember { mutableStateOf(false) }
            Window(
                visible = visible,
                onCloseRequest = {
                    if (!tray) {
                        quit()
                    } else {
                        visible = false
                        // Once: say where the server went.
                        if (settings.getString(TRAY_HINT_SHOWN) == null) {
                            settings.putString(TRAY_HINT_SHOWN, "true")
                            trayState.sendNotification(Notification(runningTitle, runningText))
                        }
                    }
                },
                title = variant.displayName,
                // The app's own icon (title bar, Windows taskbar), never the framework's default.
                icon = AppIcon,
                state = windowState,
                onPreviewKeyEvent = { e ->
                    // F11 is full screen on every screen (SF-025).
                    if (com.ks.streamflix.client.WindowRules.isFullScreenKey(e)) {
                        fullScreen = !fullScreen
                        true
                    } else e.type == KeyEventType.KeyDown && e.key == Key.Escape && vm.back()
                },
            ) {
                com.ks.streamflix.client.WindowFrameEffects(window, windowState, fullScreen) { fullScreen = it }
                UpdateMenuBar(vm, updates, com.ks.streamflix.client.settings.resolveLanguage(state.language, vm.host.preferredLanguages))
                StreamflixApp(vm, header = header@{
                    // The settings screens get the whole window: below the card their last button was cut off.
                    if (state.screen == Screen.Settings || state.screen == Screen.Servers) return@header
                    system.firewall?.let { FirewallCard(it) }
                    var name by remember { mutableStateOf(server.name) }
                    ServerCard(
                        name,
                        rename = { chosen ->
                            runCatching { server.rename(chosen) }
                            name = server.name
                            vm.serverRenamed(server.name)
                        },
                        if (loopbackOnly) listOf(local) else addresses, server.secureStoreFailed,
                    ) { server.dashboardLink() }
                })
            }
        }
    }
}

private const val TRAY_HINT_SHOWN = "desktop.trayHintShown"
/** The longest server name (the server cuts longer ones). */
private const val MAX_SERVER_NAME = 60

private fun openDashboard(desktop: Desktop?, link: String) {
    runCatching { desktop?.takeIf { it.isSupported(Desktop.Action.BROWSE) }?.browse(java.net.URI(link)) }
}

/** The DEV build's icon colour (as packaging/icon-dev). */
private val DevOrange = Color(0xFFC2410C)

/** The app icon, as on the installers (packaging/icon.icns, icon.ico): a play mark on a dark rounded square (orange in a DEV build). */
private object AppIcon : Painter() {
    override val intrinsicSize = Size(256f, 256f)
    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        drawRoundRect(if (DesktopVariant.current.dev) DevOrange else Color(0xFF18181B), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.18f, h * 0.18f))
        drawPath(
            DrawPath().apply {
                moveTo(w * 0.40f, h * 0.30f)
                lineTo(w * 0.70f, h * 0.50f)
                lineTo(w * 0.40f, h * 0.70f)
                close()
            },
            Color(0xFFFAFAFA),
        )
    }
}

/** The menu-bar / notification-area icon: a play mark in a circle, drawn (no image file). */
private object TrayIcon : Painter() {
    override val intrinsicSize = Size(64f, 64f)
    override fun DrawScope.onDraw() {
        drawCircle(if (DesktopVariant.current.dev) DevOrange else Color(0xFF71717A))
        val w = size.width
        val h = size.height
        drawPath(
            DrawPath().apply {
                moveTo(w * 0.40f, h * 0.28f)
                lineTo(w * 0.74f, h * 0.50f)
                lineTo(w * 0.40f, h * 0.72f)
                close()
            },
            Color.White,
        )
    }
}

/** Windows, on the first start: whether to add a firewall rule for private networks (specs/plan-phase2.md, B7). */
@Composable
private fun FirewallCard(rule: FirewallRule) {
    // null: not asked (any more); otherwise the question, the wait, or what became of it.
    var step by remember { mutableStateOf(if (rule.askNow) FirewallStep.ASK else null) }
    val shown = step ?: return
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline, CardShape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(
                when (shown) {
                    FirewallStep.ASK -> Res.string.client_desktop_firewall_question
                    FirewallStep.WAIT -> Res.string.client_desktop_firewall_waiting
                    FirewallStep.ADDED -> Res.string.client_desktop_firewall_added
                    FirewallStep.NOT_ADDED -> Res.string.client_desktop_firewall_not_added
                },
            ),
        )
        if (shown == FirewallStep.ASK) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.focusRing(), onClick = {
                    step = FirewallStep.WAIT
                    scope.launch { step = if (withContext(Dispatchers.IO) { rule.add() }) FirewallStep.ADDED else FirewallStep.NOT_ADDED }
                }) { Text(stringResource(Res.string.client_desktop_firewall_add)) }
                OutlinedButton(modifier = Modifier.focusRing(), onClick = {
                    rule.decline()
                    step = null
                }) { Text(stringResource(Res.string.client_desktop_firewall_no)) }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

private enum class FirewallStep { ASK, WAIT, ADDED, NOT_ADDED }

@Composable
private fun ServerCard(name: String, rename: (String) -> Unit, addresses: List<String>, keysUnprotected: Boolean, dashboardLink: () -> String) {
    /** The name being typed; null while it is not being changed. */
    var typed by remember { mutableStateOf<String?>(null) }
    fun save() { typed?.let(rename); typed = null }
    Row(
        Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline, CardShape).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(Res.string.client_desktop_server), fontWeight = FontWeight.SemiBold)
            val editing = typed
            if (editing == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.client_desktop_name, name))
                    OutlinedButton(onClick = { typed = name }, modifier = Modifier.focusRing()) { Text(stringResource(Res.string.client_desktop_rename)) }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        editing, { typed = it.take(MAX_SERVER_NAME) }, singleLine = true, modifier = Modifier.widthIn(max = 320.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }),
                    )
                    OutlinedButton(onClick = { save() }, modifier = Modifier.focusRing()) { Text(stringResource(Res.string.common_save)) }
                    TextButton(onClick = { typed = null }, modifier = Modifier.focusRing()) { Text(stringResource(Res.string.common_cancel)) }
                }
                Text(stringResource(Res.string.client_desktop_name_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                stringResource(Res.string.client_desktop_addresses, addresses.joinToString(", ")),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (keysUnprotected) {
                Text(stringResource(Res.string.client_desktop_keys_unprotected), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        // The browser pages open signed in as the owner, with a single-use token.
        OutlinedButton(onClick = { runCatching { Desktop.getDesktop().browse(URI(dashboardLink())) } }, modifier = Modifier.focusRing()) {
            Text(stringResource(Res.string.client_desktop_open_browser))
        }
    }
    Spacer(Modifier.height(16.dp))
}

/** This computer's IPv4 addresses on its networks, for other devices to connect to. */
private fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .map { it.hostAddress }
}.getOrDefault(emptyList())
