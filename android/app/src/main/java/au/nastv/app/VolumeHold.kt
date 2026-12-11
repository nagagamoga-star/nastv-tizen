package au.nastv.app

/** After the slider is released, ignore renderer polls so they cannot snap the value back. */
object VolumeHold {
    const val MS = 6_000L

    fun until(now: Long): Long = now + MS

    fun showPolled(now: Long, holdUntil: Long, dragging: Boolean): Boolean {
        return now >= holdUntil && !dragging
    }
}
