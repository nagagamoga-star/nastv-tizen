package au.nastv.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class LocalAndFinderTest {

    private fun bytes(n: Int) = ByteArray(n) { (it % 251).toByte() }

    private fun server(data: ByteArray): LocalHttp {
        val h = LocalHttp { token ->
            if (token == "abc") LocalSource(data.size.toLong(), "video/mp4") { off -> data.inputStream().also { it.skip(off) } } else null
        }
        h.start()
        return h
    }

    private fun open(h: LocalHttp, path: String, method: String = "GET", range: String? = null): HttpURLConnection {
        val c = URL("http://127.0.0.1:${h.port}$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    @Test
    fun rangeParsing() {
        assertNull(RangeHeader.parse(null, 100))
        assertNull(RangeHeader.parse("bytes=0-1,5-6", 100))
        assertEquals(Pair(10L, 19L), RangeHeader.parse("bytes=10-19", 100))
        assertEquals(Pair(90L, 99L), RangeHeader.parse("bytes=90-", 100))
        assertEquals(Pair(90L, 99L), RangeHeader.parse("bytes=-10", 100))
        assertEquals(Pair(0L, 99L), RangeHeader.parse("bytes=0-5000", 100))
        assertEquals(Pair(-1L, -1L), RangeHeader.parse("bytes=100-", 100))
        assertNull(RangeHeader.parse("bytes=20-10", 100))
    }

    @Test
    fun servesFullFileAndRanges() {
        val data = bytes(1000)
        val h = server(data)
        try {
            val full = open(h, "/m/abc")
            assertEquals(200, full.responseCode)
            assertEquals("bytes", full.getHeaderField("Accept-Ranges"))
            assertEquals("video/mp4", full.getHeaderField("Content-Type"))
            assertArrayEquals(data, full.inputStream.readBytes())

            val part = open(h, "/m/abc", range = "bytes=100-199")
            assertEquals(206, part.responseCode)
            assertEquals("bytes 100-199/1000", part.getHeaderField("Content-Range"))
            assertArrayEquals(data.copyOfRange(100, 200), part.inputStream.readBytes())

            val tail = open(h, "/m/abc", range = "bytes=-50")
            assertEquals(206, tail.responseCode)
            assertArrayEquals(data.copyOfRange(950, 1000), tail.inputStream.readBytes())

            assertEquals(416, open(h, "/m/abc", range = "bytes=5000-").responseCode)
        } finally {
            h.stop()
        }
    }

    @Test
    fun headHasNoBodyAndUnknownTokensAre404() {
        val h = server(bytes(500))
        try {
            val head = open(h, "/m/abc", "HEAD")
            assertEquals(200, head.responseCode)
            assertEquals("500", head.getHeaderField("Content-Length"))
            assertEquals(0, head.inputStream.readBytes().size)
            assertEquals(404, open(h, "/m/nope").responseCode)
            assertEquals(404, open(h, "/etc/passwd").responseCode)
            assertEquals(405, open(h, "/m/abc", "POST").responseCode)
        } finally {
            h.stop()
        }
    }

    @Test
    fun tokensAreStableAndSecretDependent() {
        val a = LocalHttp.token("s1", "local:v:1")
        assertEquals(a, LocalHttp.token("s1", "local:v:1"))
        assertNotEquals(a, LocalHttp.token("s2", "local:v:1"))
        assertNotEquals(a, LocalHttp.token("s1", "local:v:2"))
        assertEquals(24, a.length)
    }

    @Test
    fun foldersGroupAndSort() {
        fun item(id: String, t: String, f: String) = LocalItem(id, t, f, 1, "video/mp4", "video", "content://x/$id")
        val g = LocalMedia.group(listOf(item("1", "b.mp4", "Movies"), item("2", "A.mp4", "Movies"), item("3", "z.mp3", "dcim")))
        assertEquals(listOf("dcim", "Movies"), g.keys.toList())
        assertEquals(listOf("A.mp4", "b.mp4"), g["Movies"]!!.map { it.title })
        assertEquals("Movies/Trips", LocalMedia.folderOf("Movies/Trips/"))
        assertEquals("Internal storage", LocalMedia.folderOf(""))
        assertEquals("Internal storage", LocalMedia.folderOf(null))
    }

    @Test
    fun finderTargetsAndParsing() {
        val t = NasTvFinder.sweepTargets("192.168.1.23")
        assertEquals(253, t.size)
        assertFalse(t.contains("http://192.168.1.23:8080"))
        assertTrue(t.contains("http://192.168.1.1:8080"))
        assertTrue(NasTvFinder.sweepTargets(null).isEmpty())
        assertTrue(NasTvFinder.sweepTargets("not an ip").isEmpty())
        assertTrue(NasTvFinder.isNasTv("{\"app\":\"nastv\",\"port\":8080}"))
        assertFalse(NasTvFinder.isNasTv("{\"app\":\"other\"}"))
        assertEquals("http://192.168.1.10:8080", NasTvFinder.originFromLocation("http://192.168.1.10:8080/"))
        assertNull(NasTvFinder.originFromLocation("http://8.8.8.8:8080/"))
        assertNull(NasTvFinder.originFromLocation("http://127.0.0.1:8080/"))
    }
}
