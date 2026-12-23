package au.nastv.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject

/** Transport bar, ExoPlayer on this phone, and the NasTV / DLNA remote commands. */
internal class PlayerBarController(private val a: MainActivity) {
    internal var active: Player? = null
    internal var exoPlayer: ExoPlayer? = null

    private val bar get() = a.binding.playerBar

    private val castRx = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                CastNotice.ACTION_PLAY_PAUSE -> togglePlay()
                CastNotice.ACTION_STOP -> stopPlayback()
            }
        }
    }

    fun attach() {
        a.binding.video.useController = false
        a.binding.video.player = exoPlayer
        bar.btnPlayOn.setOnClickListener {
            if (a.outputs.isOpen()) a.outputs.dismiss() else a.outputs.openSheet()
        }
        bar.btnBack10.setOnClickListener { seekBy(-10.0) }
        bar.btnFwd30.setOnClickListener { seekBy(30.0) }
        bar.btnPlay.setOnClickListener { togglePlay() }
        bar.btnStop.setOnClickListener { stopPlayback() }
        bar.btnPrev.setOnClickListener { step(-1) }
        bar.btnNext.setOnClickListener { step(1) }
        bar.btnMute.setOnClickListener { toggleMute() }
        bar.btnSpeed.setOnClickListener { cycleSpeed() }
        bar.btnAudio.setOnClickListener { pickAudioTrack() }
        a.binding.btnCloseVideo.setOnClickListener { closeVideo() }
        bar.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                a.seeking = true
                if (a.now.dur > 0) this@PlayerBarController.bar.posText.text = Format.time(progress / 1000.0 * a.now.dur)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { a.seeking = true }
            override fun onStopTrackingTouch(seek: SeekBar) {
                a.seeking = false
                if (a.now.dur > 0) seekTo(seek.progress / 1000.0 * a.now.dur)
            }
        })
        bar.volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seek: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                a.volumeDragging = true
                a.volumeHoldUntil = VolumeHold.until(System.currentTimeMillis())
                a.now.volume = progress
            }
            override fun onStartTrackingTouch(seek: SeekBar) {
                a.volumeDragging = true
                a.volumeHoldUntil = VolumeHold.until(System.currentTimeMillis())
            }
            override fun onStopTrackingTouch(seek: SeekBar) {
                a.volumeDragging = false
                commitVolume(seek.progress)
            }
        })
        val castFilter = IntentFilter().apply {
            addAction(CastNotice.ACTION_PLAY_PAUSE)
            addAction(CastNotice.ACTION_STOP)
        }
        if (Build.VERSION.SDK_INT >= 33) a.registerReceiver(castRx, castFilter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") a.registerReceiver(castRx, castFilter)
        render()
    }

    fun shutdown() {
        a.watching = false
        a.watchGen++
        a.binding.video.player = null
        exoPlayer?.release()
        exoPlayer = null
        active = null
        try {
            a.unregisterReceiver(castRx)
        } catch (_: Exception) {
            // already unregistered
        }
        CastSessionService.dismiss(a)
    }

    fun loadProgress() {
        a.progressMap.clear()
        for (entry in WatchProgress.decode(a.prefs.getString("progress", "").orEmpty())) {
            a.progressMap[entry.key] = entry
        }
    }

    fun play(entry: Entry, source: String = "dlna") {
        if (!OriginGate.thisPhoneEnabled(source)) return
        val ref = entry.id.ifBlank { entry.url }
        val key = WatchProgress.key("dlna", ref)
        val saved = a.progressMap[key]
        if (WatchProgress.askBeforePlaying(saved)) {
            askResume(saved!!) { beginPlay(entry, it) }
        } else {
            restartIfWatched(key)
            beginPlay(entry, WatchProgress.plainStart(saved, savedSec(entry.url)))
        }
    }

    fun beginPlay(entry: Entry, startAt: Double) {
        val url = FilesRemote.localPlaybackUrl("dlna", entry.url) ?: return
        a.show("")
        a.lastDlna = entry
        a.nowKey = url
        val at = if (startAt.isFinite() && startAt > 0) startAt else 0.0
        a.playingRef = PlayingRef("dlna", entry.id.ifBlank { entry.url }, entry.title, url, at, System.currentTimeMillis())
        if (a.output.kind == "phone") {
            startLocal(entry, at)
            val base = a.connectedBase
            if (base != null) postOutput(base, a.output, entry, at) { }
            return
        }
        silenceLocal()
        if (url.startsWith("local://")) {
            a.show("Connect the phone to Wi-Fi to cast phone media. Playing on This phone works offline.")
            return
        }
        if (a.output.kind == "tv" && a.connectedBase != null && !a.tvOnline) {
            a.show("No TV page is connected. Open " + a.connectedBase + "/tv in the TV browser, then tap the file again.")
            return
        }
        if (a.output.kind == "tv" && a.connectedBase == null) {
            a.show("Connect a NasTV server to play on the TV browser.")
            return
        }
        try {
            Lan.assertLan(url)
        } catch (e: Exception) {
            a.show(e.message ?: "bad url")
            return
        }
        val sub = entry.sub?.takeIf { runCatching { Lan.assertLan(it) }.isSuccess }.orEmpty()
        a.now.title = entry.title
        a.now.paused = false
        a.now.error = ""
        a.now.pos = at
        a.transportHoldUntil = System.currentTimeMillis() + 1500
        render()
        val base = a.connectedBase
        if (base != null) {
            val seq = a.cmdSeq.incrementAndGet()
            a.io.execute {
                try {
                    NasClient.post(base, "/api/output", outputBody(a.output, null, 0.0))
                    val body = JSONObject()
                    body.put("cmd", "load")
                    body.put("url", url)
                    body.put("title", entry.title)
                    body.put("sub", sub)
                    body.put("mime", entry.mime)
                    body.put("mediaKind", if (entry.kind == "audio") "audio" else "video")
                    body.put("start", at)
                    body.put("startAt", at)
                    body.put("target", a.output.kind)
                    NasClient.post(base, "/api/cmd", body.toString())
                    a.ui { if (seq == a.cmdSeq.get()) armWatch() }
                } catch (e: Exception) {
                    a.ui { if (seq == a.cmdSeq.get()) a.show(e.message ?: "Could not start playback.") }
                }
            }
        } else if (a.output.kind == "dlna") {
            directCast(entry, at)
        }
    }

    fun considerFile(row: Row.File) {
        val ref = Format.joinRel(row.dir, row.item.name)
        val key = WatchProgress.key("files", ref)
        val saved = a.progressMap[key]
        if (WatchProgress.askBeforePlaying(saved)) {
            askResume(saved!!) { sendFile(row, it) }
        } else {
            restartIfWatched(key)
            sendFile(row, WatchProgress.plainStart(saved, 0.0))
        }
    }

    fun sendFile(row: Row.File, startAt: Double = -1.0) {
        val item = row.item
        if (a.output.kind == "phone") {
            a.show("This phone will not play the file.")
            return
        }
        val base = a.connectedBase
        if (base == null) {
            a.show("Connect a NasTV server. This phone will not play the file.")
            return
        }
        silenceLocal()
        if (a.output.kind == "tv" && !a.tvOnline) {
            a.show("No TV page is connected. Open $base/tv in the TV browser. This phone will not play the file.")
            return
        }
        val ref = Format.joinRel(row.dir, item.name)
        val key = "files:" + ref
        a.nowKey = key
        val title = item.info?.title?.ifBlank { item.name } ?: item.name
        val start = if (startAt >= 0) startAt else savedSec(key)
        a.playingRef = PlayingRef("files", ref, title, "", start, System.currentTimeMillis())
        a.now.title = title
        a.now.paused = false
        a.now.error = ""
        a.now.pos = start
        a.transportHoldUntil = System.currentTimeMillis() + 1500
        render()
        a.show("")
        val seq = a.cmdSeq.incrementAndGet()
        val target = a.output.kind
        a.io.execute {
            try {
                val cmd = FilesRemote.command(item.id, target, start)
                NasClient.post(base, "/api/output", outputBody(a.output, null, 0.0))
                val res = NasClient.post(base, "/api/cmd", cmd)
                a.ui {
                    if (seq != a.cmdSeq.get()) return@ui
                    if (target == "tv" && !res.optBoolean("playerOnline", true)) {
                        a.nowKey = ""
                        a.now = Now()
                        render()
                        a.show("The TV page is not open. Open $base/tv in the TV browser. This phone will not play the file.")
                    } else {
                        armWatch()
                    }
                }
            } catch (e: Exception) {
                a.ui {
                    if (seq != a.cmdSeq.get()) return@ui
                    a.nowKey = ""
                    a.show(e.message ?: "Could not start playback.")
                }
            }
        }
    }

    fun directCast(entry: Entry, start: Double) {
        val target = a.output
        if (target.kind != "dlna" || target.av.isEmpty()) return
        val url = FilesRemote.localPlaybackUrl("dlna", entry.url) ?: return
        try {
            Lan.assertLan(url)
        } catch (e: Exception) {
            a.show(e.message ?: "bad url")
            return
        }
        val caption = entry.sub?.takeIf { runCatching { Lan.assertLan(it) }.isSuccess }.orEmpty()
        val seq = a.cmdSeq.incrementAndGet()
        armWatch()
        a.io.execute {
            try {
                RendererControl.cast(
                    target.toRenderer(),
                    RendererProtocol.Item(url, entry.title, entry.mime, caption, entry.kind),
                    start,
                )
            } catch (e: Exception) {
                a.ui { if (seq == a.cmdSeq.get()) a.show(e.message ?: "renderer unreachable") }
            }
        }
    }

    fun postOutput(base: String, item: Output, entry: Entry?, start: Double, onFail: () -> Unit) {
        val seq = a.cmdSeq.incrementAndGet()
        a.io.execute {
            try {
                NasClient.post(base, "/api/output", outputBody(item, entry, start))
            } catch (e: Exception) {
                a.ui {
                    if (seq != a.cmdSeq.get()) return@ui
                    onFail()
                    a.show(e.message ?: "Could not switch output.")
                }
            }
        }
    }

    fun outputBody(item: Output, entry: Entry?, start: Double): String {
        val o = JSONObject()
        o.put("kind", item.kind)
        if (item.kind == "dlna") {
            o.put("name", item.name)
            o.put("av", item.av)
            o.put("rc", item.rc)
            o.put("avType", item.avType)
            o.put("rcType", item.rcType)
        }
        if (item.kind == "phone" && entry != null) {
            val url = FilesRemote.localPlaybackUrl("dlna", entry.url)
            if (url != null) {
                o.put("url", url)
                o.put("title", entry.title)
                o.put("sub", entry.sub ?: "")
                o.put("mime", entry.mime)
                o.put("mediaKind", if (entry.kind == "audio") "audio" else "video")
                o.put("start", start)
            }
        }
        return o.toString()
    }

    private var mutedFrom: Int? = null

    private fun caps(): RemoteCaps = RemoteCaps.forOutput(
        a.output.kind, a.outputs.castActive(), a.output.rc.isNotEmpty(),
    )

    private var navRows: List<Row>? = null
    private var navRef: PlayingRef? = null
    private var navPrev: Row? = null
    private var navNext: Row? = null

    /** Looked up again only when the folder or the playing item changes, because render() runs every tick. */
    private fun neighbourRow(delta: Int): Row? {
        val ref = a.playingRef ?: return null
        if (a.rows !== navRows || ref !== navRef) {
            navRows = a.rows
            navRef = ref
            navPrev = PlaylistNav.neighbour(a.rows, ref.source, ref.id, -1)
            navNext = PlaylistNav.neighbour(a.rows, ref.source, ref.id, 1)
        }
        return if (delta < 0) navPrev else navNext
    }

    private fun step(delta: Int) {
        val row = neighbourRow(delta)
        if (row == null) {
            a.show(if (delta > 0) "No next item in this folder." else "No previous item in this folder.")
            return
        }
        when (row) {
            is Row.Dlna -> play(row.entry)
            is Row.File -> considerFile(row)
            is Row.Dir -> Unit
        }
    }

    private fun toggleMute() {
        val r = MuteToggle.toggle(a.now.volume, mutedFrom)
        mutedFrom = r.saved
        commitVolume(r.level)
    }

    private fun cycleSpeed() {
        val p = active ?: return
        if (!caps().speed) return
        p.setPlaybackSpeed(SpeedSteps.next(p.playbackParameters.speed))
        render()
    }

    private fun pickAudioTrack() {
        val p = active ?: return
        if (!caps().audioTrack) return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
        if (groups.size < 2) {
            a.show(if (groups.isEmpty()) "No audio track to choose." else "This file has only one audio track.")
            return
        }
        val names = groups.mapIndexed { i, g ->
            val f = g.getTrackFormat(0)
            TrackLabel.of(f.language, f.label, f.channelCount, i)
        }.toTypedArray()
        val current = groups.indexOfFirst { it.isSelected }.coerceAtLeast(0)
        AlertDialog.Builder(a)
            .setTitle("Audio track")
            .setSingleChoiceItems(names, current) { dialog, which ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(groups[which].mediaTrackGroup, 0))
                    .build()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun applyCaps() {
        val c = caps()
        val hasItem = a.now.title.isNotEmpty()
        fun gate(v: View, on: Boolean) {
            v.isEnabled = on
            v.alpha = if (on) 1f else 0.35f
        }
        gate(bar.btnPrev, hasItem && neighbourRow(-1) != null)
        gate(bar.btnNext, hasItem && neighbourRow(1) != null)
        gate(bar.btnBack10, hasItem && c.seek)
        gate(bar.btnFwd30, hasItem && c.seek)
        gate(bar.seek, hasItem && c.seek)
        gate(bar.volume, c.volume)
        gate(bar.btnMute, c.volume && c.mute)
        gate(bar.btnSpeed, hasItem && c.speed)
        gate(bar.btnAudio, hasItem && c.audioTrack)
        bar.btnMute.text = if (a.now.volume == 0) "Unmute" else "Mute"
        bar.btnSpeed.text = SpeedSteps.label(if (c.speed) (active?.playbackParameters?.speed ?: 1f) else 1f)
    }

    fun togglePlay() {
        if (a.output.kind == "phone") {
            val p = active
            if (p == null || p.mediaItemCount == 0) {
                val entry = a.lastDlna
                if (entry != null && !OriginGate.phoneChoiceDisabled(a.mode)) play(entry)
                return
            }
            if (p.isPlaying) p.pause() else p.play()
            pullLocal()
            return
        }
        if (a.now.title.isEmpty() && OriginGate.phoneChoiceDisabled(a.mode)) {
            val row = a.rows.getOrNull(a.selected) as? Row.File ?: return
            considerFile(row)
            return
        }
        a.now.paused = !a.now.paused
        a.transportHoldUntil = System.currentTimeMillis() + 1500
        render()
        val base = a.connectedBase
        if (base != null) {
            remoteCmd(JSONObject().put("cmd", "toggle").toString())
        } else if (a.output.kind == "dlna") {
            val target = a.output
            val pause = a.now.paused
            a.io.execute {
                try {
                    if (pause) RendererControl.pause(target.toRenderer()) else RendererControl.play(target.toRenderer())
                } catch (e: Exception) {
                    a.ui { a.show(e.message ?: "renderer unreachable") }
                }
            }
        }
    }

    fun stopPlayback() {
        if (a.output.kind == "phone") {
            silenceLocal()
            a.now = Now()
            a.nowKey = ""
            a.playingRef = null
            render()
            a.connectedBase?.let { remoteCmd(JSONObject().put("cmd", "stop").toString()) }
            return
        }
        a.now = Now()
        a.nowKey = ""
        a.playingRef = null
        a.watching = false
        a.watchGen++
        a.transportHoldUntil = System.currentTimeMillis() + 1500
        render()
        val base = a.connectedBase
        if (base != null) remoteCmd(JSONObject().put("cmd", "stop").toString())
        else if (a.output.kind == "dlna" && a.output.av.isNotEmpty()) {
            val target = a.output
            a.io.execute {
                try {
                    RendererControl.stop(target.toRenderer())
                } catch (_: Exception) {
                    // the screen may already be idle
                }
            }
        }
    }

    fun closeVideo() {
        silenceLocal()
        a.now = Now()
        render()
    }

    private fun seekBy(delta: Double) = seekTo(a.now.pos + delta)

    private fun seekTo(raw: Double) {
        val to = raw.coerceAtLeast(0.0)
        if (a.output.kind == "phone") {
            val p = active ?: return
            p.seekTo((to * 1000).toLong())
            pullLocal()
            return
        }
        a.now.pos = to
        a.transportHoldUntil = System.currentTimeMillis() + 1500
        render()
        val base = a.connectedBase
        if (base != null) {
            remoteCmd(JSONObject().put("cmd", "seekto").put("to", to).toString())
        } else if (a.output.kind == "dlna") {
            val target = a.output
            a.io.execute {
                try {
                    RendererControl.seek(target.toRenderer(), to)
                } catch (e: Exception) {
                    a.ui { a.show(e.message ?: "renderer unreachable") }
                }
            }
        }
    }

    private fun commitVolume(level: Int) {
        val n = level.coerceIn(0, 100)
        a.now.volume = n
        a.volumeHoldUntil = VolumeHold.until(System.currentTimeMillis())
        render()
        if (a.output.kind == "phone") {
            if (a.outputs.castActive()) {
                try {
                    a.outputs.castContext?.sessionManager?.currentCastSession?.volume = n / 100.0
                } catch (_: Exception) {
                    // the TV did not take the change
                }
            } else {
                active?.volume = n / 100f
            }
            return
        }
        val base = a.connectedBase
        if (base != null) {
            remoteCmd(JSONObject().put("cmd", "volume").put("level", n).toString())
        } else if (a.output.kind == "dlna" && a.output.rc.isNotEmpty()) {
            val target = a.output
            a.io.execute {
                try {
                    RendererControl.setVolume(target.toRenderer(), n)
                } catch (e: Exception) {
                    a.ui { a.show(e.message ?: "renderer unreachable") }
                }
            }
        }
    }

    private fun remoteCmd(json: String) {
        val base = a.connectedBase ?: return
        a.io.execute {
            try {
                NasClient.post(base, "/api/cmd", json)
            } catch (e: Exception) {
                a.ui { a.show(e.message ?: "Could not reach the NasTV server.") }
            }
        }
    }

    fun armWatch() {
        if (a.output.kind == "dlna" && a.output.av.isNotEmpty()) {
            a.watchGen++
            a.watching = true
        }
    }

    fun tick() {
        if (!a.alive) return
        if (a.output.kind == "phone") {
            a.ui { pullLocal() }
            return
        }
        if (a.connectedBase != null) return
        if (!a.watching || a.output.kind != "dlna" || a.output.av.isEmpty()) return
        val gen = a.watchGen
        val target = a.output
        val readVol = VolumeHold.showPolled(System.currentTimeMillis(), a.volumeHoldUntil, a.volumeDragging)
        try {
            val snap = RendererControl.snapshot(target.toRenderer(), readVol)
            a.ui { applySnap(gen, snap) }
        } catch (_: Exception) {
            a.ui {
                if (gen != a.watchGen) return@ui
                a.now.error = "renderer unreachable"
                a.now.paused = true
                a.now.transport = "ERROR"
                render()
            }
        }
    }

    private fun applySnap(gen: Int, snap: RendererControl.Snapshot) {
        if (gen != a.watchGen || a.output.kind != "dlna") return
        val holdTransport = a.seeking || System.currentTimeMillis() < a.transportHoldUntil
        if (!holdTransport) {
            a.now.pos = snap.pos
            a.now.dur = snap.dur
            a.now.paused = !RendererProtocol.playing(snap.state)
            a.now.transport = snap.state
            a.now.error = ""
            a.now.ended = snap.state == "STOPPED" && snap.dur > 0 && snap.pos >= snap.dur - 1.5
            if (a.nowKey.isNotEmpty()) storeSec(a.nowKey, a.now.pos, a.now.dur)
            notePlayback(a.now.pos, a.now.dur)
            if (a.now.ended && a.nowKey.isNotEmpty()) a.prefs.edit().remove(posKey(a.nowKey)).apply()
        }
        if (snap.volume != null && VolumeHold.showPolled(System.currentTimeMillis(), a.volumeHoldUntil, a.volumeDragging)) {
            a.now.volume = snap.volume
        }
        render()
    }

    fun applyRemote(st: RemoteStatus, fromUserHold: Boolean) {
        val was = a.tvOnline
        a.tvOnline = st.online
        if (a.mode == "files" && was && !a.tvOnline && a.output.kind == "tv") {
            a.show("TV player disconnected. This phone will not play the file.")
        }
        if (st.outputRev >= 0) {
            if (a.outputRevSeen >= 0 && st.outputRev != a.outputRevSeen && a.output.kind != "phone") adopt(st)
            a.outputRevSeen = st.outputRev
        }
        a.outputs.renderSheet()
        if (a.output.kind == "phone") {
            render()
            return
        }
        val heldVol = !VolumeHold.showPolled(System.currentTimeMillis(), a.volumeHoldUntil, a.volumeDragging)
        val vol = if (heldVol || st.volume == null) a.now.volume else st.volume
        val holdTransport = fromUserHold && (a.seeking || System.currentTimeMillis() < a.transportHoldUntil)
        if (holdTransport) {
            a.now.volume = vol
            if (st.error.isNotEmpty()) a.now.error = st.error
        } else {
            a.now = Now(
                title = st.title, pos = st.pos, dur = st.dur, paused = st.paused, ended = st.ended,
                error = st.error, volume = vol, transport = st.transport,
            )
            if (a.nowKey.isNotEmpty()) storeSec(a.nowKey, st.pos, st.dur)
            notePlayback(st.pos, st.dur)
            if (st.ended && a.nowKey.isNotEmpty()) a.prefs.edit().remove(posKey(a.nowKey)).apply()
        }
        if (st.outputName.isNotEmpty() && a.output.kind == st.output && st.output == "dlna") {
            a.output = a.output.copy(name = st.outputName)
        }
        if (a.output.kind == "dlna" && st.title.isNotEmpty()) a.watching = true
        if (st.title.isEmpty() && st.transport == "STOPPED") a.watching = false
        render()
    }

    private fun adopt(st: RemoteStatus) {
        a.output = when (st.output) {
            "tv" -> Output(id = "tv", kind = "tv", name = "TV browser")
            "phone" -> Output(id = "phone", kind = "phone", name = "This phone")
            "dlna" -> {
                val found = a.renderers.firstOrNull { it.av == st.outputKey }
                if (found != null) Output(
                    id = "dlna:" + found.av, kind = "dlna", name = found.name, av = found.av,
                    rc = found.rc, avType = found.avType, rcType = found.rcType,
                ) else if (st.outputKey.isNotEmpty()) Output(
                    id = "dlna:" + st.outputKey, kind = "dlna",
                    name = st.outputName.ifBlank { "DLNA renderer" }, av = st.outputKey,
                ) else a.output
            }
            else -> a.output
        }
        saveOutput()
    }

    fun saveOutput() {
        a.prefs.edit()
            .putString("outId", a.output.id)
            .putString("outKind", a.output.kind)
            .putString("outName", a.output.name)
            .putString("outAv", a.output.av)
            .putString("outRc", a.output.rc)
            .putString("outAvType", a.output.avType)
            .putString("outRcType", a.output.rcType)
            .putString("outHist", a.history.joinToString("\n"))
            .apply()
    }

    fun startLocal(entry: Entry, startSec: Double? = null) {
        val url = FilesRemote.localPlaybackUrl("dlna", entry.url) ?: return
        val own = a.localItems[entry.id]
        if (own == null) {
            try {
                Lan.assertLan(url)
            } catch (e: Exception) {
                a.show(e.message ?: "bad url")
                return
            }
        }
        val cp = a.outputs.castPlayer
        if (cp != null && a.outputs.castActive()) {
            val castItem = a.outputs.castMediaItem(entry) ?: return
            a.nowKey = url
            a.lastDlna = entry
            val startCastMs = if (startSec != null) (startSec * 1000).toLong() else a.prefs.getLong(posKey(url), 0L)
            cp.setMediaItem(castItem, startCastMs)
            cp.prepare()
            cp.playWhenReady = true
            active = cp
            a.binding.videoBox.visibility = View.GONE
            a.phonePlaying = true
            a.now.title = entry.title
            a.now.paused = false
            a.now.error = ""
            a.now.pos = startCastMs / 1000.0
            a.show("Casting to " + a.outputs.castName())
            render()
            return
        }
        val p = ensurePlayer()
        active = p
        a.binding.videoBox.visibility = View.VISIBLE
        val item = MediaItem.Builder().setUri(own?.uri ?: url)
        val sub = entry.sub
        if (!sub.isNullOrEmpty() && runCatching { Lan.assertLan(sub) }.isSuccess) {
            item.setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub))
                    .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                    .setLanguage("en")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build(),
            ))
        }
        a.nowKey = url
        a.lastDlna = entry
        val startMs = if (startSec != null) (startSec * 1000).toLong() else a.prefs.getLong(posKey(url), 0L)
        p.setMediaItem(item.build(), startMs)
        p.prepare()
        p.playWhenReady = true
        a.phonePlaying = true
        a.now.title = entry.title
        a.now.paused = false
        a.now.error = ""
        a.now.pos = startMs / 1000.0
        a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render()
    }

    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val p = ExoPlayer.Builder(a).build()
        a.binding.video.player = p
        listen(p)
        exoPlayer = p
        return p
    }

    fun listen(p: Player) {
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                a.show(Friendly.playbackError(error.errorCodeName))
                a.phonePlaying = false
                render()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (a.output.kind != "phone" || p !== active) return
                a.phonePlaying = isPlaying || p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_READY
                a.now.paused = !isPlaying
                render()
            }
        })
    }

    fun pullLocal() {
        val p = active ?: return
        if (a.output.kind != "phone" || a.seeking) return
        if (p.mediaItemCount == 0) return
        a.now.pos = p.currentPosition / 1000.0
        val d = p.duration
        a.now.dur = if (d > 0) d / 1000.0 else 0.0
        a.now.paused = !p.isPlaying
        a.now.title = a.now.title.ifEmpty { a.lastDlna?.title.orEmpty() }
        a.phonePlaying = p.isPlaying
        if (p.playbackState == Player.STATE_ENDED) {
            a.now.ended = true
            a.now.paused = true
            if (a.nowKey.isNotEmpty()) a.prefs.edit().remove(posKey(a.nowKey)).apply()
        } else if (a.nowKey.isNotEmpty()) {
            storeMs(a.nowKey, p.currentPosition, d)
            notePlayback(a.now.pos, a.now.dur)
        }
        render()
    }

    fun silenceLocal() {
        active?.let {
            if (a.nowKey.isNotEmpty() && it.mediaItemCount > 0) storeMs(a.nowKey, it.currentPosition, it.duration)
            it.pause()
            it.clearMediaItems()
        }
        a.binding.videoBox.visibility = View.GONE
        a.phonePlaying = false
        a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun render() {
        bar.nowTitle.text = if (a.now.error.isNotEmpty()) a.now.error else a.now.title.ifBlank { "Nothing playing" }
        val state = when {
            a.now.error.isNotEmpty() -> "Check the screen"
            a.now.title.isNotEmpty() -> if (a.now.paused) "Paused" else "Playing"
            a.output.kind == "tv" && a.connectedBase != null && !a.tvOnline -> "TV browser offline"
            else -> "Ready"
        }
        bar.nowState.text = state
        val pulsing = a.now.title.isNotEmpty() && !a.now.paused && a.now.error.isEmpty()
        bar.nowDot.visibility = if (pulsing) View.VISIBLE else View.GONE
        val outLive = a.output.kind == "dlna" || (a.output.kind == "tv" && a.tvOnline) || (a.output.kind == "phone" && a.phonePlaying)
        bar.outDot.visibility = if (outLive) View.VISIBLE else View.GONE
        bar.playOnName.text = a.output.name.ifBlank { "TV browser" }
        val staleRenderer = a.output.kind == "dlna" && a.output.av.isNotEmpty() && a.output.av !in a.confirmedAv
        bar.playOnName.alpha = if (staleRenderer || (a.connectedBase != null && !a.nastvConfirmed && a.output.kind == "tv")) 0.45f else 1f
        val playing = a.now.title.isNotEmpty() && !a.now.paused
        bar.btnPlay.text = if (playing) "Pause" else "Play"
        bar.posText.text = Format.time(a.now.pos)
        bar.durText.text = Format.time(a.now.dur)
        if (!a.seeking) {
            bar.seek.progress = if (a.now.dur > 0) ((a.now.pos / a.now.dur) * 1000).toInt().coerceIn(0, 1000) else 0
        }
        if (VolumeHold.showPolled(System.currentTimeMillis(), a.volumeHoldUntil, a.volumeDragging)) {
            bar.volume.progress = a.now.volume ?: 50
        }
        applyCaps()
        syncCastNotice()
    }

    fun askResume(entry: WatchProgress.Entry, onPlay: (Double) -> Unit) {
        val resume = "Resume (" + WatchProgress.clock(entry.positionSec) + ")"
        AlertDialog.Builder(a)
            .setTitle(entry.title.ifBlank { "Continue" })
            .setMessage(WatchProgress.stoppedAt(entry.positionSec))
            .setPositiveButton(resume) { _, _ -> onPlay(entry.positionSec) }
            .setNegativeButton("Play from start") { _, _ -> onPlay(0.0) }
            .setNeutralButton(if (entry.watched) "Mark unwatched" else "Mark watched") { _, _ ->
                val key = entry.key.ifBlank { WatchProgress.key(entry.source, entry.ref) }
                val current = a.progressMap[key] ?: entry.copy(key = key)
                a.progressMap[key] = WatchProgress.mark(current, !current.watched, System.currentTimeMillis())
                saveProgress()
                a.continueSig = ""
                a.browse.renderContinue()
            }
            .show()
    }

    fun resumeProgress(entry: WatchProgress.Entry, startAt: Double) {
        if (entry.source == "dlna") {
            if (entry.url.isBlank()) {
                a.show("Play that item from the server list again.")
                return
            }
            beginPlay(Entry(false, entry.ref, entry.title.ifBlank { "Video" }, entry.url), startAt)
            return
        }
        val base = a.connectedBase
        if (base == null) {
            a.show("Connect a NasTV server. This phone will not play the file.")
            return
        }
        val known = a.browse.findLibraryId(entry.ref)
        if (known.isNotEmpty()) {
            sendFile(a.browse.fileRowFor(entry.title, entry.ref, known, entry.title), startAt)
            return
        }
        val slash = entry.ref.lastIndexOf('/')
        val dir = if (slash < 0) "" else entry.ref.substring(0, slash)
        val name = if (slash < 0) entry.ref else entry.ref.substring(slash + 1)
        a.io.execute {
            try {
                val page = NasClient.files(base, dir, "name", false)
                val item = page.items.firstOrNull { it.name == name && it.id.isNotEmpty() }
                a.ui {
                    if (item == null) a.show("That file is not in the share anymore.")
                    else sendFile(Row.File(item, dir), startAt)
                }
            } catch (e: Exception) {
                a.ui { a.show(e.message ?: "Could not open the file.") }
            }
        }
    }

    private fun notePlayback(pos: Double, dur: Double) {
        val ref = a.playingRef ?: return
        if (pos < 1 && ref.startAt > WatchProgress.CONTINUE_AFTER && System.currentTimeMillis() - ref.started < 8000) return
        val key = WatchProgress.key(ref.source, ref.id)
        a.progressMap[key] = WatchProgress.note(
            a.progressMap[key], ref.source, ref.id, ref.title, ref.url, pos, dur, System.currentTimeMillis(),
        )
        saveProgress()
        a.browse.renderContinue()
    }

    private fun restartIfWatched(key: String) {
        val cur = a.progressMap[key] ?: return
        if (!cur.watched) return
        a.progressMap[key] = WatchProgress.restart(cur, System.currentTimeMillis())
        saveProgress()
        a.continueSig = ""
        a.browse.renderContinue()
    }

    private fun saveProgress() {
        a.prefs.edit().putString("progress", WatchProgress.encode(a.progressMap.values)).apply()
    }

    private fun syncCastNotice() {
        val casting = a.output.kind == "dlna" || (a.output.kind == "tv" && a.connectedBase != null)
        val activeCast = casting && a.now.title.isNotEmpty() && !a.now.ended
        if (!activeCast) {
            if (a.castShown.isNotEmpty()) {
                a.castShown = ""
                CastSessionService.dismiss(a)
            }
            return
        }
        val token = a.now.title + "|" + a.output.name + "|" + (!a.now.paused)
        if (token == a.castShown) return
        a.castShown = token
        CastSessionService.show(a, a.now.title, a.output.name.ifBlank { "TV" }, !a.now.paused)
    }

    private fun savedSec(key: String): Double {
        if (key.isEmpty()) return 0.0
        return a.prefs.getLong(posKey(key), 0L) / 1000.0
    }

    private fun storeSec(key: String, pos: Double, dur: Double) {
        storeMs(key, (pos * 1000).toLong(), if (dur > 0) (dur * 1000).toLong() else C.TIME_UNSET)
    }

    private fun storeMs(key: String, pos: Long, dur: Long) {
        if (key.isEmpty()) return
        val edit = a.prefs.edit()
        if (dur > 0 && (pos < 10_000 || pos > dur - 30_000)) edit.remove(posKey(key)) else edit.putLong(posKey(key), pos)
        edit.apply()
    }

    private fun posKey(key: String) = "pos:$key"

    fun askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        val granted = a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) a.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41)
    }
}
