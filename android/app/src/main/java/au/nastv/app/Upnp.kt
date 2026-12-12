package au.nastv.app

import android.content.Context
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory

data class Server(val name: String, val ctl: String, val st: String, val host: String)

data class Entry(
    val isDir: Boolean,
    val id: String,
    val title: String,
    val url: String = "",
    val size: Long = 0,
    val sub: String? = null,
    val mime: String = "",
    val kind: String = "video",
)

data class Scan(val servers: List<Server>, val renderers: List<Renderer>)

/** Minimal UPnP/DLNA MediaServer client: SSDP discovery, ContentDirectory Browse, DIDL-Lite parsing. */
object Upnp {
    private val DESC_PATHS = listOf(
        "/dev0/desc.xml", "/rootDesc.xml", "/DeviceDescription.xml", "/description.xml",
        "/desc.xml", "/upnpdevicedesc.xml", "/",
    )

    private fun docBuilder() = DocumentBuilderFactory.newInstance().newDocumentBuilder()

    private fun parseBytes(b: ByteArray): Document = docBuilder().parse(ByteArrayInputStream(b))

    private fun text(e: Element, tag: String): String? = e.getElementsByTagName(tag).item(0)?.textContent

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun httpGet(url: String, timeoutMs: Int = 4000): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun describeDevice(location: String): Described {
        val safe = Lan.assertLan(location)
        val xml = String(httpGet(safe.toString()), Charsets.UTF_8)
        return UpnpXml.parseDescription(xml, safe.toString())
    }

    fun describe(location: String): Server? = describeDevice(location).server

    fun probe(host: String, port: Int): Server? {
        for (p in DESC_PATHS) {
            try {
                val s = describe("http://$host:$port$p")
                if (s != null) return s
            } catch (_: Exception) {
                // try the next path
            }
        }
        return null
    }

    /**
     * SSDP M-SEARCH for MediaServers and MediaRenderers. Blocking: call off the UI thread.
     * The multicast lock is held only on Wi-Fi, and the socket is bound to that network.
     * [stop] lets a Wi-Fi change abandon a listen that is already running.
     */
    fun discover(ctx: Context, listenMs: Int = 2000, stop: () -> Boolean = { false }): Scan {
        val locations = LinkedHashSet<String>()
        LanSockets.withMulticast(ctx) { network ->
            if (stop()) return@withMulticast
            val sock = try {
                LanSockets.datagram(network)
            } catch (_: Exception) {
                return@withMulticast
            }
            try {
                sock.soTimeout = 250
                val messages = listOf(
                    UpnpXml.ssdpSearchMessage(UpnpXml.MEDIA_SERVER).toByteArray(),
                    UpnpXml.ssdpSearchMessage(UpnpXml.MEDIA_RENDERER).toByteArray(),
                )
                val group = InetAddress.getByName("239.255.255.250")
                val re = Regex("(?im)^location:\\s*(.+)$")
                val buf = ByteArray(2048)
                val end = System.currentTimeMillis() + listenMs
                var lastSend = 0L
                while (System.currentTimeMillis() < end && !stop()) {
                    val now = System.currentTimeMillis()
                    if (now - lastSend > 700) {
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
                        re.find(String(p.data, 0, p.length))?.let { locations.add(it.groupValues[1].trim()) }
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
        val servers = LinkedHashMap<String, Server>()
        val renderers = LinkedHashMap<String, Renderer>()
        for (loc in locations) {
            try {
                val page = describeDevice(loc)
                page.server?.let { servers.putIfAbsent(it.ctl, it) }
                page.renderer?.let { renderers.putIfAbsent(it.av, it) }
            } catch (_: Exception) {
                // skip devices that do not answer, or that are not on the LAN
            }
        }
        return Scan(servers.values.toList(), renderers.values.toList())
    }

    private fun browseOnce(s: Server, id: String, start: Int, count: Int): Triple<String, Int, Int> {
        val body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
            "<u:Browse xmlns:u=\"${esc(s.st)}\"><ObjectID>${esc(id)}</ObjectID>" +
            "<BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter>" +
            "<StartingIndex>$start</StartingIndex><RequestedCount>$count</RequestedCount>" +
            "<SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>"
        val c = URL(s.ctl).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5000
        c.readTimeout = 15000
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        c.setRequestProperty("SOAPACTION", "\"${s.st}#Browse\"")
        try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (c.responseCode !in 200..299) throw IOException("Browse failed: HTTP ${c.responseCode}")
            val doc = parseBytes(c.inputStream.use { it.readBytes() })
            val root = doc.documentElement
            val didl = text(root, "Result").orEmpty()
            val returned = text(root, "NumberReturned")?.trim()?.toIntOrNull() ?: 0
            val total = text(root, "TotalMatches")?.trim()?.toIntOrNull() ?: 0
            return Triple(didl, returned, total)
        } finally {
            c.disconnect()
        }
    }

    /** Lists the children of container [id] (folders, video and audio items). Blocking. */
    fun browse(s: Server, id: String): List<Entry> {
        val out = ArrayList<Entry>()
        var start = 0
        for (page in 0 until 20) {
            val (didl, returned, total) = browseOnce(s, id, start, 300)
            if (didl.isNotBlank()) out.addAll(parseDidl(didl))
            start += returned
            if (returned == 0 || start >= total) break
        }
        return out
    }

    private val SUB_MIME = Regex("subrip|srt", RegexOption.IGNORE_CASE)
    private val SUB_URL = Regex("\\.srt(\\?|$)", RegexOption.IGNORE_CASE)

    fun parseDidl(didl: String): List<Entry> {
        val doc = docBuilder().parse(InputSource(StringReader(didl)))
        val out = ArrayList<Entry>()
        val kids = doc.documentElement.childNodes
        for (i in 0 until kids.length) {
            val n = kids.item(i)
            if (n.nodeType != Node.ELEMENT_NODE) continue
            val e = n as Element
            val id = e.getAttribute("id")
            val title = text(e, "dc:title")?.trim().orEmpty().ifEmpty { "(untitled)" }
            if (e.tagName == "container") {
                out.add(Entry(true, id, title))
                continue
            }
            if (e.tagName != "item") continue
            val cls = text(e, "upnp:class").orEmpty()
            if (!cls.contains("videoItem") && !cls.contains("audioItem")) continue
            var media: String? = null
            var mimeChosen = ""
            var size = 0L
            var sub: String? = null
            val res = e.getElementsByTagName("res")
            for (j in 0 until res.length) {
                val r = res.item(j) as Element
                val url = r.textContent.trim()
                if (url.isEmpty()) continue
                val mime = r.getAttribute("protocolInfo").split(":").getOrNull(2).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    if (media == null) {
                        media = url
                        mimeChosen = mime
                        size = r.getAttribute("size").toLongOrNull() ?: 0L
                    }
                } else if (sub == null && (SUB_MIME.containsMatchIn(mime) || SUB_URL.containsMatchIn(url))) {
                    sub = url
                }
            }
            if (sub == null) {
                val cap = (text(e, "sec:CaptionInfoEx") ?: text(e, "sec:CaptionInfo"))?.trim()
                if (cap != null && cap.startsWith("http")) sub = cap
            }
            if (media != null) {
                val video = cls.contains("videoItem")
                out.add(Entry(false, id, title, media, size, sub, mimeChosen, if (video) "video" else "audio"))
            }
        }
        return out
    }
}
