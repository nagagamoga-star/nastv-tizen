package au.nastv.app

/** One row in the combined search list. [lane] is Phone, Files, Library, or DLNA. */
data class SearchHit(
    val lane: String,
    val title: String,
    val detail: String,
    val key: String,
)

/**
 * Client-side match across phone names, the cached share, and DLNA rows already
 * loaded. Filenames are read with [NameParser] so "pilot" finds `Show.S01E02.Pilot`.
 * Nothing is sent off the LAN.
 */
object UnifiedSearch {
    fun matches(query: String, vararg fields: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        if (fields.any { it.contains(q, ignoreCase = true) }) return true
        for (field in fields) {
            if (field.isBlank()) continue
            val meta = NameParser.parse(field)
            if (meta.junk) continue
            if (meta.title.contains(q, ignoreCase = true)) return true
            if (meta.show.contains(q, ignoreCase = true)) return true
            if (meta.episodeTitle.contains(q, ignoreCase = true)) return true
        }
        return false
    }

    fun phone(items: List<LocalItem>, query: String, limit: Int = 80): List<SearchHit> =
        items.filter { matches(query, it.title, it.folder, it.bucket) }
            .take(limit)
            .map { SearchHit("Phone", it.title, it.folder, it.id) }

    fun files(items: List<FileItem>, query: String, limit: Int = 80): List<SearchHit> =
        items.filter { item ->
            matches(query, item.name, item.info?.title.orEmpty(), item.info?.plot.orEmpty())
        }.take(limit).map { item ->
            SearchHit("Files", item.info?.title?.ifBlank { null } ?: item.name, item.name, item.id.ifBlank { item.name })
        }

    fun library(page: LibraryPage?, query: String, limit: Int = 80): List<SearchHit> {
        if (page == null || !page.configured) return emptyList()
        val out = ArrayList<SearchHit>()
        for (movie in page.movies) {
            if (out.size >= limit) break
            val year = movie.year?.toString().orEmpty()
            if (matches(query, movie.title, movie.name, movie.path, year)) {
                out.add(SearchHit("Library", movie.title.ifBlank { movie.name }, movie.path, movie.id))
            }
        }
        for (show in page.shows) {
            for (season in show.seasons) {
                for (ep in season.episodes) {
                    if (out.size >= limit) return out
                    if (matches(query, ep.title, ep.name, ep.path, show.title, season.label)) {
                        val title = ep.title.ifBlank { ep.name }.ifBlank { show.title }
                        out.add(SearchHit("Library", title, show.title, ep.id))
                    }
                }
            }
        }
        return out
    }

    fun dlna(entries: List<Entry>, query: String, limit: Int = 80): List<SearchHit> =
        entries.filter { !it.isDir && matches(query, it.title) }
            .take(limit)
            .map { SearchHit("DLNA", it.title, "", it.id.ifBlank { it.url }) }

    /** Phone first, then the share, then DLNA, so the list can grow as each lane finishes. */
    fun progressive(phone: List<SearchHit>, nas: List<SearchHit>, dlna: List<SearchHit>): List<List<SearchHit>> =
        listOf(phone, phone + nas, phone + nas + dlna)

    /** Library titles win when the same id was also seen in a folder listing. */
    fun mergeNas(libraryHits: List<SearchHit>, fileHits: List<SearchHit>): List<SearchHit> {
        val seen = HashSet<String>()
        val out = ArrayList<SearchHit>()
        for (hit in libraryHits + fileHits) {
            val key = hit.key
            if (key.isNotEmpty() && !seen.add(key)) continue
            out.add(hit)
        }
        return out
    }
}
