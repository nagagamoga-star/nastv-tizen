package au.nastv.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class FileInfo(
    val title: String = "",
    val plot: String = "",
    val season: Int? = null,
    val episode: Int? = null,
)

data class FileItem(
    val name: String,
    val type: String,
    val kind: String,
    val size: Long,
    val id: String,
    val subs: List<String>,
    val info: FileInfo?,
)

data class FilesPage(
    val configured: Boolean,
    val error: String,
    val folderTitle: String,
    val items: List<FileItem>,
)

data class LibraryMovie(val title: String, val year: Int?, val name: String, val path: String, val id: String)
data class LibraryEpisode(val title: String, val episode: Int?, val name: String, val path: String, val id: String)
data class LibrarySeason(val season: Int, val label: String, val episodes: List<LibraryEpisode>)
data class LibraryShow(val title: String, val seasons: List<LibrarySeason>)
data class LibraryPage(val configured: Boolean, val error: String, val movies: List<LibraryMovie>, val shows: List<LibraryShow>)

data class RemoteStatus(
    val online: Boolean,
    val title: String,
    val pos: Double,
    val dur: Double,
    val paused: Boolean,
    val ended: Boolean,
    val error: String,
    val volume: Int?,
    val transport: String,
    val output: String,
    val outputName: String,
    val outputKey: String,
    val outputRev: Int,
)

/** HTTP client for a NasTV server the phone was pointed at. The phone does not open Files media. */
object NasClient {
    fun status(base: String): RemoteStatus = parseStatus(get(base.trimEnd('/') + "/api/status"))

    fun library(base: String, refresh: Boolean): LibraryPage {
        val q = base.trimEnd('/') + "/api/library" + if (refresh) "?refresh=1" else ""
        return parseLibrary(JSONObject(get(q)))
    }

    fun files(base: String, path: String, sort: String, desc: Boolean): FilesPage {
        val q = base.trimEnd('/') + "/api/files?path=" + enc(path) +
            "&sort=" + enc(sort) + "&desc=" + if (desc) "1" else "0"
        return parseFiles(JSONObject(get(q)))
    }

