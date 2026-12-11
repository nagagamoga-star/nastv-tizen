package au.nastv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibraryResumeTest {
    @Test
    fun parsesMoviesYearsEpisodesAndJunk() {
        val matrix = NameParser.parse("The.Matrix.1999.1080p.BluRay.x264.mkv")
        assertEquals("The Matrix", matrix.title)
        assertEquals(1999, matrix.year)
        assertFalse(matrix.junk)

        val inception = NameParser.parse("Inception (2010).mkv")
        assertEquals("Inception", inception.title)
        assertEquals(2010, inception.year)

        val dune = NameParser.parse("Dune.Part.Two.2024.WEB-DL.x265.mkv")
        assertEquals("Dune Part Two", dune.title)
        assertEquals(2024, dune.year)

        val episode = NameParser.parse("Show.Name.S01E02.1080p.WEB-DL.mkv")
        assertEquals("Show Name", episode.show)
        assertEquals(1, episode.season)
        assertEquals(2, episode.episode)

        val byX = NameParser.parse("Show Name 1x02.mkv")
        assertEquals("Show Name", byX.show)
        assertEquals(1, byX.season)
        assertEquals(2, byX.episode)

        val words = NameParser.parse("Show Name - Season 1 Episode 2.mkv")
        assertEquals("Show Name", words.show)
        assertEquals(1, words.season)
        assertEquals(2, words.episode)

        val nested = NameParser.parse("Episode 2.mkv", "Show Name/Season 1")
        assertEquals("Show Name", nested.show)
        assertEquals(1, nested.season)
        assertEquals(2, nested.episode)

        val special = NameParser.parse("Show.Name.S00E01.mkv")
        assertEquals(0, special.season)
        assertEquals(1, special.episode)

        val specials = NameParser.parse("Christmas Special.mkv", "Show Name/Specials")
        assertEquals(0, specials.season)
        assertEquals("Show Name", specials.show)
        assertEquals("Christmas Special", specials.title)

        assertTrue(NameParser.parse("clip.sample.mkv").junk)
        assertTrue(NameParser.parse("sample.mkv").junk)
        assertTrue(NameParser.isJunk("\$RECYCLE.BIN/movie.mkv"))
        assertTrue(NameParser.isJunk("@eaDir/thumb.mp4"))
        assertTrue(NameParser.isJunk(".Trash/gone.mkv"))
        assertTrue(NameParser.isJunk("System Volume Information/x.mkv"))
        assertFalse(NameParser.parse("The.Sampler.2020.mkv").junk)
    }

    @Test
    fun sidecarBeatsTheFilenameAndGroupsShows() {
        val parsed = NameParser.parse("Show.Name.S01E02.1080p.WEB-DL.mkv")
        val sided = NameParser.merge(parsed, NameParser.Meta(title = "The Pilot", season = 9, episode = 4, show = "Sidecar Show"))
        assertEquals("The Pilot", sided.title)
        assertEquals(9, sided.season)
        assertEquals(4, sided.episode)
        assertEquals("Sidecar Show", sided.show)

        val fromFolder = NameParser.merge(
            NameParser.parse("Show.Name.S01E02.mkv", "Folder Name/Season 1"),
            null,
            "Example Show",
        )
        assertEquals("Example Show", fromFolder.show)

        val grouped = NameParser.group(listOf(
            item("The.Matrix.1999.1080p.BluRay.x264.mkv", "Movies/The.Matrix.1999.1080p.BluRay.x264.mkv", "m1"),
            item("Inception (2010).mkv", "Movies/Inception (2010).mkv", "m2"),
            item("Show.Name.S01E02.mkv", "Shows/Show Name/Show.Name.S01E02.mkv", "e2"),
            item("Show Name 1x03.mkv", "Shows/Show Name/Show Name 1x03.mkv", "e3"),
            item("Episode 1.mkv", "Shows/Show Name/Season 2/Episode 1.mkv", "e4", "Shows/Show Name/Season 2"),
            item("Show.Name.S00E01.mkv", "Shows/Show Name/Specials/Show.Name.S00E01.mkv", "sp", "Shows/Show Name/Specials"),
            item("clip.sample.mkv", "clip.sample.mkv", "no"),
            item("hidden.mkv", "\$RECYCLE.BIN/hidden.mkv", "bin", "\$RECYCLE.BIN"),
        ))
        assertEquals(listOf("Inception", "The Matrix"), grouped.movies.map { it.title })
        assertEquals(listOf(2010, 1999), grouped.movies.map { it.year })
        assertEquals(1, grouped.shows.size)
        assertEquals("Show Name", grouped.shows[0].title)
        assertEquals(listOf("Specials", "Season 1", "Season 2"), grouped.shows[0].seasons.map { it.label })
        assertEquals(listOf(2, 3), grouped.shows[0].seasons[1].episodes.map { it.episode })
        assertNull(grouped.movies.firstOrNull { it.title.contains("sample") })
    }

    @Test
    fun continueWatchingOrdersInProgressAndForwardsStartAt() {
        val early = WatchProgress.note(null, "files", "Clip.mkv", "Clip", "", 20.0, 1000.0, 1)
        assertFalse(early.watched)
        assertFalse(WatchProgress.inProgress(early))
        val mid = WatchProgress.note(early, "files", "Clip.mkv", "Clip", "", 31.0, 1000.0, 2)
        assertTrue(WatchProgress.inProgress(mid))
        assertEquals("Stopped at 1:30", WatchProgress.stoppedAt(90.0))
        assertEquals("Stopped at 1:01:01", WatchProgress.stoppedAt(3661.0))
        val done = WatchProgress.note(mid, "files", "Clip.mkv", "Clip", "", 900.0, 1000.0, 3)
        assertTrue(done.watched)
        assertFalse(WatchProgress.inProgress(done))
        val edge = WatchProgress.note(mid, "files", "Clip.mkv", "Clip", "", 90.0, 100.0, 4)
        assertTrue(edge.watched)
        val unmarked = WatchProgress.mark(done, false, 5)
        assertFalse(unmarked.watched)
        assertTrue(WatchProgress.mark(unmarked, true, 6).watched)

        val older = WatchProgress.note(null, "dlna", "id-1", "Older", "http://192.168.1.10/a.mp4", 40.0, 200.0, 10)
        val newer = WatchProgress.note(null, "files", "Movies/A.mkv", "Newer", "", 50.0, 200.0, 20)
        val ordered = WatchProgress.continuing(listOf(older, edge, newer, early))
        assertEquals(listOf("Newer", "Older"), ordered.map { it.title })
        assertEquals("", newer.url)
        assertEquals("http://192.168.1.10/a.mp4", older.url)
        val round = WatchProgress.decode(WatchProgress.encode(listOf(newer, older)))
        assertEquals(newer.title, round[0].title)
        assertEquals(older.url, round[1].url)
        assertEquals(WatchProgress.key("files", "Movies/A.mkv"), WatchProgress.key("files", "Movies/A.mkv"))
        assertTrue(WatchProgress.key("files", "Movies/A.mkv") != WatchProgress.key("files", "Movies/B.mkv"))

        val cmd = FilesRemote.command("tok", "tv", 125.0)
        assertTrue(cmd.contains("\"startAt\":125"))
        assertTrue(cmd.contains("\"start\":125"))
        assertTrue(cmd.contains("\"source\":\"files\""))
        assertFalse(cmd.contains("\"url\""))
        assertFalse(cmd.contains("http://"))
        try {
            FilesRemote.command("http://192.168.1.10/clip.mp4", "dlna", 4.0)
            error("a phone-supplied url is not a Files id")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("invalid playback request"))
        }
    }

    @Test
    fun castNoticeDescribesTheSessionAndItsActions() {
        val state = CastNotice.State("The Pilot", "Living Room TV", playing = true)
        val model = CastNotice.model(state)
        assertEquals("The Pilot", model.title)
        assertEquals("Living Room TV", model.text)
        assertEquals("Pause", model.playPause)
        assertTrue(model.ongoing)
        assertEquals("Play", CastNotice.model(state.copy(playing = false)).playPause)
        assertTrue(CastNotice.active(state))
        assertFalse(CastNotice.active(CastNotice.State("", "Living Room TV", false)))

        val toggle = CastNotice.onAction(CastNotice.ACTION_PLAY_PAUSE, state)
        assertEquals(CastNotice.Effect.BroadcastPlayPause, toggle.effect)
        assertEquals(state, toggle.state)
        val stop = CastNotice.onAction(CastNotice.ACTION_STOP, state)
        assertEquals(CastNotice.Effect.BroadcastStop, stop.effect)
        assertEquals(state, stop.state)
        val dismiss = CastNotice.onAction(CastNotice.ACTION_DISMISS, state)
        assertEquals(CastNotice.Effect.Dismiss, dismiss.effect)
        assertNull(dismiss.state)
        val show = CastNotice.onAction(CastNotice.ACTION_SHOW, state)
        assertEquals(CastNotice.Effect.Show, show.effect)
        assertEquals(CastNotice.Effect.Ignore, CastNotice.onAction("other", state).effect)

        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .firstOrNull { it.isFile }?.readText() ?: error("manifest not found")
        for (permission in CastNotice.PERMISSIONS) assertTrue(manifest.contains(permission))
        assertTrue(manifest.contains("CastSessionService"))
        assertTrue(manifest.contains("foregroundServiceType=\"mediaPlayback\""))
        assertEquals("mediaPlayback", CastNotice.FOREGROUND_TYPE)
        assertFalse(manifest.contains("WAKE_LOCK"))
        assertFalse(manifest.contains("WIFI_MODE"))
    }

    private fun item(name: String, path: String, id: String, dir: String = ""): NameParser.Item {
        val folder = if (dir.isNotEmpty()) dir else path.substringBeforeLast('/', "")
        return NameParser.Item(name, path, id, NameParser.parse(name, folder))
    }
}
