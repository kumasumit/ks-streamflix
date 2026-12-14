package com.ks.streamflix.plugins.documents

import com.ks.streamflix.api.DocumentHit
import com.ks.streamflix.api.DocumentSearch
import com.ks.streamflix.api.DocumentsApi
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.TextRange
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.plugin.Core

/**
 * Search by name and content. Every answer is made from what the user may see: a library they may
 * not see is "not found" as if it did not exist, and a document the access rules hide is never a hit.
 */
internal class DocumentSearcher(private val core: Core, private val store: DocumentStore) {
    suspend fun search(user: User, text: String, library: String?, limit: Int?): DocumentSearch {
        val visible = core.access.visibleLibraries(user).filter { it.kind == LibraryKind.DOCUMENTS }
        val chosen = if (library == null) visible else listOf(visible.firstOrNull { it.id == library.toLongOrNull() } ?: throw notFound())
        val query = text.take(DocumentsApi.MAX_QUERY)
        val words = words(query)
        val max = (limit ?: DocumentsApi.DEFAULT_LIMIT).coerceIn(1, DocumentsApi.MAX_LIMIT)
        if (words.isEmpty() || chosen.isEmpty()) return DocumentSearch(query, emptyList(), store.contentSearch)
        val ids = chosen.map { it.id }

        // Best first from the full-text index (names weigh more than text), then names that hold the words inside a longer one.
        val wide = max * CANDIDATES
        val found = store.run { q ->
            val text = searchText(words.joinToString(" ") { "\"$it\"*" }, ids, wide)
            val inName = q.namesLike(ids, "%" + words.joinToString("%") { escape(it) } + "%", wide.toLong()).executeAsList()
            text to inName
        }
        val ordered = LinkedHashMap<Long, String?>()
        found.first.forEach { ordered[it.itemId] = it.snippet }
        found.second.forEach { ordered.putIfAbsent(it, null) }

        val hits = ArrayList<DocumentHit>()
        for ((id, snippet) in ordered) {
            if (hits.size >= max) break
            val item = runCatching { core.libraries.item(id) }.getOrNull() ?: continue
            if (!item.available || item.libraryId !in ids || !core.access.allows(user, item)) continue
            hits += hit(item, words, snippet)
        }
        return DocumentSearch(query, hits, store.contentSearch)
    }

    private fun hit(item: Item, words: List<String>, found: String?): DocumentHit {
        val name = "${item.title}.${item.container}".lowercase()
        val matchedName = words.all { name.contains(it) }
        val marked = found != null && found.contains(DocumentStore.MARK_OPEN)
        if (!marked) return DocumentHit(item, matchedName = matchedName, matchedContent = false)
        val plain = StringBuilder()
        val ranges = ArrayList<TextRange>()
        var start = -1
        for (c in found!!) when (c) {
            DocumentStore.MARK_OPEN -> start = plain.length
            DocumentStore.MARK_CLOSE -> { if (start >= 0) ranges += TextRange(start, plain.length); start = -1 }
            else -> plain.append(c)
        }
        return DocumentHit(item, matchedName, matchedContent = true, snippet = plain.toString(), highlights = ranges)
    }

    private fun notFound() = DomainException("library.error.notFound", DomainException.Kind.NOT_FOUND)

    /** `%`, `_` and the escape itself are plain characters in a name. */
    private fun escape(word: String) = word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    companion object {
        /** How many more than asked for are looked at, as some may be hidden from the user. */
        const val CANDIDATES = 3

        private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")

        /** The words of [text], lower case: what the index finds, so nothing in it is search syntax. */
        fun words(text: String): List<String> = WORD.findAll(text.lowercase()).map { it.value }.take(10).toList()
    }
}
