package au.nastv.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.DatagramSocket
import java.net.InetSocketAddress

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
}
