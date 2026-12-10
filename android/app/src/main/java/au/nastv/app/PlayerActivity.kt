package au.nastv.app

import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class PlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private var url: String = ""
    private val prefs by lazy { getSharedPreferences("nastv", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        url = intent.getStringExtra("url").orEmpty()
        if (url.isEmpty()) {
            finish()
            return
        }
        title = intent.getStringExtra("title")
        view = PlayerView(this)
        view.setBackgroundColor(0xFF000000.toInt())
        setContentView(view)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val ctl = WindowInsetsControllerCompat(window, view)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onStart() {
        super.onStart()
        if (url.isEmpty()) return
        val p = ExoPlayer.Builder(this).build()
        view.player = p

        val item = MediaItem.Builder().setUri(url)
        val sub = intent.getStringExtra("sub")
        if (!sub.isNullOrEmpty()) {
            item.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub))
                        .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                        .setLanguage("en")
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
        p.setMediaItem(item.build(), prefs.getLong("pos:$url", 0L))
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity,
                    "Cannot play this file: " + error.errorCodeName,
                    Toast.LENGTH_LONG,
                ).show()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) prefs.edit().remove("pos:$url").apply()
            }
        })
        p.prepare()
        p.playWhenReady = true
        player = p
    }

    override fun onStop() {
        super.onStop()
        player?.let {
            val pos = it.currentPosition
            val dur = it.duration
            val ended = it.playbackState == Player.STATE_ENDED
            val edit = prefs.edit()
            if (ended || pos < 10_000 || (dur != C.TIME_UNSET && pos > dur - 30_000)) {
                edit.remove("pos:$url")
            } else {
                edit.putLong("pos:$url", pos)
            }
            edit.apply()
            view.player = null
            it.release()
        }
        player = null
    }
}
