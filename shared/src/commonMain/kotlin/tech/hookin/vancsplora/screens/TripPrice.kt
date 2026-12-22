package tech.hookin.vancsplora.screens

import tech.hookin.vancsplora.model.PriceEstimate
import tech.hookin.vancsplora.model.Trip

/** The most one person should expect to pay: the high end, halved when the estimate is for two. */
fun PriceEstimate.perPersonHigh(): Double = if (forTwo) high / 2.0 else high.toDouble()

/** True when the trip stays under [cap] dollars a person, or when there is no cap. A trip without an estimate never fits a cap. */
fun Trip.fitsPrice(cap: Int?): Boolean = cap == null || (price?.let { it.perPersonHigh() <= cap } ?: false)

/** "60–80", or "13" when both ends agree. The dollar sign comes from the strings. */
fun priceFigures(low: Int, high: Int): String = if (low == high) "$low" else "$low–$high"
