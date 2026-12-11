package au.nastv.app

/**
 * Offline filename parser. A .nfo or .json sidecar still wins in [merge].
 * Sample clips and system folders stay out of Movies and Shows.
 */
object NameParser {
    data class Meta(
        val junk: Boolean = false,
        val title: String = "",
        val episodeTitle: String = "",
        val year: Int? = null,
        val show: String = "",
        val season: Int? = null,
        val episode: Int? = null,
        val plot: String = "",
    )

    data class Item(val name: String, val path: String, val id: String, val meta: Meta)

    data class Movie(val title: String, val year: Int?, val name: String, val path: String, val id: String)
    data class Episode(val episode: Int?, val title: String, val year: Int?, val name: String, val path: String, val id: String)
    data class Season(val season: Int, val label: String, val episodes: List<Episode>)
    data class Show(val title: String, val seasons: List<Season>)
    data class Library(val movies: List<Movie>, val shows: List<Show>)

    private val junkDirs = setOf(
        "\$recycle.bin", "@eadir", "@recycle", ".trash", ".trash-1000", ".trashes",
        "system volume information", "#recycle", "recycler", "sample", "samples",
    )
    private val skipShowDirs = setOf(
        "movies", "movie", "films", "film", "video", "videos",
        "tv", "shows", "show", "series", "tv shows", "television",
    )
    private val tags = setOf(
        "1080p", "720p", "2160p", "480p", "576p", "4320p", "4k", "8k", "uhd", "fhd", "hd", "sd",
        "x264", "x265", "h264", "h265", "hevc", "avc", "xvid", "divx", "av1", "vp9",
        "aac", "ac3", "eac3", "ddp", "dd", "dts", "dtshd", "truehd", "atmos", "flac", "mp3", "opus",
        "web", "webdl", "webrip", "bluray", "bdrip", "brrip", "dvdrip", "dvd", "hdtv", "hdrip",
        "pdtv", "sdtv", "remux", "proper", "repack", "limited", "internal", "extended", "unrated",
        "theatrical", "complete", "retail", "rerip", "hdr", "hdr10", "hdr10plus", "dv", "dolby",
        "vision", "10bit", "8bit", "multi", "dual", "subs", "subbed", "dubbed",
        "amzn", "nf", "dsnp", "hmax", "atvp", "yts", "rarbg", "etrg", "sample",
        "5.1", "7.1", "2.0",
    )

    private val sePattern = Regex("s(\\d{1,2})[.\\s_-]*e(\\d{1,3})", RegexOption.IGNORE_CASE)
    private val byXPattern = Regex("(?:^|[^A-Za-z0-9])(\\d{1,2})x(\\d{2})(?!\\d)", RegexOption.IGNORE_CASE)
    private val seasonWord = Regex("season\\s+(\\d{1,2})", RegexOption.IGNORE_CASE)
    private val episodeWord = Regex("episode\\s+(\\d{1,3})", RegexOption.IGNORE_CASE)
    private val parenYear = Regex("(?:\\(|\\[)((?:19|20)\\d{2})(?:\\)|\\])")
    private val tokenYear = Regex("(?:^|[._\\s-])((?:19|20)\\d{2})(?=$|[._\\s-])")
    private val seasonDir = Regex("^(?:season|s)\\s*(\\d{1,2})$", RegexOption.IGNORE_CASE)

    fun isJunk(rel: String): Boolean {
        val parts = segments(rel)
        if (parts.any { junkDirs.contains(it.lowercase()) }) return true
        return tokens(stem(parts.lastOrNull().orEmpty())).contains("sample")
    }

