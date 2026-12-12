package au.nastv.app

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** When to hold a multicast lock, and how long a cached hello may block. */
object DiscoveryPolicy {
    const val HELLO_MS = 350

    fun holdMulticast(onWifi: Boolean): Boolean = onWifi

    /** The /24 sweep runs only after SSDP produced nothing. */
    fun sweepAfterEmptySsdp(ssdpCount: Int): Boolean = ssdpCount == 0
}

/**
 * Races a cached `/api/hello` against SSDP and returns the first valid NasTV
 * origin. The sweep function is called only when both of those come back empty.
 * [stop] passed to SSDP becomes true as soon as hello wins, so the listen loop
 * can return without sitting out a fixed timer.
 */
object DiscoveryRace {
    fun race(
        hello: () -> String?,
        ssdp: (stop: () -> Boolean) -> List<String>,
        sweep: () -> List<String>,
    ): List<String> {
        val stop = AtomicBoolean(false)
        val helloAt = AtomicLong(Long.MAX_VALUE)
        val ssdpAt = AtomicLong(Long.MAX_VALUE)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val helloF = pool.submit<String?> {
                val hit = try {
                    hello()
                } catch (_: Exception) {
                    null
                }
                helloAt.set(System.nanoTime())
                if (!hit.isNullOrBlank()) stop.set(true)
                hit
            }
            val ssdpF = pool.submit<List<String>> {
                val hits = try {
                    ssdp { stop.get() }
                } catch (_: Exception) {
                    emptyList()
                }
                ssdpAt.set(System.nanoTime())
                if (hits.isNotEmpty()) stop.set(true)
                hits
            }
            val deadline = System.currentTimeMillis() + 2200
            while (System.currentTimeMillis() < deadline) {
                val winner = winner(helloF, ssdpF, helloAt, ssdpAt)
                if (winner != null) {
                    stop.set(true)
                    helloF.cancel(true)
                    ssdpF.cancel(true)
                    return winner
                }
                if (helloF.isDone && ssdpF.isDone) break
                try {
                    Thread.sleep(15)
                } catch (_: InterruptedException) {
                    break
                }
            }
            val late = winner(helloF, ssdpF, helloAt, ssdpAt)
            if (late != null) return late
            val ssdpCount = if (ssdpF.isDone) ssdpF.get().size else 0
            if (!DiscoveryPolicy.sweepAfterEmptySsdp(ssdpCount)) return emptyList()
            return try {
                sweep()
            } catch (_: Exception) {
                emptyList()
            }
        } finally {
            stop.set(true)
            pool.shutdownNow()
        }
    }

    private fun winner(
        helloF: Future<String?>,
        ssdpF: Future<List<String>>,
        helloAt: AtomicLong,
        ssdpAt: AtomicLong,
    ): List<String>? {
        val helloReady = helloF.isDone
        val ssdpReady = ssdpF.isDone
        val helloHit = if (helloReady) runCatching { helloF.get() }.getOrNull() else null
        val ssdpHits = if (ssdpReady) runCatching { ssdpF.get() }.getOrDefault(emptyList()) else emptyList()
        val helloOk = !helloHit.isNullOrBlank()
        val ssdpOk = ssdpHits.isNotEmpty()
        if (!helloOk && !ssdpOk) return null
        if (helloOk && ssdpOk) {
            return if (helloAt.get() <= ssdpAt.get()) listOf(helloHit!!) else ssdpHits
        }
        if (helloOk && (ssdpReady || helloAt.get() < ssdpAt.get())) return listOf(helloHit!!)
        if (ssdpOk && (helloReady || ssdpAt.get() < helloAt.get())) return ssdpHits
        return null
    }

    /**
     * Probe [targets] until one answers, then stop the pool. Later addresses are
     * not waited on. The first confirmed origin is the only result.
     */
    fun firstHit(targets: List<String>, threads: Int = 48, probe: (String) -> Boolean): List<String> {
        if (targets.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(threads.coerceAtMost(targets.size).coerceAtLeast(1))
        val hit = java.util.concurrent.atomic.AtomicReference<String?>(null)
        try {
            val futures = targets.map { base ->
                pool.submit {
                    if (hit.get() != null || Thread.currentThread().isInterrupted) return@submit
                    val ok = try {
                        probe(base)
                    } catch (_: Exception) {
                        false
                    }
                    if (ok) hit.compareAndSet(null, base)
                }
            }
            val deadline = System.currentTimeMillis() + 8000
            while (hit.get() == null && System.currentTimeMillis() < deadline) {
                if (futures.all { it.isDone }) break
                try {
                    Thread.sleep(20)
                } catch (_: InterruptedException) {
                    break
                }
            }
        } finally {
            pool.shutdownNow()
        }
        return listOfNotNull(hit.get())
    }
}
