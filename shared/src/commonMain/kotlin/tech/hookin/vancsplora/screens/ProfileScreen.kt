package tech.hookin.vancsplora.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.AppConfig
import tech.hookin.vancsplora.data.LocalAtlas
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.model.minutesFrom
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

/** What the reader keeps, and the settings under it. */
@Composable
fun ProfileScreen(saved: Saved, onTrip: (String) -> Unit, onTrips: () -> Unit, onHome: () -> Unit, onIntro: () -> Unit) {
    val trips = LocalAtlas.current.trips()?.filter { it.id in saved.trips }
    val origin = saved.origin
    val title = stringResource(Res.string.profile_title)
    val intro = stringResource(Res.string.profile_intro)
    Page {
        pageHeader(title, intro)
        block(top = 28, key = "trips") {
            SectionTitle(stringResource(Res.string.profile_saved_trips)) {
                TextAction(stringResource(Res.string.see_trips), onClick = onTrips)
            }
            when {
                trips == null -> {}
                trips.isEmpty() -> {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(Res.string.trips_none_saved), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
                }
                else -> trips.forEach { trip ->
                    DataRow(durationText(trip.minutesFrom(origin)), trip.name, trip.summary, leadWidth = 76) { onTrip(trip.id) }
                }
            }
        }
        block(top = 36, key = "settings") {
            SectionTitle(stringResource(Res.string.profile_settings))
            DataRow(
                lead = null,
                title = stringResource(Res.string.profile_home),
                sub = saved.home?.label ?: stringResource(Res.string.home_now_downtown),
                trail = stringResource(Res.string.today_change_home),
                onClick = onHome,
            )
            DataRow(lead = null, title = stringResource(Res.string.today_how_it_works), sub = stringResource(Res.string.profile_tour), onClick = onIntro)
            Spacer(Modifier.height(14.dp))
            Text(stringResource(Res.string.about_line), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
            LinkAction(stringResource(Res.string.privacy), AppConfig.privacyUrl)
        }
    }
}
