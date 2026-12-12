package au.nastv.app

/**
 * One search field, one in-flight query. A new keystroke cancels the previous
 * generation. The UI waits [delayMs] and then runs only if that generation is
 * still current.
 */
class SearchDebounce(val delayMs: Long = 250) {
    private var generation = 0
    private var startedAt = 0L

    fun schedule(now: Long): Int {
        generation += 1
        startedAt = now
        return generation
    }

    fun cancel() {
        generation += 1
    }

    fun isCurrent(gen: Int): Boolean = gen == generation

    fun due(gen: Int, now: Long): Boolean = gen == generation && now - startedAt >= delayMs
}
