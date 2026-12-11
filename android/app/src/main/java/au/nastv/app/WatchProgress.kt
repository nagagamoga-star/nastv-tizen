package au.nastv.app

/**
 * Continue watching, stored on the phone. The screen only receives startAt.
 * A Files item is keyed by a hash of its share-relative path. A DLNA item
 * is keyed by its id.
 */
object WatchProgress {
    const val CONTINUE_AFTER = 30.0
    const val WATCHED_RATIO = 0.9

    data class Entry(
        val key: String,
        val positionSec: Double,
        val durationSec: Double,
        val updatedAt: Long,
        val watched: Boolean,
        val title: String,
        val source: String,
        val ref: String,
        val url: String = "",
    )

    fun hash(s: String): String {
        var h = 2166136261.toInt()
        for (ch in s) {
            h = h xor ch.code
            h *= 16777619
        }
        return h.toUInt().toString(16)
    }

    fun key(source: String, id: String) = source + ":" + hash(id)

    fun note(prev: Entry?, source: String, ref: String, title: String, url: String, positionSec: Double, durationSec: Double, now: Long): Entry {
        val pos = if (positionSec.isFinite() && positionSec > 0) positionSec else 0.0
        val dur = if (durationSec.isFinite() && durationSec > 0) durationSec else 0.0
        var watched = prev?.watched == true
        if (dur > 0 && pos / dur >= WATCHED_RATIO) watched = true
        val keptUrl = if (source == "dlna") url.ifEmpty { prev?.url.orEmpty() } else ""
        return Entry(
            key = prev?.key ?: key(source, ref),
            positionSec = kotlin.math.floor(pos),
            durationSec = if (dur > 0) kotlin.math.floor(dur) else (prev?.durationSec ?: 0.0),
            updatedAt = now,
            watched = watched,
            title = title.ifEmpty { prev?.title.orEmpty() },
            source = source,
            ref = ref,
            url = keptUrl,
        )
    }

    fun inProgress(entry: Entry?): Boolean {
        if (entry == null || entry.watched) return false
        if (entry.positionSec <= CONTINUE_AFTER) return false
        if (entry.durationSec > 0 && entry.positionSec / entry.durationSec >= WATCHED_RATIO) return false
        return true
    }

    fun continuing(entries: Collection<Entry>): List<Entry> {
        return entries.filter { inProgress(it) }.sortedWith(
            compareByDescending<Entry> { it.updatedAt }.thenBy { it.title.lowercase() },
        )
    }

    fun mark(entry: Entry, watched: Boolean, now: Long): Entry = entry.copy(watched = watched, updatedAt = now)

    /** Only part-watched videos interrupt the tap with a Resume prompt. */
    fun askBeforePlaying(entry: Entry?): Boolean = inProgress(entry)

    /** Where a plain tap starts: 0 for a watched video, else the saved spot (or fallback). */
    fun plainStart(entry: Entry?, fallbackSec: Double): Double = when {
        entry == null -> fallbackSec
        entry.watched -> 0.0
        else -> entry.positionSec
    }

    /** Replaying a watched video clears the watched flag so it can show up in Continue watching again. */
    fun restart(entry: Entry, now: Long): Entry = entry.copy(watched = false, positionSec = 0.0, updatedAt = now)

    fun clock(seconds: Double): String {
        var s = kotlin.math.floor(seconds.coerceAtLeast(0.0)).toInt()
        val h = s / 3600
        s %= 3600
        val m = s / 60
        val sec = s % 60
        val pad = { n: Int -> if (n < 10) "0$n" else "$n" }
        return if (h > 0) "$h:${pad(m)}:${pad(sec)}" else "$m:${pad(sec)}"
    }

    fun stoppedAt(seconds: Double) = "Stopped at " + clock(seconds)

    fun encode(entries: Collection<Entry>): String {
        return entries.joinToString("\n") { e ->
            listOf(
                e.key,
                num(e.positionSec),
                num(e.durationSec),
                e.updatedAt.toString(),
                if (e.watched) "1" else "0",
                esc(e.title),
                e.source,
                esc(e.ref),
                esc(e.url),
            ).joinToString("\u001f")
        }
    }

    fun decode(text: String): List<Entry> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<Entry>()
        for (line in text.split('\n')) {
            if (line.isBlank()) continue
            val p = line.split('\u001f')
            if (p.size < 8) continue
            out.add(
                Entry(
                    key = p[0],
                    positionSec = p[1].toDoubleOrNull() ?: 0.0,
                    durationSec = p[2].toDoubleOrNull() ?: 0.0,
                    updatedAt = p[3].toLongOrNull() ?: 0L,
                    watched = p[4] == "1",
                    title = unesc(p[5]),
                    source = p[6],
                    ref = unesc(p[7]),
                    url = if (p.size > 8) unesc(p[8]) else "",
                ),
            )
        }
        return out
    }

    private fun num(n: Double): String {
        val whole = n.toLong()
        return if (n == whole.toDouble()) whole.toString() else n.toString()
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\u001f", " ")
    private fun unesc(s: String) = s.replace("\\n", "\n").replace("\\\\", "\\")
}
