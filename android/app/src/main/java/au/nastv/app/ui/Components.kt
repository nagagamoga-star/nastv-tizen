package au.nastv.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.Path

/**
 * One focus treatment for everything that can be selected: a cyan ring and a slight scale on a
 * television remote, press feedback on touch. Focus is read before the clickable so it sees the
 * focus target the clickable adds.
 */
fun Modifier.nasFocusable(shape: Shape, onClick: () -> Unit): Modifier = composed {
    val p = LocalNas.current
    val m = LocalMetrics.current
    val haptic = LocalHapticFeedback.current
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) m.focusScale else 1f, tween(140), label = "focusScale")
    this
        .onFocusChanged { focused = it.isFocused }
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .border(if (focused) 3.dp else 0.dp, if (focused) p.cyan else Color.Transparent, shape)
        .clip(shape)
        .clickable(role = Role.Button) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
}

/** NasTV-branded placeholder. Used for every title until real artwork is exposed by the library. */
@Composable
fun ArtPlaceholder(seed: String, label: String, modifier: Modifier = Modifier) {
    val p = LocalNas.current
    val h = seed.hashCode() and 0x7fffffff
    val warm = (h % 2) == 0
    val a = if (warm) p.cyan else p.violet
    val b = if (warm) p.violet else p.cyan
    val mix = 0.16f + (h % 7) / 60f
    val brush = Brush.linearGradient(
        listOf(lerp(p.elevated, a, mix), lerp(p.surface, b, mix * 0.7f)),
        start = Offset(0f, 0f), end = Offset(900f, 900f),
    )
    Box(modifier.background(brush), contentAlignment = Alignment.Center) {
        Text(
            text = label.trim().take(1).uppercase(),
            style = MaterialTheme.typography.headlineLarge,
            color = p.text.copy(alpha = 0.22f),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier) {
    val p = LocalNas.current
    Box(modifier.fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.35f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(p.accentBrush))
    }
}

@Composable
fun PosterCard(tile: Tile, onClick: () -> Unit) {
    val m = LocalMetrics.current
    val p = LocalNas.current
    val shape = RoundedCornerShape(NasDims.radiusCard)
    Column(Modifier.width(m.posterW)) {
        Box(
            Modifier.size(m.posterW, m.posterH)
                .semantics { contentDescription = tile.title + ". " + tile.subtitle }
                .nasFocusable(shape, onClick),
        ) {
            ArtPlaceholder(tile.title, tile.title, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(8.dp))
        Text(tile.title, style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (tile.subtitle.isNotEmpty()) {
            Text(tile.subtitle, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1)
        }
    }
}

@Composable
fun WideCard(tile: Tile, onClick: () -> Unit) {
    val m = LocalMetrics.current
    val p = LocalNas.current
    val shape = RoundedCornerShape(NasDims.radiusCard)
    Column(Modifier.width(m.wideW)) {
        Box(
            Modifier.size(m.wideW, m.wideH)
                .semantics { contentDescription = tile.title + ". " + tile.subtitle }
                .nasFocusable(shape, onClick),
        ) {
            ArtPlaceholder(tile.title, tile.title, Modifier.fillMaxSize())
            tile.progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomStart)) }
        }
        Spacer(Modifier.height(8.dp))
        Text(tile.title, style = MaterialTheme.typography.titleMedium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(tile.subtitle, style = MaterialTheme.typography.labelMedium, color = p.muted, maxLines = 1)
    }
}

@Composable
fun SectionRow(title: String, tiles: List<Tile>, wide: Boolean, onOpen: (Tile) -> Unit) {
    if (tiles.isEmpty()) return
    val m = LocalMetrics.current
    val p = LocalNas.current
    Column(Modifier.fillMaxWidth().padding(top = NasDims.gapLarge)) {
        Text(
            title, style = MaterialTheme.typography.titleLarge, color = p.text,
            modifier = Modifier.padding(horizontal = m.edge).semantics { contentDescription = "$title, ${tiles.size} items" },
        )
        Spacer(Modifier.height(NasDims.gap))
        LazyRow(
            contentPadding = PaddingValues(horizontal = m.edge, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(NasDims.gap),
        ) {
            itemsIndexed(tiles, key = { i, t -> "$i:${t.id}" }) { _, t ->
                if (wide) WideCard(t) { onOpen(t) } else PosterCard(t) { onOpen(t) }
            }
        }
    }
}

@Composable
fun PrimaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalNas.current
    val shape = RoundedCornerShape(NasDims.radiusChip)
    Box(
        modifier.height(48.dp).nasFocusable(shape, onClick).background(p.accentBrush, shape).padding(horizontal = 26.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = p.onAccent)
    }
}

@Composable
fun GhostButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalNas.current
    val shape = RoundedCornerShape(NasDims.radiusChip)
    Box(
        modifier.height(48.dp).nasFocusable(shape, onClick).background(p.elevated.copy(alpha = 0.85f), shape).padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = p.text)
    }
}

