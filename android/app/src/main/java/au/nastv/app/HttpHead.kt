package au.nastv.app

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Reads an HTTP request head without pulling one byte at a time from the socket.
 * A [BufferedInputStream] fills a small buffer, then we stop at the blank line
 * that ends the headers. Any bytes past that stay in the buffer and are dropped
 * with the connection: this server only accepts GET and HEAD.
 */
object HttpHead {
    fun read(input: InputStream, limit: Int = 8192): String? {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input, 512)
        val buf = ByteArray(128)
        val raw = ByteArrayOutputStream()
        while (raw.size() < limit) {
            val n = buffered.read(buf, 0, minOf(buf.size, limit - raw.size()))
            if (n < 0) return null
            raw.write(buf, 0, n)
            val bytes = raw.toByteArray()
            val end = indexOfHeaderEnd(bytes)
            if (end >= 0) return String(bytes, 0, end + 4, Charsets.ISO_8859_1)
        }
        return null
    }

    private fun indexOfHeaderEnd(bytes: ByteArray): Int {
        if (bytes.size < 4) return -1
        for (i in 0..bytes.size - 4) {
            if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() &&
                bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()
            ) return i
        }
        return -1
    }
}
