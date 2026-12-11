package au.nastv.app

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * SOAP against a MediaRenderer the phone can see on the LAN.
 * Used when no NasTV server is running. Files playback does not call this to load media.
 */
object RendererControl {
    private const val CAP = 256 * 1024

    data class Snapshot(val pos: Double, val dur: Double, val state: String, val volume: Int?)

    fun cast(renderer: Renderer, item: RendererProtocol.Item, start: Double) {
        RendererProtocol.check(renderer)
        Lan.assertLan(item.url)
        if (item.captionUrl.isNotEmpty()) Lan.assertLan(item.captionUrl)
        val av = renderer.avType.ifEmpty { RendererProtocol.AV_DEFAULT }
        try {
            soap(renderer.av, av, "Stop", RendererProtocol.stopBody(av))
        } catch (_: Exception) {
            // a renderer with nothing loaded often refuses Stop
        }
        soap(renderer.av, av, "SetAVTransportURI", RendererProtocol.setUriBody(av, item))
        soap(renderer.av, av, "Play", RendererProtocol.playBody(av))
        if (start > 1) soap(renderer.av, av, "Seek", RendererProtocol.seekBody(av, start))
    }

    fun play(renderer: Renderer) = av(renderer, "Play") { RendererProtocol.playBody(it) }
    fun pause(renderer: Renderer) = av(renderer, "Pause") { RendererProtocol.pauseBody(it) }
    fun stop(renderer: Renderer) = av(renderer, "Stop") { RendererProtocol.stopBody(it) }
    fun seek(renderer: Renderer, seconds: Double) = av(renderer, "Seek") { RendererProtocol.seekBody(it, seconds) }

    fun snapshot(renderer: Renderer, readVolume: Boolean): Snapshot {
        RendererProtocol.check(renderer)
        val av = renderer.avType.ifEmpty { RendererProtocol.AV_DEFAULT }
        val pos = RendererProtocol.parsePosition(soap(renderer.av, av, "GetPositionInfo", RendererProtocol.positionBody(av)))
        val tr = RendererProtocol.parseTransport(soap(renderer.av, av, "GetTransportInfo", RendererProtocol.transportBody(av)))
        val volume = if (readVolume && renderer.rc.isNotEmpty()) getVolume(renderer) else null
        return Snapshot(pos.pos, pos.dur, tr.state, volume)
    }

    fun getVolume(renderer: Renderer): Int? {
        RendererProtocol.check(renderer)
        if (renderer.rc.isEmpty()) throw IllegalArgumentException("renderer has no volume control")
        val rc = renderer.rcType.ifEmpty { RendererProtocol.RC_DEFAULT }
        return RendererProtocol.parseVolume(soap(renderer.rc, rc, "GetVolume", RendererProtocol.volumeGetBody(rc)))
    }

    fun setVolume(renderer: Renderer, level: Int): Int {
        RendererProtocol.check(renderer)
        if (renderer.rc.isEmpty()) throw IllegalArgumentException("renderer has no volume control")
        val n = level.coerceIn(0, 100)
        val rc = renderer.rcType.ifEmpty { RendererProtocol.RC_DEFAULT }
        soap(renderer.rc, rc, "SetVolume", RendererProtocol.volumeSetBody(rc, n))
        return n
    }

    private fun av(renderer: Renderer, action: String, body: (String) -> String) {
        RendererProtocol.check(renderer)
        val type = renderer.avType.ifEmpty { RendererProtocol.AV_DEFAULT }
        soap(renderer.av, type, action, body(type))
    }

    fun soap(controlUrl: String, serviceType: String, action: String, body: String): String {
        val endpoint = Lan.assertLan(controlUrl).toString()
        val c = URL(endpoint).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.instanceFollowRedirects = false
        c.connectTimeout = 4000
        c.readTimeout = 4000
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        c.setRequestProperty("SOAPACTION", "\"$serviceType#$action\"")
        try {
            try {
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            } catch (_: Exception) {
                throw IOException("renderer unreachable")
            }
            val code = try {
                c.responseCode
            } catch (_: Exception) {
                throw IOException("renderer unreachable")
            }
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.use { readCap(it) }.orEmpty()
            if (code !in 200..299 || Regex("<(?:\\w+:)?Fault\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                throw IOException("renderer rejected $action")
            }
            return text
        } finally {
            c.disconnect()
        }
    }

    private fun readCap(stream: java.io.InputStream): String {
        val buf = ByteArray(CAP + 1)
        var n = 0
        while (n < buf.size) {
            val r = stream.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
            if (n > CAP) throw IOException("renderer rejected the request")
        }
        return String(buf, 0, n.coerceAtMost(CAP), Charsets.UTF_8)
    }
}
