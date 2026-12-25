package tech.hookin.vancsplora.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.ui.SaveToggle

/**
 * The star of a trip, idea or event, to stand beside its name. [event] is the listing, for an event. There is no star
 * when that listing is gone and was never saved: there is nothing left to keep.
 */
@Composable
internal fun ActivityStar(kind: Stop.Kind, id: String, name: String, saved: Saved, event: CityEvent?, modifier: Modifier = Modifier) {
    val found = if (kind == Stop.Kind.Event) event ?: saved.events.find { it.id == id } else null
    // Taking a star off must not take the star away, or a slip of the finger could not be undone.
    var last by remember(id) { mutableStateOf(found) }
    SideEffect { if (found != null) last = found }
    val listing = found ?: last
    if (kind == Stop.Kind.Event && listing == null) return
    SaveToggle(name, saved.keeps(kind, id), modifier) { saved.toggle(kind, id, listing) }
}

/** The star of a place. It stands for the favourites. */
@Composable
internal fun PlaceStar(place: Place, saved: Saved) =
    SaveToggle(place.name, saved.isFavourite(place)) { saved.toggleFavourite(place) }
