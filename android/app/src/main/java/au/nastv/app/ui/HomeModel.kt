package au.nastv.app.ui

import au.nastv.app.LibraryMovie
import au.nastv.app.LibraryPage
import au.nastv.app.WatchProgress

enum class Kind { MOVIE, SHOW, EPISODE }

/** One poster or wide card. [progress] is 0..1 and only set for something half watched. */
data class Tile(
    val id: String,
    val title: String,
    val subtitle: String,
    val kind: Kind,
    val progress: Float? = null,
)

data class Featured(val tile: Tile, val tag: String, val line: String, val primary: String)

data class HomeContent(
    val featured: Featured? = null,
    val continueWatching: List<Tile> = emptyList(),
    val recentlyPlayed: List<Tile> = emptyList(),
    val movies: List<Tile> = emptyList(),
    val shows: List<Tile> = emptyList(),
    val isDemo: Boolean = false,
) {
    val isEmpty get() = featured == null && continueWatching.isEmpty() && movies.isEmpty() && shows.isEmpty()
}

object HomeBuilder {
    const val ROW_LIMIT = 20

    fun remaining(entry: WatchProgress.Entry): String {
        val left = (entry.durationSec - entry.positionSec).coerceAtLeast(0.0)
        val min = kotlin.math.ceil(left / 60.0).toInt()
        return when {
            entry.durationSec <= 0 -> "Resume at " + WatchProgress.clock(entry.positionSec)
            min >= 60 -> "${min / 60} h ${min % 60} min left"
            else -> "$min min left"
        }
    }

    private fun tileOf(e: WatchProgress.Entry): Tile {
        val ratio = if (e.durationSec > 0) (e.positionSec / e.durationSec).toFloat().coerceIn(0f, 1f) else null
        return Tile(e.key, e.title.ifBlank { "Untitled" }, remaining(e), Kind.EPISODE, ratio)
    }

    private fun movieTile(m: LibraryMovie) = Tile(
        id = m.id.ifBlank { m.path }, title = m.title.ifBlank { m.name },
        subtitle = m.year?.toString().orEmpty(), kind = Kind.MOVIE,
    )

    /** Built only from what the phone already knows: saved progress and the library the NasTV server returned. */
    fun build(progress: List<WatchProgress.Entry>, library: LibraryPage?): HomeContent {
        val newestFirst = progress.sortedByDescending { it.updatedAt }
        val resumable = newestFirst.filter { WatchProgress.inProgress(it) }
        val cont = resumable.take(ROW_LIMIT).map(::tileOf)
        val resumeIds = resumable.map { it.key }.toSet()
        val played = newestFirst.filter { it.key !in resumeIds }.take(ROW_LIMIT).map {
            Tile(it.key, it.title.ifBlank { "Untitled" }, if (it.watched) "Watched" else "", Kind.EPISODE)
        }
        val movies = library?.movies.orEmpty().take(200).map(::movieTile)
        val shows = library?.shows.orEmpty().take(200).map {
            val seasons = it.seasons.size
            Tile(
                id = "show:" + it.title, title = it.title,
                subtitle = if (seasons == 1) "1 season" else "$seasons seasons", kind = Kind.SHOW,
            )
        }
        val featured = when {
            resumable.isNotEmpty() -> Featured(cont.first(), "Continue watching", remaining(resumable.first()), "Resume")
            movies.isNotEmpty() -> Featured(movies.first(), "From your library", movies.first().subtitle, "Play")
            else -> null
        }
        return HomeContent(featured, cont, played, movies, shows)
    }
}

/** Clearly labelled sample titles so the layout can be judged on an empty install. Never built unless asked for. */
object DemoContent {
    val sample: HomeContent by lazy { build() }

    private val movieNames = listOf(
        "Northern Lights" to 2019, "The Long Drive" to 2021, "Paper Tigers" to 2018, "Harbour Lights" to 2023,
        "Midnight Ferry" to 2017, "Red Desert" to 2022, "Quiet Rooms" to 2020, "Salt and Iron" to 2016,
    )
    private val showNames = listOf(
        "Station Eleven Hours" to 3, "Reef Rangers" to 2, "The Night Shift" to 5,
        "Outback Detectives" to 4, "Low Tide" to 1, "Cape Stories" to 2,
    )

    fun build(): HomeContent {
        val cont = listOf(
            Tile("d1", "Reef Rangers  S02E04", "18 min left", Kind.EPISODE, 0.72f),
            Tile("d2", "The Long Drive", "1 h 12 min left", Kind.MOVIE, 0.38f),
            Tile("d3", "Outback Detectives  S01E07", "31 min left", Kind.EPISODE, 0.55f),
            Tile("d4", "Quiet Rooms", "44 min left", Kind.MOVIE, 0.2f),
        )
        val movies = movieNames.mapIndexed { i, (t, y) -> Tile("dm$i", t, y.toString(), Kind.MOVIE) }
        val shows = showNames.mapIndexed { i, (t, s) -> Tile("ds$i", t, if (s == 1) "1 season" else "$s seasons", Kind.SHOW) }
        val played = listOf(
            Tile("dp1", "Harbour Lights", "Watched", Kind.MOVIE),
            Tile("dp2", "Low Tide  S01E03", "Watched", Kind.EPISODE),
            Tile("dp3", "Paper Tigers", "Watched", Kind.MOVIE),
        )
        return HomeContent(
            featured = Featured(cont[0], "Continue watching", "18 min left", "Resume"),
            continueWatching = cont, recentlyPlayed = played, movies = movies, shows = shows, isDemo = true,
        )
    }
}
