package au.nastv.app

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns

/** A video or audio file on this phone. [uri] is a content:// string. */
data class LocalItem(
    val id: String,
    val title: String,
    val folder: String,
    val size: Long,
    val mime: String,
    val kind: String,
    val uri: String,
    val durationMs: Long = 0,
    val dateModified: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val bucket: String = "",
)

object LocalMedia {
    const val RECENT_LIMIT = 50

    enum class Sort { NAME, DATE, SIZE, DURATION }
    enum class Kind { ALL, VIDEO, AUDIO }

    fun sortOf(key: String): Sort = when (key) {
        "date" -> Sort.DATE
        "size" -> Sort.SIZE
        "duration" -> Sort.DURATION
        else -> Sort.NAME
    }

    fun kindOf(key: String): Kind = when (key) {
        "video" -> Kind.VIDEO
        "audio" -> Kind.AUDIO
        else -> Kind.ALL
    }

    /** Folder label from MediaStore's relative path ("Movies/Trips/" becomes "Movies/Trips"). */
    fun folderOf(relative: String?, bucket: String? = null): String {
        val t = relative.orEmpty().trim().trim('/')
        if (t.isNotEmpty()) return t
        val b = bucket.orEmpty().trim()
        if (b.isNotEmpty()) return b
        return "Internal storage"
    }

    fun group(items: List<LocalItem>): Map<String, List<LocalItem>> =
        items.groupBy { it.folder }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .mapValues { (_, v) -> v.sortedBy { it.title.lowercase() } }

    fun filterKind(items: List<LocalItem>, kind: Kind): List<LocalItem> = when (kind) {
        Kind.VIDEO -> items.filter { it.kind == "video" }
        Kind.AUDIO -> items.filter { it.kind == "audio" }
        Kind.ALL -> items
    }

    fun arrange(items: List<LocalItem>, sort: Sort, desc: Boolean, kind: Kind = Kind.ALL): List<LocalItem> {
        val filtered = filterKind(items, kind)
        val cmp = when (sort) {
            Sort.DATE -> compareBy<LocalItem> { it.dateModified }.thenBy { it.title.lowercase() }
            Sort.SIZE -> compareBy<LocalItem> { it.size }.thenBy { it.title.lowercase() }
            Sort.DURATION -> compareBy<LocalItem> { it.durationMs }.thenBy { it.title.lowercase() }
            Sort.NAME -> compareBy { it.title.lowercase() }
        }
        val ordered = if (desc) filtered.sortedWith(cmp.reversed()) else filtered.sortedWith(cmp)
        return ordered
    }

    /** Newest [limit] files. Date order is descending regardless of the browse sort. */
    fun recent(items: List<LocalItem>, kind: Kind = Kind.ALL, limit: Int = RECENT_LIMIT): List<LocalItem> =
        arrange(items, Sort.DATE, desc = true, kind).take(limit)

    /**
     * LIKE pattern for MediaStore DISPLAY_NAME. `%` and `_` in the query are
     * stripped so the user cannot widen the match by accident.
     */
    fun displayNameLike(query: String): String? {
        val cleaned = query.trim().replace("%", "").replace("_", "").replace("\\", "")
        if (cleaned.isEmpty()) return null
        return "%$cleaned%"
    }

    /**
     * Runs [block] and keeps rows already collected if the volume disappears
     * mid-query (the cursor throws, or the provider rejects the projection).
     */
    fun safely(block: (MutableList<LocalItem>) -> Unit): List<LocalItem> {
        val out = ArrayList<LocalItem>()
        try {
            block(out)
        } catch (_: RuntimeException) {
            // storage went away; return whatever was read
        }
        return out
    }

    /** Needs the media read permission. Blocking: call off the UI thread. */
    fun list(ctx: Context): List<LocalItem> = safely { out ->
        query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video", null, out)
        query(
            ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio",
            "${MediaStore.Audio.Media.IS_RINGTONE}=0 AND ${MediaStore.Audio.Media.IS_NOTIFICATION}=0 AND " +
                "${MediaStore.Audio.Media.IS_ALARM}=0",
            out,
        )
    }

