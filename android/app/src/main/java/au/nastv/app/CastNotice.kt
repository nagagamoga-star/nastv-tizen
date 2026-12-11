package au.nastv.app

/**
 * What the casting notification shows, and what a notification action does.
 * The service paints this. The activity still sends the real play, pause, and stop.
 */
object CastNotice {
    const val ACTION_SHOW = "au.nastv.app.cast.SHOW"
    const val ACTION_PLAY_PAUSE = "au.nastv.app.cast.PLAY_PAUSE"
    const val ACTION_STOP = "au.nastv.app.cast.STOP"
    const val ACTION_DISMISS = "au.nastv.app.cast.DISMISS"
    const val EXTRA_TITLE = "title"
    const val EXTRA_TARGET = "target"
    const val EXTRA_PLAYING = "playing"
    const val CHANNEL = "nastv.cast"
    const val FOREGROUND_TYPE = "mediaPlayback"

    val PERMISSIONS = listOf(
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
        "android.permission.POST_NOTIFICATIONS",
    )

    data class State(val title: String, val target: String, val playing: Boolean)

    data class Model(val title: String, val text: String, val playPause: String, val ongoing: Boolean)

    enum class Effect { Show, BroadcastPlayPause, BroadcastStop, Dismiss, Ignore }

    data class Result(val state: State?, val effect: Effect)

    fun active(state: State?): Boolean = state != null && state.title.isNotBlank()

    fun model(state: State): Model = Model(
        title = state.title,
        text = state.target.ifBlank { "TV" },
        playPause = if (state.playing) "Pause" else "Play",
        ongoing = true,
    )

    fun onAction(action: String?, state: State?): Result = when (action) {
        ACTION_SHOW -> Result(state, Effect.Show)
        ACTION_PLAY_PAUSE -> Result(state, Effect.BroadcastPlayPause)
        ACTION_STOP -> Result(state, Effect.BroadcastStop)
        ACTION_DISMISS -> Result(null, Effect.Dismiss)
        else -> Result(state, Effect.Ignore)
    }
}
