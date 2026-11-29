package com.ks.streamflix.plugins.photos

import java.nio.ByteBuffer

/** Small MP4 files built box by box: not playable, but laid out as a phone writes them. */
internal object TestVideos {
    const val PICTURE = "PICTURE-AND-SOUND-SAMPLES"
    const val TRACK_PLACE = "TRACK-GPS+15.5000+073.7500"
    const val USER_PLACE = "+15.5000+073.7500/"

    private fun int(vararg values: Long) = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it.toInt()) } }.array()
    private fun text(s: String) = s.toByteArray(Charsets.ISO_8859_1)
    fun box(type: String, vararg content: ByteArray): ByteArray {
        val body = content.fold(ByteArray(0), ByteArray::plus)
        return int(body.size + 8L) + text(type) + body
    }

    private fun hdlr(kind: String) = box("hdlr", int(0, 0), text(kind), ByteArray(13))

    private fun tkhd(width: Long, height: Long, turned: Boolean): ByteArray {
        val one = 0x10000L
        val matrix = if (turned) int(0, one, 0, -one, 0, 0, 0, 0, 0x40000000) else int(one, 0, 0, 0, one, 0, 0, 0, 0x40000000)
        return box("tkhd", ByteArray(40), matrix, int(width shl 16, height shl 16))
    }

    private fun track(kind: String, offset: Long, length: Int) = box(
        "trak",
        tkhd(1920, 1080, turned = kind == "vide"),
        box(
            "mdia", hdlr(kind),
            box("minf", box("stbl", box("stsz", int(0, 0, 1, length.toLong())), box("stsc", int(0, 1, 1, 1, 1)), box("stco", int(0, 1, offset)))),
        ),
        box("udta", text(USER_PLACE)),
    )

    /**
     * A phone video: picture, a metadata track with places, user data and Apple metadata with the
     * place, spare space and a trailer. [created] is in seconds since 1970; [apple] a local time.
     */
    fun phone(created: Long = 0, apple: String? = null): ByteArray {
        val ftyp = box("ftyp", text("qt  "), int(0))
        val mdat = box("mdat", text(PICTURE), text(TRACK_PLACE))
        val picture = ftyp.size + 8L
        val key = "com.apple.quicktime.creationdate"
        val meta = apple?.let {
            box(
                "meta", hdlr("mdta"),
                box("keys", int(0, 1), int(key.length + 8L), text("mdta"), text(key)),
                box("ilst", box("\u0000\u0000\u0000\u0001", box("data", int(1, 0), text(it)))),
            )
        } ?: ByteArray(0)
        val moov = box(
            "moov",
            box("mvhd", int(0, if (created == 0L) 0 else created + 2_082_844_800L), ByteArray(92)),
            track("vide", picture, PICTURE.length),
            track("meta", picture + PICTURE.length, TRACK_PLACE.length),
            meta,
            box("udta", box("©xyz", text(USER_PLACE))),
        )
        return ftyp + mdat + moov + box("free", text(USER_PLACE)) + box("uuid", text(USER_PLACE)) + text("end")
    }
}
