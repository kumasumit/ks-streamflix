package com.ks.streamflix.client

import java.util.Locale

/** The three-letter codes video files use that differ from the ones Java knows (ISO 639-2/B). */
private val bibliographic = mapOf(
    "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "chi" to "zh", "cze" to "cs", "dut" to "nl", "fre" to "fr",
    "geo" to "ka", "ger" to "de", "gre" to "el", "ice" to "is", "mac" to "mk", "mao" to "mi", "may" to "ms", "per" to "fa",
    "rum" to "ro", "slo" to "sk", "tib" to "bo", "wel" to "cy",
)

private val threeLetter: Map<String, String> by lazy {
    Locale.getISOLanguages().mapNotNull { two -> runCatching { Locale.forLanguageTag(two).isO3Language to two }.getOrNull() }.toMap()
}

actual fun languageName(code: String): String {
    val lower = code.lowercase()
    val tag = bibliographic[lower] ?: threeLetter[lower] ?: lower
    if (tag == "und") return code
    val name = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault())
    return if (name.isBlank() || name.equals(tag, ignoreCase = true)) code else name
}
