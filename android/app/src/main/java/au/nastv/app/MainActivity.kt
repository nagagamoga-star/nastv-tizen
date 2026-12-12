package au.nastv.app

import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import au.nastv.app.databinding.ActivityMainBinding
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {
    internal val io = Executors.newCachedThreadPool()
    internal val poll = Executors.newSingleThreadScheduledExecutor()
    internal val prefs by lazy { getSharedPreferences("nastv", MODE_PRIVATE) }
    internal lateinit var binding: ActivityMainBinding

    internal var alive = true
    internal var mode = "dlna"
    internal var fileSort = "name"
    internal var fileDesc = false
    internal var phoneView = "recent"
    internal var phoneSort = "date"
    internal var phoneDesc = true
    internal var phoneKind = "all"
    internal var server: Server? = null
    internal val stack = ArrayList<Crumb>()
    internal var rows: List<Row> = emptyList()
    internal var selected = -1
    internal val selectedKeys = LinkedHashSet<String>()
    internal var selecting = false
    internal var searching = false
    internal var loadSeq = 0
    internal val localItems = ConcurrentHashMap<String, LocalItem>()
    internal val localByToken = ConcurrentHashMap<String, LocalItem>()
    internal val phoneOrigins = ConcurrentHashMap<String, Origin.Phone>()
    internal lateinit var localHttp: LocalHttp
    internal val localSecret: String by lazy {
        prefs.getString("localSecret", null)
            ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("localSecret", it).apply() }
    }
    internal val cmdSeq = AtomicInteger()

    @Volatile internal var connectedBase: String? = null
    internal var sse: NasClient.Events? = null
    internal var tvOnline = false
    internal var outputRevSeen = -1
    internal var renderers: List<Renderer> = emptyList()
    internal val confirmedAv = HashSet<String>()
    internal var localFound: List<Renderer> = emptyList()
    internal var serverFound: List<Renderer> = emptyList()

    @Volatile internal var output = Output(id = "tv", kind = "tv", name = "TV browser")
    internal var history: List<String> = emptyList()
    internal var lastDlna: Entry? = null
    internal var nowKey = ""
    internal var phonePlaying = false
    internal var library: LibraryPage? = null
    internal val filesById = LinkedHashMap<String, Pair<FileItem, String>>()
    internal val dlnaIndex = LinkedHashMap<String, Entry>()
    internal val progressMap = LinkedHashMap<String, WatchProgress.Entry>()
    internal var playingRef: PlayingRef? = null
    internal var continueSig = ""
    internal var castShown = ""

    @Volatile internal var watching = false
    internal var watchGen = 0
    internal var now = Now()
    internal var seeking = false

    @Volatile internal var volumeDragging = false
    @Volatile internal var volumeHoldUntil = 0L
    @Volatile internal var transportHoldUntil = 0L
    internal var nastvConfirmed = false
    internal var scanGen = 0
    internal lateinit var mediaRepo: LocalMediaRepository
    internal lateinit var thumbCache: ThumbCache
    internal lateinit var thumbs: ThumbLoader

    internal lateinit var discovery: DiscoveryController
    internal lateinit var browse: BrowseController
    internal lateinit var player: PlayerBarController
    internal lateinit var outputs: OutputController

    private var retryAction: (() -> Unit)? = null

    internal val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (::browse.isInitialized) browse.onDeleteResult(result.resultCode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        mediaRepo = LocalMediaRepository(this)
        thumbCache = ThumbCache(java.io.File(cacheDir, "thumbs"))
        thumbs = ThumbLoader(this, thumbCache)
        restore()
        discovery = DiscoveryController(this)
        browse = BrowseController(this)
        player = PlayerBarController(this)
        outputs = OutputController(this)
        localHttp = LocalHttp(
            origins = { token -> OriginGate.classify(token, phoneOrigins) },
            openPhone = { phone -> browse.localSource(phone) },
        )
        discovery.edgeToEdge()
        player.loadProgress()
        player.attach()
        outputs.attach()
        browse.attach()
        player.askNotifications()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (browse.onBack()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
        poll.scheduleAtFixedRate({ player.tick() }, 1, 1, TimeUnit.SECONDS)
        discovery.start()
    }

    override fun onDestroy() {
        alive = false
        watching = false
        watchGen++
        sse?.close()
        outputs.shutdown()
        player.shutdown()
        browse.shutdown()
        discovery.shutdown()
        poll.shutdownNow()
        io.shutdownNow()
        if (::localHttp.isInitialized) localHttp.stop()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 77) return
        val granted = grantResults.isNotEmpty() && grantResults.all {
            it == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        browse.onPermission(granted)
    }

    internal fun ui(block: () -> Unit) {
        if (!alive) return
        runOnUiThread { if (alive && !isFinishing) block() }
    }

    internal fun show(text: String?) = setStatus(text.orEmpty(), R.color.warn, busy = false, retry = null)

    internal fun showBusy(text: String) = setStatus(text, R.color.muted, busy = true, retry = null)

    internal fun showError(text: String, retry: (() -> Unit)?) = setStatus(text, R.color.warn, busy = false, retry = retry)

    internal fun color(id: Int) = getColor(id)

    private fun setStatus(text: String, colorRes: Int, busy: Boolean, retry: (() -> Unit)?) {
        binding.status.text = text
        binding.status.setTextColor(color(colorRes))
        binding.statusBusy.visibility = if (busy && text.isNotEmpty()) View.VISIBLE else View.GONE
        retryAction = retry
        binding.btnRetry.visibility = if (retry != null && text.isNotEmpty()) View.VISIBLE else View.GONE
        binding.btnRetry.setOnClickListener { retryAction?.invoke() }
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
    }

    private fun defaultName(kind: String) = when (kind) {
        "phone" -> "This phone"
        "dlna" -> "DLNA renderer"
        else -> "TV browser"
    }
}
