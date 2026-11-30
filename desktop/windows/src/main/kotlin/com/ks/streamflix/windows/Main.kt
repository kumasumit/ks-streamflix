package com.ks.streamflix.windows

import com.ks.streamflix.browserremote.browserRemotePlugins
import com.ks.streamflix.client.DesktopJaiPlayer
import com.ks.streamflix.client.DesktopVariant
import com.ks.streamflix.client.plugin.JaiPlayerPlugin
import com.ks.streamflix.client.plugin.MediaInfoPlugin as MediaInfoClient
import com.ks.streamflix.client.plugin.MetadataPlugin as MetadataClient
import com.ks.streamflix.client.plugin.WatchStatePlugin as WatchStateClient
import com.ks.streamflix.desktop.runDesktopApp
import com.ks.streamflix.plugins.backup.BackupPlugin
import com.ks.streamflix.plugins.discovery.DiscoveryPlugin
import com.ks.streamflix.plugins.localmetadata.LocalMetadataPlugin
import com.ks.streamflix.plugins.mediainfo.MediaInfoPlugin
import com.ks.streamflix.plugins.subtitles.SubtitlesPlugin
import com.ks.streamflix.plugins.tmdb.TmdbPlugin
import com.ks.streamflix.plugins.transcode.TranscodePlugin
import com.ks.streamflix.plugins.networkadmin.NetworkAdminPlugin
import com.ks.streamflix.plugins.qrpairing.QrPairingPlugin
import com.ks.streamflix.plugins.remoteaccess.RemoteAccessPlugin
import com.ks.streamflix.plugins.users.UsersPlugin
import com.ks.streamflix.plugins.folderwatch.FolderWatchPlugin
import com.ks.streamflix.plugins.frameposters.FramePostersPlugin
import com.ks.streamflix.plugins.photos.PhotosPlugin
import com.ks.streamflix.plugins.playbackmarks.PlaybackMarksPlugin
import com.ks.streamflix.plugins.watchstate.WatchStatePlugin
import com.ks.streamflix.plugins.web.WebPlugin
import java.nio.file.Paths

/** Windows entry point: the server and its window, with the plugins this app includes. */
fun main(args: Array<String>) {
    // Asks for a firewall rule on private networks: does nothing unless phase 2 train C is on.
    val firewall = WindowsFirewall()
    runDesktopApp(
        args,
        dataDir = Paths.get(System.getenv("APPDATA") ?: Paths.get(System.getProperty("user.home"), "AppData", "Roaming").toString(), DesktopVariant.current.appName),
        serverPlugins = listOf(
            WebPlugin(), WatchStatePlugin(), DiscoveryPlugin(DesktopVariant.current.port),
            LocalMetadataPlugin(), TmdbPlugin(), FramePostersPlugin(), PhotosPlugin(), MediaInfoPlugin(), SubtitlesPlugin(), TranscodePlugin(),
            UsersPlugin(), QrPairingPlugin(), NetworkAdminPlugin(), FolderWatchPlugin(),
            // Backup and restore: does nothing unless phase 2 train C is on.
            BackupPlugin(),
            // Remote access: does nothing unless phase 2 trains B and D are on.
            RemoteAccessPlugin(),
            // Skip intro marks: does nothing unless phase 2 train A is on.
            PlaybackMarksPlugin(),
        ) + browserRemotePlugins() + firewall,
        clientPlugins = listOf(
            WatchStateClient(), MetadataClient(), MediaInfoClient(),
            JaiPlayerPlugin(DesktopJaiPlayer::isInstalled) { url, _ -> DesktopJaiPlayer.open(url) },
        ),
        system = WindowsSystem(firewall = firewall),
    )
}
