package au.nastv.app

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Shows the last NasTV server and DLNA renderers at once, then confirms them.
 * A Wi-Fi change starts a short rescan. The multicast lock lives in [LanSockets]
 * and is held only while the phone is on Wi-Fi.
 */
internal class DiscoveryController(private val a: MainActivity) {
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var ignoreUntil = 0L
    private val rescan = Runnable { quickRescan() }

    fun start() {
        showCached()
        watchNetwork()
        val saved = savedServer()
        if (saved != null) openServer(saved)
        scan(showPicker = saved == null)
        val noAuto = a.prefs.getBoolean("nastvNoAuto", false)
        if (a.connectedBase != null || !noAuto) {
            seekNastv(silent = true, sweepIfEmpty = a.connectedBase == null)
        }
    }

    fun shutdown() {
        handler.removeCallbacks(rescan)
        val cm = a.getSystemService(ConnectivityManager::class.java)
        try {
            callback?.let { cm.unregisterNetworkCallback(it) }
        } catch (_: RuntimeException) {
            // already unregistered
        }
        callback = null
    }

    fun edgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(a.window, false)
        val light = a.resources.getBoolean(R.bool.light_bars)
        WindowInsetsControllerCompat(a.window, a.binding.root).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(a.binding.root) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    fun showCached() {
        val snap = DiscoveryCache.decode(a.prefs.getString("discovery", null))
        if (snap.renderers.isNotEmpty() && a.localFound.isEmpty()) {
            a.localFound = snap.renderers
            a.confirmedAv.clear()
            a.renderers = Renderers.dedupe(a.localFound, a.serverFound)
        }
        a.nastvConfirmed = false
        markNastv()
    }

    fun saveCache() {
        val snap = DiscoverySnapshot(a.connectedBase, a.localFound)
        a.prefs.edit().putString("discovery", DiscoveryCache.encode(snap)).apply()
    }

    fun markNastv() {
        val on = a.connectedBase != null
        a.binding.btnNastv.alpha = if (on && !a.nastvConfirmed) 0.45f else 1f
        a.binding.btnNastv.setTextColor(a.color(if (on && a.nastvConfirmed) R.color.accent else R.color.fg))
    }

