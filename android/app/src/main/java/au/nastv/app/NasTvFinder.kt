package au.nastv.app

import android.content.Context
import java.net.HttpURLConnection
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
        val found = LinkedHashSet<String>()
        LanSockets.ssdpSearch(
            ctx, listOf(UpnpXml.ssdpSearchMessage(ST).toByteArray()),
            listenMs, soTimeoutMs = 200, resendMs = 400, stop = stop,
        ) { location ->
            val origin = originFromLocation(location)
            if (origin == null || origin in found) return@ssdpSearch false
            val hit = probe(origin, DiscoveryPolicy.HELLO_MS, DiscoveryPolicy.HELLO_MS)
            if (hit) found.add(origin)
            hit
        }
        return found.toList()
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
