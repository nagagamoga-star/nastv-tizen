package au.nastv.app

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.ImageView
import androidx.activity.result.IntentSenderRequest
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import java.util.concurrent.Executors

/**
 * The browse list: Files, Movies, Shows, DLNA, phone Recent / Folders / All,
 * and one debounced search across those lanes.
 */
internal class BrowseController(private val a: MainActivity) {
    private val debounce = SearchDebounce(250)
    private val handler = Handler(Looper.getMainLooper())
    private val thumbIo = Executors.newFixedThreadPool(2)
    private var repoStarted = false
    private var searchTask: Runnable? = null

    private val adapter = BrowseAdapter(
        onClick = { row -> onRow(row) },
        onLong = { row -> onLong(row) },
        bindThumb = { view, row -> bindThumb(view, row) },
    )

    fun attach() {
        a.binding.list.layoutManager = LinearLayoutManager(a)
        a.binding.list.adapter = adapter
        val divider = DividerItemDecoration(a, LinearLayoutManager.VERTICAL)
        androidx.core.content.ContextCompat.getDrawable(a, R.drawable.list_div)?.let { divider.setDrawable(it) }
        a.binding.list.addItemDecoration(divider)
        a.binding.navPhone.setOnClickListener { showPhone() }
        a.binding.navFiles.setOnClickListener { showFiles() }
        a.binding.navMovies.setOnClickListener { showLibrary("movies") }
        a.binding.navShows.setOnClickListener { showLibrary("shows") }
        a.binding.navServers.setOnClickListener {
            if (a.mode != "dlna") showDlna() else a.discovery.scan(showPicker = true)
        }
        a.binding.btnNastv.setOnClickListener { a.discovery.askServer() }
        a.binding.chipRecent.setOnClickListener { setPhoneView("recent") }
        a.binding.chipFolders.setOnClickListener { setPhoneView("folders") }
        a.binding.chipAll.setOnClickListener { setPhoneView("all") }
        a.binding.chipVideo.setOnClickListener { setPhoneKind("video") }
        a.binding.chipAudio.setOnClickListener { setPhoneKind("audio") }
        a.binding.sortName.setOnClickListener { setSort("name") }
        a.binding.sortDate.setOnClickListener { setSort("date") }
        a.binding.sortSize.setOnClickListener { setSort("size") }
        a.binding.chipDuration.setOnClickListener { setSort("duration") }
        a.binding.btnShare.setOnClickListener { shareSelected() }
        a.binding.btnCastSel.setOnClickListener { castSelected() }
        a.binding.btnDelete.setOnClickListener { deleteSelected() }
        a.binding.btnClearSelect.setOnClickListener { clearSelection() }
        a.binding.btnDelete.visibility = if (Build.VERSION.SDK_INT >= 30) View.VISIBLE else View.GONE
        a.binding.search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                searchNow()
                true
            } else {
                false
            }
        }
        a.binding.search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                scheduleSearch(s?.toString().orEmpty())
            }
        })
        if (hasMediaAccess()) ensureRepo()
        markMode()
        renderContinue()
    }

    fun shutdown() {
        a.mediaRepo.stop()
        thumbIo.shutdownNow()
        searchTask?.let { handler.removeCallbacks(it) }
    }

    fun onBack(): Boolean {
        if (a.binding.videoBox.visibility == View.VISIBLE) {
            a.player.closeVideo()
            return true
        }
        if (a.selecting) {
            clearSelection()
            return true
        }
        if (a.searching) {
            a.binding.search.setText("")
            return true
        }
        if (a.stack.size > 1) {
            a.stack.removeAt(a.stack.size - 1)
            load()
            return true
        }
        return false
    }

    fun markMode() {
        paintNav(a.binding.navFiles, a.mode == "files")
        paintNav(a.binding.navMovies, a.mode == "movies")
        paintNav(a.binding.navShows, a.mode == "shows")
        paintNav(a.binding.navPhone, a.mode == "phone")
        paintNav(a.binding.navServers, a.mode == "dlna")
        val phone = a.mode == "phone"
        val files = a.mode == "files"
        a.binding.chipScroll.visibility = if (phone || files) View.VISIBLE else View.GONE
        val phoneVis = if (phone) View.VISIBLE else View.GONE
        a.binding.chipRecent.visibility = phoneVis
        a.binding.chipFolders.visibility = phoneVis
        a.binding.chipAll.visibility = phoneVis
        a.binding.chipVideo.visibility = phoneVis
        a.binding.chipAudio.visibility = phoneVis
        a.binding.chipDuration.visibility = phoneVis
        val sortVis = if (phone || files) View.VISIBLE else View.GONE
        a.binding.sortName.visibility = sortVis
        a.binding.sortDate.visibility = sortVis
        a.binding.sortSize.visibility = sortVis
        markChips()
        if (!phone) clearSelection()
    }

    fun load() {
        renderContinue()
        if (a.searching) return
        when (a.mode) {
            "files" -> loadFiles()
            "phone" -> loadPhone()
            "movies", "shows" -> if (a.library == null || a.stack.size <= 1) loadLibrary() else renderLibrary()
            else -> loadDlna()
        }
    }

    fun showFiles() {
        if (a.connectedBase == null) {
            a.discovery.askServer()
            return
        }
        a.mode = "files"
        a.selected = -1
        if (a.output.kind == "phone") a.player.silenceLocal()
        markMode()
        a.stack.clear()
        a.stack.add(Crumb("", "Files"))
        a.player.render()
        a.outputs.renderSheet()
        load()
    }

    fun showDlna() {
        a.mode = "dlna"
        a.selected = -1
        a.binding.folderLine.visibility = View.GONE
        markMode()
        a.player.render()
        a.outputs.renderSheet()
        val srv = a.server
        if (srv != null) {
            a.stack.clear()
            a.stack.add(Crumb("0", srv.name))
            load()
        } else {
            a.stack.clear()
            submit(emptyList())
            a.binding.crumb.text = ""
            a.discovery.scan(showPicker = true)
        }
    }

    fun showPhone() {
        if (!hasMediaAccess()) {
            a.requestPermissions(mediaPermissions(), 77)
            return
        }
        ensureRepo()
        a.mode = "phone"
        a.selected = -1
        a.binding.folderLine.visibility = View.GONE
        markMode()
        a.stack.clear()
        a.stack.add(Crumb("", "Phone"))
        a.player.render()
        a.outputs.renderSheet()
        load()
    }

    fun onPermission(granted: Boolean) {
        if (granted) showPhone() else a.show("Allow access to videos and music to browse this phone.")
    }

    fun showLibrary(which: String) {
        if (a.connectedBase == null) {
            a.discovery.askServer()
            return
        }
        a.mode = which
        a.selected = -1
        if (a.output.kind == "phone") a.player.silenceLocal()
        a.binding.folderLine.visibility = View.GONE
        markMode()
        a.stack.clear()
        a.stack.add(Crumb("", if (which == "movies") "Movies" else "Shows"))
        a.library = null
        a.player.render()
        a.outputs.renderSheet()
        load()
    }

    fun localSource(phone: Origin.Phone): LocalSource? {
        val item = a.localItems[phone.id] ?: return null
        val uri = Uri.parse(item.uri)
        val len = try {
            a.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: return null
        } catch (_: Exception) {
            return null
        }
        val length = if (len >= 0) len else item.size
        return LocalSource(length, item.mime) { offset ->
            val afd = a.contentResolver.openAssetFileDescriptor(uri, "r") ?: throw java.io.IOException("gone")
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

    fun renderContinue() {
        val items = WatchProgress.continuing(a.progressMap.values)
        val sig = items.joinToString("|") { it.key }
        a.binding.continueBox.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        if (sig == a.continueSig && a.binding.continueRow.childCount == items.size) return
        a.continueSig = sig
        a.binding.continueRow.removeAllViews()
        for (entry in items) {
            val button = Button(a)
            button.text = (entry.title.ifBlank { "Video" }) + "\n" + WatchProgress.stoppedAt(entry.positionSec)
            button.setOnClickListener { a.player.askResume(entry) { a.player.resumeProgress(entry, it) } }
            a.binding.continueRow.addView(button)
        }
    }

    fun onDeleteResult(resultCode: Int) {
        if (resultCode != android.app.Activity.RESULT_OK) return
        clearSelection()
        a.io.execute {
            val fresh = a.mediaRepo.refresh()
            a.ui {
                if (a.mode == "phone" && !a.searching) publishPhone(fresh)
            }
        }
    }

    private fun loadPhone() {
        val seq = ++a.loadSeq
        paintCrumb()
        a.binding.folderLine.visibility = View.GONE
        val cached = a.mediaRepo.snapshot
        if (cached.isNotEmpty()) publishPhone(cached)
        else a.showBusy("Loading...")
        a.io.execute {
            val fresh = try {
                a.mediaRepo.refresh()
            } catch (_: Exception) {
                cached
            }
            a.ui {
                if (seq != a.loadSeq || a.mode != "phone" || a.searching) return@ui
                publishPhone(fresh)
            }
        }
    }

    private fun publishPhone(items: List<LocalItem>) {
        val kind = LocalMedia.kindOf(a.phoneKind)
        val sort = LocalMedia.sortOf(a.phoneSort)
        val cur = a.stack.lastOrNull()
        val (ip, port) = endpoint()
        val built: List<Row> = when (a.phoneView) {
            "folders" -> {
                if (cur == null || cur.key.isEmpty()) {
                    LocalMedia.filterKind(items, kind)
                        .groupBy { it.folder }
                        .toSortedMap(String.CASE_INSENSITIVE_ORDER)
                        .map { (name, files) -> Row.Dir("$name  (${files.size})", name) }
                } else {
                    LocalMedia.arrange(items.filter { it.folder == cur.key }, sort, a.phoneDesc, kind)
                        .map { phoneRow(it, ip, port) }
                }
            }
            "all" -> LocalMedia.arrange(items, sort, a.phoneDesc, kind).map { phoneRow(it, ip, port) }
            else -> LocalMedia.recent(items, kind).map { phoneRow(it, ip, port) }
        }
        a.selected = -1
        submit(built)
        a.show(if (built.isEmpty()) "No videos or music found on this phone." else "")
        a.binding.list.requestFocus()
    }

    private fun loadDlna() {
        val srv = a.server ?: return
        val cur = a.stack.lastOrNull() ?: return
        val seq = ++a.loadSeq
        paintCrumb()
        a.binding.folderLine.visibility = View.GONE
        a.showBusy("Loading...")
        a.io.execute {
            try {
                val items = Upnp.browse(srv, cur.key).sortedBy { !it.isDir }
                a.ui {
                    if (seq != a.loadSeq) return@ui
                    for (entry in items) if (!entry.isDir) a.dlnaIndex[entry.id.ifBlank { entry.url }] = entry
                    a.selected = -1
                    submit(items.map { if (it.isDir) Row.Dir(it.title, it.id) else Row.Dlna(it) })
                    a.show(if (items.isEmpty()) "Nothing playable in this folder." else "")
                    a.binding.list.requestFocus()
                }
            } catch (e: Exception) {
                a.ui { if (seq == a.loadSeq) a.showError(Friendly.browseError(e)) { load() } }
            }
        }
    }

    private fun loadFiles() {
        val base = a.connectedBase ?: return
        val cur = a.stack.lastOrNull() ?: return
        val seq = ++a.loadSeq
        paintCrumb()
        a.binding.folderLine.visibility = View.GONE
        a.showBusy("Loading...")
        val sort = a.fileSort
        val desc = a.fileDesc
        a.io.execute {
            try {
                val page = NasClient.files(base, cur.key, sort, desc)
                a.ui {
                    if (seq != a.loadSeq) return@ui
                    if (!page.configured) {
                        submit(emptyList())
                        a.show(page.error.ifBlank { "The file share is not configured on this server." })
                        return@ui
                    }
                    a.selected = -1
                    if (page.folderTitle.isNotBlank()) {
                        a.binding.folderLine.visibility = View.VISIBLE
                        a.binding.folderLine.text = page.folderTitle
                    }
                    val built = page.items.map { item ->
                        if (item.type == "dir") {
                            Row.Dir(item.name, Format.joinRel(cur.key, item.name))
                        } else {
                            val dir = cur.key
                            if (item.id.isNotEmpty()) a.filesById[item.id] = item to dir
                            a.filesById[Format.joinRel(dir, item.name)] = item to dir
                            Row.File(item, dir)
                        }
                    }
                    submit(built)
                    a.show(if (page.items.isEmpty()) "This folder is empty." else "")
                }
            } catch (e: Exception) {
                a.ui { if (seq == a.loadSeq) a.showError(Friendly.browseError(e)) { load() } }
            }
        }
    }

    private fun loadLibrary() {
        val base = a.connectedBase ?: return
        val seq = ++a.loadSeq
        paintCrumb()
        a.showBusy("Loading...")
        val refresh = a.stack.size <= 1
        a.io.execute {
            try {
                val page = NasClient.library(base, refresh)
                a.ui {
                    if (seq != a.loadSeq) return@ui
                    a.library = page
                    renderLibrary()
                }
            } catch (e: Exception) {
                a.ui { if (seq == a.loadSeq) a.showError(Friendly.browseError(e)) { load() } }
            }
        }
    }

    private fun renderLibrary() {
        val page = a.library
        paintCrumb()
        a.binding.folderLine.visibility = View.GONE
        if (page == null) return
        if (!page.configured) {
            submit(emptyList())
            a.show(page.error.ifBlank { "The file share is not configured on this server." })
            return
        }
        val cur = a.stack.lastOrNull() ?: return
        val built = when {
            a.mode == "movies" && a.stack.size == 1 -> page.movies.map { movieRow(it) }
            a.mode == "shows" && a.stack.size == 1 -> page.shows.mapIndexed { index, show ->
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
        indexLibrary(page)
        a.selected = -1
        submit(built)
        a.show(if (built.isEmpty()) "Nothing in this list." else "")
    }

    private fun onRow(row: Row) {
        if (a.selecting && row is Row.Dlna && OriginGate.isPhoneItemId(row.entry.id)) {
            toggle(row.entry.id)
            return
        }
        when (row) {
            is Row.Dir -> {
                a.selected = -1
                a.stack.add(Crumb(row.key, row.title.substringBefore("  (")))
                load()
            }
            is Row.Dlna -> a.player.play(row.entry)
            is Row.File -> {
                val item = row.item
                if (item.kind == "video" && item.id.isNotEmpty()) {
                    a.selected = a.rows.indexOfFirst { it.stableId == row.stableId }
                    submit(a.rows)
                    a.player.considerFile(row)
                } else {
                    a.show(Format.fileBlurb(item))
                }
            }
        }
    }

    private fun onLong(row: Row): Boolean {
        if (a.mode != "phone") return false
        val id = (row as? Row.Dlna)?.entry?.id ?: return false
        if (!OriginGate.isPhoneItemId(id)) return false
        if (!a.selecting) a.selecting = true
        toggle(id)
        return true
    }

    private fun scheduleSearch(raw: String) {
        val query = raw.trim()
        searchTask?.let { handler.removeCallbacks(it) }
        if (query.isEmpty()) {
            debounce.cancel()
            val was = a.searching
            a.searching = false
            if (was) load()
            return
        }
        val gen = debounce.schedule(System.currentTimeMillis())
        val run = Runnable {
            if (!debounce.isCurrent(gen)) return@Runnable
            startSearch(query, gen)
        }
        searchTask = run
        handler.postDelayed(run, debounce.delayMs)
    }

    private fun searchNow() {
        val query = a.binding.search.text?.toString()?.trim().orEmpty()
        searchTask?.let { handler.removeCallbacks(it) }
        if (query.isEmpty()) {
            a.searching = false
            load()
            return
        }
        val gen = debounce.schedule(System.currentTimeMillis() - debounce.delayMs)
        startSearch(query, gen)
    }

    private fun startSearch(query: String, gen: Int) {
        a.searching = true
        a.loadSeq++
        a.binding.crumb.text = "Search"
        a.showBusy("Searching...")
        val base = a.connectedBase
        val fileItems = a.filesById.values.map { it.first }.distinctBy { it.id.ifBlank { it.name } }
        val dlnaEntries = a.dlnaIndex.values.toList()
        var page = a.library
        a.io.execute {
            if (!debounce.isCurrent(gen)) return@execute
            val phoneItems = if (!hasMediaAccess()) {
                emptyList()
            } else {
                try {
                    LocalMedia.search(a, query)
                } catch (_: RuntimeException) {
                    a.mediaRepo.snapshot.filter { it.title.contains(query, ignoreCase = true) }
                }
            }
            val phoneHits = UnifiedSearch.phone(phoneItems, query)
            publishSearch(gen, phoneHits, phoneItems)
            if (!debounce.isCurrent(gen)) return@execute
            if (page == null && base != null) {
                page = try {
                    NasClient.library(base, false)
                } catch (_: Exception) {
                    null
                }
                val loaded = page
                if (loaded != null) a.ui { if (debounce.isCurrent(gen)) a.library = loaded }
            }
            val nas = UnifiedSearch.mergeNas(
                UnifiedSearch.library(page, query),
                UnifiedSearch.files(fileItems, query),
            )
            publishSearch(gen, phoneHits + nas, phoneItems)
            if (!debounce.isCurrent(gen)) return@execute
            val dlnaHits = UnifiedSearch.dlna(dlnaEntries, query)
            publishSearch(gen, UnifiedSearch.progressive(phoneHits, nas, dlnaHits).last(), phoneItems)
        }
    }

    private fun publishSearch(gen: Int, hits: List<SearchHit>, phoneItems: List<LocalItem>) {
        val phones = phoneItems.toList()
        a.ui {
            if (!debounce.isCurrent(gen) || !a.searching) return@ui
            val (ip, port) = endpoint()
            val rows = ArrayList<Row>()
            for (hit in hits) {
                val row = when (hit.lane) {
                    "Phone" -> phones.firstOrNull { it.id == hit.key }?.let { phoneRow(it, ip, port, "Phone") }
                    "Files" -> a.filesById[hit.key]?.let { (item, dir) -> Row.File(item, dir, badge = "Files") }
                    "Library" -> libraryHit(hit)
                    "DLNA" -> a.dlnaIndex[hit.key]?.let { Row.Dlna(it, badge = "DLNA") }
                    else -> null
                }
                if (row != null) rows.add(row)
            }
            a.selected = -1
            submit(rows)
            a.show(if (rows.isEmpty()) "No matches." else "")
        }
    }

    private fun libraryHit(hit: SearchHit): Row? {
        val page = a.library ?: return null
        page.movies.firstOrNull { it.id == hit.key }?.let { return movieRow(it).copy(badge = "Library") }
        for (show in page.shows) {
            for (season in show.seasons) {
                season.episodes.firstOrNull { it.id == hit.key }?.let { return episodeRow(it).copy(badge = "Library") }
            }
        }
        return null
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
        val item = FileItem(name, "file", "video", 0, id, emptyList(), FileInfo(title = title.ifBlank { label }))
        if (id.isNotEmpty()) a.filesById[id] = item to dir
        return Row.File(item, dir)
    }

    private fun indexLibrary(page: LibraryPage) {
        for (movie in page.movies) if (movie.id.isNotEmpty()) {
            val slash = movie.path.lastIndexOf('/')
            val dir = if (slash < 0) "" else movie.path.substring(0, slash)
            val name = if (slash < 0) movie.path else movie.path.substring(slash + 1)
            a.filesById[movie.id] = FileItem(name, "file", "video", 0, movie.id, emptyList(), FileInfo(title = movie.title)) to dir
        }
    }

    private fun phoneRow(item: LocalItem, ip: String?, port: Int, badge: String = ""): Row.Dlna {
        val entry = localEntry(item, ip, port)
        return Row.Dlna(entry, badge = badge, extra = Format.phoneMeta(item))
    }

    private fun localEntry(item: LocalItem, ip: String?, port: Int): Entry {
        val token = LocalHttp.token(a.localSecret, item.id)
        a.localByToken[token] = item
        a.localItems[item.id] = item
        a.phoneOrigins[token] = Origin.Phone(item.id)
        val url = if (ip != null) "http://$ip:$port/m/$token" else "local://$token"
        return Entry(false, item.id, item.title, url, item.size, null, item.mime, item.kind)
    }

    private fun endpoint(): Pair<String?, Int> {
        val ip = LocalIp.find()
        val port = if (ip != null) a.localHttp.start() else 0
        return ip to port
    }

    private fun submit(next: List<Row>) {
        val painted = next.mapIndexed { index, row ->
            when (row) {
                is Row.Dlna -> row.copy(checked = a.selecting && row.entry.id in a.selectedKeys)
                is Row.File -> row.copy(marked = index == a.selected)
                else -> row
            }
        }
        a.rows = painted
        adapter.submitList(painted)
        renderSelection()
    }

    private fun toggle(id: String) {
        if (!a.selectedKeys.add(id)) a.selectedKeys.remove(id)
        if (a.selectedKeys.isEmpty()) a.selecting = false
        submit(a.rows.map { row ->
            if (row is Row.Dlna) row.copy(checked = false) else row
        })
    }

    private fun clearSelection() {
        a.selecting = false
        a.selectedKeys.clear()
        if (a.rows.any { it is Row.Dlna && it.checked }) submit(a.rows)
        else renderSelection()
    }

    private fun renderSelection() {
        val n = a.selectedKeys.size
        a.binding.selectBar.visibility = if (a.selecting && n > 0) View.VISIBLE else View.GONE
        a.binding.selectCount.text = if (n == 1) "1 selected" else "$n selected"
    }

    private fun selectedItems(): List<LocalItem> =
        a.selectedKeys.mapNotNull { a.localItems[it] }

    private fun shareSelected() {
        val items = selectedItems()
        if (items.isEmpty()) return
        val uris = items.map { Uri.parse(it.uri) }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = items[0].mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uris[0])
                clipData = ClipData.newRawUri("", uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                val clip = ClipData.newRawUri("", uris[0])
                for (uri in uris.drop(1)) clip.addItem(ClipData.Item(uri))
                clipData = clip
            }
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        a.startActivity(Intent.createChooser(send, "Share"))
    }

    private fun castSelected() {
        val item = selectedItems().firstOrNull() ?: return
        if (a.output.kind != "dlna" || a.output.av.isEmpty()) {
            a.show("Choose a DLNA renderer in Play on, then cast again.")
            a.outputs.openSheet()
            return
        }
        if (a.selectedKeys.size > 1) a.show("Casting the first selected file.")
        val (ip, port) = endpoint()
        val entry = localEntry(item, ip, port)
        clearSelection()
        a.player.play(entry)
    }

    private fun deleteSelected() {
        val items = selectedItems()
        if (items.isEmpty()) return
        if (Build.VERSION.SDK_INT < 30) {
            a.show("Deleting files needs Android 11 or newer.")
            return
        }
        val uris = items.map { Uri.parse(it.uri) }
        try {
            val pending = MediaStore.createDeleteRequest(a.contentResolver, uris)
            a.deleteLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
        } catch (_: Exception) {
            a.show("Could not ask Android to delete those files.")
        }
    }

    private fun setPhoneView(view: String) {
        if (a.mode != "phone") return
        a.phoneView = view
        a.stack.clear()
        a.stack.add(Crumb("", "Phone"))
        markChips()
        if (a.searching) return
        publishPhone(a.mediaRepo.snapshot)
    }

    private fun setPhoneKind(kind: String) {
        if (a.mode != "phone") return
        a.phoneKind = if (a.phoneKind == kind) "all" else kind
        markChips()
        if (!a.searching) publishPhone(a.mediaRepo.snapshot)
    }

    private fun setSort(key: String) {
        if (a.mode == "phone") {
            if (a.phoneSort == key) a.phoneDesc = !a.phoneDesc else {
                a.phoneSort = key
                a.phoneDesc = key != "name"
            }
            markChips()
            if (!a.searching) publishPhone(a.mediaRepo.snapshot)
            return
        }
        if (a.fileSort == key) a.fileDesc = !a.fileDesc else {
            a.fileSort = key
            a.fileDesc = key != "name"
        }
        markChips()
        if (a.mode == "files") load()
    }

    private fun markChips() {
        val phone = a.mode == "phone"
        a.binding.chipRecent.isSelected = phone && a.phoneView == "recent"
        a.binding.chipFolders.isSelected = phone && a.phoneView == "folders"
        a.binding.chipAll.isSelected = phone && a.phoneView == "all"
        a.binding.chipVideo.isSelected = phone && a.phoneKind == "video"
        a.binding.chipAudio.isSelected = phone && a.phoneKind == "audio"
        val sort = if (phone) a.phoneSort else a.fileSort
        a.binding.sortName.isSelected = (phone || a.mode == "files") && sort == "name"
        a.binding.sortDate.isSelected = (phone || a.mode == "files") && sort == "date"
        a.binding.sortSize.isSelected = (phone || a.mode == "files") && sort == "size"
        a.binding.chipDuration.isSelected = phone && sort == "duration"
        paintCrumb()
    }

    private fun paintCrumb() {
        val base = a.stack.joinToString(" / ") { it.title }
        a.binding.crumb.text = if (a.mode == "phone" && a.stack.size <= 1 && !a.searching) {
            val view = when (a.phoneView) {
                "folders" -> "Folders"
                "all" -> "All"
                else -> "Recent"
            }
            if (base.isEmpty()) view else "$base / $view"
        } else {
            base
        }
    }

    private fun paintNav(button: Button, on: Boolean) {
        button.isSelected = on
        button.setTextColor(a.color(if (on) R.color.accent else R.color.fg))
    }

    private fun ensureRepo() {
        if (repoStarted) return
        repoStarted = true
        a.mediaRepo.start { items ->
            a.ui {
                if (a.mode == "phone" && !a.searching) publishPhone(items)
            }
        }
    }

    private fun bindThumb(view: ImageView, row: Row) {
        val item = (row as? Row.Dlna)?.entry?.id?.let { a.localItems[it] }
        view.setImageDrawable(null)
        if (item == null || item.kind != "video") {
            view.tag = null
            view.setBackgroundResource(R.drawable.thumb_bg)
            return
        }
        view.tag = item.uri
        a.thumbCache.peek(item.uri)?.let {
            view.setImageBitmap(it)
            return
        }
        thumbIo.execute {
            val bmp = try {
                a.thumbs.load(item)
            } catch (_: Exception) {
                null
            }
            view.post {
                if (view.tag == item.uri && bmp != null) view.setImageBitmap(bmp)
            }
        }
    }

    private fun hasMediaAccess() = mediaPermissions().all {
        a.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun mediaPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(android.Manifest.permission.READ_MEDIA_VIDEO, android.Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun findLibraryId(path: String): String {
        val page = a.library ?: return ""
        page.movies.firstOrNull { it.path == path }?.let { return it.id }
        for (show in page.shows) {
            for (season in show.seasons) {
                season.episodes.firstOrNull { it.path == path }?.let { return it.id }
            }
        }
        return ""
    }

    fun fileRowFor(label: String, path: String, id: String, title: String) = fileRow(label, path, id, title)
}
