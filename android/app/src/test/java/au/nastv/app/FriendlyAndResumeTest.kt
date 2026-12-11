package au.nastv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FriendlyAndResumeTest {
    private fun entry(pos: Double, dur: Double, watched: Boolean) = WatchProgress.Entry(
        key = "files:abc",
        positionSec = pos,
        durationSec = dur,
        updatedAt = 1L,
        watched = watched,
        title = "Film",
        source = "files",
        ref = "Movies/Film.mkv",
    )

    @Test
    fun browseErrorsNeverShowExceptionNames() {
        val timeout = Friendly.browseError(java.net.SocketTimeoutException("Read timed out"))
        assertTrue(timeout.contains("too long"))
        assertFalse(timeout.contains("Exception"))

        val refused = Friendly.browseError(java.net.ConnectException("Connection refused"))
        assertTrue(refused.contains("reach the NAS"))

        val wrapped = Friendly.browseError(RuntimeException("x", java.net.UnknownHostException("nas")))
        assertTrue(wrapped.contains("reach the NAS"))

        val io = Friendly.browseError(java.io.IOException("HTTP 500"))
        assertFalse(io.contains("500"))
        assertTrue(io.startsWith("Couldn't open that folder"))

        assertEquals("Couldn't open that folder.", Friendly.browseError(null))
    }

    @Test
    fun ownMessagesPassThrough() {
        assertEquals("Not a media server.", Friendly.browseError(IllegalStateException("Not a media server.")))
    }

    @Test
    fun playbackErrorsAreReadable() {
        assertTrue(Friendly.playbackError("ERROR_CODE_DECODING_FAILED").contains("format"))
        assertTrue(Friendly.playbackError("ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED").contains("format"))
        assertTrue(Friendly.playbackError("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED").contains("reach"))
        assertTrue(Friendly.playbackError("ERROR_CODE_IO_FILE_NOT_FOUND").contains("isn't there"))
        assertEquals("Couldn't play that file.", Friendly.playbackError("ERROR_CODE_SOMETHING_NEW"))
        for (code in listOf("ERROR_CODE_DECODING_FAILED", "ERROR_CODE_IO_BAD_HTTP_STATUS", "ERROR_CODE_X")) {
            assertFalse(Friendly.playbackError(code).contains("ERROR_CODE"))
        }
    }

    @Test
    fun onlyPartWatchedVideosAskBeforePlaying() {
        assertFalse(WatchProgress.askBeforePlaying(null))
        assertFalse(WatchProgress.askBeforePlaying(entry(10.0, 7200.0, false)))
        assertTrue(WatchProgress.askBeforePlaying(entry(1200.0, 7200.0, false)))
        assertFalse(WatchProgress.askBeforePlaying(entry(7000.0, 7200.0, false)))
        assertFalse(WatchProgress.askBeforePlaying(entry(1200.0, 7200.0, true)))
    }

    @Test
    fun plainStartRules() {
        assertEquals(5.0, WatchProgress.plainStart(null, 5.0), 0.0)
        assertEquals(0.0, WatchProgress.plainStart(entry(7100.0, 7200.0, true), 99.0), 0.0)
        assertEquals(12.0, WatchProgress.plainStart(entry(12.0, 7200.0, false), 99.0), 0.0)
    }

    @Test
    fun restartClearsWatchedSoItCanContinueAgain() {
        val done = entry(7100.0, 7200.0, true)
        val again = WatchProgress.restart(done, 50L)
        assertFalse(again.watched)
        assertEquals(0.0, again.positionSec, 0.0)
        assertEquals(50L, again.updatedAt)
        val later = WatchProgress.note(again, "files", "Movies/Film.mkv", "Film", "", 600.0, 7200.0, 60L)
        assertTrue(WatchProgress.inProgress(later))
    }
}
