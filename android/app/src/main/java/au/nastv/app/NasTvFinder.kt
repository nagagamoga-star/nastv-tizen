package au.nastv.app

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Finds a running NasTV server on the Wi-Fi network without typing its address.
 * 1) SSDP search for the NasTV service (the server answers it).
 * 2) If nothing answers, ask every address in this phone's /24 on port 8080.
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

    /** Blocking: call off the UI thread. */
    fun find(ctx: Context): List<String> {
        val viaSsdp = ssdp(ctx)
        if (viaSsdp.isNotEmpty()) return viaSsdp
        return sweep(LocalIp.find())
    }

    private fun ssdp(ctx: Context, listenMs: Int = 2500): List<String> {
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("nastv-find").apply {
            setReferenceCounted(false)
            acquire()
        }
        val found = LinkedHashSet<String>()
        try {
            val sock = DatagramSocket(null)
            sock.reuseAddress = true
            sock.bind(InetSocketAddress(0))
            sock.soTimeout = 300
            val msg = UpnpXml.ssdpSearchMessage(ST).toByteArray()
            val group = InetAddress.getByName("239.255.255.250")
            val re = Regex("(?im)^location:\\s*(.+)$")
            val buf = ByteArray(2048)
            val end = System.currentTimeMillis() + listenMs
            var lastSend = 0L
            while (System.currentTimeMillis() < end) {
                val now = System.currentTimeMillis()
                if (now - lastSend > 700) {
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
                    re.find(String(p.data, 0, p.length))?.let { m ->
                        originFromLocation(m.groupValues[1].trim())?.let { found.add(it) }
                    }
                } catch (_: SocketTimeoutException) {
                    // loop again
                }
            }
            sock.close()
        } finally {
            lock.release()
        }
        return found.toList()
    }

    private fun probe(base: String): Boolean = try {
        val c = URL("$base/api/hello").openConnection() as HttpURLConnection
        c.connectTimeout = 350
        c.readTimeout = 700
        try {
            c.responseCode == 200 && isNasTv(c.inputStream.use { it.readBytes() }.take(512).toByteArray().toString(Charsets.UTF_8))
        } finally {
            c.disconnect()
        }
    } catch (_: Exception) {
        false
    }

    private fun sweep(ip: String?): List<String> {
        val targets = sweepTargets(ip)
        if (targets.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(48)
        val hits = ConcurrentLinkedQueue<String>()
        try {
            val tasks = targets.map { base ->
                Callable {
                    val ok = probe(base)
                    if (ok) hits.add(base)
                    ok
                }
            }
            pool.invokeAll(tasks, 8, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
        return hits.toList()
    }
}
