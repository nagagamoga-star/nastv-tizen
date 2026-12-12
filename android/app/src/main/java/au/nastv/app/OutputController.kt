package au.nastv.app

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.MediaItem
import androidx.recyclerview.widget.LinearLayoutManager
import au.nastv.app.databinding.PlayOnSheetBinding
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext

/** Play on sheet, output choice, and the Google Cast handoff. */
internal class OutputController(private val a: MainActivity) {
    internal var castPlayer: CastPlayer? = null
    internal var castContext: CastContext? = null

    private var sheet: android.app.Dialog? = null
    private var sheetMsg: android.widget.TextView? = null
    private var sheetAdapter: OutputAdapter? = null
    private var refreshing = false

    fun attach() {
        setupCast()
    }

    fun shutdown() {
        sheet?.dismiss()
        castPlayer?.setSessionAvailabilityListener(null)
        castPlayer?.release()
        castPlayer = null
    }

    fun isOpen() = sheet?.isShowing == true

    fun dismiss() {
        sheet?.dismiss()
    }

    fun openSheet() {
        val d = android.app.Dialog(a)
        val binding = PlayOnSheetBinding.inflate(a.layoutInflater)
        d.setContentView(binding.root)
        d.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        sheet = d
        sheetMsg = binding.sheetMsg
        val adapter = OutputAdapter(onClick = { chooseOutput(it) }, color = { a.color(it) })
        sheetAdapter = adapter
        binding.outList.layoutManager = LinearLayoutManager(a)
        binding.outList.adapter = adapter
        binding.btnRefresh.setOnClickListener { refreshOutputs() }
        d.setOnDismissListener {
            sheet = null
            sheetMsg = null
            sheetAdapter = null
        }
        renderSheet()
        d.show()
        refreshOutputs()
    }

    fun renderSheet() {
        val adapter = sheetAdapter ?: return
        val active = if (a.output.kind == "dlna" && a.output.av.isNotEmpty()) "dlna:" + a.output.av else a.output.id
        adapter.submit(outputItems(), active)
        if (sheetMsg?.text.isNullOrEmpty()) sheetMsg?.text = idleSheetMsg()
    }

    private fun idleSheetMsg(): String =
        if (castPlayer == null) "Google Cast needs Google Play services, which this phone does not have." else ""

    private fun refreshOutputs() {
        if (refreshing) return
        refreshing = true
        sheetMsg?.text = idleSheetMsg()
        a.discovery.refreshRenderers { ok ->
            if (!ok) sheetMsg?.text = "Refresh failed. The list is unchanged."
            else sheetMsg?.text = idleSheetMsg()
            refreshing = false
            renderSheet()
        }
    }

    private fun outputItems(): List<Output> {
        val items = ArrayList<Output>()
        items.add(Output(
            id = "tv", kind = "tv", name = "TV browser",
            status = when {
                a.connectedBase == null -> "Connect a NasTV server"
                a.tvOnline -> "Online · /tv"
                a.nastvConfirmed -> "Offline · open ${a.connectedBase}/tv on the TV"
                else -> "Last seen · open ${a.connectedBase}/tv on the TV"
            },
            live = a.tvOnline && a.output.kind == "tv",
            stale = a.connectedBase != null && !a.nastvConfirmed,
        ))
        var seen = false
        for (r in a.renderers) {
            val on = a.output.kind == "dlna" && a.output.av == r.av
            if (on) seen = true
            val confirmed = r.av in a.confirmedAv
            val line = when {
                on && a.now.transport == "PLAYING" -> "Playing"
                on && a.now.transport == "PAUSED_PLAYBACK" -> "Paused"
                on && a.now.error.isNotEmpty() -> "Unreachable"
                !confirmed -> "Last seen"
                else -> "Available"
            }
            items.add(Output(
                id = "dlna:" + r.av,
                kind = "dlna",
                name = r.name.ifBlank { "DLNA renderer" },
                av = r.av, rc = r.rc, avType = r.avType, rcType = r.rcType,
                status = line,
                live = on && !a.now.paused && a.now.title.isNotEmpty(),
                stale = !confirmed,
            ))
        }
        if (a.output.kind == "dlna" && a.output.av.isNotEmpty() && !seen) {
            items.add(a.output.copy(
                id = "dlna:" + a.output.av,
                status = "Last seen",
                live = false,
                disabled = false,
                stale = true,
            ))
        }
        val phoneOff = OriginGate.phoneChoiceDisabled(a.mode)
        items.add(Output(
            id = "phone", kind = "phone", name = "This phone",
            status = if (phoneOff) "Files play on a TV, not on this phone" else "DLNA on this phone",
            disabled = phoneOff,
            live = a.output.kind == "phone" && a.phonePlaying,
        ))
        val active = if (a.output.kind == "dlna" && a.output.av.isNotEmpty()) "dlna:" + a.output.av else a.output.id.ifEmpty { a.output.kind }
        return Rank.rankOutputs(items, a.history, active) { it.id }
    }

