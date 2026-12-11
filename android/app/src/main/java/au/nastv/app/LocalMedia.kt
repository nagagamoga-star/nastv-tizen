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
)

object LocalMedia {
    /** Folder label from MediaStore's relative path ("Movies/Trips/" becomes "Movies/Trips"). */
    fun folderOf(relative: String?): String {
        val t = relative.orEmpty().trim().trim('/')
        return if (t.isEmpty()) "Internal storage" else t
    }

    fun group(items: List<LocalItem>): Map<String, List<LocalItem>> =
        items.groupBy { it.folder }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .mapValues { (_, v) -> v.sortedBy { it.title.lowercase() } }

    /** Needs the media read permission. Blocking: call off the UI thread. */
    fun list(ctx: Context): List<LocalItem> {
        val out = ArrayList<LocalItem>()
        query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video", null, out)
        query(
            ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio",
            "${MediaStore.Audio.Media.IS_RINGTONE}=0 AND ${MediaStore.Audio.Media.IS_NOTIFICATION}=0 AND " +
                "${MediaStore.Audio.Media.IS_ALARM}=0",
            out,
        )
        return out
    }

    @Suppress("DEPRECATION")
    private fun query(ctx: Context, base: android.net.Uri, kind: String, selection: String?, out: MutableList<LocalItem>) {
        val where = if (Build.VERSION.SDK_INT >= 29) MediaColumns.RELATIVE_PATH else MediaColumns.DATA
        val proj = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.SIZE, MediaColumns.MIME_TYPE, where)
        ctx.contentResolver.query(base, proj, selection, null, null)?.use { cur ->
            val iId = cur.getColumnIndexOrThrow(MediaColumns._ID)
            val iName = cur.getColumnIndexOrThrow(MediaColumns.DISPLAY_NAME)
            val iSize = cur.getColumnIndexOrThrow(MediaColumns.SIZE)
            val iMime = cur.getColumnIndexOrThrow(MediaColumns.MIME_TYPE)
            val iWhere = cur.getColumnIndexOrThrow(where)
            var n = 0
            while (cur.moveToNext() && n < 8000) {
                n++
                val rowId = cur.getLong(iId)
                val rel = cur.getString(iWhere)
                val folder = if (Build.VERSION.SDK_INT >= 29) {
                    folderOf(rel)
                } else {
                    folderOf(rel?.substringBeforeLast('/', "")?.removePrefix("/storage/emulated/0"))
                }
                out.add(
                    LocalItem(
                        id = "local:" + kind[0] + ":" + rowId,
                        title = cur.getString(iName).orEmpty().ifEmpty { "(untitled)" },
                        folder = folder,
                        size = cur.getLong(iSize),
                        mime = cur.getString(iMime) ?: if (kind == "video") "video/mp4" else "audio/mpeg",
                        kind = kind,
                        uri = ContentUris.withAppendedId(base, rowId).toString(),
                    ),
                )
            }
        }
    }
}