    /** DISPLAY_NAME LIKE, used by the search bar so a keystroke does not rescan every column. */
    fun search(ctx: Context, query: String): List<LocalItem> {
        val like = displayNameLike(query) ?: return emptyList()
        val sel = "${MediaColumns.DISPLAY_NAME} LIKE ?"
        return safely { out ->
            query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video", sel, out, arrayOf(like))
            val audio = "${MediaStore.Audio.Media.IS_RINGTONE}=0 AND ${MediaStore.Audio.Media.IS_NOTIFICATION}=0 AND " +
                "${MediaStore.Audio.Media.IS_ALARM}=0 AND $sel"
            query(ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio", audio, out, arrayOf(like))
        }
    }

    @Suppress("DEPRECATION")
    private fun query(
        ctx: Context,
        base: android.net.Uri,
        kind: String,
        selection: String?,
        out: MutableList<LocalItem>,
        args: Array<String>? = null,
    ) {
        val modern = Build.VERSION.SDK_INT >= 29
        val pathCol = if (modern) MediaColumns.RELATIVE_PATH else MediaColumns.DATA
        val proj = ArrayList<String>()
        proj.add(MediaColumns._ID)
        proj.add(MediaColumns.DISPLAY_NAME)
        proj.add(MediaColumns.SIZE)
        proj.add(MediaColumns.MIME_TYPE)
        proj.add(MediaColumns.DURATION)
        if (modern) {
            proj.add(MediaColumns.DATE_MODIFIED)
            proj.add(MediaColumns.BUCKET_DISPLAY_NAME)
            if (kind == "video") {
                proj.add(MediaColumns.WIDTH)
                proj.add(MediaColumns.HEIGHT)
            }
        }
        proj.add(pathCol)
        try {
            read(ctx, base, kind, proj.toTypedArray(), selection, args, out, modern, pathCol)
        } catch (_: IllegalArgumentException) {
            val minimal = arrayOf(
                MediaColumns._ID,
                MediaColumns.DISPLAY_NAME,
                MediaColumns.SIZE,
                MediaColumns.MIME_TYPE,
                pathCol,
            )
            try {
                read(ctx, base, kind, minimal, selection, args, out, false, pathCol)
            } catch (_: RuntimeException) {
                // this volume is gone; keep rows from the other query
            }
        } catch (_: RuntimeException) {
            // this volume is gone; keep rows from the other query
        }
    }

    private fun read(
        ctx: Context,
        base: android.net.Uri,
        kind: String,
        proj: Array<String>,
        selection: String?,
        args: Array<String>?,
        out: MutableList<LocalItem>,
        modern: Boolean,
        pathCol: String,
    ) {
        ctx.contentResolver.query(base, proj, selection, args, null)?.use { cur ->
            val iId = cur.getColumnIndex(MediaColumns._ID)
            val iName = cur.getColumnIndex(MediaColumns.DISPLAY_NAME)
            if (iId < 0 || iName < 0) return@use
            val iSize = cur.getColumnIndex(MediaColumns.SIZE)
            val iMime = cur.getColumnIndex(MediaColumns.MIME_TYPE)
            val iDur = cur.getColumnIndex(MediaColumns.DURATION)
            val iDate = cur.getColumnIndex(MediaColumns.DATE_MODIFIED)
            val iBucket = cur.getColumnIndex(MediaColumns.BUCKET_DISPLAY_NAME)
            val iW = cur.getColumnIndex(MediaColumns.WIDTH)
            val iH = cur.getColumnIndex(MediaColumns.HEIGHT)
            val iWhere = cur.getColumnIndex(pathCol)
            var n = 0
            while (n < 8000) {
                val moved = try {
                    cur.moveToNext()
                } catch (_: RuntimeException) {
                    false
                }
                if (!moved) break
                n++
                try {
                    val rowId = cur.getLong(iId)
                    val rel = if (iWhere >= 0) cur.getString(iWhere) else null
                    val bucket = if (iBucket >= 0) cur.getString(iBucket) else null
                    val folder = if (modern && pathCol == MediaColumns.RELATIVE_PATH) {
                        folderOf(rel, bucket)
                    } else {
                        val parent = rel?.substringBeforeLast('/', "")?.removePrefix("/storage/emulated/0")
                        folderOf(parent, bucket)
                    }
                    out.add(
                        LocalItem(
                            id = "local:" + kind[0] + ":" + rowId,
                            title = cur.getString(iName).orEmpty().ifEmpty { "(untitled)" },
                            folder = folder,
                            size = if (iSize >= 0) cur.getLong(iSize) else 0L,
                            mime = (if (iMime >= 0) cur.getString(iMime) else null)
                                ?: if (kind == "video") "video/mp4" else "audio/mpeg",
                            kind = kind,
                            uri = ContentUris.withAppendedId(base, rowId).toString(),
                            durationMs = if (iDur >= 0) cur.getLong(iDur) else 0L,
                            dateModified = if (iDate >= 0) cur.getLong(iDate) else 0L,
                            width = if (iW >= 0) cur.getInt(iW) else 0,
                            height = if (iH >= 0) cur.getInt(iH) else 0,
                            bucket = bucket.orEmpty(),
                        ),
                    )
                } catch (_: RuntimeException) {
                    break
                }
            }
        }
    }
}
