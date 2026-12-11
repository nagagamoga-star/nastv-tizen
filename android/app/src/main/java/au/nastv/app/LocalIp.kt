package au.nastv.app

import java.net.Inet4Address
import java.net.NetworkInterface

/** The phone's own private IPv4 on Wi-Fi, Ethernet or hotspot. Never a mobile-data address. */
object LocalIp {
    fun find(): String? {
        val nets = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        val usable = nets.filter { n ->
            val name = n.name.lowercase()
            runCatching { n.isUp && !n.isLoopback }.getOrDefault(false) &&
                (name.contains("wlan") || name.startsWith("eth") || name.startsWith("ap"))
        }.sortedBy { if (it.name.lowercase().contains("wlan")) 0 else 1 }
        for (n in usable) {
            for (a in n.inetAddresses) {
                if (a is Inet4Address && a.isSiteLocalAddress) return a.hostAddress
            }
        }
        return null
    }
}
