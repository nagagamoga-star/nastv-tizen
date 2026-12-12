package au.nastv.app

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import java.io.File
import java.security.MessageDigest

/**
 * Video frames for the browse rows. Memory first, then a small JPEG folder
 * under the app cache. API 29 uses [ContentResolver.loadThumbnail]; older
 * phones fall back to [MediaMetadataRetriever].
 */
class ThumbCache(private val dir: File) {
    private val mem = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    fun peek(key: String): Bitmap? = mem.get(key)

    fun get(key: String): Bitmap? {
        mem.get(key)?.let { return it }
        val file = file(key)
        if (!file.isFile) return null
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        mem.put(key, bmp)
        return bmp
    }

    fun put(key: String, bmp: Bitmap) {
        mem.put(key, bmp)
        try {
            if (!dir.isDirectory) dir.mkdirs()
            file(key).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            trim()
        } catch (_: Exception) {
            // the cache is a hint; the row still works without it
        }
    }

    private fun trim() {
        val files = dir.listFiles() ?: return
        if (files.size <= 200) return
        files.sortedBy { it.lastModified() }.take(files.size - 160).forEach { it.delete() }
    }

    private fun file(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val name = digest.take(8).joinToString("") { "%02x".format(it) }
        return File(dir, "$name.jpg")
    }
}

class ThumbLoader(
    private val ctx: Context,
    private val cache: ThumbCache,
) {
    fun load(item: LocalItem): Bitmap? {
        if (item.kind != "video") return null
        cache.get(item.uri)?.let { return it }
        val bmp = decode(item) ?: return null
        cache.put(item.uri, bmp)
        return bmp
    }

    private fun decode(item: LocalItem): Bitmap? {
        val uri = Uri.parse(item.uri)
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return ctx.contentResolver.loadThumbnail(uri, Size(256, 256), null)
            } catch (_: Exception) {
                // fall through to the retriever
            }
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(ctx, uri)
            retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime()
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // already released
            }
        }
    }
}
