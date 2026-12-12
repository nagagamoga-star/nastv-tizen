package au.nastv.app

/**
 * Collapses a burst of identical events into one later run.
 * [kick] invalidates any earlier generation. [due] is true only for the latest
 * generation, and only after [delayMs] have passed since that kick.
 */
class Coalesce(val delayMs: Long = 350) {
    private var generation = 0
    private var startedAt = 0L

    fun kick(now: Long): Int {
        generation += 1
        startedAt = now
        return generation
    }

    fun isLatest(gen: Int): Boolean = gen == generation

    fun due(gen: Int, now: Long): Boolean = gen == generation && now - startedAt >= delayMs
}
