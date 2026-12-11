package au.nastv.app

import java.net.URI

/**
 * Same rule as the NasTV server: only plain http to a private IPv4 literal.
 * Loopback is refused. The phone is not the computer that runs the server.
 */
object Lan {
    fun assertLan(urlStr: String): URI {
        val u = try {
            URI(urlStr.trim())
        } catch (_: Exception) {
            throw IllegalArgumentException("bad url")
        }
        if (u.scheme != "http") throw IllegalArgumentException("only http is allowed")
        if (!u.userInfo.isNullOrEmpty()) throw IllegalArgumentException("bad url")
        val host = u.host ?: throw IllegalArgumentException("only IPv4 LAN addresses are allowed")
        val m = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)\\.(\\d+)$").matchEntire(host)
            ?: throw IllegalArgumentException("only IPv4 LAN addresses are allowed")
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].toInt()
        val ok = a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        if (!ok) throw IllegalArgumentException("address is not on a private network")
        return u
    }

    /** Origin only: scheme, host, and port. A pasted path is not stored. */
    fun origin(urlStr: String): String {
        val u = assertLan(urlStr)
        val port = if (u.port == -1) "" else ":" + u.port
        return "http://" + u.host + port
    }
}
