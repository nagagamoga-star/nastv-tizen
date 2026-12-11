package au.nastv.app

/**
 * A Files video is an id, not a URL. The phone posts the load command and does
 * not download, decode, or play the file. This phone is not a legal target.
 */
object FilesRemote {
    fun playsOnPhone(source: String): Boolean = source != "files"

    /** The only media address the local player may open. Files has none. */
    fun localPlaybackUrl(source: String, url: String?): String? {
        if (source == "files") return null
        if (url.isNullOrBlank()) return null
        return url
    }

    fun command(id: String, target: String, startSec: Double): String {
        if (id.isBlank() || id.contains("://")) throw IllegalArgumentException("invalid playback request")
        val kind = when (target) {
            "local", "phone" -> throw IllegalArgumentException("files cannot play on this phone")
            "tv", "dlna" -> target
            else -> throw IllegalArgumentException("invalid playback request")
        }
        if (Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE).containsMatchIn(kind)) {
            throw IllegalArgumentException("invalid playback request")
        }
        val start = if (startSec.isFinite() && startSec > 0) startSec else 0.0
        val body = "{\"cmd\":\"load\",\"source\":\"files\",\"id\":" + jsonString(id) +
            ",\"target\":" + jsonString(kind) + ",\"start\":" + num(start) +
            ",\"startAt\":" + num(start) + "}"
        check(!body.contains("\"url\""))
        return body
    }

    private fun num(n: Double): String {
        val whole = n.toLong()
        return if (n == whole.toDouble()) whole.toString() else n.toString()
    }

    fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                else -> if (ch < ' ') sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
