package com.ks.streamflix.server.domain

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.charset.Charset

/**
 * Takes stream keys, credentials and tokens out of every line the server writes (phase 2, train D;
 * specs/remote-listener.md). The server never logs them on purpose; this also covers a request's
 * address or header inside a library's message or an error's text.
 */
object LogRedaction {
    private const val GONE = "[removed]"

    private val rules: List<Pair<Regex, String>> = listOf(
        // A stream link's key and the dashboard's single-use token, in an address.
        Regex("""([?&](?:key|t)=)[^&\s"'<>]+""", RegexOption.IGNORE_CASE) to "$1$GONE",
        // A stream key on its own.
        Regex("""\b\d{10,16}\.[du]\d+(?:p\d+)?\.[A-Za-z0-9_-]{20,}""") to GONE,
        // A paired device's credential.
        Regex("""sfd1\.\d+\.[A-Za-z0-9_-]+""") to GONE,
        Regex("""(\bBearer\s+)(?!\[)[A-Za-z0-9._~+/=-]{8,}""", RegexOption.IGNORE_CASE) to "$1$GONE",
        // The pages' cookies and the profile session.
        Regex("""((?:__Host-)?sf_(?:session|csrf|admin|remote)[A-Za-z_]*=)[^;,\s"]+""") to "$1$GONE",
        Regex("""(X-StreamFlix-Profile["']?\s*[:=,]\s*\[?)[A-Za-z0-9_-]{8,}""", RegexOption.IGNORE_CASE) to "$1$GONE",
        // A conversion's ID names its files (its key is covered above).
        Regex("""(plugins/transcode/sessions/)[0-9a-f]{32}""") to "$1$GONE",
        // A QR pairing link carries its one-time secret.
        Regex("""ksstreamflix(?:-dev)?-pair:[^\s"'<>]+""") to GONE,
    )

    fun line(text: String): String = rules.fold(text) { found, (pattern, with) -> pattern.replace(found, with) }

    /** From now on everything written to the process's output and error streams is redacted. */
    @Synchronized
    fun install() {
        if (System.out !is Redacting) System.setOut(Redacting(Lines(System.out), charset("sun.stdout.encoding")))
        if (System.err !is Redacting) System.setErr(Redacting(Lines(System.err), charset("sun.stderr.encoding")))
    }

    private fun charset(property: String): Charset =
        System.getProperty(property)?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charset.defaultCharset()

    private class Redacting(out: OutputStream, charset: Charset) : PrintStream(out, true, charset.name())

    /**
     * Holds each line until it is whole, so nothing is split past the rules. Bytes are read one to a
     * character (ISO 8859-1), so text in any other encoding passes through unchanged.
     */
    private class Lines(private val out: PrintStream) : OutputStream() {
        private val buffer = ByteArrayOutputStream()

        @Synchronized
        override fun write(b: Int) {
            buffer.write(b)
            if (b == '\n'.code || buffer.size() >= LONGEST) send()
        }

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            for (i in off until off + len) write(b[i].toInt() and 0xff)
        }

        @Synchronized
        override fun flush() = out.flush()

        @Synchronized
        override fun close() {
            send()
            out.flush()
        }

        private fun send() {
            if (buffer.size() == 0) return
            val bytes = line(String(buffer.toByteArray(), Charsets.ISO_8859_1)).toByteArray(Charsets.ISO_8859_1)
            buffer.reset()
            out.write(bytes, 0, bytes.size)
            out.flush()
        }

        private companion object {
            const val LONGEST = 64 * 1024
        }
    }
}
