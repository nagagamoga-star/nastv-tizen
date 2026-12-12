package au.nastv.app

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors

/** One servable file. [open] returns a stream positioned at the given byte offset. */
class LocalSource(val length: Long, val mime: String, val open: (Long) -> InputStream)

/** Range header handling, kept separate so it can be tested without a socket. */
object RangeHeader {
    /**
     * null: no usable Range header, send the whole file.
     * Pair(-1, -1): the range cannot be satisfied (416).
     * Otherwise the inclusive first and last byte to send.
     */
    fun parse(header: String?, len: Long): Pair<Long, Long>? {
        if (header == null) return null
        val m = Regex("^\\s*bytes\\s*=\\s*(\\d*)\\s*-\\s*(\\d*)\\s*$", RegexOption.IGNORE_CASE).matchEntire(header)
            ?: return null
        val a = m.groupValues[1]
        val b = m.groupValues[2]
        if (a.isEmpty() && b.isEmpty()) return null
        if (a.isEmpty()) {
            val n = b.toLongOrNull() ?: return null
            if (n == 0L || len == 0L) return Pair(-1L, -1L)
            return Pair(maxOf(0L, len - n), len - 1)
        }
        val start = a.toLongOrNull() ?: return null
        if (start >= len) return Pair(-1L, -1L)
        val end = if (b.isEmpty()) len - 1 else minOf(b.toLongOrNull() ?: return null, len - 1)
        if (end < start) return null
        return Pair(start, end)
    }
}

/**
 * A tiny HTTP server so a DLNA renderer, or the NasTV TV page, can pull a file from this phone.
 * Only GET and HEAD of /m/<token>. A token is unguessable and only exists for files the user listed.
 * Peers outside private networks are dropped.
 */
class LocalHttp(
    private val origins: (String) -> Origin?,
    private val openPhone: (Origin.Phone) -> LocalSource?,
) {
    /**
     * Serves whatever [lookup] returns. A null lookup is a 404.
     * Prefer the origin constructor: a Files id cannot pass [OriginGate.serve].
     */
    constructor(lookup: (String) -> LocalSource?) : this(
        origins = { token ->
            val src = lookup(token)
            if (src != null) Origin.Phone("local:$token") else null
        },
        openPhone = { phone -> lookup(phone.id.removePrefix("local:")) },
    )
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    @Volatile
    var port = 0
        private set

    @Synchronized
    fun start(): Int {
        server?.let { return port }
        val ss = ServerSocket(0)
        server = ss
        port = ss.localPort
        val t = Thread({
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    pool.execute { handle(s) }
                } catch (_: Exception) {
                    // closed or transient accept error
                }
            }
        }, "nastv-local-http")
        t.isDaemon = true
        t.start()
        return port
    }

    @Synchronized
    fun stop() {
        try {
            server?.close()
        } catch (_: Exception) {
            // already closed
        }
        server = null
        port = 0
        pool.shutdownNow()
    }

    private fun isLan(a: InetAddress) = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress

    private fun readHead(input: InputStream): String? = HttpHead.read(input)

    private fun plain(out: java.io.OutputStream, code: Int, text: String, extra: String = "") {
        val head = "HTTP/1.1 $code $text\r\n$extra" + "Content-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun handle(s: Socket) {
        try {
            s.use {
                s.soTimeout = 20000
                if (!isLan(s.inetAddress)) return
                val head = readHead(s.getInputStream()) ?: return
                val lines = head.split("\r\n")
                val parts = lines[0].split(" ")
                val out = s.getOutputStream()
                if (parts.size < 2) return plain(out, 400, "Bad Request")
                val method = parts[0]
                if (method != "GET" && method != "HEAD") return plain(out, 405, "Method Not Allowed")
                val path = parts[1].substringBefore('?')
                if (!path.startsWith("/m/")) return plain(out, 404, "Not Found")
                val token = path.removePrefix("/m/")
                val src = OriginGate.serve(origins(token), openPhone) ?: return plain(out, 404, "Not Found")
                val rangeHeader = lines.firstOrNull { it.startsWith("range:", ignoreCase = true) }
                    ?.substringAfter(":")?.trim()
                val range = RangeHeader.parse(rangeHeader, src.length)
                if (range != null && range.first < 0) {
                    return plain(out, 416, "Range Not Satisfiable", "Content-Range: bytes */${src.length}\r\n")
                }
                val start = range?.first ?: 0L
                val end = range?.second ?: (src.length - 1)
                val count = if (src.length == 0L) 0L else end - start + 1
                val mime = src.mime.filter { it.code in 32..126 }.ifEmpty { "application/octet-stream" }
                val sb = StringBuilder()
                sb.append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                sb.append("Content-Type: ").append(mime).append("\r\n")
                sb.append("Content-Length: ").append(count).append("\r\n")
                sb.append("Accept-Ranges: bytes\r\n")
                if (range != null) sb.append("Content-Range: bytes $start-$end/${src.length}\r\n")
                sb.append("transferMode.dlna.org: Streaming\r\n")
                sb.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n")
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                if (method == "GET" && count > 0) {
                    src.open(start).use { input ->
                        val buf = ByteArray(64 * 1024)
                        var left = count
                        while (left > 0) {
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) break
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                }
                out.flush()
            }
        } catch (_: IOException) {
            // the renderer closed the connection (seek, stop): normal
        } catch (_: RuntimeException) {
            // lookup or open failed: drop the connection
        }
    }

    companion object {
        /** Stable, unguessable name for a file. Stable so resume positions survive a restart. */
        fun token(secret: String, id: String): String =
            MessageDigest.getInstance("SHA-256").digest("$secret:$id".toByteArray())
                .joinToString("") { "%02x".format(it) }.take(24)
    }
}