    fun parse(filename: String, dir: String = ""): Meta {
        val rel = (segments(dir) + segments(filename)).joinToString("/")
        if (isJunk(rel)) return Meta(junk = true)
        val folder = folderHint(dir)
        if (folder.junk) return Meta(junk = true)

        var work = stem(filename)
        var year: Int? = null
        val paren = parenYear.find(work)
        if (paren != null) {
            year = paren.groupValues[1].toInt()
            work = work.removeRange(paren.range)
        }

        var season: Int? = null
        var episode: Int? = null
        var showRaw = ""
        var titleRaw = ""
        val se = sePattern.find(work)
        val byX = byXPattern.find(work)
        val seasonHit = seasonWord.find(work)
        val episodeHit = episodeWord.find(work)
        var patterned = false
        if (se != null) {
            patterned = true
            season = se.groupValues[1].toInt()
            episode = se.groupValues[2].toInt()
            showRaw = work.substring(0, se.range.first)
            titleRaw = work.substring(se.range.last + 1).replace(Regex("^[.\\s_-]*e\\d{1,3}", RegexOption.IGNORE_CASE), "")
        } else if (byX != null && byX.groupValues[1].toInt() <= 50) {
            patterned = true
            season = byX.groupValues[1].toInt()
            episode = byX.groupValues[2].toInt()
            showRaw = work.substring(0, byX.range.first)
            titleRaw = work.substring(byX.range.last + 1)
        } else if (seasonHit != null || episodeHit != null) {
            patterned = true
            if (seasonHit != null) season = seasonHit.groupValues[1].toInt()
            if (episodeHit != null) episode = episodeHit.groupValues[1].toInt()
            val cuts = listOfNotNull(seasonHit?.range?.first, episodeHit?.range?.first)
            showRaw = work.substring(0, cuts.min())
            var end = 0
            if (seasonHit != null) end = maxOf(end, seasonHit.range.last + 1)
            if (episodeHit != null) end = maxOf(end, episodeHit.range.last + 1)
            titleRaw = work.substring(end)
        }

        if (season == null && folder.season != null) season = folder.season
        if (year == null) {
            val fromShow = takeTokenYear(if (showRaw.isNotEmpty()) showRaw else work)
            if (fromShow.year != null) {
                year = fromShow.year
                if (showRaw.isNotEmpty()) showRaw = fromShow.rest else work = fromShow.rest
            }
        }

        val episodeTitle = clean(titleRaw)
        var show = clean(showRaw).ifEmpty { folder.show }
        val isEpisode = season != null && (episode != null || season == 0)
        var title = ""
        if (isEpisode) {
            title = episodeTitle
            if (title.isEmpty() && !patterned) title = clean(work)
        } else if (episode == null) {
            title = clean(work)
            season = null
        }
        return Meta(
            title = title,
            episodeTitle = if (isEpisode) episodeTitle.ifEmpty { title } else "",
            year = year,
            show = if (isEpisode) show else "",
            season = if (isEpisode) season else null,
            episode = episode,
        )
    }

    fun merge(parsed: Meta, sidecar: Meta?, folderShow: String = ""): Meta {
        if (parsed.junk) return Meta(junk = true)
        val side = sidecar ?: Meta()
        val season = side.season ?: parsed.season
        val episode = side.episode ?: parsed.episode
        val year = side.year ?: parsed.year
        var show = side.show
        if (show.isEmpty() && folderShow.isNotEmpty()) show = folderShow
        if (show.isEmpty()) show = parsed.show
        val episodic = season != null && (episode != null || season == 0)
        if (!episodic) show = side.show
        var title = side.title
        if (title.isEmpty()) title = if (episodic) parsed.episodeTitle.ifEmpty { parsed.title } else parsed.title
        return Meta(
            title = title,
            episodeTitle = if (side.title.isNotEmpty() && episodic) side.title else parsed.episodeTitle,
            year = year,
            show = if (episodic) show else side.show,
            season = season,
            episode = episode,
            plot = side.plot,
        )
    }

