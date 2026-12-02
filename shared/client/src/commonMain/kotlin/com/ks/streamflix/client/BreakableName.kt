package com.ks.streamflix.client

/**
 * [name] with an invisible line-break chance (U+200B) after each dot, underscore and hyphen, so a long
 * name such as `The.Gilded.Age.S04E04` wraps between its parts and not in the middle of a word.
 * Nothing is added at the very end.
 */
fun breakableName(name: String): String = buildString(name.length + 8) {
    name.forEachIndexed { i, c ->
        append(c)
        if ((c == '.' || c == '_' || c == '-') && i < name.lastIndex) append('​')
    }
}
