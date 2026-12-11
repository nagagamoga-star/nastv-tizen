package au.nastv.app

/**
 * DLNA SOAP and DIDL-Lite, matching the NasTV server's renderer client.
 * A Files video never reaches [didlLite] from the phone: the server builds that.
 */
object RendererProtocol {
    private val AV_TYPE = Regex("^urn:schemas-upnp-org:service:AVTransport:\\d+$")
    private val RC_TYPE = Regex("^urn:schemas-upnp-org:service:RenderingControl:\\d+$")
    const val AV_DEFAULT = "urn:schemas-upnp-org:service:AVTransport:1"
    const val RC_DEFAULT = "urn:schemas-upnp-org:service:RenderingControl:1"

    data class Item(
        val url: String,
        val title: String,
        val mime: String = "",
        val captionUrl: String = "",
        val kind: String = "video",
    )

    data class Position(val pos: Double, val dur: Double, val uri: String)
    data class Transport(val state: String, val status: String)

    fun xmlEscape(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    fun cleanMime(mime: String, kind: String): String {
        val m = mime.lowercase()
        if (Regex("^(video|audio)/[a-z0-9.+-]+$").matches(m)) return m
        return if (kind == "audio") "audio/mpeg" else "video/mp4"
    }

    fun cleanTitle(title: String): String {
        val t = title.replace(Regex("[\\u0000-\\u001f]+"), " ").trim().take(180)
        return t.ifEmpty { "NasTV" }
    }

    fun protocolInfo(mime: String, kind: String): String {
        return "http-get:*:" + cleanMime(mime, kind) +
            ":DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
    }

    fun didlLite(item: Item): String {
        val kind = if (item.kind == "audio") "audio" else "video"
        val cls = if (kind == "audio") "object.item.audioItem.musicTrack" else "object.item.videoItem"
        var inner = "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>" + xmlEscape(cleanTitle(item.title)) + "</dc:title>" +
            "<upnp:class>" + cls + "</upnp:class>" +
            "<res protocolInfo=\"" + xmlEscape(protocolInfo(item.mime, kind)) + "\">" +
            xmlEscape(item.url) + "</res>"
        if (item.captionUrl.isNotEmpty() && kind == "video") {
            val cap = xmlEscape(item.captionUrl)
            inner += "<sec:CaptionInfoEx sec:type=\"srt\">$cap</sec:CaptionInfoEx>"
            inner += "<sec:CaptionInfo sec:type=\"srt\">$cap</sec:CaptionInfo>"
        }
        inner += "</item>"
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:sec=\"http://www.sec.co.kr/\">" + inner + "</DIDL-Lite>"
    }

    fun formatRelTime(seconds: Double): String {
        var s = kotlin.math.floor(seconds).toLong()
        if (s < 0) s = 0
        val h = s / 3600
        s -= h * 3600
        val m = s / 60
        s -= m * 60
        fun pad(n: Long) = if (n < 10) "0$n" else n.toString()
        return pad(h) + ":" + pad(m) + ":" + pad(s)
    }

    fun parseRelTime(text: String?): Double {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty() || raw.contains("not_implemented", ignoreCase = true)) return 0.0
        val m = Regex("^(\\d+):(\\d{1,2}):(\\d{1,2}(?:\\.\\d+)?)$").matchEntire(raw) ?: return 0.0
        return m.groupValues[1].toDouble() * 3600 + m.groupValues[2].toDouble() * 60 + m.groupValues[3].toDouble()
    }

    fun tag(xml: String, name: String): String? {
        val m = Regex("<$name\\b[^>]*>([\\s\\S]*?)</$name>", RegexOption.IGNORE_CASE).find(xml) ?: return null
        return m.groupValues[1]
    }

    fun envelope(serviceType: String, action: String, inner: String): String {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
            "<u:$action xmlns:u=\"" + xmlEscape(serviceType) + "\">" + inner +
            "</u:$action></s:Body></s:Envelope>"
    }

    private fun avInner(extra: String = "") = "<InstanceID>0</InstanceID>$extra"

    fun setUriBody(avType: String, item: Item): String {
        val didl = didlLite(item)
        return envelope(avType, "SetAVTransportURI", avInner(
            "<CurrentURI>" + xmlEscape(item.url) + "</CurrentURI>" +
                "<CurrentURIMetaData>" + xmlEscape(didl) + "</CurrentURIMetaData>",
        ))
    }

    fun playBody(avType: String) = envelope(avType, "Play", avInner("<Speed>1</Speed>"))
    fun pauseBody(avType: String) = envelope(avType, "Pause", avInner())
    fun stopBody(avType: String) = envelope(avType, "Stop", avInner())
    fun seekBody(avType: String, seconds: Double) = envelope(
        avType, "Seek", avInner("<Unit>REL_TIME</Unit><Target>" + formatRelTime(seconds) + "</Target>"),
    )
    fun positionBody(avType: String) = envelope(avType, "GetPositionInfo", avInner())
    fun transportBody(avType: String) = envelope(avType, "GetTransportInfo", avInner())
    fun volumeGetBody(rcType: String) = envelope(rcType, "GetVolume", avInner("<Channel>Master</Channel>"))
    fun volumeSetBody(rcType: String, level: Int) = envelope(
        rcType, "SetVolume", avInner("<Channel>Master</Channel><DesiredVolume>$level</DesiredVolume>"),
    )

    fun parsePosition(xml: String) = Position(
        pos = parseRelTime(tag(xml, "RelTime")),
        dur = parseRelTime(tag(xml, "TrackDuration")),
        uri = tag(xml, "TrackURI") ?: "",
    )

    fun parseTransport(xml: String) = Transport(
        state = (tag(xml, "CurrentTransportState") ?: "").trim(),
        status = (tag(xml, "CurrentTransportStatus") ?: "").trim(),
    )

    fun parseVolume(xml: String): Int? {
        val n = tag(xml, "CurrentVolume")?.trim()?.toIntOrNull() ?: return null
        return n.coerceIn(0, 100)
    }

    fun playing(state: String) = state == "PLAYING" || state == "TRANSITIONING"

    fun check(renderer: Renderer) {
        if (renderer.av.isEmpty()) throw IllegalArgumentException("choose a DLNA renderer first")
        val avType = renderer.avType.ifEmpty { AV_DEFAULT }
        val rcType = renderer.rcType.ifEmpty { RC_DEFAULT }
        if (!AV_TYPE.matches(avType)) throw IllegalArgumentException("bad renderer service")
        if (renderer.rc.isNotEmpty() && !RC_TYPE.matches(rcType)) throw IllegalArgumentException("bad renderer service")
        Lan.assertLan(renderer.av)
        if (renderer.rc.isNotEmpty()) Lan.assertLan(renderer.rc)
    }
}
