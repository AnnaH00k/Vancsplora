package tech.hookin.vancsplora.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** One family of line icons: 24 unit grid, 1.8 stroke, round ends. */
object CozyIcons {
    val Today = line("Today", "M4 11 L12 4.5 L20 11 V19.5 H4 Z M10 19.5 V14 H14 V19.5")
    // A compass, a folded map, and a person.
    val Explore = line("Explore", "M3.5 12 a8.5 8.5 0 1 0 17 0 a8.5 8.5 0 1 0 -17 0 M15.8 8.2 L13.4 13.4 L8.2 15.8 L10.6 10.6 Z")
    val Map = line("Map", "M3.5 6.5 L9 4 L15 6.5 L20.5 4 V17.5 L15 20 L9 17.5 L3.5 20 Z M9 4 V17.5 M15 6.5 V20")
    val Profile = line("Profile", "M8 8 a4 4 0 1 0 8 0 a4 4 0 1 0 -8 0 M4.5 20 Q5 14.5 12 14.5 Q19 14.5 19.5 20")
    /** Two people side by side. */
    val Crew = line("Crew", "M5.5 8.5 a3 3 0 1 0 6 0 a3 3 0 1 0 -6 0 M2.5 19 Q3 13.8 8.5 13.8 Q14 13.8 14.5 19 M14.5 5.8 a3 3 0 1 1 1 5.6 M17 14 Q21 14.6 21.5 19")
    val Search = line("Search", "M4 10.5 a6.5 6.5 0 1 0 13 0 a6.5 6.5 0 1 0 -13 0 M15.3 15.3 L20.5 20.5")
    val Check = line("Check", "M5.5 12.5 L10 17 L18.5 7.5")
    val Arrow = line("Arrow", "M5 12 H19 M13 6 L19 12 L13 18")
    val Down = line("Down", "M12 5 V19 M6 13 L12 19 L18 13")
    val Back = line("Back", "M19 12 H5 M11 6 L5 12 L11 18")
    val External = line("External", "M8 5 H5 V19 H19 V16 M12 5 H19 V12 M19 5 L10.5 13.5")
    val Dice = line("Dice", "M5 5 H19 V19 H5 Z M9 9 h0.01 M15 9 h0.01 M12 12 h0.01 M9 15 h0.01 M15 15 h0.01")
    val Star = line("Star", "M12 3.8 L14.5 9.2 L20.3 9.9 L16 13.9 L17.1 19.7 L12 16.8 L6.9 19.7 L8 13.9 L3.7 9.9 L9.5 9.2 Z")
    val Plus = line("Plus", "M12 5 V19 M5 12 H19")
    val Pen = line("Pen", "M4.5 19.5 L5.5 15 L16 4.5 L19.5 8 L9 18.5 Z M13.5 7 L17 10.5")
    val Clear = line("Clear", "M6.5 6.5 L17.5 17.5 M17.5 6.5 L6.5 17.5")

    /** [Star] pressed full: saved, or a rating. */
    val StarFull = line("StarFull", "M12 3.8 L14.5 9.2 L20.3 9.9 L16 13.9 L17.1 19.7 L12 16.8 L6.9 19.7 L8 13.9 L3.7 9.9 L9.5 9.2 Z", full = true)
    /** Round to the other side. */
    val Turn = line("Turn", "M19 12 A7 7 0 1 1 16.5 6.6 M16.8 2.8 V7 H12.6")
    /** Starts a trailer. */
    val Play = line("Play", "M8 5.5 L18.5 12 L8 18.5 Z")
    val Minus = line("Minus", "M5 12 H19")

    private fun line(name: String, path: String, full: Boolean = false): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes(path),
            fill = if (full) SolidColor(Color.Black) else null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
}
