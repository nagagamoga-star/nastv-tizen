package au.nastv.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    private val io = Executors.newCachedThreadPool()
    private val poll = Executors.newSingleThreadScheduledExecutor()
    private val prefs by lazy { getSharedPreferences("nastv", MODE_PRIVATE) }

    private lateinit var list: ListView
    private lateinit var statusLine: TextView
    private lateinit var statusBusy: ProgressBar
    private lateinit var btnRetry: Button
    private var retryAction: (() -> Unit)? = null
    private lateinit var crumb: TextView
    private lateinit var folderLine: TextView
    private lateinit var sortRow: View
    private lateinit var btnFiles: Button
    private lateinit var btnPhone: Button
    private lateinit var btnMovies: Button
    private lateinit var btnShows: Button
    private lateinit var btnServers: Button
    private lateinit var btnNastv: Button
    private lateinit var continueBox: View
    private lateinit var continueRow: LinearLayout
    private lateinit var videoBox: View
    private lateinit var video: PlayerView
    private lateinit var nowTitle: TextView
    private lateinit var nowState: TextView
    private lateinit var nowDot: View
    private lateinit var outDot: View
    private lateinit var playOnName: TextView
    private lateinit var btnPlay: Button
    private lateinit var seek: SeekBar
    private lateinit var volume: SeekBar
    private lateinit var posText: TextView
    private lateinit var durText: TextView

    private var player: Player? = null // whichever player is active: local ExoPlayer or CastPlayer
    private var exoPlayer: ExoPlayer? = null
    private var castPlayer: CastPlayer? = null
    private var castContext: CastContext? = null
    private var alive = true
    private var mode = "dlna"
    private var fileSort = "name"
    private var fileDesc = false
    private var server: Server? = null
    private val stack = ArrayList<Crumb>()
    private var rows: List<Row> = emptyList()
    private var selected = -1
    private var loadSeq = 0
    private val localItems = java.util.concurrent.ConcurrentHashMap<String, LocalItem>()
    private val localByToken = java.util.concurrent.ConcurrentHashMap<String, LocalItem>()
    private val localHttp = LocalHttp { token -> localSource(token) }
    private val localSecret: String by lazy {
        prefs.getString("localSecret", null)
            ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("localSecret", it).apply() }
    }
    private val cmdSeq = AtomicInteger()

    @Volatile private var connectedBase: String? = null
    private var sse: NasClient.Events? = null
    private var tvOnline = false
    private var outputRevSeen = -1

    private var renderers: List<Renderer> = emptyList()
    private var localFound: List<Renderer> = emptyList()
    private var serverFound: List<Renderer> = emptyList()
    private var refreshing = false

    @Volatile private var output = Output(id = "tv", kind = "tv", name = "TV browser")
    private var history: List<String> = emptyList()
    private var lastDlna: Entry? = null
    private var nowKey = ""
    private var phonePlaying = false
    private var library: LibraryPage? = null
    private val progressMap = LinkedHashMap<String, WatchProgress.Entry>()
    private var playingRef: PlayingRef? = null
    private var continueSig = ""
    private var castShown = ""
    @Volatile private var watching = false
    private var watchGen = 0

    private var now = Now()
    private var seeking = false
    @Volatile private var volumeDragging = false
    @Volatile private var volumeHoldUntil = 0L
    @Volatile private var transportHoldUntil = 0L

    private var sheet: android.app.Dialog? = null
    private var sheetList: ListView? = null
    private var sheetMsg: TextView? = null
    private val sheetAdapter = SheetAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bind()
        restore()
        loadProgress()
        wire()
        renderContinue()
        val castFilter = IntentFilter().apply {
            addAction(CastNotice.ACTION_PLAY_PAUSE)
            addAction(CastNotice.ACTION_STOP)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(castRx, castFilter, RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(castRx, castFilter)
        askNotifications()
        poll.scheduleAtFixedRate({ tick() }, 1, 1, TimeUnit.SECONDS)
        val saved = savedServer()
        if (saved != null) openServer(saved)
        scan(showPicker = saved == null)
        connectedBase?.let { connectServer(it, announce = false) }
        if (connectedBase == null && !prefs.getBoolean("nastvNoAuto", false)) autoFindNastv(silent = true)
    }

    override fun onDestroy() {
        alive = false
        watching = false
        watchGen++
        sse?.close()
        sheet?.dismiss()
        video.player = null
        exoPlayer?.release()
        exoPlayer = null
        castPlayer?.setSessionAvailabilityListener(null)
        castPlayer?.release()
        castPlayer = null
        player = null
        poll.shutdownNow()
        io.shutdownNow()
        localHttp.stop()
        try {
            unregisterReceiver(castRx)
        } catch (_: Exception) {
            // already unregistered
        }
        CastSessionService.dismiss(this)
        super.onDestroy()
    }

    private val castRx = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                CastNotice.ACTION_PLAY_PAUSE -> togglePlay()
                CastNotice.ACTION_STOP -> stopPlayback()
            }
        }
    }

    private fun bind() {
        list = findViewById(R.id.list)
        statusLine = findViewById(R.id.status)
        statusBusy = findViewById(R.id.statusBusy)
        btnRetry = findViewById(R.id.btnRetry)
        btnRetry.setOnClickListener { retryAction?.invoke() }
        crumb = findViewById(R.id.crumb)
        folderLine = findViewById(R.id.folderLine)
        sortRow = findViewById(R.id.sortRow)
        btnFiles = findViewById(R.id.btnFiles)
        btnPhone = findViewById(R.id.btnPhone)
        btnMovies = findViewById(R.id.btnMovies)
        btnShows = findViewById(R.id.btnShows)
        btnServers = findViewById(R.id.btnServers)
        btnNastv = findViewById(R.id.btnNastv)
        continueBox = findViewById(R.id.continueBox)
        continueRow = findViewById(R.id.continueRow)
        videoBox = findViewById(R.id.videoBox)
        video = findViewById(R.id.video)
        video.useController = false
        setupCast()
        nowTitle = findViewById(R.id.nowTitle)
        nowState = findViewById(R.id.nowState)
        nowDot = findViewById(R.id.nowDot)
        outDot = findViewById(R.id.outDot)
        playOnName = findViewById(R.id.playOnName)
        btnPlay = findViewById(R.id.btnPlay)
        seek = findViewById(R.id.seek)
        volume = findViewById(R.id.volume)
        posText = findViewById(R.id.posText)
        durText = findViewById(R.id.durText)
        list.adapter = BrowseAdapter()
    }

    private fun wire() {
        btnFiles.setOnClickListener { showFiles() }
        btnMovies.setOnClickListener { showLibrary("movies") }
        btnShows.setOnClickListener { showLibrary("shows") }
        btnPhone.setOnClickListener { showPhone() }
        btnServers.setOnClickListener {
            if (mode != "dlna") showDlna() else scan(showPicker = true)
        }
        btnNastv.setOnClickListener { askServer() }
        findViewById<View>(R.id.btnPlayOn).setOnClickListener {
            if (sheet?.isShowing == true) sheet?.dismiss() else openSheet()
        }
        findViewById<Button>(R.id.btnBack10).setOnClickListener { seekBy(-10.0) }
        findViewById<Button>(R.id.btnFwd30).setOnClickListener { seekBy(30.0) }
        btnPlay.setOnClickListener { togglePlay() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopPlayback() }
        findViewById<Button>(R.id.btnCloseVideo).setOnClickListener {
            silenceLocal()
            now = Now()
            renderPlayer()
        }
        findViewById<Button>(R.id.sortName).setOnClickListener { setSort("name") }
        findViewById<Button>(R.id.sortDate).setOnClickListener { setSort("date") }
        findViewById<Button>(R.id.sortSize).setOnClickListener { setSort("size") }
        list.setOnItemClickListener { _, _, pos, _ -> onRow(pos) }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                seeking = true
                if (now.dur > 0) posText.text = fmtT(progress / 1000.0 * now.dur)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                if (now.dur > 0) seekTo(bar.progress / 1000.0 * now.dur)
            }
        })
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                volumeDragging = true
                volumeHoldUntil = VolumeHold.until(System.currentTimeMillis())
                now.volume = progress
            }
            override fun onStartTrackingTouch(bar: SeekBar) {
                volumeDragging = true
                volumeHoldUntil = VolumeHold.until(System.currentTimeMillis())
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                volumeDragging = false
                commitVolume(bar.progress)
            }
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (videoBox.visibility == View.VISIBLE) {
                    silenceLocal()
                    now = Now()
                    renderPlayer()
                    return
                }
                if (stack.size > 1) {
                    stack.removeAt(stack.size - 1)
                    load()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        renderPlayer()
        markMode()
    }

    private fun restore() {
        history = prefs.getString("outHist", "").orEmpty().split('\n').filter { it.isNotEmpty() }.takeLast(Rank.HISTORY)
        val kind = prefs.getString("outKind", "tv").orEmpty()
        output = Output(
            id = prefs.getString("outId", kind).orEmpty().ifEmpty { kind },
            kind = if (kind == "dlna" || kind == "phone" || kind == "tv") kind else "tv",
            name = prefs.getString("outName", null) ?: defaultName(kind),
            av = prefs.getString("outAv", "").orEmpty(),
            rc = prefs.getString("outRc", "").orEmpty(),
            avType = prefs.getString("outAvType", "").orEmpty(),
            rcType = prefs.getString("outRcType", "").orEmpty(),
        )
        if (output.kind == "dlna" && output.av.isEmpty()) output = Output(id = "tv", kind = "tv", name = "TV browser")
        val saved = prefs.getString("nastvUrl", null)
        if (!saved.isNullOrBlank()) {
            connectedBase = try {
                Lan.origin(saved)
            } catch (_: Exception) {
                null
            }
        }
        markNastv()
    }

    private fun savedServer(): Server? {
        val ctl = prefs.getString("ctl", null) ?: return null
        return Server(
            prefs.getString("name", "Home NAS").orEmpty(),
            ctl,
            prefs.getString("st", "urn:schemas-upnp-org:service:ContentDirectory:1").orEmpty(),
            prefs.getString("host", "").orEmpty(),
        )
    }

    private fun saveOutput() {
        prefs.edit()
            .putString("outId", output.id)
            .putString("outKind", output.kind)
            .putString("outName", output.name)
            .putString("outAv", output.av)
            .putString("outRc", output.rc)
            .putString("outAvType", output.avType)
            .putString("outRcType", output.rcType)
            .putString("outHist", history.joinToString("\n"))
            .apply()
    }

    private fun ui(block: () -> Unit) {
        if (!alive) return
        runOnUiThread { if (alive && !isFinishing) block() }
    }

    /** Hints and warnings: warn colour, no spinner, no Retry. */
    private fun show(text: String?) = setStatus(text.orEmpty(), R.color.warn, busy = false, retry = null)

    /** Work in progress: muted colour with a spinner. */
    private fun showBusy(text: String) = setStatus(text, R.color.muted, busy = true, retry = null)

    /** A failure the user can retry: warn colour and a Retry button. */
    private fun showError(text: String, retry: (() -> Unit)?) = setStatus(text, R.color.warn, busy = false, retry = retry)

    private fun setStatus(text: String, colorRes: Int, busy: Boolean, retry: (() -> Unit)?) {
        statusLine.text = text
        statusLine.setTextColor(color(colorRes))
        statusBusy.visibility = if (busy && text.isNotEmpty()) View.VISIBLE else View.GONE
        retryAction = retry
        btnRetry.visibility = if (retry != null && text.isNotEmpty()) View.VISIBLE else View.GONE
    }

    /* ---- NasTV server ---- */

    private fun askServer() {
        val input = EditText(this)
        input.hint = "http://192.168.1.10:8080"
        input.setText(connectedBase.orEmpty())
        input.inputType = InputType.TYPE_TEXT_VARIATION_URI
        input.setSingleLine()
        AlertDialog.Builder(this)
            .setTitle("NasTV server")
            .setMessage("Address of the computer running NasTV. The phone only sends commands.")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) return@setPositiveButton
                val origin = try {
                    Lan.origin(raw)
                } catch (e: Exception) {
                    show(e.message ?: "bad url")
                    return@setPositiveButton
                }
                prefs.edit().remove("nastvNoAuto").apply()
                connectServer(origin, announce = true)
            }
            .setNeutralButton("Forget") { _, _ -> forgetServer() }
            .setNegativeButton("Find automatically") { _, _ -> autoFindNastv(silent = false) }
            .show()
    }

    private fun connectServer(origin: String, announce: Boolean) {
        show(if (announce) "Connecting..." else "")
        io.execute {
            try {
                val st = NasClient.status(origin)
                ui {
                    connectedBase = origin
                    prefs.edit().putString("nastvUrl", origin).apply()
                    markNastv()
                    applyRemote(st, fromUserHold = false)
                    startSse()
                    if (announce) show("")
                    refreshOutputs()
                }
            } catch (_: Exception) {
                ui {
                    connectedBase = origin
                    prefs.edit().putString("nastvUrl", origin).apply()
                    markNastv()
                    show("Cannot reach the NasTV server.")
                    startSse()
                }
            }
        }
    }

    private fun autoFindNastv(silent: Boolean) {
        if (!silent) show("Looking for a NasTV server on this Wi-Fi...")
        io.execute {
            val found = try {
                NasTvFinder.find(this)
            } catch (_: Exception) {
                emptyList()
            }
            ui {
                when {
                    found.isEmpty() -> {
                        if (!silent) show("No NasTV server found. Is it running on this Wi-Fi? Enter its address instead.")
                    }
                    found.size == 1 -> {
                        prefs.edit().remove("nastvNoAuto").apply()
                        connectServer(found[0], announce = true)
                    }
                    else -> AlertDialog.Builder(this)
                        .setTitle("NasTV servers found")
                        .setItems(found.toTypedArray()) { _, i ->
                            prefs.edit().remove("nastvNoAuto").apply()
                            connectServer(found[i], announce = true)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
        }
    }

    private fun forgetServer() {
        sse?.close()
        sse = null
        connectedBase = null
        tvOnline = false
        serverFound = emptyList()
        renderers = Renderers.dedupe(localFound, serverFound)
        prefs.edit().remove("nastvUrl").putBoolean("nastvNoAuto", true).apply()
        markNastv()
        if (mode == "files") showDlna()
        renderPlayer()
        renderSheet()
    }

    private fun startSse() {
        val base = connectedBase ?: return
        sse?.close()
        val events = NasClient.Events(base, onStatus = { st -> ui { applyRemote(st, fromUserHold = true) } }, onDown = {
            ui {
                if (tvOnline && mode == "files" && output.kind == "tv") {
                    show("TV player disconnected. This phone will not play the file.")
                }
                tvOnline = false
                renderPlayer()
                renderSheet()
            }
        })
        sse = events
        events.start()
    }

    private fun markNastv() {
        btnNastv.setTextColor(color(if (connectedBase != null) R.color.accent else R.color.fg))
    }

    /* ---- library ---- */

    private fun showFiles() {
        if (connectedBase == null) {
            askServer()
            return
        }
        mode = "files"
        selected = -1
        if (output.kind == "phone") silenceLocal()
        sortRow.visibility = View.VISIBLE
        markMode()
        markSort()
        stack.clear()
        stack.add(Crumb("", "Files"))
        renderPlayer()
        renderSheet()
        load()
    }

    private fun showDlna() {
        mode = "dlna"
        selected = -1
        sortRow.visibility = View.GONE
        folderLine.visibility = View.GONE
        markMode()
        renderPlayer()
        renderSheet()
        val srv = server
        if (srv != null) {
            stack.clear()
            stack.add(Crumb("0", srv.name))
            load()
        } else {
            stack.clear()
            rows = emptyList()
            (list.adapter as BaseAdapter).notifyDataSetChanged()
            crumb.text = ""
            scan(showPicker = true)
        }
    }

    private fun mediaPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(android.Manifest.permission.READ_MEDIA_VIDEO, android.Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun hasMediaAccess() = mediaPermissions().all {
        checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 41) return
        if (requestCode != 77) return
        if (hasMediaAccess()) showPhone() else show("Allow access to videos and music to browse this phone.")
    }

    private fun showPhone() {
        if (!hasMediaAccess()) {
            requestPermissions(mediaPermissions(), 77)
            return
        }
        mode = "phone"
        selected = -1
        sortRow.visibility = View.GONE
        folderLine.visibility = View.GONE
        markMode()
        stack.clear()
        stack.add(Crumb("", "Phone"))
        renderPlayer()
        renderSheet()
        load()
    }

    private fun localSource(token: String): LocalSource? {
        val item = localByToken[token] ?: return null
        val uri = Uri.parse(item.uri)
        val len = try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: return null
        } catch (_: Exception) {
            return null
        }
        val length = if (len >= 0) len else item.size
        return LocalSource(length, item.mime) { offset ->
            val afd = contentResolver.openAssetFileDescriptor(uri, "r") ?: throw java.io.IOException("gone")
            val input = java.io.FileInputStream(afd.fileDescriptor)
            input.channel.position(afd.startOffset + offset)
            object : java.io.FilterInputStream(input) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        afd.close()
                    }
                }
            }
        }
    }

    private fun localEntry(item: LocalItem, ip: String?, port: Int): Entry {
        val token = LocalHttp.token(localSecret, item.id)
        localByToken[token] = item
        localItems[item.id] = item
        val url = if (ip != null) "http://$ip:$port/m/$token" else "local://$token"
        return Entry(false, item.id, item.title, url, item.size, null, item.mime, item.kind)
    }

    private fun loadPhone() {
        val cur = stack.lastOrNull() ?: return
        val seq = ++loadSeq
        crumb.text = stack.joinToString(" / ") { it.title }
        sortRow.visibility = View.GONE
        folderLine.visibility = View.GONE
        show("Loading...")
        io.execute {
            try {
                val groups = LocalMedia.group(LocalMedia.list(this))
                val ip = LocalIp.find()
                val port = if (ip != null) localHttp.start() else 0
                val built: List<Row> = if (cur.key.isEmpty()) {
                    groups.map { (name, files) -> Row.Dir("$name  (${files.size})", name) }
                } else {
                    groups[cur.key].orEmpty().map { Row.Dlna(localEntry(it, ip, port)) }
                }
                ui {
                    if (seq != loadSeq) return@ui
                    selected = -1
                    rows = built
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
                    show(if (built.isEmpty()) "No videos or music found on this phone." else "")
                    list.requestFocus()
                }
            } catch (e: Exception) {
                ui { if (seq == loadSeq) show("Could not read phone media: " + (e.message ?: "error")) }
            }
        }
    }

    private fun markMode() {
        btnFiles.setTextColor(color(if (mode == "files") R.color.accent else R.color.fg))
        btnMovies.setTextColor(color(if (mode == "movies") R.color.accent else R.color.fg))
        btnShows.setTextColor(color(if (mode == "shows") R.color.accent else R.color.fg))
        btnPhone.setTextColor(color(if (mode == "phone") R.color.accent else R.color.fg))
        btnServers.setTextColor(color(if (mode == "dlna") R.color.accent else R.color.fg))
        sortRow.visibility = if (mode == "files") View.VISIBLE else View.GONE
    }

    private fun setSort(key: String) {
        if (fileSort == key) fileDesc = !fileDesc else {
            fileSort = key
            fileDesc = key != "name"
        }
        markSort()
        if (mode == "files") load()
    }

    private fun markSort() {
        for ((id, key) in listOf(R.id.sortName to "name", R.id.sortDate to "date", R.id.sortSize to "size")) {
            findViewById<Button>(id).setTextColor(color(if (fileSort == key) R.color.accent else R.color.fg))
        }
    }

    private fun scan(showPicker: Boolean) {
        if (showPicker) showBusy("Scanning the network...")
        io.execute {
            val found = try {
                Upnp.discover(this)
            } catch (_: Exception) {
                Scan(emptyList(), emptyList())
            }
            ui {
                localFound = found.renderers
                renderers = Renderers.dedupe(localFound, serverFound)
                renderSheet()
                if (!showPicker) return@ui
                if (found.servers.size == 1) {
                    show("")
                    openServer(found.servers[0])
                    return@ui
                }
                if (found.servers.isEmpty()) {
                    showError("No media server found automatically.") { scan(showPicker = true) }
                } else {
                    show("")
                }
                val labels = found.servers.map { it.name + "  (" + it.host + ")" } + "Enter IP address..."
                AlertDialog.Builder(this)
                    .setTitle("Media server")
                    .setItems(labels.toTypedArray()) { _, i ->
                        if (i < found.servers.size) openServer(found.servers[i]) else askManual()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun askManual() {
        val input = EditText(this)
        input.hint = "192.168.1.10 or 192.168.1.10:9000"
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.setSingleLine()
        AlertDialog.Builder(this)
            .setTitle("NAS address")
            .setView(input)
            .setPositiveButton("Connect") { _, _ -> connectManual(input.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun connectManual(addr: String) {
        if (addr.isEmpty()) return
        val host = addr.substringBefore(":")
        val given = addr.substringAfter(":", "").toIntOrNull()
        try {
            Lan.assertLan("http://$host:${given ?: 9}/")
        } catch (e: Exception) {
            show(e.message ?: "bad url")
            return
        }
        val ports = if (given != null) listOf(given) else listOf(9000, 50001, 8200)
        showBusy("Looking for a media server...")
        io.execute {
            for (p in ports) {
                val s = try {
                    Upnp.probe(host, p)
                } catch (_: Exception) {
                    null
                }
                if (s != null) {
                    ui { show(""); openServer(s) }
                    return@execute
                }
            }
            ui { showError("No DLNA server found. Check the IP and that DLNA is on.") { askManual() } }
        }
    }

    private fun openServer(s: Server) {
        server = s
        mode = "dlna"
        prefs.edit().putString("ctl", s.ctl).putString("name", s.name).putString("st", s.st)
            .putString("host", s.host).apply()
        stack.clear()
        stack.add(Crumb("0", s.name))
        markMode()
        load()
    }

    private fun load() {
        renderContinue()
        when (mode) {
            "files" -> loadFiles()
            "phone" -> loadPhone()
            "movies", "shows" -> if (library == null || stack.size <= 1) loadLibrary() else renderLibrary()
            else -> loadDlna()
        }
    }

    private fun showLibrary(which: String) {
        if (connectedBase == null) {
            askServer()
            return
        }
        mode = which
        selected = -1
        if (output.kind == "phone") silenceLocal()
        sortRow.visibility = View.GONE
        folderLine.visibility = View.GONE
        markMode()
        stack.clear()
        stack.add(Crumb("", if (which == "movies") "Movies" else "Shows"))
        library = null
        renderPlayer()
        renderSheet()
        load()
    }

    private fun loadLibrary() {
        val base = connectedBase ?: return
        val seq = ++loadSeq
        val cur = stack.lastOrNull()
        crumb.text = stack.joinToString(" / ") { it.title }
        showBusy("Loading...")
        val refresh = stack.size <= 1
        io.execute {
            try {
                val page = NasClient.library(base, refresh)
                ui {
                    if (seq != loadSeq) return@ui
                    library = page
                    if (cur != null) renderLibrary()
                }
            } catch (e: Exception) {
                ui { if (seq == loadSeq) showError(Friendly.browseError(e)) { load() } }
            }
        }
    }

    private fun renderLibrary() {
        val page = library
        crumb.text = stack.joinToString(" / ") { it.title }
        sortRow.visibility = View.GONE
        folderLine.visibility = View.GONE
        if (page == null) return
        if (!page.configured) {
            rows = emptyList()
            (list.adapter as BaseAdapter).notifyDataSetChanged()
            show(page.error.ifBlank { "The file share is not configured on this server." })
            return
        }
        val cur = stack.lastOrNull() ?: return
        rows = when {
            mode == "movies" && stack.size == 1 -> page.movies.map { movieRow(it) }
            mode == "shows" && stack.size == 1 -> page.shows.mapIndexed { index, show ->
                Row.Dir(show.title, "s:$index")
            }
            cur.key.startsWith("s:") && !cur.key.contains(":n:") -> {
                val show = page.shows.getOrNull(cur.key.removePrefix("s:").toIntOrNull() ?: -1)
                show?.seasons?.mapIndexed { index, season ->
                    Row.Dir(season.label.ifBlank { "Season ${season.season}" }, cur.key + ":n:$index")
                }.orEmpty()
            }
            cur.key.contains(":n:") -> {
                val showIndex = cur.key.substringAfter("s:").substringBefore(":n:").toIntOrNull() ?: -1
                val seasonIndex = cur.key.substringAfter(":n:").toIntOrNull() ?: -1
                val season = page.shows.getOrNull(showIndex)?.seasons?.getOrNull(seasonIndex)
                season?.episodes?.map { episodeRow(it) }.orEmpty()
            }
            else -> emptyList()
        }
        selected = -1
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        show(if (rows.isEmpty()) "Nothing in this list." else "")
    }

    private fun movieRow(movie: LibraryMovie): Row.File {
        val title = if (movie.year != null) movie.title + "  " + movie.year else movie.title
        val shown = title.ifBlank { movie.name }
        return fileRow(shown, movie.path, movie.id, shown)
    }

    private fun episodeRow(ep: LibraryEpisode): Row.File {
        val label = ep.title.ifBlank { ep.name }
        return fileRow(label, ep.path, ep.id, label)
    }

    private fun fileRow(label: String, path: String, id: String, title: String): Row.File {
        val slash = path.lastIndexOf('/')
        val dir = if (slash < 0) "" else path.substring(0, slash)
        val name = if (slash < 0) path else path.substring(slash + 1)
        return Row.File(FileItem(name, "file", "video", 0, id, emptyList(), FileInfo(title = title.ifBlank { label })), dir)
    }

    private fun loadDlna() {
        val srv = server ?: return
        val cur = stack.lastOrNull() ?: return
        val seq = ++loadSeq
        crumb.text = stack.joinToString(" / ") { it.title }
        sortRow.visibility = View.GONE
        folderLine.visibility = View.GONE
        showBusy("Loading...")
        io.execute {
            try {
                val items = Upnp.browse(srv, cur.key).sortedBy { !it.isDir }
                ui {
                    if (seq != loadSeq) return@ui
                    selected = -1
                    rows = items.map { if (it.isDir) Row.Dir(it.title, it.id) else Row.Dlna(it) }
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
                    show(if (items.isEmpty()) "Nothing playable in this folder." else "")
                    list.requestFocus()
                }
            } catch (e: Exception) {
                ui { if (seq == loadSeq) showError(Friendly.browseError(e)) { load() } }
            }
        }
    }

    private fun loadFiles() {
        val base = connectedBase ?: return
        val cur = stack.lastOrNull() ?: return
        val seq = ++loadSeq
        crumb.text = stack.joinToString(" / ") { it.title }
        sortRow.visibility = View.VISIBLE
        folderLine.visibility = View.GONE
        showBusy("Loading...")
        val sort = fileSort
        val desc = fileDesc
        io.execute {
            try {
                val page = NasClient.files(base, cur.key, sort, desc)
                ui {
                    if (seq != loadSeq) return@ui
                    if (!page.configured) {
                        rows = emptyList()
                        (list.adapter as BaseAdapter).notifyDataSetChanged()
                        show(page.error.ifBlank { "The file share is not configured on this server." })
                        return@ui
                    }
                    selected = -1
                    if (page.folderTitle.isNotBlank()) {
                        folderLine.visibility = View.VISIBLE
                        folderLine.text = page.folderTitle
                    }
                    rows = page.items.map { item ->
                        if (item.type == "dir") Row.Dir(item.name, joinRel(cur.key, item.name))
                        else Row.File(item, cur.key)
                    }
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
                    show(if (page.items.isEmpty()) "This folder is empty." else "")
                }
            } catch (e: Exception) {
                ui { if (seq == loadSeq) showError(Friendly.browseError(e)) { load() } }
            }
        }
    }

    private fun onRow(pos: Int) {
        when (val row = rows.getOrNull(pos) ?: return) {
            is Row.Dir -> {
                selected = -1
                stack.add(Crumb(row.key, row.title))
                load()
            }
            is Row.Dlna -> play(row.entry)
            is Row.File -> {
                val item = row.item
                if (item.kind == "video" && item.id.isNotEmpty()) {
                    selected = pos
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
                    considerFile(row)
                } else {
                    show(fileBlurb(item))
                }
            }
        }
    }

    /* ---- playback ---- */

    private fun play(entry: Entry) {
        if (mode == "files" || mode == "movies" || mode == "shows") return
        val ref = entry.id.ifBlank { entry.url }
        val key = WatchProgress.key("dlna", ref)
        val saved = progressMap[key]
        if (WatchProgress.askBeforePlaying(saved)) {
            askResume(saved!!) { beginPlay(entry, it) }
        } else {
            restartIfWatched(key)
            beginPlay(entry, WatchProgress.plainStart(saved, savedSec(entry.url)))
        }
    }

    private fun beginPlay(entry: Entry, startAt: Double) {
        val url = FilesRemote.localPlaybackUrl("dlna", entry.url) ?: return
        show("")
        lastDlna = entry
        nowKey = url
        val at = if (startAt.isFinite() && startAt > 0) startAt else 0.0
        playingRef = PlayingRef("dlna", entry.id.ifBlank { entry.url }, entry.title, url, at, System.currentTimeMillis())
        if (output.kind == "phone") {
            startLocal(entry, at)
            val base = connectedBase
            if (base != null) postOutput(base, output, entry, at) { }
            return
        }
        silenceLocal()
        if (url.startsWith("local://")) {
            show("Connect the phone to Wi-Fi to cast phone media. Playing on This phone works offline.")
            return
        }
        if (output.kind == "tv" && connectedBase != null && !tvOnline) {
            show("No TV page is connected. Open " + connectedBase + "/tv in the TV browser, then tap the file again.")
            return
        }
        if (output.kind == "tv" && connectedBase == null) {
            show("Connect a NasTV server to play on the TV browser.")
            return
        }
        try {
            Lan.assertLan(url)
        } catch (e: Exception) {
            show(e.message ?: "bad url")
            return
        }
        val sub = entry.sub?.takeIf { runCatching { Lan.assertLan(it) }.isSuccess }.orEmpty()
        now.title = entry.title
        now.paused = false
        now.error = ""
        now.pos = at
        transportHoldUntil = System.currentTimeMillis() + 1500
        renderPlayer()
        val base = connectedBase
        if (base != null) {
            val seq = cmdSeq.incrementAndGet()
            io.execute {
                try {
                    NasClient.post(base, "/api/output", outputBody(output, null, 0.0))
                    val body = JSONObject()
                    body.put("cmd", "load")
                    body.put("url", url)
                    body.put("title", entry.title)
                    body.put("sub", sub)
                    body.put("mime", entry.mime)
                    body.put("mediaKind", if (entry.kind == "audio") "audio" else "video")
                    body.put("start", at)
                    body.put("startAt", at)
                    body.put("target", output.kind)
                    NasClient.post(base, "/api/cmd", body.toString())
                    ui { if (seq == cmdSeq.get()) armWatch() }
                } catch (e: Exception) {
                    ui { if (seq == cmdSeq.get()) show(e.message ?: "Could not start playback.") }
                }
            }
        } else if (output.kind == "dlna") {
            directCast(entry, at)
        }
    }

    private fun considerFile(row: Row.File) {
        val ref = joinRel(row.dir, row.item.name)
        val key = WatchProgress.key("files", ref)
        val saved = progressMap[key]
        if (WatchProgress.askBeforePlaying(saved)) {
            askResume(saved!!) { sendFile(row, it) }
        } else {
            restartIfWatched(key)
            sendFile(row, WatchProgress.plainStart(saved, 0.0))
        }
    }

    private fun sendFile(row: Row.File, startAt: Double = -1.0) {
        val item = row.item
        if (output.kind == "phone") {
            show("This phone will not play the file.")
            return
        }
        val base = connectedBase
        if (base == null) {
            show("Connect a NasTV server. This phone will not play the file.")
            return
        }
        silenceLocal()
        if (output.kind == "tv" && !tvOnline) {
            show("No TV page is connected. Open $base/tv in the TV browser. This phone will not play the file.")
            return
        }
        val ref = joinRel(row.dir, item.name)
        val key = "files:" + ref
        nowKey = key
        val title = item.info?.title?.ifBlank { item.name } ?: item.name
        val start = if (startAt >= 0) startAt else savedSec(key)
        playingRef = PlayingRef("files", ref, title, "", start, System.currentTimeMillis())
        now.title = title
        now.paused = false
        now.error = ""
        now.pos = start
        transportHoldUntil = System.currentTimeMillis() + 1500
        renderPlayer()
        show("")
        val seq = cmdSeq.incrementAndGet()
        val target = output.kind
        io.execute {
            try {
                val cmd = FilesRemote.command(item.id, target, start)
                NasClient.post(base, "/api/output", outputBody(output, null, 0.0))
                val res = NasClient.post(base, "/api/cmd", cmd)
                ui {
                    if (seq != cmdSeq.get()) return@ui
                    if (target == "tv" && !res.optBoolean("playerOnline", true)) {
                        nowKey = ""
                        now = Now()
                        renderPlayer()
                        show("The TV page is not open. Open $base/tv in the TV browser. This phone will not play the file.")
                    } else {
                        armWatch()
                    }
                }
            } catch (e: Exception) {
                ui {
                    if (seq != cmdSeq.get()) return@ui
                    nowKey = ""
                    show(e.message ?: "Could not start playback.")
                }
            }
        }
    }

    private fun directCast(entry: Entry, start: Double) {
        val target = output
        if (target.kind != "dlna" || target.av.isEmpty()) return
        val url = FilesRemote.localPlaybackUrl("dlna", entry.url) ?: return
        try {
            Lan.assertLan(url)
        } catch (e: Exception) {
            show(e.message ?: "bad url")
            return
        }
        val caption = entry.sub?.takeIf { runCatching { Lan.assertLan(it) }.isSuccess }.orEmpty()
        val seq = cmdSeq.incrementAndGet()
        armWatch()
        io.execute {
            try {
                RendererControl.cast(
                    target.toRenderer(),
                    RendererProtocol.Item(url, entry.title, entry.mime, caption, entry.kind),
                    start,
                )
            } catch (e: Exception) {
                ui { if (seq == cmdSeq.get()) show(e.message ?: "renderer unreachable") }
            }
        }
    }

    private fun postOutput(base: String, item: Output, entry: Entry?, start: Double, onFail: () -> Unit) {
        val seq = cmdSeq.incrementAndGet()
        io.execute {
            try {
                NasClient.post(base, "/api/output", outputBody(item, entry, start))
            } catch (e: Exception) {
                ui {
                    if (seq != cmdSeq.get()) return@ui
                    onFail()
                    show(e.message ?: "Could not switch output.")
                }
            }
        }
    }

    private fun outputBody(item: Output, entry: Entry?, start: Double): String {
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

    private fun chooseOutput(item: Output) {
        if (item.disabled || (item.kind == "phone" && mode == "files")) {
            show("This phone will not play the file.")
            return
        }
        val prev = output
        output = item.copy(status = "", disabled = false, live = false)
        history = Rank.remember(history, item.id)
        saveOutput()
        renderPlayer()
        sheet?.dismiss()
        if (item.kind == "phone") {
            val entry = lastDlna
            if (entry != null && mode != "files") startLocal(entry)
            val base = connectedBase
            if (base != null) postOutput(base, output, if (mode == "files") null else entry, now.pos) { revert(prev) }
            return
        }
        silenceLocal()
        if (connectedBase == null && prev.kind == "dlna" && prev.av.isNotEmpty() && prev.av != item.av) {
            val previous = prev
            io.execute {
                try {
                    RendererControl.stop(previous.toRenderer())
                } catch (_: Exception) {
                    // the previous screen may already be idle
                }
            }
        }
        val base = connectedBase
        if (base != null) {
            postOutput(base, output, null, 0.0) { revert(prev) }
            if (output.kind == "dlna") armWatch()
        } else if (item.kind == "dlna") {
            val entry = lastDlna
            if (entry != null && mode != "files") directCast(entry, now.pos)
        } else if (item.kind == "tv") {
            show("Connect a NasTV server to play on the TV browser.")
        }
    }

    private fun revert(prev: Output) {
        output = prev
        saveOutput()
        renderPlayer()
    }

    private fun togglePlay() {
        if (output.kind == "phone") {
            val p = player
            if (p == null || p.mediaItemCount == 0) {
                val entry = lastDlna
                if (entry != null && mode != "files") play(entry)
                return
            }
            if (p.isPlaying) p.pause() else p.play()
            pullLocal()
            return
        }
        if (now.title.isEmpty() && (mode == "files" || mode == "movies" || mode == "shows")) {
            val row = rows.getOrNull(selected) as? Row.File ?: return
            considerFile(row)
            return
        }
        now.paused = !now.paused
        transportHoldUntil = System.currentTimeMillis() + 1500
        renderPlayer()
        val base = connectedBase
        if (base != null) {
            remoteCmd(JSONObject().put("cmd", "toggle").toString())
        } else if (output.kind == "dlna") {
            val target = output
            val pause = now.paused
            io.execute {
                try {
                    if (pause) RendererControl.pause(target.toRenderer()) else RendererControl.play(target.toRenderer())
                } catch (e: Exception) {
                    ui { show(e.message ?: "renderer unreachable") }
                }
            }
        }
    }

    private fun stopPlayback() {
        if (output.kind == "phone") {
            silenceLocal()
            now = Now()
            nowKey = ""
            playingRef = null
            renderPlayer()
            connectedBase?.let { remoteCmd(JSONObject().put("cmd", "stop").toString()) }
            return
        }
        now = Now()
        nowKey = ""
        playingRef = null
        watching = false
        watchGen++
        transportHoldUntil = System.currentTimeMillis() + 1500
        renderPlayer()
        val base = connectedBase
        if (base != null) remoteCmd(JSONObject().put("cmd", "stop").toString())
        else if (output.kind == "dlna" && output.av.isNotEmpty()) {
            val target = output
            io.execute {
                try {
                    RendererControl.stop(target.toRenderer())
                } catch (_: Exception) {
                    // the screen may already be idle
                }
            }
        }
    }

    private fun seekBy(delta: Double) = seekTo((now.pos) + delta)

    private fun seekTo(raw: Double) {
        val to = raw.coerceAtLeast(0.0)
        if (output.kind == "phone") {
            val p = player ?: return
            p.seekTo((to * 1000).toLong())
            pullLocal()
            return
        }
        now.pos = to
        transportHoldUntil = System.currentTimeMillis() + 1500
        renderPlayer()
        val base = connectedBase
        if (base != null) {
            remoteCmd(JSONObject().put("cmd", "seekto").put("to", to).toString())
        } else if (output.kind == "dlna") {
            val target = output
            io.execute {
                try {
                    RendererControl.seek(target.toRenderer(), to)
                } catch (e: Exception) {
                    ui { show(e.message ?: "renderer unreachable") }
                }
            }
        }
    }

    private fun commitVolume(level: Int) {
        val n = level.coerceIn(0, 100)
        now.volume = n
        volumeHoldUntil = VolumeHold.until(System.currentTimeMillis())
        renderPlayer()
        if (output.kind == "phone") {
            if (castActive()) {
                try {
                    castContext?.sessionManager?.currentCastSession?.volume = n / 100.0
                } catch (_: Exception) {
                    // the TV did not take the change
                }
            } else {
                player?.volume = n / 100f
            }
            return
        }
        val base = connectedBase
        if (base != null) {
            remoteCmd(JSONObject().put("cmd", "volume").put("level", n).toString())
        } else if (output.kind == "dlna" && output.rc.isNotEmpty()) {
            val target = output
            io.execute {
                try {
                    RendererControl.setVolume(target.toRenderer(), n)
                } catch (e: Exception) {
                    ui { show(e.message ?: "renderer unreachable") }
                }
            }
        }
    }

    private fun remoteCmd(json: String) {
        val base = connectedBase ?: return
        io.execute {
            try {
                NasClient.post(base, "/api/cmd", json)
            } catch (e: Exception) {
                ui { show(e.message ?: "Could not reach the NasTV server.") }
            }
        }
    }

    private fun armWatch() {
        if (output.kind == "dlna" && output.av.isNotEmpty()) {
            watchGen++
            watching = true
        }
    }

    private fun tick() {
        if (!alive) return
        if (output.kind == "phone") {
            ui { pullLocal() }
            return
        }
        // The NasTV server polls a renderer it is driving and pushes /api/events.
        // The phone polls only when it is the one talking SOAP, so a failed read
        // cannot wipe a status the server already has.
        if (connectedBase != null) return
        if (!watching || output.kind != "dlna" || output.av.isEmpty()) return
        val gen = watchGen
        val target = output
        val readVol = VolumeHold.showPolled(System.currentTimeMillis(), volumeHoldUntil, volumeDragging)
        try {
            val snap = RendererControl.snapshot(target.toRenderer(), readVol)
            ui { applySnap(gen, snap) }
        } catch (_: Exception) {
            ui {
                if (gen != watchGen) return@ui
                now.error = "renderer unreachable"
                now.paused = true
                now.transport = "ERROR"
                renderPlayer()
            }
        }
    }

    private fun applySnap(gen: Int, snap: RendererControl.Snapshot) {
        if (gen != watchGen || output.kind != "dlna") return
        val holdTransport = seeking || System.currentTimeMillis() < transportHoldUntil
        if (!holdTransport) {
            now.pos = snap.pos
            now.dur = snap.dur
            now.paused = !RendererProtocol.playing(snap.state)
            now.transport = snap.state
            now.error = ""
            now.ended = snap.state == "STOPPED" && snap.dur > 0 && snap.pos >= snap.dur - 1.5
            if (nowKey.isNotEmpty()) storeSec(nowKey, now.pos, now.dur)
            notePlayback(now.pos, now.dur)
            if (now.ended && nowKey.isNotEmpty()) prefs.edit().remove(posKey(nowKey)).apply()
        }
        if (snap.volume != null && VolumeHold.showPolled(System.currentTimeMillis(), volumeHoldUntil, volumeDragging)) {
            now.volume = snap.volume
        }
        renderPlayer()
    }

    private fun applyRemote(st: RemoteStatus, fromUserHold: Boolean) {
        val was = tvOnline
        tvOnline = st.online
        if (mode == "files" && was && !tvOnline && output.kind == "tv") {
            show("TV player disconnected. This phone will not play the file.")
        }
        if (st.outputRev >= 0) {
            if (outputRevSeen >= 0 && st.outputRev != outputRevSeen && output.kind != "phone") adopt(st)
            outputRevSeen = st.outputRev
        }
        renderSheet()
        if (output.kind == "phone") {
            renderPlayer()
            return
        }
        val heldVol = !VolumeHold.showPolled(System.currentTimeMillis(), volumeHoldUntil, volumeDragging)
        val vol = if (heldVol || st.volume == null) now.volume else st.volume
        val holdTransport = fromUserHold && (seeking || System.currentTimeMillis() < transportHoldUntil)
        if (holdTransport) {
            now.volume = vol
            if (st.error.isNotEmpty()) now.error = st.error
        } else {
            now = Now(
                title = st.title, pos = st.pos, dur = st.dur, paused = st.paused, ended = st.ended,
                error = st.error, volume = vol, transport = st.transport,
            )
            if (nowKey.isNotEmpty()) storeSec(nowKey, st.pos, st.dur)
            notePlayback(st.pos, st.dur)
            if (st.ended && nowKey.isNotEmpty()) prefs.edit().remove(posKey(nowKey)).apply()
        }
        if (st.outputName.isNotEmpty() && output.kind == st.output && st.output == "dlna") {
            output = output.copy(name = st.outputName)
        }
        if (output.kind == "dlna" && st.title.isNotEmpty()) watching = true
        if (st.title.isEmpty() && st.transport == "STOPPED") {
            watching = false
        }
        renderPlayer()
    }

    private fun adopt(st: RemoteStatus) {
        output = when (st.output) {
            "tv" -> Output(id = "tv", kind = "tv", name = "TV browser")
            "phone" -> Output(id = "phone", kind = "phone", name = "This phone")
            "dlna" -> {
                val found = renderers.firstOrNull { it.av == st.outputKey }
                if (found != null) Output(
                    id = "dlna:" + found.av, kind = "dlna", name = found.name, av = found.av,
                    rc = found.rc, avType = found.avType, rcType = found.rcType,
                ) else if (st.outputKey.isNotEmpty()) Output(
                    id = "dlna:" + st.outputKey, kind = "dlna",
                    name = st.outputName.ifBlank { "DLNA renderer" }, av = st.outputKey,
                ) else output
            }
            else -> output
        }
        saveOutput()
    }

    /* ---- local player, DLNA only ---- */

    private fun startLocal(entry: Entry, startSec: Double? = null) {
        val url = FilesRemote.localPlaybackUrl("dlna", entry.url) ?: return
        val own = localItems[entry.id]
        if (own == null) {
            try {
                Lan.assertLan(url)
            } catch (e: Exception) {
                show(e.message ?: "bad url")
                return
            }
        }
        val cp = castPlayer
        if (cp != null && castActive()) {
            val castItem = castMediaItem(entry) ?: return
            nowKey = url
            lastDlna = entry
            val startCastMs = if (startSec != null) (startSec * 1000).toLong() else prefs.getLong(posKey(url), 0L)
            cp.setMediaItem(castItem, startCastMs)
            cp.prepare()
            cp.playWhenReady = true
            player = cp
            videoBox.visibility = View.GONE
            phonePlaying = true
            now.title = entry.title
            now.paused = false
            now.error = ""
            now.pos = startCastMs / 1000.0
            show("Casting to " + castName())
            renderPlayer()
            return
        }
        val p = ensurePlayer()
        player = p
        videoBox.visibility = View.VISIBLE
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
        nowKey = url
        lastDlna = entry
        val startMs = if (startSec != null) (startSec * 1000).toLong() else prefs.getLong(posKey(url), 0L)
        p.setMediaItem(item.build(), startMs)
        p.prepare()
        p.playWhenReady = true
        phonePlaying = true
        now.title = entry.title
        now.paused = false
        now.error = ""
        now.pos = startMs / 1000.0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderPlayer()
    }

    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val p = ExoPlayer.Builder(this).build()
        video.player = p
        listen(p)
        exoPlayer = p
        return p
    }

    private fun listen(p: Player) {
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                show(Friendly.playbackError(error.errorCodeName))
                phonePlaying = false
                renderPlayer()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (output.kind != "phone" || p !== player) return
                phonePlaying = isPlaying || p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_READY
                now.paused = !isPlaying
                renderPlayer()
            }
        })
    }

    /* ---- Google Cast: moves what plays on the phone onto a TV, like VLC's cast button ---- */

    private fun castActive() = castPlayer?.isCastSessionAvailable == true

    private fun setupCast() {
        val button = findViewById<androidx.mediarouter.app.MediaRouteButton>(R.id.btnCast)
        try {
            val ctx = CastContext.getSharedInstance(this)
            castContext = ctx
            CastButtonFactory.setUpMediaRouteButton(this, button)
            // keep the icon on screen even when no Cast device is found, so the chooser can say it is searching
            button.setAlwaysVisible(true)
            val cp = CastPlayer(ctx)
            listen(cp)
            cp.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                override fun onCastSessionAvailable() = ui { moveToCast() }
                override fun onCastSessionUnavailable() = ui { moveBackToPhone() }
            })
            castPlayer = cp
        } catch (_: Exception) {
            // no Google Play services on this device: hide the button
            button.visibility = View.GONE
        }
    }

    private fun castName(): String =
        castContext?.sessionManager?.currentCastSession?.castDevice?.friendlyName ?: "the TV"

    private fun castMediaItem(entry: Entry): MediaItem? {
        val url = entry.url
        if (url.startsWith("local://")) {
            show("Connect the phone to Wi-Fi to cast phone media.")
            return null
        }
        try {
            Lan.assertLan(url)
        } catch (e: Exception) {
            show(e.message ?: "bad url")
            return null
        }
        val mime = entry.mime.ifEmpty { if (entry.kind == "audio") "audio/mpeg" else "video/mp4" }
        return MediaItem.Builder()
            .setUri(url)
            .setMimeType(mime)
            .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(entry.title).build())
            .build()
    }

    /** A Cast session started: hand whatever is playing on the phone over to the TV, at the same position. */
    private fun moveToCast() {
        val cp = castPlayer ?: return
        val entry = lastDlna
        val from = player
        if (entry == null || from == null || from === cp || from.mediaItemCount == 0) {
            show("Connected to " + castName() + ". Pick a file to play on it.")
            player = cp
            return
        }
        val item = castMediaItem(entry) ?: return
        val pos = from.currentPosition
        from.pause()
        from.clearMediaItems()
        cp.setMediaItem(item, pos)
        cp.prepare()
        cp.playWhenReady = true
        player = cp
        videoBox.visibility = View.GONE
        phonePlaying = true
        now.title = entry.title
        now.paused = false
        now.error = ""
        now.pos = pos / 1000.0
        show("Casting to " + castName())
        renderPlayer()
    }

    /** The Cast session ended: carry on from the same spot on the phone. */
    private fun moveBackToPhone() {
        val cp = castPlayer ?: return
        if (player !== cp) return
        val entry = lastDlna
        val pos = if (cp.mediaItemCount > 0) cp.currentPosition else 0L
        cp.clearMediaItems()
        player = exoPlayer
        show("")
        if (entry != null && now.title.isNotEmpty() && !now.ended) startLocal(entry, pos / 1000.0)
    }

    private fun pullLocal() {
        val p = player ?: return
        if (output.kind != "phone" || seeking) return
        if (p.mediaItemCount == 0) return
        now.pos = p.currentPosition / 1000.0
        val d = p.duration
        now.dur = if (d > 0) d / 1000.0 else 0.0
        now.paused = !p.isPlaying
        now.title = now.title.ifEmpty { lastDlna?.title.orEmpty() }
        phonePlaying = p.isPlaying
        if (p.playbackState == Player.STATE_ENDED) {
            now.ended = true
            now.paused = true
            if (nowKey.isNotEmpty()) prefs.edit().remove(posKey(nowKey)).apply()
        } else if (nowKey.isNotEmpty()) {
            storeMs(nowKey, p.currentPosition, d)
            notePlayback(now.pos, now.dur)
        }
        renderPlayer()
    }

    private fun silenceLocal() {
        player?.let {
            if (nowKey.isNotEmpty() && it.mediaItemCount > 0) storeMs(nowKey, it.currentPosition, it.duration)
            it.pause()
            it.clearMediaItems()
        }
        videoBox.visibility = View.GONE
        phonePlaying = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /* ---- play on sheet ---- */

    private fun openSheet() {
        val d = android.app.Dialog(this)
        val v = layoutInflater.inflate(R.layout.play_on_sheet, null)
        d.setContentView(v)
        d.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        sheet = d
        sheetList = v.findViewById(R.id.outList)
        sheetMsg = v.findViewById(R.id.sheetMsg)
        sheetList?.adapter = sheetAdapter
        sheetList?.setOnItemClickListener { _, _, pos, _ ->
            val item = sheetAdapter.item(pos) ?: return@setOnItemClickListener
            chooseOutput(item)
        }
        v.findViewById<View>(R.id.btnRefresh).setOnClickListener { refreshOutputs() }
        d.setOnDismissListener {
            sheet = null
            sheetList = null
            sheetMsg = null
        }
        renderSheet()
        d.show()
        refreshOutputs()
    }

    /** Shown in the Play On sheet when nothing else needs saying. */
    private fun idleSheetMsg(): String =
        if (castPlayer == null) "Google Cast needs Google Play services, which this phone does not have." else ""

    private fun refreshOutputs() {
        if (refreshing) return
        refreshing = true
        sheetMsg?.text = idleSheetMsg()
        val base = connectedBase
        io.execute {
            val local = try {
                Upnp.discover(this).renderers
            } catch (_: Exception) {
                null
            }
            val remote = if (base == null) emptyList() else try {
                NasClient.renderers(base)
            } catch (_: Exception) {
                null
            }
            ui {
                if (local != null) localFound = local
                if (remote != null) serverFound = remote
                if (local == null && remote == null) {
                    sheetMsg?.text = "Refresh failed. The list is unchanged."
                } else {
                    renderers = Renderers.dedupe(localFound, serverFound)
                    sheetMsg?.text = idleSheetMsg()
                }
                refreshing = false
                renderSheet()
            }
        }
    }

    private fun outputItems(): List<Output> {
        val items = ArrayList<Output>()
        items.add(Output(
            id = "tv", kind = "tv", name = "TV browser",
            status = when {
                connectedBase == null -> "Connect a NasTV server"
                tvOnline -> "Online · /tv"
                else -> "Offline · open $connectedBase/tv on the TV"
            },
            live = tvOnline && output.kind == "tv",
        ))
        var seen = false
        for (r in renderers) {
            val on = output.kind == "dlna" && output.av == r.av
            if (on) seen = true
            val line = when {
                on && now.transport == "PLAYING" -> "Playing"
                on && now.transport == "PAUSED_PLAYBACK" -> "Paused"
                on && now.error.isNotEmpty() -> "Unreachable"
                else -> "Available"
            }
            items.add(Output(
                id = "dlna:" + r.av,
                kind = "dlna",
                name = r.name.ifBlank { "DLNA renderer" },
                av = r.av, rc = r.rc, avType = r.avType, rcType = r.rcType,
                status = line,
                live = on && !now.paused && now.title.isNotEmpty(),
            ))
        }
        if (output.kind == "dlna" && output.av.isNotEmpty() && !seen) {
            items.add(output.copy(
                id = "dlna:" + output.av,
                status = "Not seen on the last scan",
                live = false,
                disabled = false,
            ))
        }
        items.add(Output(
            id = "phone", kind = "phone", name = "This phone",
            status = if (mode == "files") "Files play on a TV, not on this phone" else "DLNA on this phone",
            disabled = mode == "files",
            live = output.kind == "phone" && phonePlaying,
        ))
        val active = if (output.kind == "dlna" && output.av.isNotEmpty()) "dlna:" + output.av else output.id.ifEmpty { output.kind }
        return Rank.rankOutputs(items, history, active) { it.id }
    }

    private fun renderSheet() {
        val view = sheetList ?: return
        sheetAdapter.items = outputItems()
        if (sheetMsg?.text.isNullOrEmpty()) sheetMsg?.text = idleSheetMsg()
        sheetAdapter.active = if (output.kind == "dlna" && output.av.isNotEmpty()) "dlna:" + output.av else output.id
        (view.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun renderPlayer() {
        nowTitle.text = if (now.error.isNotEmpty()) now.error else now.title.ifBlank { "Nothing playing" }
        val state = when {
            now.error.isNotEmpty() -> "Check the screen"
            now.title.isNotEmpty() -> if (now.paused) "Paused" else "Playing"
            output.kind == "tv" && connectedBase != null && !tvOnline -> "TV browser offline"
            else -> "Ready"
        }
        nowState.text = state
        val pulsing = now.title.isNotEmpty() && !now.paused && now.error.isEmpty()
        nowDot.visibility = if (pulsing) View.VISIBLE else View.GONE
        val outLive = output.kind == "dlna" || (output.kind == "tv" && tvOnline) || (output.kind == "phone" && phonePlaying)
        outDot.visibility = if (outLive) View.VISIBLE else View.GONE
        playOnName.text = output.name.ifBlank { "TV browser" }
        val playing = now.title.isNotEmpty() && !now.paused
        btnPlay.text = if (playing) "Pause" else "Play"
        posText.text = fmtT(now.pos)
        durText.text = fmtT(now.dur)
        if (!seeking) {
            seek.progress = if (now.dur > 0) ((now.pos / now.dur) * 1000).toInt().coerceIn(0, 1000) else 0
        }
        if (VolumeHold.showPolled(System.currentTimeMillis(), volumeHoldUntil, volumeDragging)) {
            volume.progress = now.volume ?: 50
        }
        syncCastNotice()
    }

    /* ---- continue watching and the cast notification ---- */

    private data class PlayingRef(
        val source: String,
        val id: String,
        val title: String,
        val url: String,
        val startAt: Double,
        val started: Long,
    )

    private fun loadProgress() {
        progressMap.clear()
        for (entry in WatchProgress.decode(prefs.getString("progress", "").orEmpty())) {
            progressMap[entry.key] = entry
        }
    }

    private fun saveProgress() {
        prefs.edit().putString("progress", WatchProgress.encode(progressMap.values)).apply()
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        val granted = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41)
    }

    private fun notePlayback(pos: Double, dur: Double) {
        val ref = playingRef ?: return
        if (pos < 1 && ref.startAt > WatchProgress.CONTINUE_AFTER && System.currentTimeMillis() - ref.started < 8000) return
        val key = WatchProgress.key(ref.source, ref.id)
        progressMap[key] = WatchProgress.note(
            progressMap[key], ref.source, ref.id, ref.title, ref.url, pos, dur, System.currentTimeMillis(),
        )
        saveProgress()
        renderContinue()
    }

    private fun renderContinue() {
        if (!::continueRow.isInitialized) return
        val items = WatchProgress.continuing(progressMap.values)
        val sig = items.joinToString("|") { it.key }
        continueBox.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        if (sig == continueSig && continueRow.childCount == items.size) return
        continueSig = sig
        continueRow.removeAllViews()
        for (entry in items) {
            val button = Button(this)
            button.text = (entry.title.ifBlank { "Video" }) + "\n" + WatchProgress.stoppedAt(entry.positionSec)
            button.setOnClickListener { askResume(entry) { resumeProgress(entry, it) } }
            continueRow.addView(button)
        }
    }

    /** A watched video played again starts over and counts as unwatched until it finishes again. */
    private fun restartIfWatched(key: String) {
        val cur = progressMap[key] ?: return
        if (!cur.watched) return
        progressMap[key] = WatchProgress.restart(cur, System.currentTimeMillis())
        saveProgress()
        continueSig = ""
        renderContinue()
    }

    private fun askResume(entry: WatchProgress.Entry, onPlay: (Double) -> Unit) {
        val resume = "Resume (" + WatchProgress.clock(entry.positionSec) + ")"
        AlertDialog.Builder(this)
            .setTitle(entry.title.ifBlank { "Continue" })
            .setMessage(WatchProgress.stoppedAt(entry.positionSec))
            .setPositiveButton(resume) { _, _ -> onPlay(entry.positionSec) }
            .setNegativeButton("Play from start") { _, _ -> onPlay(0.0) }
            .setNeutralButton(if (entry.watched) "Mark unwatched" else "Mark watched") { _, _ ->
                val key = entry.key.ifBlank { WatchProgress.key(entry.source, entry.ref) }
                val current = progressMap[key] ?: entry.copy(key = key)
                progressMap[key] = WatchProgress.mark(current, !current.watched, System.currentTimeMillis())
                saveProgress()
                continueSig = ""
                renderContinue()
            }
            .show()
    }

    private fun resumeProgress(entry: WatchProgress.Entry, startAt: Double) {
        if (entry.source == "dlna") {
            if (entry.url.isBlank()) {
                show("Play that item from the server list again.")
                return
            }
            beginPlay(Entry(false, entry.ref, entry.title.ifBlank { "Video" }, entry.url), startAt)
            return
        }
        val base = connectedBase
        if (base == null) {
            show("Connect a NasTV server. This phone will not play the file.")
            return
        }
        val known = findLibraryId(entry.ref)
        if (known.isNotEmpty()) {
            sendFile(fileRow(entry.title, entry.ref, known, entry.title), startAt)
            return
        }
        val slash = entry.ref.lastIndexOf('/')
        val dir = if (slash < 0) "" else entry.ref.substring(0, slash)
        val name = if (slash < 0) entry.ref else entry.ref.substring(slash + 1)
        io.execute {
            try {
                val page = NasClient.files(base, dir, "name", false)
                val item = page.items.firstOrNull { it.name == name && it.id.isNotEmpty() }
                ui {
                    if (item == null) show("That file is not in the share anymore.")
                    else sendFile(Row.File(item, dir), startAt)
                }
            } catch (e: Exception) {
                ui { show(e.message ?: "Could not open the file.") }
            }
        }
    }

    private fun findLibraryId(path: String): String {
        val page = library ?: return ""
        page.movies.firstOrNull { it.path == path }?.let { return it.id }
        for (show in page.shows) {
            for (season in show.seasons) {
                season.episodes.firstOrNull { it.path == path }?.let { return it.id }
            }
        }
        return ""
    }

    private fun syncCastNotice() {
        val casting = output.kind == "dlna" || (output.kind == "tv" && connectedBase != null)
        val active = casting && now.title.isNotEmpty() && !now.ended
        if (!active) {
            if (castShown.isNotEmpty()) {
                castShown = ""
                CastSessionService.dismiss(this)
            }
            return
        }
        val token = now.title + "|" + output.name + "|" + (!now.paused)
        if (token == castShown) return
        castShown = token
        CastSessionService.show(this, now.title, output.name.ifBlank { "TV" }, !now.paused)
    }

    /* ---- helpers ---- */

    private fun savedSec(key: String): Double {
        if (key.isEmpty()) return 0.0
        return prefs.getLong(posKey(key), 0L) / 1000.0
    }

    private fun storeSec(key: String, pos: Double, dur: Double) {
        storeMs(key, (pos * 1000).toLong(), if (dur > 0) (dur * 1000).toLong() else C.TIME_UNSET)
    }

    private fun storeMs(key: String, pos: Long, dur: Long) {
        if (key.isEmpty()) return
        val edit = prefs.edit()
        if (dur > 0 && (pos < 10_000 || pos > dur - 30_000)) edit.remove(posKey(key)) else edit.putLong(posKey(key), pos)
        edit.apply()
    }

    private fun posKey(key: String) = "pos:$key"

    private fun joinRel(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

    private fun fileBlurb(it: FileItem): String {
        val bits = ArrayList<String>()
        bits.add(it.name)
        it.info?.title?.takeIf { t -> t.isNotBlank() }?.let { bits.add(it) }
        val info = it.info
        if (info?.season != null && info.episode != null) bits.add("S%02dE%02d".format(info.season, info.episode))
        if (it.subs.isNotEmpty()) bits.add("Subtitles: " + it.subs.joinToString(", "))
        info?.plot?.takeIf { p -> p.isNotBlank() }?.let { bits.add(it) }
        return bits.joinToString(" — ")
    }

    private fun fileMeta(it: FileItem): String {
        val bits = ArrayList<String>()
        val info = it.info
        if (info?.season != null && info.episode != null) bits.add("S%02dE%02d".format(info.season, info.episode))
        if (it.subs.isNotEmpty()) bits.add("Subtitles: " + it.subs.joinToString(", "))
        val size = fmtSize(it.size)
        if (it.type != "dir" && size.isNotEmpty()) bits.add(size)
        return bits.joinToString("  ")
    }

    private fun fmtT(seconds: Double): String {
        var s = kotlin.math.floor(seconds.coerceAtLeast(0.0)).toInt()
        val h = s / 3600
        s %= 3600
        val m = s / 60
        val x = s % 60
        val sec = if (x < 10) "0$x" else "$x"
        val min = if (h > 0 && m < 10) "0$m" else "$m"
        return if (h > 0) "$h:$min:$sec" else "$m:$sec"
    }

    private fun fmtSize(b: Long): String = when {
        b <= 0 -> ""
        b >= 1_000_000_000 -> String.format("%.1f GB", b / 1e9)
        b >= 10_000_000 -> "${b / 1_000_000} MB"
        b >= 1_000_000 -> String.format("%.1f MB", b / 1e6)
        b >= 1_000 -> "${b / 1_000} KB"
        else -> "$b B"
    }

    private fun color(id: Int) = getColor(id)

    private fun defaultName(kind: String) = when (kind) {
        "phone" -> "This phone"
        "dlna" -> "DLNA renderer"
        else -> "TV browser"
    }

    private data class Crumb(val key: String, val title: String)
    private data class Now(
        var title: String = "",
        var pos: Double = 0.0,
        var dur: Double = 0.0,
        var paused: Boolean = true,
        var ended: Boolean = false,
        var error: String = "",
        var volume: Int? = null,
        var transport: String = "",
    )

    private sealed class Row {
        abstract val title: String
        abstract val meta: String
        data class Dir(override val title: String, val key: String) : Row() {
            override val meta = ""
        }
        data class Dlna(val entry: Entry) : Row() {
            override val title = entry.title
            override val meta = ""
        }
        data class File(val item: FileItem, val dir: String) : Row() {
            override val title = item.info?.title?.ifBlank { null } ?: item.name
            override val meta = ""
        }
    }

    private inner class BrowseAdapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val v = convert ?: layoutInflater.inflate(R.layout.row, parent, false)
            val row = rows[position]
            val title = v.findViewById<TextView>(R.id.title)
            val meta = v.findViewById<TextView>(R.id.meta)
            val label = if (row is Row.Dir) "▸  " + row.title else row.title
            title.text = label
            val detail = when (row) {
                is Row.Dir -> ""
                is Row.Dlna -> fmtSize(row.entry.size)
                is Row.File -> fileMeta(row.item)
            }
            if (detail.isEmpty()) {
                meta.visibility = View.GONE
            } else {
                meta.visibility = View.VISIBLE
                meta.text = detail
            }
            v.setBackgroundColor(if (position == selected) color(R.color.sel) else Color.TRANSPARENT)
            return v
        }
    }

    private inner class SheetAdapter : BaseAdapter() {
        var items: List<Output> = emptyList()
        var active: String = ""
        fun item(position: Int) = items.getOrNull(position)
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val v = convert ?: layoutInflater.inflate(R.layout.play_on_row, parent, false)
            val item = items[position]
            v.findViewById<TextView>(R.id.outName).text = item.name
            v.findViewById<TextView>(R.id.outStatus).text = item.status
            val on = item.id == active
            v.setBackgroundColor(if (on) color(R.color.accent_dim) else Color.TRANSPARENT)
            v.alpha = if (item.disabled) 0.55f else 1f
            v.findViewById<TextView>(R.id.outName).setTextColor(color(if (on) R.color.accent else R.color.fg))
            return v
        }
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
