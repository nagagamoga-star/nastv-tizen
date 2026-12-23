package au.nastv.app

/** Which remote controls the selected screen can actually honour. */
internal data class RemoteCaps(
    val seek: Boolean,
    val volume: Boolean,
    val mute: Boolean,
    val speed: Boolean,
    val audioTrack: Boolean,
) {
    companion object {
        val NONE = RemoteCaps(seek = false, volume = false, mute = false, speed = false, audioTrack = false)

        /**
         * Speed and audio track are only possible on this phone's own player. A DLNA renderer has
         * volume and mute only when it exposes RenderingControl. The NasTV TV page takes seek and
         * volume commands but nothing else.
         */
        fun forOutput(kind: String, castActive: Boolean, hasRenderingControl: Boolean): RemoteCaps = when (kind) {
            "phone" -> if (castActive) {
                RemoteCaps(seek = true, volume = true, mute = true, speed = false, audioTrack = false)
            } else {
                RemoteCaps(seek = true, volume = true, mute = true, speed = true, audioTrack = true)
            }
            "dlna" -> RemoteCaps(
                seek = true, volume = hasRenderingControl, mute = hasRenderingControl,
                speed = false, audioTrack = false,
            )
            "tv" -> RemoteCaps(seek = true, volume = true, mute = true, speed = false, audioTrack = false)
            else -> NONE
        }
    }
}

/** Previous and next item within the folder the phone is showing. */
internal object PlaylistNav {
    /** The (source, id) pair PlayerBarController stores in PlayingRef for this row, or null for folders. */
    fun refOf(row: Row): Pair<String, String>? = when (row) {
        is Row.Dlna -> if (row.entry.isDir) null else "dlna" to row.entry.id.ifBlank { row.entry.url }
        is Row.File -> "files" to Format.joinRel(row.dir, row.item.name)
        is Row.Dir -> null
    }

    /** The playable row [step] places from the one playing, or null at either end or when it is not listed. */
    fun neighbour(rows: List<Row>, source: String, id: String, step: Int): Row? {
        val playable = ArrayList<Row>()
        var at = -1
        for (row in rows) {
            val ref = refOf(row) ?: continue
            if (at < 0 && ref.first == source && ref.second == id) at = playable.size
            playable.add(row)
        }
        return if (at < 0) null else playable.getOrNull(at + step)
    }
}

internal object SpeedSteps {
    val STEPS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

    fun next(current: Float): Float {
        val at = STEPS.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
        return STEPS[(at + 1) % STEPS.size].takeIf { at >= 0 } ?: 1f
    }

    fun label(speed: Float): String = (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "x"
}

/** Mute is volume 0 plus a remembered level, so it works on every route that has volume. */
internal object MuteToggle {
    data class Result(val level: Int, val saved: Int?)

    fun toggle(current: Int?, saved: Int?): Result {
        val now = current ?: 50
        return if (now > 0) Result(0, now) else Result(saved?.takeIf { it > 0 } ?: 50, null)
    }
}

internal object TrackLabel {
    fun of(language: String?, label: String?, channels: Int, index: Int): String {
        val name = label?.takeIf { it.isNotBlank() }
            ?: language?.takeIf { it.isNotBlank() && it != "und" }?.let { java.util.Locale(it).displayLanguage.ifBlank { it } }
            ?: "Track ${index + 1}"
        val layout = when (channels) {
            1 -> " (mono)"
            2 -> " (stereo)"
            6 -> " (5.1)"
            8 -> " (7.1)"
            else -> ""
        }
        return name + layout
    }
}
