package com.ks.streamflix.client

import com.ks.streamflix.api.MediaInfo

/**
 * A video's quality in the words used on boxes and screens: its resolution, HDR, and Dolby Atmos
 * when a sound track has it. These are names, the same in every language. A film in a wide shape is
 * lower than its class (1920×800 is 1080p), so the width counts as much as the height.
 */
fun qualityLabels(info: MediaInfo): List<String> = buildList {
    info.video?.takeIf { it.width > 0 && it.height > 0 }?.let { video ->
        add(
            when {
                video.width >= 3200 || video.height >= 1800 -> "4K Ultra HD"
                video.width >= 1800 || video.height >= 1000 -> "1080p Full HD"
                video.width >= 1200 || video.height >= 700 -> "720p HD"
                else -> "SD"
            },
        )
        if (video.hdr) add("HDR")
    }
    if (info.audio.any { it.atmos }) add("Dolby Atmos")
}
