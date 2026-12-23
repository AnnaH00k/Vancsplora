package tech.hookin.vancsplora.model

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** What people do, across ideas, trips and events. Also what someone picks as a favourite. */
@Serializable enum class Activity {
    Hiking, Beach, Surf, Swimming, Skating, Snow, Cycling, Paddling, Food, Drinks, Culture, Music, Market, Wildlife, Views, Games, Wellness, Cosy, Nightlife
}

/** What the weather can spoil. [Covered] is outdoors with a roof, or mostly under one. */
@Serializable enum class Shelter { Indoor, Covered, Outdoor }

/** The light an idea needs. [Sunrise] and [Sunset] are about being there at that moment. */
@Serializable enum class Light { Any, Day, Dark, Sunrise, Sunset }

/** Something to do for an hour or an afternoon in Metro Vancouver: one stop of a day plan. */
@Serializable
data class Idea(
    val id: String,
    val name: String,
    /** One or two sentences. */
    val summary: String,
    val activities: Set<Activity>,
    val shelter: Shelter,
    val light: Light = Light.Any,
    /** How long people usually stay. */
    val minutes: Int,
    /** OpenStreetMap opening_hours syntax. Null only outdoors, where nothing is ever locked. */
    val hours: String? = null,
    /** Months (1 to 12) it is possible in. Empty means all year. */
    val months: Set<Int> = emptySet(),
    val area: String,
    val point: GeoPoint,
    /** Per person in whole Canadian dollars, without the way there. 0 to 0 is free. */
    val low: Int,
    val high: Int,
    /** Worth suggesting between 23:30 and 05:00. */
    val overnight: Boolean = false,
    /** True when it cannot be done today without a reservation. Then it is only found by searching. */
    val book: Boolean = false,
    val tip: String? = null,
    val links: List<Link>,
    /** The day the facts were last compared with [links]. */
    val checked: LocalDate,
    /** Single days it is shut although [hours] say otherwise, such as over Christmas. */
    val closed: Set<LocalDate> = emptySet(),
) {
    val free: Boolean get() = high == 0
}