    fun group(items: List<Item>): Library {
        val movies = ArrayList<Movie>()
        val shows = LinkedHashMap<String, MutableShow>()
        for (item in items) {
            val meta = item.meta
            if (meta.junk) continue
            val episodic = meta.show.isNotEmpty() && meta.season != null && (meta.episode != null || meta.season == 0)
            if (episodic) {
                val key = meta.show.lowercase()
                val show = shows.getOrPut(key) { MutableShow(meta.show) }
                val bucket = show.seasons.getOrPut(meta.season!!) {
                    SeasonBucket(meta.season, if (meta.season == 0) "Specials" else "Season ${meta.season}")
                }
                val epTitle = meta.title.ifEmpty { if (meta.episode != null) "Episode ${meta.episode}" else item.name }
                bucket.episodes.add(Episode(meta.episode, epTitle, meta.year, item.name, item.path, item.id))
            } else {
                movies.add(Movie(meta.title.ifEmpty { item.name }, meta.year, item.name, item.path, item.id))
            }
        }
        movies.sortBy { it.title.lowercase() }
        val showList = shows.values.map { show ->
            val seasons = show.seasons.values.sortedBy { it.season }.map { bucket ->
                val episodes = bucket.episodes.sortedWith(compareBy<Episode> { it.episode == null }.thenBy { it.episode ?: 0 }.thenBy { it.title.lowercase() })
                Season(bucket.season, bucket.label, episodes)
            }
            Show(show.title, seasons)
        }.sortedBy { it.title.lowercase() }
        return Library(movies, showList)
    }

    private class MutableShow(val title: String) {
        val seasons = LinkedHashMap<Int, SeasonBucket>()
    }
    private class SeasonBucket(val season: Int, val label: String) {
        val episodes = ArrayList<Episode>()
    }

    private data class Folder(val junk: Boolean, val season: Int?, val show: String)
    private data class YearRest(val year: Int?, val rest: String)

    private fun segments(rel: String) = rel.replace('\\', '/').split('/').filter { it.isNotEmpty() }
    private fun stem(name: String): String {
        val base = segments(name).lastOrNull().orEmpty()
        val dot = base.lastIndexOf('.')
        return if (dot > 0) base.substring(0, dot) else base
    }
    private fun tokens(stem: String) = stem.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    private fun folderHint(dir: String): Folder {
        var season: Int? = null
        val showParts = ArrayList<String>()
        for (part in segments(dir)) {
            val low = part.lowercase()
            if (junkDirs.contains(low)) return Folder(true, null, "")
            if (low == "specials" || low == "special") {
                season = 0
                continue
            }
            val named = seasonDir.matchEntire(part.trim())
            if (named != null) {
                season = named.groupValues[1].toInt()
                continue
            }
            if (skipShowDirs.contains(low)) continue
            val cleaned = clean(part)
            if (cleaned.isNotEmpty()) showParts.add(cleaned)
        }
        return Folder(false, season, showParts.joinToString(" "))
    }

    private fun takeTokenYear(text: String): YearRest {
        val m = tokenYear.find(text) ?: return YearRest(null, text)
        val year = m.groupValues[1]
        val at = m.range.first + (m.value.length - year.length)
        val rest = text.substring(0, at) + " " + text.substring(at + year.length)
        return YearRest(year.toInt(), rest)
    }

    private fun prepare(s: String): String {
        var t = s.replace(Regex("[._]+"), " ")
        val drops = listOf(
            "\\bweb[\\s-]?dl\\b", "\\bweb[\\s-]?rip\\b", "\\bblu[\\s-]?ray\\b",
            "\\bbd[\\s-]?rip\\b", "\\bbr[\\s-]?rip\\b", "\\bdvd[\\s-]?rip\\b",
            "\\bh[\\s.]?264\\b", "\\bh[\\s.]?265\\b", "\\bdts[\\s-]?hd(?:[\\s-]?ma)?\\b",
            "\\b(?:10|8)[\\s-]?bit\\b", "\\bhdr[\\s-]?10(?:[\\s-]?plus)?\\b",
            "\\b(?:ddp|dd)(?:[\\s.]?5[\\s.]1)?\\b", "\\b[257]\\.1\\b",
        )
        for (re in drops) t = t.replace(Regex(re, RegexOption.IGNORE_CASE), " ")
        return t.replace(Regex("[\\[\\]{}()]"), " ")
    }

    private fun clean(s: String): String {
        val kept = ArrayList<String>()
        for (word in prepare(s).split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val low = word.lowercase().replace(Regex("[^a-z0-9.]+"), "")
            if (low.isEmpty() || tags.contains(low) || Regex("^\\d{3,4}p$").matches(low)) continue
            val trimmed = word.trim { !it.isLetterOrDigit() }
            if (trimmed.isNotEmpty()) kept.add(trimmed)
        }
        return kept.joinToString(" ")
    }
}
