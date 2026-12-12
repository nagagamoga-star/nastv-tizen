package au.nastv.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * SSDP sockets follow the Wi-Fi network. The multicast lock is taken only while
 * that network is Wi-Fi, and it is released when the listen returns.
 */
object LanSockets {
    fun wifiNetwork(cm: ConnectivityManager): Network? {
        val active = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(active) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        return active
    }

    fun <T> withMulticast(ctx: Context, block: (Network?) -> T): T {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = try {
            wifiNetwork(cm)
        } catch (_: RuntimeException) {
            null
        }
        val lock = if (DiscoveryPolicy.holdMulticast(network != null)) {
            try {
                val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                wifi.createMulticastLock("nastv").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (_: RuntimeException) {
                null
            }
        } else {
            null
        }
        try {
            return block(network)
        } finally {
            try {
                lock?.release()
            } catch (_: RuntimeException) {
                // already released
            }
        }
    }

    /** Unbound datagram socket tied to [network] when the phone is on Wi-Fi. */
    fun datagram(network: Network?): DatagramSocket {
        val sock = DatagramSocket(null)
        sock.reuseAddress = true
        if (network != null) {
            try {
                network.bindSocket(sock)
            } catch (_: Exception) {
                // fall back to the process default network
            }
        }
        sock.bind(InetSocketAddress(0))
        return sock
    }

    private val LOCATION = Regex("(?im)^location:\\s*(.+)$")

    /**
     * One SSDP search for every discovery path. Sends each of [messages] every [resendMs] and
     * hands each reply's LOCATION header to [onLocation]. Returning true from it ends the listen
     * early. Stops at [listenMs] or when [stop] says so. Blocking: call off the UI thread.
     */
    fun ssdpSearch(
        ctx: Context,
        messages: List<ByteArray>,
        listenMs: Int,
        soTimeoutMs: Int,
        resendMs: Long,
        stop: () -> Boolean,
        onLocation: (String) -> Boolean,
    ) {
        withMulticast(ctx) { network ->
            if (stop()) return@withMulticast
            val sock = try {
                datagram(network)
            } catch (_: Exception) {
                return@withMulticast
            }
            try {
                sock.soTimeout = soTimeoutMs
                val group = InetAddress.getByName("239.255.255.250")
                val buf = ByteArray(2048)
                val end = System.currentTimeMillis() + listenMs
                var lastSend = 0L
                while (System.currentTimeMillis() < end && !stop()) {
                    val now = System.currentTimeMillis()
                    if (now - lastSend > resendMs) {
                        for (msg in messages) {
                            try {
                                sock.send(DatagramPacket(msg, msg.size, group, 1900))
                            } catch (_: Exception) {
                                // network may be down; keep listening until timeout
                            }
                        }
                        lastSend = now
                    }
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        sock.receive(p)
                        val location = LOCATION.find(String(p.data, 0, p.length))?.groupValues?.get(1)?.trim() ?: continue
                        if (onLocation(location)) return@withMulticast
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
        }
    }
}
