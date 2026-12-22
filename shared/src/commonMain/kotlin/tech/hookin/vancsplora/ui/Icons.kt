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
    val Trips = line("Trips", "M2.5 19 L9 7.5 L12.5 13.5 L14.8 10 L21.5 19 Z M16.2 5.6 a1.7 1.7 0 1 0 3.4 0 a1.7 1.7 0 1 0 -3.4 0")
    val Events = line("Events", "M12 2.5 V5 M8.5 5 H15.5 M8.5 5 Q4.5 11.5 8.5 18 H15.5 Q19.5 11.5 15.5 5 M12 18 V21.5 M12 9 V14")
    val Places = line("Places", "M12 21 Q5 14.5 5 9.8 A7 7 0 0 1 19 9.8 Q19 14.5 12 21 Z M9.6 9.8 a2.4 2.4 0 1 0 4.8 0 a2.4 2.4 0 1 0 -4.8 0")
    // A signpost: which way to go first.
    val NewHere = line("NewHere", "M12 21 V3 M12 5 H18 L20.5 7.5 L18 10 H12 M12 12 H6 L3.5 14.5 L6 17 H12")
    val Search = line("Search", "M4 10.5 a6.5 6.5 0 1 0 13 0 a6.5 6.5 0 1 0 -13 0 M15.3 15.3 L20.5 20.5")
    val Check = line("Check", "M5.5 12.5 L10 17 L18.5 7.5")
    val Arrow = line("Arrow", "M5 12 H19 M13 6 L19 12 L13 18")
    val Back = line("Back", "M19 12 H5 M11 6 L5 12 L11 18")
    val External = line("External", "M8 5 H5 V19 H19 V16 M12 5 H19 V12 M19 5 L10.5 13.5")
    val Clear = line("Clear", "M6.5 6.5 L17.5 17.5 M17.5 6.5 L6.5 17.5")

    private fun line(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
}
