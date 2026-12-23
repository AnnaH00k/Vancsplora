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
import tech.hookin.vancsplora.resources.headline
import tech.hookin.vancsplora.resources.mono_medium
import tech.hookin.vancsplora.resources.mono_regular
import tech.hookin.vancsplora.resources.schibsted_bold
import tech.hookin.vancsplora.resources.schibsted_medium
import tech.hookin.vancsplora.resources.schibsted_regular

/**
 * "The explorer's toolbox". Two colours from the logo, ink #240403 and leather #4E2927, on old paper. Nothing else:
 * what is open or closed, land or bus, is told by words, shapes and line styles. At night it is the logo itself.
 */
@Immutable
data class Palette(
    val paper: Color,
    /** A lighter sheet on top: the search field. */
    val card: Color,
    /** A quiet darker fill behind a selected row or a highlighted block. */
    val shade: Color,
    val ink: Color,
    val inkSoft: Color,
    val line: Color,
    /** Actions and accents: filled buttons, links, the current tab, the small label above a title. */
    val leather: Color,
    val onLeather: Color,
    // The map.
    val water: Color,
    val land: Color,
    val park: Color,
    val road: Color,
    val isDark: Boolean,
)

val LightPalette = Palette(
    paper = Color(0xFFEADBBE),
    card = Color(0xFFF6EEDC),
    shade = Color(0xFFDCC9A3),
    ink = Color(0xFF240403),
    inkSoft = Color(0xFF5E3D38),
    line = Color(0xFFC3AA84),
    leather = Color(0xFF4E2927),
    onLeather = Color(0xFFF6EEDC),
    water = Color(0xFFDFCDA9),
    land = Color(0xFFF1E6CE),
    park = Color(0xFFDECDA6),
    road = Color(0xFF8D6C58),
    isDark = false,
)

val DarkPalette = Palette(
    paper = Color(0xFF240403),
    card = Color(0xFF371311),
    shade = Color(0xFF4E2927),
    ink = Color(0xFFF1E6CE),
    inkSoft = Color(0xFFD6C2A0),
    line = Color(0xFF6B4540),
    leather = Color(0xFFEADBBE),
    onLeather = Color(0xFF240403),
    // The logo: a leather coast in a sea of ink.
    water = Color(0xFF240403),
    land = Color(0xFF4E2927),
    park = Color(0xFF5E3833),
    road = Color(0xFFA98A70),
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
)

@Composable
private fun mono() = FontFamily(
    Font(Res.font.mono_regular, FontWeight.Normal),
    Font(Res.font.mono_medium, FontWeight.Medium),
)

/** Headlines, written by hand. One weight only: asking for bold would smear it. */
@Composable
private fun calligraphy() = FontFamily(Font(Res.font.headline, FontWeight.Normal))

@Composable
private fun cozyTypography(text: FontFamily, pen: FontFamily): Typography {
    fun heading(size: Int, line: Int) = TextStyle(fontFamily = pen, fontWeight = FontWeight.Normal, fontSize = size.sp, lineHeight = line.sp)
    fun body(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
        fontFamily = text, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
    )
    return Typography(
        displaySmall = heading(40, 44),
        headlineMedium = heading(33, 37),
        titleLarge = heading(25, 30),
        titleMedium = heading(21, 26),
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
        primary = p.leather, onPrimary = p.onLeather,
        primaryContainer = p.shade, onPrimaryContainer = p.ink,
        secondary = p.leather, secondaryContainer = p.shade, onSecondaryContainer = p.ink,
        tertiary = p.leather, tertiaryContainer = p.shade, onTertiaryContainer = p.ink,
        background = p.paper, onBackground = p.ink,
        surface = p.paper, onSurface = p.ink,
        surfaceVariant = p.card, onSurfaceVariant = p.inkSoft,
        // Dialogs and pickers would otherwise come in Material's own lavender.
        surfaceBright = p.card, surfaceDim = p.shade, surfaceContainerLowest = p.paper, surfaceContainerLow = p.paper,
        surfaceContainer = p.paper, surfaceContainerHigh = p.paper, surfaceContainerHighest = p.card, surfaceTint = p.paper,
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
            typography = cozyTypography(grotesk(), calligraphy()),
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
