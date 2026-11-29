package com.ks.streamflix.client

import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.tv.TvContract
import android.media.tv.TvContract.WatchNextPrograms
import android.net.Uri
import com.ks.streamflix.client.plugin.WatchNextEntry
import com.ks.streamflix.client.plugin.WatchNextRow
import java.util.concurrent.Executors

/** The intent extra naming the item a Watch Next entry opens. */
const val EXTRA_ITEM_ID = "com.ks.streamflix.ITEM_ID"

/**
 * Google TV's Watch Next row through Android's TV provider (needs the TV app's
 * `WRITE_EPG_DATA` permission). The provider shows an app only its own entries and takes no
 * selection from it, so entries are matched here and changed one by one. A device without the
 * provider is left alone.
 */
class TvWatchNextRow(context: Context) : WatchNextRow {
    private val context = context.applicationContext
    private val resolver: ContentResolver = this.context.contentResolver
    // One thread: changes happen in the order asked, away from the screen's.
    private val worker = Executors.newSingleThreadExecutor()

    private class Row(val id: Long, val key: String?, val browsable: Boolean)

    override fun put(entry: WatchNextEntry) = later {
        val rows = rows().filter { it.key == entry.key }
        // An entry the viewer removed from the row is made anew: they are watching it again.
        val kept = rows.firstOrNull { it.browsable }
        rows.filter { it !== kept }.forEach { delete(it.id) }
        if (kept == null) resolver.insert(WatchNextPrograms.CONTENT_URI, values(entry))
        else resolver.update(uri(kept.id), values(entry), null, null)
    }

    override fun remove(key: String) = later { rows().filter { it.key == key }.forEach { delete(it.id) } }

    override fun clear() = later { rows().forEach { delete(it.id) } }

    private fun later(change: () -> Unit) {
        worker.execute { runCatching(change) }
    }

    private fun uri(id: Long) = ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, id)

    private fun delete(id: Long) {
        resolver.delete(uri(id), null, null)
    }

    private fun rows(): List<Row> {
        val columns = arrayOf(WatchNextPrograms._ID, WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, WatchNextPrograms.COLUMN_BROWSABLE)
        return resolver.query(WatchNextPrograms.CONTENT_URI, columns, null, null, null)?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(Row(cursor.getLong(0), cursor.getString(1), cursor.getInt(2) == 1)) }
        }.orEmpty()
    }

    private companion object { const val ART = "com.ks.streamflix.WATCH_NEXT_ART" }

    private fun values(entry: WatchNextEntry) = ContentValues().apply {
        put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, entry.key)
        put(WatchNextPrograms.COLUMN_TYPE, if (entry.episodeTitle != null) WatchNextPrograms.TYPE_TV_EPISODE else WatchNextPrograms.TYPE_MOVIE)
        put(
            WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
            if (entry.upNext) WatchNextPrograms.WATCH_NEXT_TYPE_NEXT else WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE,
        )
        put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, System.currentTimeMillis())
        put(WatchNextPrograms.COLUMN_TITLE, entry.title)
        put(WatchNextPrograms.COLUMN_EPISODE_TITLE, entry.episodeTitle)
        put(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, entry.season?.toString())
        put(WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, entry.episode?.toString())
        put(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, entry.positionMs.toInt())
        if (entry.durationMs > 0) put(WatchNextPrograms.COLUMN_DURATION_MILLIS, entry.durationMs.toInt())
        // The app's own banner: a poster from the server would put its address in the row.
        banner()?.let {
            put(WatchNextPrograms.COLUMN_POSTER_ART_URI, it.toString())
            put(WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, WatchNextPrograms.ASPECT_RATIO_16_9)
        }
        context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)?.component?.let { activity ->
            put(WatchNextPrograms.COLUMN_INTENT_URI, open(activity, entry.itemId))
        }
    }

    private fun open(activity: ComponentName, itemId: Long): String =
        Intent(Intent.ACTION_VIEW).setComponent(activity).putExtra(EXTRA_ITEM_ID, itemId).toUri(Intent.URI_INTENT_SCHEME)

    private fun banner(): Uri? {
        // The TV app names a bitmap of its banner: Google TV leaves a vector blank in this row.
        val app = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        val id = app.metaData?.getInt(ART)?.takeIf { it != 0 } ?: return null
        // By number: the launcher cannot look up another app's resource by name.
        return Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/$id")
    }
}