    private fun chooseOutput(item: Output) {
        if (item.disabled || (item.kind == "phone" && OriginGate.phoneChoiceDisabled(a.mode))) {
            a.show("This phone will not play the file.")
            return
        }
        val prev = a.output
        a.output = item.copy(status = "", disabled = false, live = false, stale = false)
        a.history = Rank.remember(a.history, item.id)
        a.player.saveOutput()
        a.player.render()
        sheet?.dismiss()
        if (item.kind == "phone") {
            val entry = a.lastDlna
            if (entry != null && !OriginGate.phoneChoiceDisabled(a.mode)) a.player.startLocal(entry)
            val base = a.connectedBase
            if (base != null) {
                a.player.postOutput(base, a.output, if (OriginGate.phoneChoiceDisabled(a.mode)) null else entry, a.now.pos) {
                    revert(prev)
                }
            }
            return
        }
        a.player.silenceLocal()
        if (a.connectedBase == null && prev.kind == "dlna" && prev.av.isNotEmpty() && prev.av != item.av) {
            val previous = prev
            a.io.execute {
                try {
                    RendererControl.stop(previous.toRenderer())
                } catch (_: Exception) {
                    // the previous screen may already be idle
                }
            }
        }
        val base = a.connectedBase
        if (base != null) {
            a.player.postOutput(base, a.output, null, 0.0) { revert(prev) }
            if (a.output.kind == "dlna") a.player.armWatch()
        } else if (item.kind == "dlna") {
            val entry = a.lastDlna
            if (entry != null && !OriginGate.phoneChoiceDisabled(a.mode)) a.player.directCast(entry, a.now.pos)
        } else if (item.kind == "tv") {
            a.show("Connect a NasTV server to play on the TV browser.")
        }
    }

    private fun revert(prev: Output) {
        a.output = prev
        a.player.saveOutput()
        a.player.render()
    }

    fun castActive() = castPlayer?.isCastSessionAvailable == true

    fun castName(): String =
        castContext?.sessionManager?.currentCastSession?.castDevice?.friendlyName ?: "the TV"

    fun castMediaItem(entry: Entry): MediaItem? {
        val url = entry.url
        if (url.startsWith("local://")) {
            a.show("Connect the phone to Wi-Fi to cast phone media.")
            return null
        }
        try {
            Lan.assertLan(url)
        } catch (e: Exception) {
            a.show(e.message ?: "bad url")
            return null
        }
        val mime = entry.mime.ifEmpty { if (entry.kind == "audio") "audio/mpeg" else "video/mp4" }
        return MediaItem.Builder()
            .setUri(url)
            .setMimeType(mime)
            .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(entry.title).build())
            .build()
    }

    private fun setupCast() {
        val button = a.binding.btnCast
        try {
            val ctx = CastContext.getSharedInstance(a)
            castContext = ctx
            CastButtonFactory.setUpMediaRouteButton(a, button)
            button.visibility = View.VISIBLE
            button.setAlwaysVisible(true)
            val cp = CastPlayer(ctx)
            a.player.listen(cp)
            cp.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                override fun onCastSessionAvailable() = a.ui { moveToCast() }
                override fun onCastSessionUnavailable() = a.ui { moveBackToPhone() }
            })
            castPlayer = cp
        } catch (_: Exception) {
            button.visibility = View.GONE
        }
    }

    private fun moveToCast() {
        val cp = castPlayer ?: return
        val entry = a.lastDlna
        val from = a.player.active
        if (entry == null || from == null || from === cp || from.mediaItemCount == 0) {
            a.show("Connected to " + castName() + ". Pick a file to play on it.")
            a.player.active = cp
            return
        }
        val item = castMediaItem(entry) ?: return
        val pos = from.currentPosition
        from.pause()
        from.clearMediaItems()
        cp.setMediaItem(item, pos)
        cp.prepare()
        cp.playWhenReady = true
        a.player.active = cp
        a.binding.videoBox.visibility = View.GONE
        a.phonePlaying = true
        a.now.title = entry.title
        a.now.paused = false
        a.now.error = ""
        a.now.pos = pos / 1000.0
        a.show("Casting to " + castName())
        a.player.render()
    }

    private fun moveBackToPhone() {
        val cp = castPlayer ?: return
        if (a.player.active !== cp) return
        val entry = a.lastDlna
        val pos = if (cp.mediaItemCount > 0) cp.currentPosition else 0L
        cp.clearMediaItems()
        a.player.active = a.player.exoPlayer
        a.show("")
        if (entry != null && a.now.title.isNotEmpty() && !a.now.ended) a.player.startLocal(entry, pos / 1000.0)
    }
}
