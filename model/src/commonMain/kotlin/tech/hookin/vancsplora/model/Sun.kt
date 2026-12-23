package tech.hookin.vancsplora.model

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan
import kotlinx.datetime.LocalDate

/** Sunrise and sunset in Vancouver, in minutes after midnight on the fixed UTC-7 clock. Good to about two minutes. */
data class Sun(val rise: Int, val set: Int) {
    companion object {
        /** NOAA's short formula: https://gml.noaa.gov/grad/solcalc/solareqns.PDF */
        fun on(date: LocalDate): Sun {
            val g = 2 * PI / 365 * (date.dayOfYear - 0.5)
            val equation = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
            val tilt = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) -
                0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
            val lat = Geo.DOWNTOWN.lat * PI / 180
            val angle = acos(cos(90.833 * PI / 180) / (cos(lat) * cos(tilt)) - tan(lat) * tan(tilt)) * 180 / PI
            val noon = 720 - 4 * Geo.DOWNTOWN.lon - equation - 7 * 60
            return Sun((noon - 4 * angle).roundToInt(), (noon + 4 * angle).roundToInt())
        }
    }
}
