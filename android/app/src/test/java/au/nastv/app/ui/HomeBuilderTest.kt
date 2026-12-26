package au.nastv.app.ui

import au.nastv.app.LibraryEpisode
import au.nastv.app.LibraryMovie
import au.nastv.app.LibraryPage
import au.nastv.app.LibrarySeason
import au.nastv.app.LibraryShow
import au.nastv.app.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBuilderTest {

    private fun entry(key: String, pos: Double, dur: Double, at: Long, watched: Boolean = false, title: String = key) =
        WatchProgress.Entry(key, pos, dur, at, watched, title, "files", key)

    private fun library(movies: Int = 2, shows: Int = 1) = LibraryPage(
        configured = true, error = "",
        movies = (1..movies).map { LibraryMovie("Movie $it", 2000 + it, "m$it.mkv", "Movies/m$it.mkv", "id$it") },
        shows = (1..shows).map {
            LibraryShow("Show $it", listOf(LibrarySeason(1, "Season 1", listOf(LibraryEpisode("E1", 1, "e1.mkv", "S/e1.mkv", "e1")))))
        },
    )

    @Test
    fun continueWatchingIsNewestFirstAndSkipsWatchedOrBarelyStarted() {
        val items = listOf(
            entry("old", 600.0, 3000.0, 100),
            entry("new", 900.0, 3000.0, 300),
            entry("done", 2900.0, 3000.0, 400, watched = true),
            entry("barely", 10.0, 3000.0, 500),
        )
        val c = HomeBuilder.build(items, null)
        assertEquals(listOf("new", "old"), c.continueWatching.map { it.id })
        assertEquals("new", c.featured!!.tile.id)
        assertEquals("Resume", c.featured!!.primary)
    }

    @Test
    fun progressFractionAndRemainingLabel() {
        val c = HomeBuilder.build(listOf(entry("a", 1800.0, 3600.0, 1)), null)
        assertEquals(0.5f, c.continueWatching[0].progress!!, 0.001f)
        assertEquals("30 min left", c.continueWatching[0].subtitle)
        assertEquals("1 h 30 min left", HomeBuilder.remaining(entry("b", 600.0, 6000.0, 1)))
        assertEquals("Resume at 10:00", HomeBuilder.remaining(entry("c", 600.0, 0.0, 1)))
    }

    @Test
    fun recentlyPlayedHoldsEverythingNotInContinue() {
        val items = listOf(entry("half", 600.0, 3000.0, 100), entry("done", 2900.0, 3000.0, 200, watched = true))
        val c = HomeBuilder.build(items, null)
        assertEquals(listOf("done"), c.recentlyPlayed.map { it.id })
        assertEquals("Watched", c.recentlyPlayed[0].subtitle)
    }

    @Test
    fun libraryFeedsMoviesAndShowsAndFeaturesAMovieWhenNothingIsHalfWatched() {
        val c = HomeBuilder.build(emptyList(), library())
        assertEquals(listOf("Movie 1", "Movie 2"), c.movies.map { it.title })
        assertEquals("2001", c.movies[0].subtitle)
        assertEquals("1 season", c.shows[0].subtitle)
        assertEquals("Play", c.featured!!.primary)
        assertEquals("Movie 1", c.featured!!.tile.title)
        assertFalse(c.isEmpty)
    }

    @Test
    fun nothingKnownIsEmptyAndHasNoFeatured() {
        val c = HomeBuilder.build(emptyList(), null)
        assertTrue(c.isEmpty)
        assertNull(c.featured)
        assertFalse(c.isDemo)
    }

    @Test
    fun rowsAreCapped() {
        val many = (1..50).map { entry("k$it", 600.0, 3000.0, it.toLong()) }
        assertEquals(HomeBuilder.ROW_LIMIT, HomeBuilder.build(many, null).continueWatching.size)
    }

    @Test
    fun demoContentIsFlaggedAsDemo() {
        val d = DemoContent.build()
        assertTrue(d.isDemo)
        assertFalse(d.isEmpty)
        assertTrue(d.continueWatching.all { it.progress != null })
    }

    @Test
    fun metricsDifferByFormFactor() {
        val phone = metricsFor(FormFactor.PHONE)
        val tv = metricsFor(FormFactor.TV)
        assertTrue(tv.edge > phone.edge)
        assertTrue(tv.posterW > phone.posterW)
        assertTrue(tv.focusScale > 1f)
        assertEquals(1f, phone.focusScale, 0f)
    }
}
