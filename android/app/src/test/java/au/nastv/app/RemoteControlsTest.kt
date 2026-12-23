package au.nastv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteControlsTest {

    private fun file(name: String, dir: String = "Shows") =
        Row.File(FileItem(name = name, type = "video", kind = "video", size = 1, id = "id-$name", subs = emptyList(), info = null), dir)

    private fun dlna(id: String, dir: Boolean = false) =
        Row.Dlna(Entry(isDir = dir, id = id, title = "t-$id", url = "http://192.168.1.10/$id.mkv"))

    @Test
    fun phoneGetsEverythingUnlessCasting() {
        val own = RemoteCaps.forOutput("phone", castActive = false, hasRenderingControl = false)
        assertTrue(own.speed && own.audioTrack && own.volume && own.mute && own.seek)
        val cast = RemoteCaps.forOutput("phone", castActive = true, hasRenderingControl = false)
        assertFalse(cast.speed)
        assertFalse(cast.audioTrack)
        assertTrue(cast.volume && cast.seek)
    }

    @Test
    fun rendererWithoutRenderingControlHasNoVolumeOrMute() {
        val bare = RemoteCaps.forOutput("dlna", castActive = false, hasRenderingControl = false)
        assertFalse(bare.volume)
        assertFalse(bare.mute)
        assertTrue(bare.seek)
        val full = RemoteCaps.forOutput("dlna", castActive = false, hasRenderingControl = true)
        assertTrue(full.volume && full.mute)
        assertFalse(full.speed || full.audioTrack)
    }

    @Test
    fun tvPageAndUnknownRoutes() {
        val tv = RemoteCaps.forOutput("tv", castActive = false, hasRenderingControl = false)
        assertTrue(tv.seek && tv.volume && tv.mute)
        assertFalse(tv.speed || tv.audioTrack)
        assertEquals(RemoteCaps.NONE, RemoteCaps.forOutput("nonsense", castActive = false, hasRenderingControl = true))
    }

    @Test
    fun neighbourWalksFilesAndSkipsFolders() {
        val rows = listOf<Row>(Row.Dir("Season 1", "s1"), file("e1.mkv"), file("e2.mkv"), Row.Dir("Extras", "x"), file("e3.mkv"))
        assertEquals("e2.mkv", (PlaylistNav.neighbour(rows, "files", "Shows/e1.mkv", 1) as Row.File).item.name)
        assertEquals("e3.mkv", (PlaylistNav.neighbour(rows, "files", "Shows/e2.mkv", 1) as Row.File).item.name)
        assertEquals("e1.mkv", (PlaylistNav.neighbour(rows, "files", "Shows/e2.mkv", -1) as Row.File).item.name)
    }

    @Test
    fun neighbourStopsAtTheEndsAndWhenNotListed() {
        val rows = listOf<Row>(file("e1.mkv"), file("e2.mkv"))
        assertNull(PlaylistNav.neighbour(rows, "files", "Shows/e1.mkv", -1))
        assertNull(PlaylistNav.neighbour(rows, "files", "Shows/e2.mkv", 1))
        assertNull(PlaylistNav.neighbour(rows, "files", "Elsewhere/other.mkv", 1))
        assertNull(PlaylistNav.neighbour(rows, "dlna", "Shows/e1.mkv", 1))
    }

    @Test
    fun neighbourWorksForDlnaRowsAndIgnoresDlnaFolders() {
        val rows = listOf<Row>(dlna("a"), dlna("folder", dir = true), dlna("b"))
        val next = PlaylistNav.neighbour(rows, "dlna", "a", 1) as Row.Dlna
        assertEquals("b", next.entry.id)
    }

    @Test
    fun dlnaRefFallsBackToUrlWhenIdIsBlank() {
        val row = Row.Dlna(Entry(isDir = false, id = "", title = "x", url = "http://192.168.1.10/x.mkv"))
        assertEquals("dlna" to "http://192.168.1.10/x.mkv", PlaylistNav.refOf(row))
    }

    @Test
    fun speedCyclesAndRecoversFromOddValues() {
        assertEquals(1.25f, SpeedSteps.next(1f), 0.001f)
        assertEquals(0.75f, SpeedSteps.next(2f), 0.001f)
        assertEquals(1f, SpeedSteps.next(1.1f), 0.001f)
        assertEquals("1x", SpeedSteps.label(1f))
        assertEquals("1.25x", SpeedSteps.label(1.25f))
    }

    @Test
    fun muteRemembersAndRestoresTheLevel() {
        val muted = MuteToggle.toggle(current = 40, saved = null)
        assertEquals(MuteToggle.Result(0, 40), muted)
        assertEquals(MuteToggle.Result(40, null), MuteToggle.toggle(current = 0, saved = muted.saved))
        assertEquals(MuteToggle.Result(50, null), MuteToggle.toggle(current = 0, saved = null))
        assertEquals(MuteToggle.Result(0, 50), MuteToggle.toggle(current = null, saved = null))
    }

    @Test
    fun trackLabelPrefersNameThenLanguageThenNumber() {
        assertEquals("Commentary (stereo)", TrackLabel.of("en", "Commentary", 2, 1))
        assertEquals("Track 3 (5.1)", TrackLabel.of("und", null, 6, 2))
        assertEquals("Track 1", TrackLabel.of(null, " ", 0, 0))
        assertTrue(TrackLabel.of("fr", null, 2, 0).endsWith("(stereo)"))
    }
}
