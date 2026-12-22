package tech.hookin.vancsplora.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import tech.hookin.vancsplora.resources.Res
import tech.hookin.vancsplora.resources.mono_medium
import tech.hookin.vancsplora.resources.mono_regular
import tech.hookin.vancsplora.resources.schibsted_bold
import tech.hookin.vancsplora.resources.schibsted_extrabold
import tech.hookin.vancsplora.resources.schibsted_medium
import tech.hookin.vancsplora.resources.schibsted_regular

/**
 * "Field guide and transit map". Fog paper, ink for text and actions, one ferry orange for the single thing that
 * moves or matters most in a view. Green says open, sea and land are the map. Names kept from the first design so
 * every screen keeps compiling: cedar is now the action colour (ink), lantern the ferry orange.
 */
@Immutable
data class Palette(
    val paper: Color,
    /** Raised surfaces: the search field, the bottom bar. */
    val card: Color,
    val ink: Color,
    val inkSoft: Color,
    val line: Color,
    /** Actions: filled buttons, links. */
    val cedar: Color,
    val onCedar: Color,
    /** A quiet fill behind a selected row or a highlighted block. */
    val cedarSoft: Color,
    /** Sea blue: water facts, pools and rinks on the map. */
    val rain: Color,
    val rainSoft: Color,
    /** Ferry orange: the route, the moving dot, the current tab. One per view. */
    val lantern: Color,
    val lanternText: Color,
    val lanternSoft: Color,
    /** Open now, good conditions. */
    val go: Color,
    /** Closing soon, check first. Text colour, passes 4.5:1 on paper. */
    val wait: Color,
    // The map.
    val water: Color,
    val land: Color,
    val park: Color,
    val road: Color,
    val isDark: Boolean,
)

val LightPalette = Palette(
    paper = Color(0xFFF4F3EF),
    card = Color(0xFFFFFFFF),
    ink = Color(0xFF16262E),
    inkSoft = Color(0xFF3B4A51),
    line = Color(0xFFD6D6CF),
    cedar = Color(0xFF16262E),
    onCedar = Color(0xFFFFFFFF),
    cedarSoft = Color(0xFFE6E7E1),
    rain = Color(0xFF1F4E79),
    rainSoft = Color(0xFFDCE6EC),
    lantern = Color(0xFFC2410C),
    lanternText = Color(0xFFB23A08),
    lanternSoft = Color(0xFFF6E2D6),
    go = Color(0xFF2F5D3A),
    wait = Color(0xFF7A4A00),
    water = Color(0xFFC8D8DD),
    land = Color(0xFFE4E6DE),
    park = Color(0xFFD3DFCC),
    road = Color(0xFFFFFFFF),
    isDark = false,
)

val DarkPalette = Palette(
    paper = Color(0xFF111A1E),
    card = Color(0xFF1A252A),
    ink = Color(0xFFECEEEA),
    inkSoft = Color(0xFFB4BEC1),
    line = Color(0xFF2E3A40),
    cedar = Color(0xFFECEEEA),
    onCedar = Color(0xFF111A1E),
    cedarSoft = Color(0xFF223036),
    rain = Color(0xFF8DB7D8),
    rainSoft = Color(0xFF1C3140),
    lantern = Color(0xFFF08A4B),
    lanternText = Color(0xFFF5A26F),
    lanternSoft = Color(0xFF40281B),
    go = Color(0xFF8CC79A),
    wait = Color(0xFFE6B566),
    // Sea clearly darker and bluer than land, so the coast reads at night too.
    water = Color(0xFF0B1E2A),
    land = Color(0xFF2A363A),
    park = Color(0xFF2B4033),
    road = Color(0xFF46565C),
    isDark = true,
)

private val LocalPalette = staticCompositionLocalOf { LightPalette }
private val LocalData = staticCompositionLocalOf { TextStyle.Default }
private val LocalEyebrow = staticCompositionLocalOf { TextStyle.Default }

object Cozy {
    val colors: Palette @Composable get() = LocalPalette.current
    /** Times, distances, prices: the timetable voice. */
    val data: TextStyle @Composable get() = LocalData.current
    /** The small label above a title, such as "This weekend". */
    val eyebrow: TextStyle @Composable get() = LocalEyebrow.current
}

@Composable
private fun grotesk() = FontFamily(
    Font(Res.font.schibsted_regular, FontWeight.Normal),
    Font(Res.font.schibsted_medium, FontWeight.Medium),
    Font(Res.font.schibsted_bold, FontWeight.Bold),
    Font(Res.font.schibsted_extrabold, FontWeight.ExtraBold),
)

@Composable
private fun mono() = FontFamily(
    Font(Res.font.mono_regular, FontWeight.Normal),
    Font(Res.font.mono_medium, FontWeight.Medium),
)

@Composable
private fun cozyTypography(text: FontFamily): Typography {
    fun heading(size: Int, line: Int, weight: FontWeight = FontWeight.ExtraBold, track: Double = -0.03) = TextStyle(
        fontFamily = text, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = track.em,
    )
    fun body(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
        fontFamily = text, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
    )
    return Typography(
        displaySmall = heading(36, 38),
        headlineMedium = heading(30, 32),
        titleLarge = heading(20, 26, FontWeight.ExtraBold, -0.01),
        titleMedium = heading(17, 23, FontWeight.Bold, 0.0),
        titleSmall = body(16, 22, FontWeight.Bold),
        bodyLarge = body(16, 24),
        bodyMedium = body(15, 22),
        bodySmall = body(14, 20),
        labelLarge = body(15, 20, FontWeight.Bold),
        labelMedium = body(13, 18, FontWeight.Medium),
        labelSmall = body(12, 16, FontWeight.Medium),
    )
}

@Composable
fun CozyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (dark) DarkPalette else LightPalette
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = p.cedar, onPrimary = p.onCedar,
        primaryContainer = p.cedarSoft, onPrimaryContainer = p.ink,
        secondary = p.rain, secondaryContainer = p.rainSoft, onSecondaryContainer = p.ink,
        tertiary = p.lantern, tertiaryContainer = p.lanternSoft, onTertiaryContainer = p.ink,
        background = p.paper, onBackground = p.ink,
        surface = p.paper, onSurface = p.ink,
        surfaceVariant = p.card, onSurfaceVariant = p.inkSoft,
        outline = p.inkSoft, outlineVariant = p.line,
    )
    val numbers = mono()
    CompositionLocalProvider(
        LocalPalette provides p,
        LocalData provides TextStyle(fontFamily = numbers, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
        LocalEyebrow provides TextStyle(fontFamily = numbers, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.06.em),
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = cozyTypography(grotesk()),
            // Square-ish corners: a field guide, not a bubble.
            shapes = Shapes(
                small = RoundedCornerShape(4.dp),
                medium = RoundedCornerShape(6.dp),
                large = RoundedCornerShape(8.dp),
            ),
            content = content,
        )
    }
}
