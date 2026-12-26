package au.nastv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

enum class Tab(val label: String, val glyph: Glyph) {
    HOME("Home", Glyph.HOME),
    MOVIES("Movies", Glyph.MOVIES),
    SHOWS("Shows", Glyph.SHOWS),
    FILES("Files", Glyph.FILES),
    REMOTE("Remote", Glyph.REMOTE),
}

/** What the shell asks the host activity to do. Keeps this file free of Android framework calls. */
class ShellActions(
    val onRefresh: () -> Unit,
    val onDemo: (Boolean) -> Unit,
    val onToggleLayout: () -> Unit,
    val onOpenClassic: () -> Unit,
    val onNotice: (String) -> Unit,
)

@Composable
fun NasShell(state: HomeUiState, canToggleLayout: Boolean, actions: ShellActions) {
    val p = LocalNas.current
    val m = LocalMetrics.current
    var tabName by rememberSaveable { mutableStateOf(Tab.HOME.name) }
    val tab = Tab.valueOf(tabName)
    val select = { t: Tab -> tabName = t.name }

    val body: @Composable () -> Unit = {
        when (tab) {
            Tab.HOME -> HomeScreen(state, canToggleLayout, actions)
            Tab.MOVIES -> LibraryGrid("Movies", state.content.movies, state, actions, sortable = true)
            Tab.SHOWS -> LibraryGrid("Shows", state.content.shows, state, actions, sortable = false)
            Tab.FILES -> Handoff("Files", "The poster-style file browser is the next stage. The classic browser keeps working in the meantime.", actions)
            Tab.REMOTE -> Handoff("Remote", "The full-screen Now Playing and remote screen arrive in a later stage. The classic remote keeps working in the meantime.", actions)
        }
    }

    Box(Modifier.fillMaxSize().background(p.bg).windowInsetsPadding(WindowInsets.systemBars)) {
        if (m.form == FormFactor.TV) {
            Row(Modifier.fillMaxSize()) {
                SideRail(tab, select)
                Box(Modifier.weight(1f).fillMaxHeight()) { body() }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) { body() }
                BottomBar(tab, select)
            }
        }
    }
}

@Composable
private fun BottomBar(current: Tab, onSelect: (Tab) -> Unit) {
    val p = LocalNas.current
    Row(
        Modifier.fillMaxWidth().background(p.surface).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        for (t in Tab.values()) {
            val on = t == current
            val color = if (on) p.cyan else p.muted
            val shape = RoundedCornerShape(16.dp)
            Column(
                Modifier.weight(1f).padding(horizontal = 2.dp).nasFocusable(shape) { onSelect(t) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.width(56.dp).height(30.dp).background(if (on) p.cyan.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(15.dp)),
                    contentAlignment = Alignment.Center,
                ) { NavGlyph(t.glyph, color) }
                Text(t.label, style = MaterialTheme.typography.labelMedium, color = color)
            }
        }
    }
}

@Composable
private fun SideRail(current: Tab, onSelect: (Tab) -> Unit) {
    val p = LocalNas.current
    val m = LocalMetrics.current
    Column(
        Modifier.width(m.railW).fillMaxHeight().background(p.surface).padding(horizontal = 14.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Wordmark(Modifier.padding(start = 12.dp, bottom = 20.dp))
        for (t in Tab.values()) {
            val on = t == current
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier.fillMaxWidth().height(56.dp).nasFocusable(shape) { onSelect(t) }
                    .background(if (on) p.cyan.copy(alpha = 0.16f) else Color.Transparent, shape)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NavGlyph(t.glyph, if (on) p.cyan else p.muted, 26.dp)
                Spacer(Modifier.width(14.dp))
                Text(t.label, style = MaterialTheme.typography.titleMedium, color = if (on) p.text else p.muted)
            }
        }
    }
}

