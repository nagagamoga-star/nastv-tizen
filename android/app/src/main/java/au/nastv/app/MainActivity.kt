package au.nastv.app

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val io = Executors.newCachedThreadPool()
    private val prefs by lazy { getSharedPreferences("nastv", MODE_PRIVATE) }

    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var crumb: TextView

    private var server: Server? = null
    private val stack = ArrayList<Pair<String, String>>() // container id to title
    private var entries: List<Entry> = emptyList()
    private var loadSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.list)
        status = findViewById(R.id.status)
        crumb = findViewById(R.id.crumb)
        findViewById<Button>(R.id.btnServers).setOnClickListener { pickServer() }
        list.setOnItemClickListener { _, _, pos, _ -> onEntry(entries[pos]) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (stack.size > 1) {
                    stack.removeAt(stack.size - 1)
                    load()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        val ctl = prefs.getString("ctl", null)
        if (ctl != null) {
            val s = Server(
                prefs.getString("name", "NAS").orEmpty(), ctl,
                prefs.getString("st", "urn:schemas-upnp-org:service:ContentDirectory:1").orEmpty(),
                prefs.getString("host", "").orEmpty(),
            )
            choose(s)
        } else {
            pickServer()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    private fun pickServer() {
        status.text = "Scanning the network..."
        io.execute {
            val found = try {
                Upnp.discover(this)
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                status.text = if (found.isEmpty()) "No media server found automatically." else ""
                showPicker(found)
            }
        }
    }

    private fun showPicker(found: List<Server>) {
        val labels = found.map { it.name + "  (" + it.host + ")" } + "Enter IP address..."
        AlertDialog.Builder(this)
            .setTitle("Media server")
            .setItems(labels.toTypedArray()) { _, i ->
                if (i < found.size) choose(found[i]) else askManual()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askManual() {
        val input = EditText(this)
        input.hint = "192.168.0.111 or 192.168.0.111:9000"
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
        val ports = if (given != null) listOf(given) else listOf(9000, 50001, 8200)
        status.text = "Looking for a media server at $host..."
        io.execute {
            for (p in ports) {
                val s = Upnp.probe(host, p)
                if (s != null) {
                    runOnUiThread { choose(s) }
                    return@execute
                }
            }
            runOnUiThread { status.text = "No DLNA server found at $host. Check the IP and that DLNA is on." }
        }
    }

    private fun choose(s: Server) {
        server = s
        prefs.edit().putString("ctl", s.ctl).putString("name", s.name).putString("st", s.st)
            .putString("host", s.host).apply()
        stack.clear()
        stack.add("0" to s.name)
        load()
    }

    private fun load() {
        val srv = server ?: return
        val cur = stack.last()
        val seq = ++loadSeq
        crumb.text = stack.joinToString(" / ") { it.second }
        status.text = "Loading..."
        io.execute {
            try {
                val items = Upnp.browse(srv, cur.first).sortedBy { !it.isDir }
                runOnUiThread {
                    if (seq != loadSeq || isFinishing) return@runOnUiThread
                    entries = items
                    val labels = items.map {
                        if (it.isDir) "▸  " + it.title else it.title + sizeLabel(it.size)
                    }
                    list.adapter = ArrayAdapter(this, R.layout.row, labels)
                    status.text = if (items.isEmpty()) "Nothing playable in this folder." else ""
                    list.requestFocus()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (seq == loadSeq) status.text = "Browse failed: " + (e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    private fun sizeLabel(b: Long): String = when {
        b <= 0 -> ""
        b > 1_000_000_000 -> "   (" + String.format("%.1f", b / 1e9) + " GB)"
        else -> "   (" + (b / 1_000_000) + " MB)"
    }

    private fun onEntry(e: Entry) {
        if (e.isDir) {
            stack.add(e.id to e.title)
            load()
        } else {
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("url", e.url)
                    .putExtra("title", e.title)
                    .putExtra("sub", e.sub),
            )
        }
    }
}
