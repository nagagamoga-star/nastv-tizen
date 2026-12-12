package au.nastv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class ModernBrowseTest {

    @Test
    fun bufferedHeadStopsAtTheBlankLine() {
        val raw = "GET /m/abc HTTP/1.1\r\nRange: bytes=0-1\r\n\r\nBODY-NOT-A-HEADER"
        val stream = ChunkStream(raw.toByteArray(Charsets.ISO_8859_1))
        val head = HttpHead.read(stream)
        assertEquals("GET /m/abc HTTP/1.1\r\nRange: bytes=0-1\r\n\r\n", head)
        assertEquals(0, stream.singleByteReads)
        assertTrue(stream.bulkReads > 0)
        assertNull(HttpHead.read(ByteArrayInputStream("GET /no-end".toByteArray())))
    }

    @Test
    fun filesIdNeverResolvesToLocalHttp() {
        val phoneToken = LocalHttp.token("secret", "local:v:1")
        val phones = mapOf(phoneToken to Origin.Phone("local:v:1"))
        val filesId = "share-file-42"
        assertTrue(OriginGate.classify(phoneToken, phones) is Origin.Phone)
        assertTrue(OriginGate.classify(filesId, phones) is Origin.Files)
        assertTrue(OriginGate.classify(filesId, mapOf(filesId to Origin.Phone(filesId))) is Origin.Files)
        assertNull(OriginGate.serve(Origin.Files(filesId)) { bytes("nope") })
        assertNull(OriginGate.serve(Origin.Phone(filesId)) { bytes("nope") })
        assertNotNull(OriginGate.serve(Origin.Phone("local:v:1")) { bytes("ok") })
        assertFalse(OriginGate.thisPhoneEnabled("files"))
        assertTrue(OriginGate.thisPhoneEnabled("dlna"))
        assertTrue(OriginGate.phoneChoiceDisabled("files"))
        assertTrue(OriginGate.phoneChoiceDisabled("movies"))
        assertTrue(OriginGate.phoneChoiceDisabled("shows"))
        assertFalse(OriginGate.phoneChoiceDisabled("phone"))
        assertFalse(OriginGate.phoneChoiceDisabled("dlna"))
    }

    @Test
    fun localHttpRefusesAFilesOrigin() {
        val body = bytes("nope")
        val http = LocalHttp(
            origins = { Origin.Files(it) },
            openPhone = { body },
        )
        http.start()
        try {
            val c = URL("http://127.0.0.1:${http.port}/m/share-file-42").openConnection() as HttpURLConnection
            assertEquals(404, c.responseCode)
        } finally {
            http.stop()
        }
    }

    @Test
    fun helloBeatsASlowSsdpAndSkipsTheSweep() {
        var sweeps = 0
        val found = DiscoveryRace.race(
            hello = { "http://192.168.1.10:8080" },
            ssdp = { stop ->
                val until = System.currentTimeMillis() + 2000
                while (!stop() && System.currentTimeMillis() < until) Thread.sleep(20)
                emptyList()
            },
            sweep = { sweeps++; listOf("http://10.0.0.9:8080") },
        )
        assertEquals(listOf("http://192.168.1.10:8080"), found)
        assertEquals(0, sweeps)
    }

    @Test
    fun ssdpWinsWhenItAnswersBeforeHello() {
        val start = System.currentTimeMillis()
        val found = DiscoveryRace.race(
            hello = {
                Thread.sleep(800)
                "http://10.0.0.8:8080"
            },
            ssdp = { listOf("http://192.168.1.10:8080") },
            sweep = { emptyList() },
        )
        assertEquals(listOf("http://192.168.1.10:8080"), found)
        assertTrue(System.currentTimeMillis() - start < 500)
    }

    @Test
    fun sweepRunsOnlyAfterSsdpIsEmpty() {
        var sweeps = 0
        val found = DiscoveryRace.race(
            hello = { null },
            ssdp = { emptyList() },
            sweep = { sweeps++; listOf("http://10.0.0.4:8080") },
        )
        assertEquals(1, sweeps)
        assertEquals(listOf("http://10.0.0.4:8080"), found)
        assertTrue(DiscoveryPolicy.sweepAfterEmptySsdp(0))
        assertFalse(DiscoveryPolicy.sweepAfterEmptySsdp(2))
        assertFalse(DiscoveryPolicy.holdMulticast(false))
        assertTrue(DiscoveryPolicy.holdMulticast(true))
    }

    @Test(timeout = 4000)
    fun sweepStopsOnTheFirstHit() {
        val found = DiscoveryRace.firstHit((1..40).map { "http://10.0.0.$it:8080" }, threads = 8) { base ->
            if (base.endsWith(".3:8080")) {
                true
            } else {
                try {
                    Thread.sleep(8000)
                } catch (_: InterruptedException) {
                    // cancelled because another host already answered
                }
                false
            }
        }
        assertEquals(listOf("http://10.0.0.3:8080"), found)
    }

    @Test
    fun discoveryCacheRoundTrips() {
        val snap = DiscoverySnapshot(
            "http://192.168.1.10:8080",
            listOf(
                Renderer(
                    "Living Room TV",
                    "192.168.1.10",
                    "http://192.168.1.10:8000/av",
                    "urn:schemas-upnp-org:service:AVTransport:1",
                    "http://192.168.1.10:8000/rc",
                    "urn:schemas-upnp-org:service:RenderingControl:1",
                ),
            ),
        )
        assertEquals(snap, DiscoveryCache.decode(DiscoveryCache.encode(snap)))
        val odd = DiscoverySnapshot("http://192.168.1.10:8080", listOf(
            Renderer("Room\tA", "10.0.0.2", "http://10.0.0.2/av", "t", "", ""),
        ))
        assertEquals(odd, DiscoveryCache.decode(DiscoveryCache.encode(odd)))
        assertTrue(DiscoveryCache.decode("").renderers.isEmpty())
        assertNull(DiscoveryCache.decode(null).nastv)
    }

    @Test
    fun phoneListsSortFilterAndRecent() {
        fun item(id: String, title: String, folder: String, date: Long, size: Long, dur: Long, kind: String) =
            LocalItem(id, title, folder, size, if (kind == "video") "video/mp4" else "audio/mpeg", kind, "content://x/$id", dur, date)
        val items = listOf(
            item("1", "b.mp4", "Movies", 10, 5, 1000, "video"),
            item("2", "A.mp4", "Movies", 50, 9, 2000, "video"),
            item("3", "z.mp3", "Music", 40, 1, 9000, "audio"),
        )
        assertEquals(listOf("2", "3"), LocalMedia.recent(items, LocalMedia.Kind.ALL, 2).map { it.id })
        assertEquals(LocalMedia.RECENT_LIMIT, LocalMedia.recent((1..60).map {
            item("$it", "f$it.mp4", "Movies", it.toLong(), 1, 1, "video")
        }).size)
        assertEquals(listOf("A.mp4", "b.mp4"), LocalMedia.arrange(items, LocalMedia.Sort.NAME, false, LocalMedia.Kind.VIDEO).map { it.title })
        assertEquals(listOf("z.mp3"), LocalMedia.arrange(items, LocalMedia.Sort.DURATION, true, LocalMedia.Kind.AUDIO).map { it.title })
        assertEquals(listOf("2", "3", "1"), LocalMedia.arrange(items, LocalMedia.Sort.DATE, true).map { it.id })
        assertEquals("Camera", LocalMedia.folderOf(null, "Camera"))
        assertEquals("Movies/Trips", LocalMedia.folderOf("Movies/Trips/", "Camera"))
        assertEquals("%Holiday%", LocalMedia.displayNameLike(" %_Holiday\\ "))
        assertNull(LocalMedia.displayNameLike("   "))
        val partial = LocalMedia.safely { out ->
            out.add(items[0])
            throw RuntimeException("volume unmounted")
        }
        assertEquals(1, partial.size)
        assertTrue(LocalMedia.safely { throw RuntimeException("gone") }.isEmpty())
    }

    @Test
    fun unifiedSearchStreamsPhoneThenNasThenDlna() {
        val phone = listOf(LocalItem("local:v:1", "Holiday.mp4", "Movies", 1, "video/mp4", "video", "content://h"))
        val phoneHits = UnifiedSearch.phone(phone, "holiday")
        assertEquals(listOf("Phone"), phoneHits.map { it.lane })
        val files = listOf(FileItem("Show.S01E02.Pilot.mkv", "file", "video", 10, "id1", emptyList(), null))
        assertEquals(1, UnifiedSearch.files(files, "pilot").size)
        assertTrue(UnifiedSearch.matches("the office", "The.Office.S01E02.mkv"))
        val lib = LibraryPage(
            true, "",
            listOf(LibraryMovie("Arrival", 2016, "Arrival.mkv", "Movies/Arrival.mkv", "m1")),
            emptyList(),
        )
        assertEquals(1, UnifiedSearch.library(lib, "arriv").size)
        assertTrue(UnifiedSearch.library(LibraryPage(false, "", emptyList(), emptyList()), "arriv").isEmpty())
        val dlna = UnifiedSearch.dlna(listOf(Entry(false, "d1", "Living Room Clip", "http://192.168.1.10/a")), "clip")
        assertEquals("DLNA", dlna.single().lane)
        val steps = UnifiedSearch.progressive(phoneHits, UnifiedSearch.library(lib, "arriv"), dlna)
        assertEquals(phoneHits, steps[0])
        assertEquals("Library", steps[1].last().lane)
        assertEquals("DLNA", steps[2].last().lane)
        assertEquals("Phone", steps[2].first().lane)
        val merged = UnifiedSearch.mergeNas(
            listOf(SearchHit("Library", "Arrival", "Movies/Arrival.mkv", "m1")),
            listOf(SearchHit("Files", "Arrival.mkv", "Arrival.mkv", "m1")),
        )
        assertEquals(1, merged.size)
        assertEquals("Library", merged[0].lane)
    }

    @Test
    fun searchAndObserverDebounceKeepTheLatestKick() {
        val search = SearchDebounce(250)
        val first = search.schedule(0)
        val second = search.schedule(100)
        assertFalse(search.due(first, 400))
        assertFalse(search.due(second, 349))
        assertTrue(search.due(second, 350))
        search.cancel()
        assertFalse(search.isCurrent(second))

        val burst = Coalesce(350)
        val a = burst.kick(0)
        val b = burst.kick(100)
        assertFalse(burst.due(a, 500))
        assertFalse(burst.due(b, 449))
        assertTrue(burst.due(b, 450))
        assertEquals(350L, LocalMediaRepository.DEBOUNCE_MS)
    }

    private fun bytes(text: String) = LocalSource(text.length.toLong(), "video/mp4") { text.byteInputStream() }

    /** Returns at most a few bytes per read, and counts single-byte reads. */
    private class ChunkStream(val data: ByteArray) : InputStream() {
        var pos = 0
        var singleByteReads = 0
        var bulkReads = 0
        override fun read(): Int {
            singleByteReads++
            if (pos >= data.size) return -1
            return data[pos++].toInt() and 0xff
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            bulkReads++
            if (pos >= data.size) return -1
            val n = minOf(3, len, data.size - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }
}