    fun askServer() {
        val input = EditText(a)
        input.hint = "http://192.168.1.10:8080"
        input.setText(a.connectedBase.orEmpty())
        input.inputType = InputType.TYPE_TEXT_VARIATION_URI
        input.setSingleLine()
        AlertDialog.Builder(a)
            .setTitle("NasTV server")
            .setMessage("Address of the computer running NasTV. The phone only sends commands.")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) return@setPositiveButton
                val origin = try {
                    Lan.origin(raw)
                } catch (e: Exception) {
                    a.show(e.message ?: "bad url")
                    return@setPositiveButton
                }
                a.prefs.edit().remove("nastvNoAuto").apply()
                connectServer(origin, announce = true)
            }
            .setNeutralButton("Forget") { _, _ -> forgetServer() }
            .setNegativeButton("Find automatically") { _, _ ->
                a.prefs.edit().remove("nastvNoAuto").apply()
                seekNastv(silent = false, sweepIfEmpty = true)
            }
            .show()
    }

    fun connectServer(origin: String, announce: Boolean) {
        a.show(if (announce) "Connecting..." else "")
        a.io.execute {
            try {
                val st = NasClient.status(origin)
                a.ui {
                    a.connectedBase = origin
                    a.prefs.edit().putString("nastvUrl", origin).apply()
                    a.nastvConfirmed = true
                    markNastv()
                    a.player.applyRemote(st, fromUserHold = false)
                    startSse()
                    if (announce) a.show("")
                    saveCache()
                    a.outputs.renderSheet()
                }
            } catch (_: Exception) {
                a.ui {
                    a.connectedBase = origin
                    a.prefs.edit().putString("nastvUrl", origin).apply()
                    a.nastvConfirmed = false
                    markNastv()
                    a.show("Cannot reach the NasTV server.")
                    startSse()
                    saveCache()
                }
            }
        }
    }

    fun seekNastv(silent: Boolean, sweepIfEmpty: Boolean) {
        if (!silent) a.show("Looking for a NasTV server on this Wi-Fi...")
        noteScan()
        val cached = a.connectedBase
        a.io.execute {
            val found = try {
                NasTvFinder.find(a, cached, sweepIfEmpty)
            } catch (_: Exception) {
                emptyList()
            }
            a.ui {
                when {
                    found.isEmpty() -> {
                        if (cached != null) {
                            connectServer(cached, announce = !silent)
                        } else {
                            a.nastvConfirmed = false
                            markNastv()
                            if (!silent) a.show("No NasTV server found. Is it running on this Wi-Fi? Enter its address instead.")
                        }
                    }
                    found.size == 1 -> {
                        a.prefs.edit().remove("nastvNoAuto").apply()
                        connectServer(found[0], announce = !silent || found[0] != cached)
                    }
                    else -> AlertDialog.Builder(a)
                        .setTitle("NasTV servers found")
                        .setItems(found.toTypedArray()) { _, i ->
                            a.prefs.edit().remove("nastvNoAuto").apply()
                            connectServer(found[i], announce = true)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
        }
    }

    fun forgetServer() {
        a.sse?.close()
        a.sse = null
        a.connectedBase = null
        a.tvOnline = false
        a.nastvConfirmed = false
        a.serverFound = emptyList()
        a.renderers = Renderers.dedupe(a.localFound, a.serverFound)
        a.prefs.edit().remove("nastvUrl").putBoolean("nastvNoAuto", true).apply()
        saveCache()
        markNastv()
        if (a.mode == "files" || a.mode == "movies" || a.mode == "shows") a.browse.showDlna()
        a.player.render()
        a.outputs.renderSheet()
    }

    fun startSse() {
        val base = a.connectedBase ?: return
        a.sse?.close()
        val events = NasClient.Events(base, onStatus = { st -> a.ui { a.player.applyRemote(st, fromUserHold = true) } }, onDown = {
            a.ui {
                if (a.tvOnline && a.mode == "files" && a.output.kind == "tv") {
                    a.show("TV player disconnected. This phone will not play the file.")
                }
                a.tvOnline = false
                a.player.render()
                a.outputs.renderSheet()
            }
        })
        a.sse = events
        events.start()
    }

    fun scan(showPicker: Boolean) {
        if (showPicker) a.showBusy("Scanning the network...")
        val stop = nextStop()
        noteScan()
        a.io.execute {
            val found = try {
                Upnp.discover(a, listenMs = if (showPicker) 2000 else 900, stop = stop)
            } catch (_: Exception) {
                Scan(emptyList(), emptyList())
            }
            a.ui {
                if (stop()) return@ui
                mergeRenderers(found.renderers)
                saveCache()
                a.outputs.renderSheet()
                if (!showPicker) return@ui
                if (found.servers.size == 1) {
                    a.show("")
                    openServer(found.servers[0])
                    return@ui
                }
                if (found.servers.isEmpty()) {
                    a.showError("No media server found automatically.") { scan(showPicker = true) }
                } else {
                    a.show("")
                }
                val labels = found.servers.map { it.name + "  (" + it.host + ")" } + "Enter IP address..."
                AlertDialog.Builder(a)
                    .setTitle("Media server")
                    .setItems(labels.toTypedArray()) { _, i ->
                        if (i < found.servers.size) openServer(found.servers[i]) else askManual()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    fun refreshRenderers(onDone: (Boolean) -> Unit) {
        val base = a.connectedBase
        val stop = nextStop()
        a.io.execute {
            val local = try {
                Upnp.discover(a, listenMs = 1200, stop = stop).renderers
            } catch (_: Exception) {
                null
            }
            val remote = if (base == null) emptyList() else try {
                NasClient.renderers(base)
            } catch (_: Exception) {
                null
            }
            a.ui {
                var ok = false
                if (local != null) {
                    mergeRenderers(local)
                    ok = true
                }
                if (remote != null) {
                    a.serverFound = remote
                    ok = true
                }
                a.renderers = Renderers.dedupe(a.localFound, a.serverFound)
                if (ok) saveCache()
                onDone(ok)
            }
        }
    }

    fun mergeRenderers(found: List<Renderer>) {
        val foundAv = found.map { it.av }.toSet()
        a.confirmedAv.addAll(foundAv)
        val kept = a.localFound.filter { it.av.isNotEmpty() && it.av !in foundAv }
        a.localFound = found + kept
        a.renderers = Renderers.dedupe(a.localFound, a.serverFound)
    }

    fun openServer(s: Server) {
        a.server = s
        a.mode = "dlna"
        a.prefs.edit().putString("ctl", s.ctl).putString("name", s.name).putString("st", s.st)
            .putString("host", s.host).apply()
        a.stack.clear()
        a.stack.add(Crumb("0", s.name))
        a.browse.markMode()
        a.browse.load()
    }

    private fun savedServer(): Server? {
        val ctl = a.prefs.getString("ctl", null) ?: return null
        return Server(
            a.prefs.getString("name", "Home NAS").orEmpty(),
            ctl,
            a.prefs.getString("st", "urn:schemas-upnp-org:service:ContentDirectory:1").orEmpty(),
            a.prefs.getString("host", "").orEmpty(),
        )
    }

    private fun askManual() {
        val input = EditText(a)
        input.hint = "192.168.1.10 or 192.168.1.10:9000"
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.setSingleLine()
        AlertDialog.Builder(a)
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
            a.show(e.message ?: "bad url")
            return
        }
        val ports = if (given != null) listOf(given) else listOf(9000, 50001, 8200)
        a.showBusy("Looking for a media server...")
        a.io.execute {
            for (p in ports) {
                val s = try {
                    Upnp.probe(host, p)
                } catch (_: Exception) {
                    null
                }
                if (s != null) {
                    a.ui { a.show(""); openServer(s) }
                    return@execute
                }
            }
            a.ui { a.showError("No DLNA server found. Check the IP and that DLNA is on.") { askManual() } }
        }
    }

    private fun watchNetwork() {
        val cm = a.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onWifi(network)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) onWifi(network)
            }

            override fun onLost(network: Network) {
                a.ui {
                    a.confirmedAv.clear()
                    a.nastvConfirmed = false
                    markNastv()
                    a.player.render()
                    a.outputs.renderSheet()
                }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        } catch (_: RuntimeException) {
            // no network permission on this device
        }
    }

    private fun onWifi(network: Network) {
        val cm = a.getSystemService(ConnectivityManager::class.java)
        val caps = try {
            cm.getNetworkCapabilities(network)
        } catch (_: RuntimeException) {
            null
        } ?: return
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return
        if (System.currentTimeMillis() < ignoreUntil) return
        handler.removeCallbacks(rescan)
        handler.postDelayed(rescan, 400)
    }

    private fun quickRescan() {
        if (!a.alive) return
        val stop = nextStop()
        noteScan()
        val cached = a.connectedBase
        a.io.execute {
            val found = try {
                NasTvFinder.find(a, cached, sweepIfEmpty = false)
            } catch (_: Exception) {
                emptyList()
            }
            val dlna = try {
                Upnp.discover(a, listenMs = 900, stop = stop)
            } catch (_: Exception) {
                Scan(emptyList(), emptyList())
            }
            a.ui {
                if (!a.alive || stop()) return@ui
                if (found.size == 1 && found[0] != a.connectedBase) {
                    connectServer(found[0], announce = false)
                } else if (found.size == 1) {
                    a.nastvConfirmed = true
                    markNastv()
                }
                mergeRenderers(dlna.renderers)
                if (a.server == null && dlna.servers.size == 1) openServer(dlna.servers[0])
                saveCache()
                a.outputs.renderSheet()
                a.player.render()
            }
        }
    }

    private fun noteScan() {
        ignoreUntil = System.currentTimeMillis() + 1200
    }

    private fun nextStop(): () -> Boolean {
        val gen = ++a.scanGen
        return { gen != a.scanGen || !a.alive }
    }
}
