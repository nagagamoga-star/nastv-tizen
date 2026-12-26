package au.nastv.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Every colour the screens use. Components read this, never a raw hex. */
data class NasPalette(
    val bg: Color,
    val surface: Color,
    val elevated: Color,
    val cyan: Color,
    val violet: Color,
    val mint: Color,
    val text: Color,
    val muted: Color,
    val warn: Color,
    val error: Color,
    val onAccent: Color,
) {
    /** Cyan to violet. Used for selection, progress and the primary button only. */
    val accentBrush: Brush get() = Brush.horizontalGradient(listOf(cyan, violet))
}

val DarkPalette = NasPalette(
    bg = Color(0xFF090D1A),
    surface = Color(0xFF141C30),
    elevated = Color(0xFF202B43),
    cyan = Color(0xFF36D9F5),
    violet = Color(0xFF9875FF),
    mint = Color(0xFF48E5B2),
    text = Color(0xFFF4F7FF),
    muted = Color(0xFF8996B0),
    warn = Color(0xFFFFB86B),
    error = Color(0xFFFF7185),
    onAccent = Color(0xFF04131A),
)

/** Complementary light theme: cool off-white, white cards, deep navy text, darker accents for contrast. */
val LightPalette = NasPalette(
    bg = Color(0xFFF3F6FB),
    surface = Color(0xFFFFFFFF),
    elevated = Color(0xFFE6ECF6),
    cyan = Color(0xFF0A87A0),
    violet = Color(0xFF6B4EE6),
    mint = Color(0xFF0F8F6B),
    text = Color(0xFF0B1330),
    muted = Color(0xFF55627D),
    warn = Color(0xFF9A5B00),
    error = Color(0xFFC1304A),
    onAccent = Color(0xFFFFFFFF),
)

val LocalNas = staticCompositionLocalOf { DarkPalette }

/** Spacing and shape in one place so screens do not invent their own numbers. */
object NasDims {
    val radiusCard = 14.dp
    val radiusChip = 999.dp
    val gap = 12.dp
    val gapLarge = 24.dp
}

/** Sizes that differ between a phone held in the hand and a television across the room. */
data class Metrics(
    val form: FormFactor,
    val edge: androidx.compose.ui.unit.Dp,
    val posterW: androidx.compose.ui.unit.Dp,
    val posterH: androidx.compose.ui.unit.Dp,
    val wideW: androidx.compose.ui.unit.Dp,
    val wideH: androidx.compose.ui.unit.Dp,
    val heroH: androidx.compose.ui.unit.Dp,
    val railW: androidx.compose.ui.unit.Dp,
    val focusScale: Float,
    val textScale: Float,
)

enum class FormFactor { PHONE, TV }

fun metricsFor(form: FormFactor): Metrics = when (form) {
    FormFactor.PHONE -> Metrics(
        form = form, edge = 16.dp, posterW = 120.dp, posterH = 180.dp, wideW = 232.dp, wideH = 130.dp,
        heroH = 300.dp, railW = 0.dp, focusScale = 1f, textScale = 1f,
    )
    // 48dp keeps content inside the overscan-safe area; the type is larger for a 3 m viewing distance.
    FormFactor.TV -> Metrics(
        form = form, edge = 48.dp, posterW = 168.dp, posterH = 252.dp, wideW = 320.dp, wideH = 180.dp,
        heroH = 360.dp, railW = 232.dp, focusScale = 1.08f, textScale = 1.3f,
    )
}

val LocalMetrics = staticCompositionLocalOf { metricsFor(FormFactor.PHONE) }

private fun typography(scale: Float): Typography {
    fun s(size: Int, weight: FontWeight, line: Int) = TextStyle(
        fontSize = (size * scale).sp, fontWeight = weight, lineHeight = (line * scale).sp,
    )
    return Typography(
        headlineLarge = s(30, FontWeight.Bold, 36),
        headlineMedium = s(24, FontWeight.Bold, 30),
        titleLarge = s(20, FontWeight.SemiBold, 26),
        titleMedium = s(16, FontWeight.SemiBold, 22),
        bodyLarge = s(16, FontWeight.Normal, 24),
        bodyMedium = s(14, FontWeight.Normal, 20),
        labelLarge = s(14, FontWeight.SemiBold, 20),
        labelMedium = s(12, FontWeight.Medium, 16),
    )
}

@Composable
fun NasTheme(dark: Boolean, form: FormFactor, content: @Composable () -> Unit) {
    val p = if (dark) DarkPalette else LightPalette
    val m = metricsFor(form)
    val scheme = if (dark) {
        darkColorScheme(
            primary = p.cyan, onPrimary = p.onAccent, secondary = p.violet, tertiary = p.mint,
            background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text,
            surfaceVariant = p.elevated, onSurfaceVariant = p.muted, error = p.error,
        )
    } else {
        lightColorScheme(
            primary = p.cyan, onPrimary = p.onAccent, secondary = p.violet, tertiary = p.mint,
            background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text,
            surfaceVariant = p.elevated, onSurfaceVariant = p.muted, error = p.error,
        )
    }
    CompositionLocalProvider(LocalNas provides p, LocalMetrics provides m) {
        MaterialTheme(colorScheme = scheme, typography = typography(m.textScale), content = content)
    }
}
