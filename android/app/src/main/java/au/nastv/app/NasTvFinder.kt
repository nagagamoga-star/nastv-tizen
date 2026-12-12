package au.nastv.app

import android.content.Context
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Finds a running NasTV server on the Wi-Fi network without typing its address.
 * A cached address is checked with `/api/hello` at the same time as SSDP.
 * The first valid answer wins. The /24 sweep runs only when SSDP found nothing,
 * and it stops at the first host that answers.
 */
object NasTvFinder {
    const val ST = "urn:nastv:service:web:1"
    const val PORT = 8080

    fun originFromLocation(location: String): String? = try {
        Lan.origin(location)
    } catch (_: Exception) {
        null
    }

    fun sweepTargets(ip: String?, port: Int = PORT): List<String> {
        val m = Regex("^(\\d+\\.\\d+\\.\\d+)\\.(\\d+)$").matchEntire(ip ?: return emptyList()) ?: return emptyList()
        return (1..254).filter { it.toString() != m.groupValues[2] }.map { "http://${m.groupValues[1]}.$it:$port" }
    }

    fun isNasTv(body: String): Boolean = Regex("\"app\"\\s*:\\s*\"nastv\"").containsMatchIn(body)

    /**
     * Blocking: call off the UI thread. [cached] is probed immediately, in parallel with SSDP.
     * [sweepIfEmpty] is the /24 fallback. A saved address that failed hello does not sweep
     * unless the caller is doing an automatic search.
     */
    fun find(ctx: Context, cached: String? = null, sweepIfEmpty: Boolean = true): List<String> {
        return DiscoveryRace.race(
            hello = {
                val base = cached?.trim().orEmpty()
                if (base.isEmpty()) null
                else if (probe(base, DiscoveryPolicy.HELLO_MS, DiscoveryPolicy.HELLO_MS)) base else null
            },
            ssdp = { stop -> ssdp(ctx, stop) },
            sweep = {
                if (!sweepIfEmpty) emptyList()
                else DiscoveryRace.firstHit(sweepTargets(LocalIp.find())) { probe(it, DiscoveryPolicy.HELLO_MS, 700) }
            },
        )
    }

    private fun ssdp(ctx: Context, stop: () -> Boolean, listenMs: Int = 1600): List<String> {
        return LanSockets.withMulticast(ctx) { network ->
            if (stop()) return@withMulticast emptyList()
            val found = LinkedHashSet<String>()
            val sock = try {
                LanSockets.datagram(network)
            } catch (_: Exception) {
                return@withMulticast emptyList()
            }
            try {
                sock.soTimeout = 200
                val msg = UpnpXml.ssdpSearchMessage(ST).toByteArray()
                val group = InetAddress.getByName("239.255.255.250")
                val re = Regex("(?im)^location:\\s*(.+)$")
                val buf = ByteArray(2048)
                val end = System.currentTimeMillis() + listenMs
                var lastSend = 0L
                while (System.currentTimeMillis() < end && !stop()) {
                    val now = System.currentTimeMillis()
                    if (now - lastSend > 400) {
                        try {
                            sock.send(DatagramPacket(msg, msg.size, group, 1900))
                        } catch (_: Exception) {
                            // network may be down
                        }
                        lastSend = now
                    }
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        sock.receive(p)
                        val location = re.find(String(p.data, 0, p.length))?.groupValues?.get(1)?.trim() ?: continue
                        val origin = originFromLocation(location) ?: continue
                        if (origin in found) continue
                        if (probe(origin, DiscoveryPolicy.HELLO_MS, DiscoveryPolicy.HELLO_MS)) {
                            found.add(origin)
                            return@withMulticast found.toList()
                        }
                    } catch (_: SocketTimeoutException) {
                        // loop again
                    }
                }
            } finally {
                try {
                    sock.close()
                } catch (_: Exception) {
                    // already closed
                }
            }
            found.toList()
        }
    }

    fun probe(base: String, connectMs: Int = DiscoveryPolicy.HELLO_MS, readMs: Int = 700): Boolean = try {
        val c = URL("$base/api/hello").openConnection() as HttpURLConnection
        c.connectTimeout = connectMs
        c.readTimeout = readMs
        try {
            c.responseCode == 200 && isNasTv(
                c.inputStream.use { it.readBytes() }.take(512).toByteArray().toString(Charsets.UTF_8),
            )
        } finally {
            c.disconnect()
        }
    } catch (_: Exception) {
        false
    }
}
