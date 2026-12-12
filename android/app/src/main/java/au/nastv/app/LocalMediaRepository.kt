package au.nastv.app

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore

/**
 * One cached copy of phone videos and music. A [ContentObserver] debounces
 * scanner bursts so MediaStore is queried again only after the burst settles.
 */
class LocalMediaRepository(private val ctx: Context) {
    @Volatile
    var snapshot: List<LocalItem> = emptyList()
        private set

    private val coalesce = Coalesce(DEBOUNCE_MS)
    private val handler = Handler(Looper.getMainLooper())
    private var observer: ContentObserver? = null
    private var onChange: ((List<LocalItem>) -> Unit)? = null
    private var kickAt = 0L

    fun start(listener: (List<LocalItem>) -> Unit) {
        onChange = listener
        if (observer != null) return
        val obs = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = schedule()
            override fun onChange(selfChange: Boolean, uri: Uri?) = schedule()
        }
        observer = obs
        val resolver = ctx.contentResolver
        try {
            resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, obs)
            resolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, obs)
        } catch (_: RuntimeException) {
            // observer is optional; a manual refresh still works
        }
    }

    fun stop() {
        onChange = null
        val obs = observer ?: return
        observer = null
        try {
            ctx.contentResolver.unregisterContentObserver(obs)
        } catch (_: RuntimeException) {
            // already gone
        }
    }

    /** Reads MediaStore now and replaces [snapshot]. Safe if a volume disappears. */
    fun refresh(): List<LocalItem> {
        val next = try {
            LocalMedia.list(ctx)
        } catch (_: RuntimeException) {
            snapshot
        }
        snapshot = next
        return next
    }

    private fun schedule() {
        kickAt = System.currentTimeMillis()
        val gen = coalesce.kick(kickAt)
        val run = Runnable {
            if (!coalesce.isLatest(gen)) return@Runnable
            val now = System.currentTimeMillis()
            if (!coalesce.due(gen, now)) {
                handler.postDelayed({ if (coalesce.isLatest(gen)) reload(gen) }, (coalesce.delayMs - (now - kickAt)).coerceAtLeast(1))
                return@Runnable
            }
            reload(gen)
        }
        handler.postDelayed(run, coalesce.delayMs)
    }

    private fun reload(gen: Int) {
        Thread({
            val next = try {
                LocalMedia.list(ctx)
            } catch (_: RuntimeException) {
                null
            }
            handler.post {
                if (!coalesce.isLatest(gen)) return@post
                if (next != null) snapshot = next
                onChange?.invoke(snapshot)
            }
        }, "nastv-media").start()
    }

    companion object {
        const val DEBOUNCE_MS = 350L
    }
}
