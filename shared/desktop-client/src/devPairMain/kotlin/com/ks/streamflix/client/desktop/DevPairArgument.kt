package com.ks.streamflix.client.desktop

// DEV builds only (-PksVariant=dev); production has src/prodPairMain's function, which names no file.

/** SF-034: the file named by `--dev-pair <file>`, else by the STREAMFLIX_DEV_PAIR variable; null when neither. */
fun devPairFile(args: Array<String>): java.nio.file.Path? {
    val named = args.indexOf("--dev-pair").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) } ?: System.getenv("STREAMFLIX_DEV_PAIR")
    return named?.takeIf { it.isNotBlank() }?.let { java.nio.file.Paths.get(it) }
}

/** The profile `--dev-profile <name>` (else STREAMFLIX_DEV_PROFILE) opens after pairing, its PIN read from the same file; null when neither. */
fun devProfileName(args: Array<String>): String? =
    (args.indexOf("--dev-profile").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) } ?: System.getenv("STREAMFLIX_DEV_PROFILE"))?.takeIf { it.isNotBlank() }