@Composable
fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    val p = LocalNas.current
    val shape = RoundedCornerShape(NasDims.radiusChip)
    Box(
        Modifier.height(36.dp)
            .nasFocusable(shape, onClick)
            .background(if (on) p.cyan.copy(alpha = 0.18f) else p.elevated.copy(alpha = 0.6f), shape)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (on) p.cyan else p.muted)
    }
}

@Composable
fun Hero(featured: Featured, demo: Boolean, onPrimary: () -> Unit, onDetails: () -> Unit, primaryModifier: Modifier = Modifier) {
    val m = LocalMetrics.current
    val p = LocalNas.current
    Box(Modifier.fillMaxWidth().height(m.heroH)) {
        ArtPlaceholder(featured.tile.title, featured.tile.title, Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color.Transparent, p.bg.copy(alpha = 0.55f), p.bg)),
            ),
        )
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = m.edge, vertical = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    featured.tag.uppercase(), style = MaterialTheme.typography.labelMedium,
                    color = p.cyan, fontWeight = FontWeight.SemiBold,
                )
                if (demo) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "DEMO", style = MaterialTheme.typography.labelMedium, color = p.warn,
                        modifier = Modifier.border(1.dp, p.warn, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                featured.tile.title, style = MaterialTheme.typography.headlineLarge, color = p.text,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (featured.line.isNotEmpty()) {
                Text(featured.line, style = MaterialTheme.typography.bodyMedium, color = p.muted)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(NasDims.gap)) {
                PrimaryButton(featured.primary, onPrimary, primaryModifier)
                GhostButton("Details", onDetails)
            }
        }
    }
}

@Composable
fun EmptyState(title: String, body: String, action: String?, onAction: () -> Unit, second: String? = null, onSecond: () -> Unit = {}) {
    val p = LocalNas.current
    val m = LocalMetrics.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = m.edge, vertical = 48.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = p.text)
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge, color = p.muted)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(NasDims.gap)) {
            if (action != null) PrimaryButton(action, onAction)
            if (second != null) GhostButton(second, onSecond)
        }
    }
}

enum class Glyph { HOME, MOVIES, SHOWS, FILES, REMOTE }

/** Geometric line icons drawn on a 24 unit grid, so there is no icon font and no extra library. */
@Composable
fun NavGlyph(glyph: Glyph, color: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        val stroke = Stroke(width = 2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun pt(x: Float, y: Float) = Offset(x * s, y * s)
        val path = Path()
        when (glyph) {
            Glyph.HOME -> {
                path.moveTo(3 * s, 11 * s); path.lineTo(12 * s, 3.5f * s); path.lineTo(21 * s, 11 * s)
                path.moveTo(5.5f * s, 9.5f * s); path.lineTo(5.5f * s, 20 * s); path.lineTo(18.5f * s, 20 * s); path.lineTo(18.5f * s, 9.5f * s)
            }
            Glyph.MOVIES -> {
                path.addRoundRect(androidx.compose.ui.geometry.RoundRect(3 * s, 5 * s, 21 * s, 19 * s, 2.5f * s, 2.5f * s))
                path.moveTo(10 * s, 9 * s); path.lineTo(15 * s, 12 * s); path.lineTo(10 * s, 15 * s); path.close()
            }
            Glyph.SHOWS -> {
                path.addRoundRect(androidx.compose.ui.geometry.RoundRect(3 * s, 7 * s, 21 * s, 20 * s, 2.5f * s, 2.5f * s))
                path.moveTo(8 * s, 3 * s); path.lineTo(12 * s, 7 * s); path.lineTo(16 * s, 3 * s)
            }
            Glyph.FILES -> {
                path.moveTo(3 * s, 7 * s); path.lineTo(3 * s, 19 * s); path.lineTo(21 * s, 19 * s); path.lineTo(21 * s, 9 * s)
                path.lineTo(12 * s, 9 * s); path.lineTo(10 * s, 6 * s); path.lineTo(3 * s, 6 * s); path.close()
            }
            Glyph.REMOTE -> {
                path.addRoundRect(androidx.compose.ui.geometry.RoundRect(7.5f * s, 2.5f * s, 16.5f * s, 21.5f * s, 4 * s, 4 * s))
                path.addOval(androidx.compose.ui.geometry.Rect(pt(10f, 6f), pt(14f, 10f)))
                path.moveTo(10 * s, 14.5f * s); path.lineTo(14 * s, 14.5f * s)
                path.moveTo(10 * s, 18 * s); path.lineTo(14 * s, 18 * s)
            }
        }
        drawPath(path, color, style = stroke)
    }
}

@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    val p = LocalNas.current
    Text(
        "NasTV",
        modifier = modifier,
        style = MaterialTheme.typography.headlineMedium.copy(brush = p.accentBrush, fontWeight = FontWeight.ExtraBold),
    )
}

fun Modifier.dimmed(on: Boolean): Modifier = if (on) alpha(0.4f) else this
