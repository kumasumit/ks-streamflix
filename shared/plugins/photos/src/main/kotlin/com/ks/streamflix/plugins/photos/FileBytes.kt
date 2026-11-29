package com.ks.streamflix.plugins.photos

import java.io.RandomAccessFile

/** Single bytes of a large file (or of one in memory), read a block at a time. */
internal class FileBytes(val length: Long, private val read: (at: Long, into: ByteArray, size: Int) -> Unit) {
    constructor(file: RandomAccessFile) : this(file.length(), { at, into, size ->
        file.seek(at)
        file.readFully(into, 0, size)
    })

    constructor(bytes: ByteArray) : this(bytes.size.toLong(), { at, into, size ->
        bytes.copyInto(into, 0, at.toInt(), at.toInt() + size)
    })

    private val block = ByteArray(1 shl 16)
    private var from = 0L
    private var size = 0

    /** The byte at [at] (0 to 255), or -1 outside the file. */
    operator fun get(at: Long): Int {
        if (at < 0 || at >= length) return -1
        if (at < from || at >= from + size) {
            from = at
            size = minOf(block.size.toLong(), length - at).toInt()
            read(at, block, size)
        }
        return block[(at - from).toInt()].toInt() and 255
    }

    /** [count] bytes from [at] as a number, or -1 past the end. */
    fun number(at: Long, count: Int, little: Boolean = false): Long {
        var value = 0L
        for (i in 0 until count) {
            val byte = get(at + if (little) count - 1 - i else i)
            if (byte < 0) return -1
            value = (value shl 8) or byte.toLong()
        }
        return value
    }

    fun matches(at: Long, text: String): Boolean = text.indices.all { get(at + it) == text[it].code }
}