    fun renderers(base: String): List<Renderer> {
        val o = JSONObject(get(base.trimEnd('/') + "/api/renderers"))
        val arr = o.optJSONArray("renderers") ?: JSONArray()
        val out = ArrayList<Renderer>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val av = r.optString("av")
            if (av.isEmpty()) continue
            try {
                Lan.assertLan(av)
                val rc = r.optString("rc")
                if (rc.isNotEmpty()) Lan.assertLan(rc)
            } catch (_: Exception) {
                continue
            }
            out.add(Renderer(
                name = r.optString("name").ifBlank { "DLNA renderer" },
                host = r.optString("host"),
                av = av,
                avType = r.optString("avType"),
                rc = r.optString("rc"),
                rcType = r.optString("rcType"),
            ))
        }
        return out
    }

    fun post(base: String, path: String, json: String): JSONObject {
        val url = base.trimEnd('/') + path
        Lan.assertLan(url)
        val c = open(url)
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        try {
            c.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            return readJson(c)
        } finally {
            c.disconnect()
        }
    }

    fun parseStatus(text: String): RemoteStatus {
        val o = JSONObject(text)
        val vol = if (o.isNull("volume")) null else o.optInt("volume")
        return RemoteStatus(
            online = o.optBoolean("online"),
            title = o.optString("title"),
            pos = o.optDouble("pos", 0.0),
            dur = o.optDouble("dur", 0.0),
            paused = if (o.has("paused")) o.optBoolean("paused") else true,
            ended = o.optBoolean("ended"),
            error = o.optString("error"),
            volume = vol,
            transport = o.optString("transport"),
            output = o.optString("output"),
            outputName = o.optString("outputName"),
            outputKey = o.optString("outputKey"),
            outputRev = if (o.has("outputRev")) o.optInt("outputRev") else -1,
        )
    }

    fun parseLibrary(o: JSONObject): LibraryPage {
        val movies = ArrayList<LibraryMovie>()
        val movieArr = o.optJSONArray("movies") ?: JSONArray()
        for (i in 0 until movieArr.length()) {
            val it = movieArr.optJSONObject(i) ?: continue
            movies.add(LibraryMovie(
                title = it.optString("title"),
                year = if (it.has("year") && !it.isNull("year")) it.optInt("year") else null,
                name = it.optString("name"),
                path = it.optString("path"),
                id = it.optString("id"),
            ))
        }
        val shows = ArrayList<LibraryShow>()
        val showArr = o.optJSONArray("shows") ?: JSONArray()
        for (i in 0 until showArr.length()) {
            val show = showArr.optJSONObject(i) ?: continue
            val seasons = ArrayList<LibrarySeason>()
            val seasonArr = show.optJSONArray("seasons") ?: JSONArray()
            for (s in 0 until seasonArr.length()) {
                val season = seasonArr.optJSONObject(s) ?: continue
                val episodes = ArrayList<LibraryEpisode>()
                val epArr = season.optJSONArray("episodes") ?: JSONArray()
                for (e in 0 until epArr.length()) {
                    val ep = epArr.optJSONObject(e) ?: continue
                    episodes.add(LibraryEpisode(
                        title = ep.optString("title"),
                        episode = if (ep.has("episode") && !ep.isNull("episode")) ep.optInt("episode") else null,
                        name = ep.optString("name"),
                        path = ep.optString("path"),
                        id = ep.optString("id"),
                    ))
                }
                seasons.add(LibrarySeason(season.optInt("season"), season.optString("label"), episodes))
            }
            shows.add(LibraryShow(show.optString("title"), seasons))
        }
        return LibraryPage(o.optBoolean("configured"), o.optString("error"), movies, shows)
    }

    fun parseFiles(o: JSONObject): FilesPage {
        val info = o.optJSONObject("info")
        val items = ArrayList<FileItem>()
        val arr = o.optJSONArray("items") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val subs = ArrayList<String>()
            val subArr = it.optJSONArray("subs")
            if (subArr != null) for (j in 0 until subArr.length()) subs.add(subArr.optString(j))
            items.add(FileItem(
                name = it.optString("name"),
                type = it.optString("type"),
                kind = it.optString("kind"),
                size = it.optLong("size"),
                id = it.optString("id"),
                subs = subs,
                info = infoOf(it.optJSONObject("info")),
            ))
        }
        return FilesPage(
            configured = o.optBoolean("configured"),
            error = o.optString("error"),
            folderTitle = info?.optString("title").orEmpty(),
            items = items,
        )
    }

    private fun infoOf(o: JSONObject?): FileInfo? {
        if (o == null) return null
        return FileInfo(
            title = o.optString("title"),
            plot = o.optString("plot"),
            season = if (o.has("season") && !o.isNull("season")) o.optInt("season") else null,
            episode = if (o.has("episode") && !o.isNull("episode")) o.optInt("episode") else null,
        )
    }

    private fun get(url: String): String {
        Lan.assertLan(url)
        val c = open(url)
        try {
            return readBody(c)
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 15000
        c.instanceFollowRedirects = false
        return c
    }

    private fun readJson(c: HttpURLConnection): JSONObject {
        val text = readBody(c)
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun readBody(c: HttpURLConnection): String {
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.use { it.readBytes() }?.toString(Charsets.UTF_8).orEmpty()
        if (code !in 200..299) {
            val err = try {
                JSONObject(text).optString("error")
            } catch (_: Exception) {
                ""
            }
            throw IOException(err.ifBlank { "HTTP $code" })
        }
        return text
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    class Events(private val base: String, private val onStatus: (RemoteStatus) -> Unit, private val onDown: () -> Unit) {
        private val stop = AtomicBoolean(false)
        private val conn = AtomicReference<HttpURLConnection?>(null)
        private var thread: Thread? = null

        fun start() {
            thread = Thread({
                while (!stop.get()) {
                    try {
                        readOnce()
                    } catch (_: Exception) {
                        if (!stop.get()) onDown()
                    }
                    if (!stop.get()) {
                        try {
                            Thread.sleep(2000)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            }, "nastv-sse").also { it.isDaemon = true; it.start() }
        }

        fun close() {
            stop.set(true)
            conn.get()?.disconnect()
            thread?.interrupt()
        }

        private fun readOnce() {
            val url = base.trimEnd('/') + "/api/events?role=controller"
            Lan.assertLan(url)
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 5000
            c.readTimeout = 60000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "text/event-stream")
            conn.set(c)
            try {
                val reader = c.inputStream.bufferedReader(Charsets.UTF_8)
                var event = ""
                val data = StringBuilder()
                while (!stop.get()) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) {
                        if (event == "status" && data.isNotEmpty()) {
                            try {
                                onStatus(parseStatus(data.toString()))
                            } catch (_: Exception) {
                                // ignore a malformed event
                            }
                        }
                        event = ""
                        data.setLength(0)
                    } else if (line.startsWith("event:")) {
                        event = line.substring(6).trim()
                    } else if (line.startsWith("data:")) {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.substring(5).trim())
                    }
                }
            } finally {
                c.disconnect()
                if (conn.get() === c) conn.set(null)
            }
        }
    }
}
