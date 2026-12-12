package au.nastv.app

internal object Format {
    fun time(seconds: Double): String {
        var s = kotlin.math.floor(seconds.coerceAtLeast(0.0)).toInt()
        val h = s / 3600
        s %= 3600
        val m = s / 60
        val x = s % 60
        val sec = if (x < 10) "0$x" else "$x"
        val min = if (h > 0 && m < 10) "0$m" else "$m"
        return if (h > 0) "$h:$min:$sec" else "$m:$sec"
    }

    fun size(b: Long): String = when {
        b <= 0 -> ""
        b >= 1_000_000_000 -> String.format("%.1f GB", b / 1e9)
        b >= 10_000_000 -> "${b / 1_000_000} MB"
        b >= 1_000_000 -> String.format("%.1f MB", b / 1e6)
        b >= 1_000 -> "${b / 1_000} KB"
        else -> "$b B"
    }

    fun joinRel(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

    fun fileMeta(it: FileItem): String {
        val bits = ArrayList<String>()
        val info = it.info
        if (info?.season != null && info.episode != null) bits.add("S%02dE%02d".format(info.season, info.episode))
        if (it.subs.isNotEmpty()) bits.add("Subtitles: " + it.subs.joinToString(", "))
        val size = size(it.size)
        if (it.type != "dir" && size.isNotEmpty()) bits.add(size)
        return bits.joinToString("  ")
    }

    fun fileBlurb(it: FileItem): String {
        val bits = ArrayList<String>()
        bits.add(it.name)
        it.info?.title?.takeIf { t -> t.isNotBlank() }?.let { bits.add(it) }
        val info = it.info
        if (info?.season != null && info.episode != null) bits.add("S%02dE%02d".format(info.season, info.episode))
        if (it.subs.isNotEmpty()) bits.add("Subtitles: " + it.subs.joinToString(", "))
        info?.plot?.takeIf { p -> p.isNotBlank() }?.let { bits.add(it) }
        return bits.joinToString(" — ")
    }

    fun phoneMeta(item: LocalItem): String {
        val bits = ArrayList<String>()
        size(item.size).takeIf { it.isNotEmpty() }?.let { bits.add(it) }
        if (item.durationMs > 0) bits.add(time(item.durationMs / 1000.0))
        if (item.folder.isNotEmpty() && item.folder != "Internal storage") bits.add(item.folder)
        return bits.joinToString(" · ")
    }
}
