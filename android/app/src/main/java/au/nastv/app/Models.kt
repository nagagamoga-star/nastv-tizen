package au.nastv.app

internal data class Crumb(val key: String, val title: String)

internal class Now(
    var title: String = "",
    var pos: Double = 0.0,
    var dur: Double = 0.0,
    var paused: Boolean = true,
    var ended: Boolean = false,
    var error: String = "",
    var volume: Int? = null,
    var transport: String = "",
)

internal data class PlayingRef(
    val source: String,
    val id: String,
    val title: String,
    val url: String,
    val startAt: Double,
    val started: Long,
)

internal sealed class Row {
    abstract val title: String
    abstract val stableId: String
    abstract val badge: String

    data class Dir(
        override val title: String,
        val key: String,
        override val badge: String = "",
    ) : Row() {
        override val stableId = "dir:$key"
    }

    data class Dlna(
        val entry: Entry,
        val checked: Boolean = false,
        override val badge: String = "",
        val extra: String = "",
    ) : Row() {
        override val title = entry.title
        override val stableId = "dlna:${entry.id}:${entry.url}"
    }

    data class File(
        val item: FileItem,
        val dir: String,
        val marked: Boolean = false,
        override val badge: String = "",
    ) : Row() {
        override val title = item.info?.title?.ifBlank { null } ?: item.name
        override val stableId = "file:$dir/${item.name}:${item.id}"
    }
}

data class Output(
    val id: String,
    val kind: String,
    val name: String,
    val av: String = "",
    val rc: String = "",
    val avType: String = "",
    val rcType: String = "",
    val status: String = "",
    val disabled: Boolean = false,
    val live: Boolean = false,
    val stale: Boolean = false,
) {
    fun toRenderer() = Renderer(
        name = name.ifBlank { "DLNA renderer" },
        host = "",
        av = av,
        avType = avType,
        rc = rc,
        rcType = rcType,
    )
}
