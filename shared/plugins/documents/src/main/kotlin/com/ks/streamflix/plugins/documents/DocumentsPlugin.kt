package com.ks.streamflix.plugins.documents

import com.ks.streamflix.api.DocumentsApi
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.details.PartialDetails
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import com.ks.streamflix.server.plugin.StoredData
import com.ks.utility.file.pdf.PdfEngine
import com.ks.utility.file.pdf.PdfRenderer
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/**
 * Plugin `documents` (specs/plan-homehub.md, section 2): the files of a Documents library found by
 * name and, for TXT, MD, CSV, DOCX and XLSX, by what is written in them, and a thumbnail for each
 * (the first page of a PDF; the first lines of the others). All of it is made in the background
 * after a scan, only for new and changed files, in the plugin's own database and folder, and is
 * derived from the files, which are never changed.
 *
 * The thumbnail is served by the core's own image route (`/items/{id}/image/poster`): this plugin
 * is its metadata provider for documents, so it is by item id and through the access rules.
 */
class DocumentsPlugin(
    private val clock: () -> Long = System::currentTimeMillis,
    private val thumbnailBytes: Long = Thumbnails.DEFAULT_CACHE_BYTES,
    private val pdf: () -> PdfRenderer = { PdfEngine.desktop() },
    private val fullText: Boolean = true,
    /** The longest a document's text may take to read at scan time, and the largest file whose text is read. */
    readTimeoutMillis: Long = Extraction.DEFAULT_TIMEOUT_MILLIS,
    readMaxBytes: Long = Extraction.DEFAULT_MAX_BYTES,
) : ServerPlugin {
    /** Tests give their own reader (before the plugin is installed). */
    internal var extraction = Extraction(readMaxBytes, readTimeoutMillis)

    override val id = "documents"

    // Everything here is made again from the files, so a backup keeps none of it.
    override fun storedData(dir: Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) =
        StoredData(replaced = listOf("documents.db", "documents.db-wal", "documents.db-shm", "thumbnails"))

    internal lateinit var index: DocumentIndex
        private set

    internal lateinit var store: DocumentStore
        private set

    /** How many reads were given up for time. */
    internal val timedOut get() = extraction.timedOut

    override fun install(context: PluginContext) {
        val core = context.core
        store = DocumentStore(context.dataDir, fullText)
        val thumbnails = Thumbnails(context.dataDir.resolve("thumbnails"), thumbnailBytes, clock, pdf)
        val thumbs = ThumbnailService(store, thumbnails, core.pictures)
        index = DocumentIndex(core.libraries, store, extraction, thumbs)
        val searcher = DocumentSearcher(core, store)
        core.libraries.onScanned { library, _ -> index.request(library.id) }
        // Libraries scanned before are caught up without waiting for a scan.
        context.onStarted {
            runBlocking { core.libraries.libraries() }.filter { it.kind == LibraryKind.DOCUMENTS }.forEach { index.request(it.id) }
        }
        context.onStopped {
            index.close()
            store.close()
        }
        // Also away from home (phase 2, train D): looking, never changing.
        context.openToRemote("GET ${DocumentsApi.SEARCH}")
        context.routes { documentRoutes(searcher) }
        context.addMetadataProvider(object : MetadataProvider {
            override val id = "documents"
            // Before the others: nothing else makes a picture of a document.
            override val priority = -5
            override suspend fun details(item: Item, file: Path): PartialDetails? = null
            override suspend fun image(item: Item, file: Path, kind: ImageKind): Path? {
                if (kind != ImageKind.POSTER || item.kind != ItemKind.DOCUMENT) return null
                return thumbs.of(item.id, file)
            }
        })
    }
}
