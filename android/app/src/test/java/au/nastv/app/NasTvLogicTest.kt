package au.nastv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NasTvLogicTest {

    @Test
    fun ssdpSearchesForServersAndRenderers() {
        val renderer = UpnpXml.ssdpSearchMessage(UpnpXml.MEDIA_RENDERER)
        val server = UpnpXml.ssdpSearchMessage(UpnpXml.MEDIA_SERVER)
        assertTrue(renderer.contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1"))
        assertTrue(server.contains("ST: urn:schemas-upnp-org:device:MediaServer:1"))
        assertFalse(server.contains("MediaRenderer"))
    }

    @Test
    fun parsesRendererControlUrlsAgainstUrlBase() {
        val xml = """
            <?xml version="1.0"?>
            <root>
              <URLBase>http://192.168.1.10:9/</URLBase>
              <device>
                <friendlyName>Living Room TV</friendlyName>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/AVTransport1</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>control/RenderingControl1</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
                    <controlURL>/ctl/CD</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        val parsed = UpnpXml.parseDescription(xml, "http://192.168.1.10:9/dev0/desc.xml")
        val renderer = parsed.renderer ?: error("renderer")
        assertEquals("Living Room TV", renderer.name)
        assertEquals("192.168.1.10", renderer.host)
        assertEquals("http://192.168.1.10:9/upnp/control/AVTransport1", renderer.av)
        assertEquals("http://192.168.1.10:9/control/RenderingControl1", renderer.rc)
        assertEquals("urn:schemas-upnp-org:service:AVTransport:1", renderer.avType)
        assertEquals("urn:schemas-upnp-org:service:RenderingControl:1", renderer.rcType)
        assertEquals("http://192.168.1.10:9/ctl/CD", parsed.server?.ctl)
    }

    @Test
    fun mediaServerWithoutAvTransportIsNotARenderer() {
        val xml = "<root><device><friendlyName>Home NAS</friendlyName><serviceList>" +
            "<service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>" +
            "<controlURL>/ctl</controlURL></service></serviceList></device></root>"
        val parsed = UpnpXml.parseDescription(xml, "http://10.1.2.3:8200/desc.xml")
        assertNull(parsed.renderer)
        assertEquals("Home NAS", parsed.server?.name)
        assertEquals("http://10.1.2.3:8200/ctl", parsed.server?.ctl)
    }

    @Test
    fun rendererMayOmitVolumeControl() {
        val xml = "<root><URLBase>http://10.1.2.3:7676/</URLBase><device><friendlyName>Living Room TV</friendlyName>" +
            "<serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>" +
            "<controlURL>/av</controlURL></service></serviceList></device></root>"
        val renderer = UpnpXml.parseDescription(xml, "http://10.1.2.3:7676/desc.xml").renderer ?: error("renderer")
        assertEquals("http://10.1.2.3:7676/av", renderer.av)
        assertEquals("", renderer.rc)
    }

    @Test
    fun publicControlUrlIsRefused() {
        val xml = "<root><device><serviceList><service>" +
            "<serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>" +
            "<controlURL>http://8.8.8.8/av</controlURL></service></serviceList></device></root>"
        try {
            UpnpXml.parseDescription(xml, "http://192.168.1.10/desc.xml")
            error("public control url should be refused")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("private"))
        }
    }

    @Test
    fun didlLiteEscapesTitleAndSetsProtocolInfo() {
        val xml = RendererProtocol.didlLite(RendererProtocol.Item(
            url = "http://192.168.1.10:8080/api/media/abc",
            title = "A & B <show>",
            mime = "video/mp4",
            captionUrl = "http://192.168.1.10:8080/api/media/abc/caption.srt",
            kind = "video",
        ))
        assertTrue(xml.contains("A &amp; B &lt;show&gt;"))
        assertFalse(xml.contains("A & B"))
        assertTrue(xml.contains("sec:CaptionInfoEx sec:type=\"srt\""))
        assertTrue(xml.contains("DLNA.ORG_OP=01"))
        assertTrue(RendererProtocol.protocolInfo("video/mp4", "video").startsWith("http-get:*:video/mp4:"))
        assertTrue(RendererProtocol.protocolInfo("not a mime", "audio").contains("audio/mpeg"))
        assertEquals("00:01:30", RendererProtocol.formatRelTime(90.0))
        assertEquals("01:01:01", RendererProtocol.formatRelTime(3661.0))
        assertEquals(600.0, RendererProtocol.parseRelTime("00:10:00"), 0.0)
        assertEquals(0.0, RendererProtocol.parseRelTime("NOT_IMPLEMENTED"), 0.0)

        val body = RendererProtocol.seekBody(RendererProtocol.AV_DEFAULT, 90.0)
        assertTrue(body.contains("<Unit>REL_TIME</Unit>"))
        assertTrue(body.contains("<Target>00:01:30</Target>"))
        val meta = RendererProtocol.setUriBody(RendererProtocol.AV_DEFAULT, RendererProtocol.Item(
            url = "http://192.168.1.10:8080/clip.mp4",
            title = "Clip",
            mime = "video/mp4",
        ))
        assertTrue(meta.contains("SetAVTransportURI"))
        assertTrue(meta.contains("DLNA.ORG_OP=01"))
    }

    @Test
    fun parsesRendererPositionTransportAndVolume() {
        val pos = RendererProtocol.parsePosition(
            "<s:Body><RelTime>0:01:02</RelTime><TrackDuration>0:10:00</TrackDuration>" +
                "<TrackURI>http://192.168.1.10/clip.mp4</TrackURI></s:Body>",
        )
        assertEquals(62.0, pos.pos, 0.0)
        assertEquals(600.0, pos.dur, 0.0)
        val tr = RendererProtocol.parseTransport(
            "<CurrentTransportState>PAUSED_PLAYBACK</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus>",
        )
        assertEquals("PAUSED_PLAYBACK", tr.state)
        assertFalse(RendererProtocol.playing(tr.state))
        assertTrue(RendererProtocol.playing("PLAYING"))
        assertEquals(18, RendererProtocol.parseVolume("<CurrentVolume>18</CurrentVolume>"))
    }

    @Test
    fun lanGuardAllowsOnlyPrivateIpv4() {
        assertEquals("192.168.1.10", Lan.assertLan("http://192.168.1.10:8080/tv").host)
        assertEquals("10.1.2.3", Lan.assertLan("http://10.1.2.3/").host)
        assertEquals("172.16.5.5", Lan.assertLan("http://172.16.5.5/").host)
        assertEquals("172.31.255.255", Lan.assertLan("http://172.31.255.255/").host)
        assertEquals("169.254.1.1", Lan.assertLan("http://169.254.1.1/").host)
        assertEquals("http://192.168.1.10:8080", Lan.origin("http://192.168.1.10:8080/tv"))
        assertRejected("http://8.8.8.8/x")
        assertRejected("http://11.0.0.1/")
        assertRejected("http://172.15.5.5/")
        assertRejected("http://172.32.5.5/")
        assertRejected("http://192.169.1.10/")
        assertRejected("http://127.0.0.1:8080/")
        assertRejected("http://example.com/")
        assertRejected("https://192.168.1.10/")
        assertRejected("http://user:pass@192.168.1.10/")
    }

    @Test
    fun filesNeverPlayOnThePhone() {
        assertFalse(FilesRemote.playsOnPhone("files"))
        assertTrue(FilesRemote.playsOnPhone("dlna"))
        assertNull(FilesRemote.localPlaybackUrl("files", "http://192.168.1.10/clip.mp4"))
        assertEquals(
            "http://192.168.1.10/clip.mp4",
            FilesRemote.localPlaybackUrl("dlna", "http://192.168.1.10/clip.mp4"),
        )
        val cmd = FilesRemote.command("tok", "tv", 4.0)
        assertTrue(cmd.contains("\"cmd\":\"load\""))
        assertTrue(cmd.contains("\"source\":\"files\""))
        assertTrue(cmd.contains("\"id\":\"tok\""))
        assertTrue(cmd.contains("\"target\":\"tv\""))
        assertTrue(cmd.contains("\"start\":4"))
        assertFalse(cmd.contains("\"url\""))
        assertEquals("dlna", jsonTarget(FilesRemote.command("tok", "dlna", 0.0)))
        assertRejectedFiles("phone")
        assertRejectedFiles("local")
        assertRejectedFiles("http://192.168.1.10/av")
    }

    @Test
    fun ranksActiveThenFrequentThenRecentAcross32Picks() {
        val items = listOf("tv", "dlna:a", "phone", "dlna:b")
        assertEquals(listOf("tv", "dlna:a", "phone", "dlna:b"), Rank.rankOutputs(items, emptyList(), "tv") { it })
        val ranked = Rank.rankOutputs(items, listOf("dlna:a", "dlna:a", "dlna:a", "phone", "dlna:b"), "dlna:b") { it }
        assertEquals("dlna:b", ranked[0])
        assertEquals("dlna:a", ranked[1])
        val tie = Rank.rankOutputs(items, listOf("dlna:a", "phone"), "tv") { it }
        assertEquals(listOf("tv", "phone", "dlna:a", "dlna:b"), tie)
        var hist = emptyList<String>()
        for (n in 0 until 40) hist = Rank.remember(hist, if (n % 2 == 1) "tv" else "phone")
        assertEquals(Rank.HISTORY, hist.size)
        assertEquals(32, hist.size)
        assertEquals("tv", hist.last())
        assertEquals(16, hist.count { it == "tv" })
    }

    @Test
    fun dedupesRenderersFromThePhoneAndTheServer() {
        val local = Renderer(
            name = "Living Room TV", host = "10.1.2.3",
            av = "http://10.1.2.3:9/av", avType = "urn:schemas-upnp-org:service:AVTransport:1",
        )
        val remote = local.copy(
            rc = "http://10.1.2.3:9/rc",
            rcType = "urn:schemas-upnp-org:service:RenderingControl:1",
        )
        val extra = Renderer(
            name = "Guest room", host = "10.1.2.4",
            av = "http://10.1.2.4:9/av", avType = "urn:schemas-upnp-org:service:AVTransport:1",
            rc = "http://10.1.2.4:9/rc", rcType = "urn:schemas-upnp-org:service:RenderingControl:1",
        )
        val merged = Renderers.dedupe(listOf(local), listOf(remote, extra))
        assertEquals(2, merged.size)
        assertEquals("http://10.1.2.3:9/rc", merged[0].rc)
        assertEquals("Living Room TV", merged[0].name)
        assertEquals("Guest room", merged[1].name)
    }

    @Test
    fun volumeHoldIgnoresStalePollsForSixSeconds() {
        val now = 1_000L
        val until = VolumeHold.until(now)
        assertEquals(now + 6_000L, until)
        assertFalse(VolumeHold.showPolled(now + 5_999L, until, dragging = false))
        assertTrue(VolumeHold.showPolled(until, until, dragging = false))
        assertFalse(VolumeHold.showPolled(until + 10, until, dragging = true))
    }

    private fun jsonTarget(json: String): String {
        val m = Regex("\"target\":\"([^\"]+)\"").find(json) ?: error(json)
        return m.groupValues[1]
    }

    private fun assertRejected(url: String) {
        try {
            Lan.assertLan(url)
            error("should reject $url")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    private fun assertRejectedFiles(target: String) {
        try {
            FilesRemote.command("tok", target, 0.0)
            error("should reject $target")
        } catch (e: IllegalArgumentException) {
            assertFalse(e.message!!.contains("http://192.168.1.10"))
        }
    }
}
