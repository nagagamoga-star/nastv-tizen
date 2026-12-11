package au.nastv.app

/**
 * Play on order: the output in use stays first, then the ones the user actually
 * picked, most often and most recently, across the last 32 explicit choices.
 * Discovery order is only the tie-break.
 */
object Rank {
    const val HISTORY = 32

    fun remember(history: List<String>?, id: String?): List<String> {
        val next = ArrayList<String>()
        if (history != null) {
            for (s in history) if (s.isNotEmpty()) next.add(s)
        }
        if (!id.isNullOrEmpty()) next.add(id)
        if (next.size > HISTORY) return next.subList(next.size - HISTORY, next.size).toList()
        return next
    }

    fun <T> rankOutputs(items: List<T>, history: List<String>?, activeId: String?, idOf: (T) -> String): List<T> {
        val freq = HashMap<String, Int>()
        val recent = HashMap<String, Int>()
        val src = history ?: emptyList()
        for (i in src.indices) {
            val id = src[i]
            if (id.isEmpty()) continue
            freq[id] = (freq[id] ?: 0) + 1
            recent[id] = i
        }
        return items.withIndex().sortedWith { a, b ->
            val aActive = idOf(a.value) == activeId
            val bActive = idOf(b.value) == activeId
            if (aActive != bActive) {
                if (aActive) -1 else 1
            } else {
                val df = (freq[idOf(b.value)] ?: 0) - (freq[idOf(a.value)] ?: 0)
                if (df != 0) df
                else {
                    val ar = recent[idOf(a.value)] ?: -1
                    val br = recent[idOf(b.value)] ?: -1
                    val dr = br - ar
                    if (dr != 0) dr else a.index - b.index
                }
            }
        }.map { it.value }
    }
}
