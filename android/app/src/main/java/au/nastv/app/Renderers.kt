package au.nastv.app

/** One row per AVTransport URL. A later copy fills in a missing volume URL. */
object Renderers {
    fun dedupe(local: List<Renderer>, remote: List<Renderer>): List<Renderer> {
        val map = LinkedHashMap<String, Renderer>()
        for (r in local) if (r.av.isNotEmpty()) map[r.av] = r
        for (r in remote) {
            if (r.av.isEmpty()) continue
            val prev = map[r.av]
            map[r.av] = if (prev == null) r else richer(prev, r)
        }
        return map.values.toList()
    }

    private fun richer(first: Renderer, second: Renderer) = Renderer(
        name = first.name.ifBlank { second.name },
        host = first.host.ifBlank { second.host },
        av = first.av,
        avType = first.avType.ifBlank { second.avType },
        rc = first.rc.ifBlank { second.rc },
        rcType = first.rcType.ifBlank { second.rcType },
    )
}
