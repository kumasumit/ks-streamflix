package com.ks.streamflix.client

/** A language code as its name in the app's language (`hin` → Hindi / हिन्दी), or the code when unknown. */
expect fun languageName(code: String): String

/**
 * Audio and subtitle tracks as the lists show them: the language’s name (“Hindi”), and the file’s
 * title only for a track with no language (files often put a site’s name there). Tracks left with
 * the same name are numbered: “Hindi 1”, “Hindi 2”.
 */
fun trackNames(tracks: List<Pair<String?, String?>>): List<String> {
    val names = tracks.map { (language, title) ->
        language?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }?.let(::languageName) ?: title?.trim().orEmpty()
    }
    val times = names.groupingBy { it }.eachCount()
    val seen = mutableMapOf<String, Int>()
    return names.map { name ->
        if (name.isEmpty() || times.getValue(name) == 1) name
        else "$name ${(seen.getOrElse(name) { 0 } + 1).also { seen[name] = it }}"
    }
}
