package au.nastv.app

/** Last NasTV server and DLNA renderers, so the next launch can show them at once. */
data class DiscoverySnapshot(
    val nastv: String?,
    val renderers: List<Renderer>,
)

/**
 * A tiny text codec. No JSON library, and nothing in here is a real device name:
 * callers pass whatever the phone already stored.
 */
object DiscoveryCache {
    fun encode(snapshot: DiscoverySnapshot): String {
        val sb = StringBuilder()
        sb.append("v1\n")
        sb.append("n\t").append(esc(snapshot.nastv.orEmpty())).append('\n')
        for (r in snapshot.renderers) {
            if (r.av.isEmpty()) continue
            sb.append("r")
            for (part in listOf(r.name, r.host, r.av, r.avType, r.rc, r.rcType)) {
                sb.append('\t').append(esc(part))
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun decode(raw: String?): DiscoverySnapshot {
        if (raw.isNullOrBlank()) return DiscoverySnapshot(null, emptyList())
        var nastv: String? = null
        val renderers = ArrayList<Renderer>()
        for (line in raw.split('\n')) {
            if (line.isBlank() || line == "v1") continue
            val parts = line.split('\t').map { unesc(it) }
            when (parts.firstOrNull()) {
                "n" -> nastv = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                "r" -> {
                    val av = parts.getOrNull(3).orEmpty()
                    if (av.isBlank()) continue
                    renderers.add(
                        Renderer(
                            name = parts.getOrElse(1) { "" }.ifBlank { "DLNA renderer" },
                            host = parts.getOrElse(2) { "" },
                            av = av,
                            avType = parts.getOrElse(4) { "" },
                            rc = parts.getOrElse(5) { "" },
                            rcType = parts.getOrElse(6) { "" },
                        ),
                    )
                }
            }
        }
        return DiscoverySnapshot(nastv, renderers)
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unesc(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(s[i])
                i++
            }
        }
        return sb.toString()
    }
}
