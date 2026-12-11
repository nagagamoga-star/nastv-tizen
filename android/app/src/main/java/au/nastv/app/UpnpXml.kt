package au.nastv.app

import java.net.URI

data class Described(
    val name: String,
    val host: String,
    val server: Server?,
    val renderer: Renderer?,
)

data class Renderer(
    val name: String,
    val host: String,
    val av: String,
    val avType: String,
    val rc: String = "",
    val rcType: String = "",
)

/**
 * Device description parsing shared by discovery. Control URLs are resolved
 * against URLBase and refused unless they are private IPv4, same as the server.
 */
object UpnpXml {
    const val MEDIA_SERVER = "urn:schemas-upnp-org:device:MediaServer:1"
    const val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"

    fun ssdpSearchMessage(st: String): String = listOf(
        "M-SEARCH * HTTP/1.1",
        "HOST: 239.255.255.250:1900",
        "MAN: \"ssdp:discover\"",
        "MX: 2",
        "ST: $st",
        "",
        "",
    ).joinToString("\r\n")

    fun xmlUnescape(s: String): String {
        var t = s
        t = Regex("&#x([0-9a-fA-F]+);").replace(t) { ch ->
            String(Character.toChars(ch.groupValues[1].toInt(16)))
        }
        t = Regex("&#(\\d+);").replace(t) { ch ->
            String(Character.toChars(ch.groupValues[1].toInt()))
        }
        return t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&amp;", "&")
    }

    private fun tag(block: String, name: String): String? {
        val m = Regex("<$name\\b[^>]*>([\\s\\S]*?)</$name>", RegexOption.IGNORE_CASE).find(block) ?: return null
        return m.groupValues[1]
    }

    fun parseDescription(xml: String, location: String): Described {
        val u = Lan.assertLan(location)
        val baseRaw = xmlUnescape((tag(xml, "URLBase") ?: "").trim())
        val base = baseRaw.ifEmpty { u.toString() }
        val host = u.host
        val name = xmlUnescape((tag(xml, "friendlyName") ?: host).trim()).ifEmpty { host }
        val services = ArrayList<Pair<String, String>>()
        val re = Regex("<service>([\\s\\S]*?)</service>", RegexOption.IGNORE_CASE)
        for (m in re.findAll(xml)) {
            val block = m.groupValues[1]
            val st = xmlUnescape((tag(block, "serviceType") ?: "").trim())
            val ctlRaw = xmlUnescape((tag(block, "controlURL") ?: "").trim())
            if (st.isEmpty() || ctlRaw.isEmpty()) continue
            val ctl = try {
                URI(base).resolve(ctlRaw).toString()
            } catch (_: Exception) {
                continue
            }
            Lan.assertLan(ctl)
            services.add(st to ctl)
        }
        fun find(pattern: Regex) = services.firstOrNull { pattern.containsMatchIn(it.first) }
        val cd = find(Regex(":service:ContentDirectory:", RegexOption.IGNORE_CASE))
        val av = find(Regex(":service:AVTransport:", RegexOption.IGNORE_CASE))
        val rc = find(Regex(":service:RenderingControl:", RegexOption.IGNORE_CASE))
        return Described(
            name = name,
            host = host,
            server = cd?.let { Server(name, it.second, it.first, host) },
            renderer = av?.let {
                Renderer(
                    name = name,
                    host = host,
                    av = it.second,
                    avType = it.first,
                    rc = rc?.second ?: "",
                    rcType = rc?.first ?: "",
                )
            },
        )
    }
}