@Composable
private fun TopBar(state: HomeUiState, canToggleLayout: Boolean, actions: ShellActions) {
    val m = LocalMetrics.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = m.edge, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (m.form == FormFactor.PHONE) Wordmark()
        Spacer(Modifier.weight(1f))
        if (state.demo) Chip("Demo on", true) { actions.onDemo(false) }
        if (canToggleLayout) {
            Chip(if (m.form == FormFactor.TV) "Phone layout" else "TV layout preview", false) { actions.onToggleLayout() }
        }
    }
}

@Composable
private fun HomeScreen(state: HomeUiState, canToggleLayout: Boolean, actions: ShellActions) {
    val m = LocalMetrics.current
    val p = LocalNas.current
    val content = state.content
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(m.form, content.featured != null) {
        if (m.form == FormFactor.TV && content.featured != null) runCatching { firstFocus.requestFocus() }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { TopBar(state, canToggleLayout, actions) }
        if (state.loading && content.isEmpty) {
            item {
                Row(Modifier.padding(m.edge), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = p.cyan, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Loading your library", color = p.muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (state.error.isNotEmpty() && !state.demo) {
            item {
                Row(
                    Modifier.padding(horizontal = m.edge, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(state.error, color = p.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
                    Chip("Retry", false) { actions.onRefresh() }
                }
            }
        }
        val featured = content.featured
        if (featured != null) {
            item {
                Hero(
                    featured, content.isDemo,
                    onPrimary = { actions.onNotice("Playback hand-off is wired in the next stage. The classic app still plays everything.") },
                    onDetails = { actions.onNotice("The details page is part of the next stage.") },
                    primaryModifier = Modifier.focusRequester(firstFocus),
                )
            }
        }
        item { SectionRow("Continue watching", content.continueWatching, wide = true) { actions.onNotice(it.title) } }
        item { SectionRow("Movies", content.movies, wide = false) { actions.onNotice(it.title) } }
        item { SectionRow("Shows", content.shows, wide = false) { actions.onNotice(it.title) } }
        item { SectionRow("Recently played", content.recentlyPlayed, wide = true) { actions.onNotice(it.title) } }
        if (content.isEmpty && !state.loading) {
            item {
                EmptyState(
                    title = "Nothing to show yet",
                    body = if (state.serverKnown) {
                        "Connected, but no movies, shows or watch history were found."
                    } else {
                        "No NasTV server is saved yet. Connect one in the classic app, or preview the layout with sample titles."
                    },
                    action = "Preview with sample titles", onAction = { actions.onDemo(true) },
                    second = "Open classic app", onSecond = actions.onOpenClassic,
                )
            }
        }
    }
}

@Composable
private fun LibraryGrid(title: String, tiles: List<Tile>, state: HomeUiState, actions: ShellActions, sortable: Boolean) {
    val m = LocalMetrics.current
    val p = LocalNas.current
    var byYear by rememberSaveable { mutableStateOf(false) }
    val shown = remember(tiles, byYear) {
        if (byYear) tiles.sortedByDescending { it.subtitle } else tiles.sortedBy { it.title.lowercase() }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(m.posterW + 12.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = m.edge, end = m.edge, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(NasDims.gap),
        verticalArrangement = Arrangement.spacedBy(NasDims.gapLarge),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 16.dp)) {
                Text(title, style = MaterialTheme.typography.headlineMedium, color = p.text)
                if (sortable && tiles.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("A to Z", !byYear) { byYear = false }
                        Chip("Newest", byYear) { byYear = true }
                    }
                }
            }
        }
        if (shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    if (state.loading) "Loading" else "Nothing here yet. Connect a NasTV server in the classic app, or turn on the demo from Home.",
                    color = p.muted, style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        itemsIndexed(shown, key = { i, t -> "$i:${t.id}" }) { _, t -> PosterCard(t) { actions.onNotice(t.title) } }
    }
}

@Composable
private fun Handoff(title: String, body: String, actions: ShellActions) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        EmptyState(title, body, "Open classic app", actions.onOpenClassic)
    }
}
