package com.ks.streamflix.client

/** A language code as its name in the app's language (`hin` → Hindi / हिन्दी), or the code when unknown. */
expect fun languageName(code: String): String

/**
 * Audio and subtitle tracks as the lists show them: the language's name, then the file's title.
 * Files often give several tracks the same two, so those are numbered.
 */
fun trackNames(tracks: List<Pair<String?, String?>>): List<String> {
    val names = tracks.map { (language, title) ->
        listOfNotNull(language?.let(::languageName), title?.takeIf { it.isNotBlank() && !it.equals(language, ignoreCase = true) })
            .distinct().joinToString(" · ")
    }
    val times = names.groupingBy { it }.eachCount()
    val seen = mutableMapOf<String, Int>()
    return names.map { name ->
        if (name.isEmpty() || times.getValue(name) == 1) name
        else "$name (${(seen.getOrElse(name) { 0 } + 1).also { seen[name] = it }})"
    }
}
