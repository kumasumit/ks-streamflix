package com.ks.streamflix.client.desktop

// DEV builds only (-PksVariant=dev); production has src/prodPairMain's function, which names no file.

/** SF-034: the file named by `--dev-pair <file>`, else by the STREAMFLIX_DEV_PAIR variable; null when neither. */
fun devPairFile(args: Array<String>): java.nio.file.Path? {
    val named = args.indexOf("--dev-pair").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) } ?: System.getenv("STREAMFLIX_DEV_PAIR")
    return named?.takeIf { it.isNotBlank() }?.let { java.nio.file.Paths.get(it) }
}
