package tech.hookin.vancsplora.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.data.LocalAtlas
import tech.hookin.vancsplora.data.Members
import tech.hookin.vancsplora.data.Reply
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

/** The page of one of the others: what they like, what they did in figures, and what they saved, as far as they show it. */
@Composable
internal fun PersonScreen(members: Members, id: String, onBack: () -> Unit, onTrip: (String) -> Unit) {
    val crew = members.crew
    val person = members.others.firstOrNull { it.id == id }
    // Signed out, or that person has left.
    if (person == null) { LaunchedEffect(Unit) { onBack() }; return }
    var page by remember(id) { mutableStateOf<MemberPage?>(null) }
    val loading = rememberAsking()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(id, crew.session, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { loading.start { crew.page(id).also { if (it is Reply.Yes) page = it.value } } }
    }
    val here = whereabouts(members).firstOrNull { it.seen.member.id == id }
    val catalogue = LocalAtlas.current.current()
    Page {
        block(key = "person") {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            BackAction(onBack)
            Spacer(Modifier.height(8.dp))
            Text(person.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(4.dp))
            val home = crew.account?.household.orEmpty().any { it.id == id }
            Text(
                listOfNotNull(stringResource(person.kind.label), stringResource(Res.string.person_household).takeIf { home }).joinToString(" · "),
                style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft,
            )
            here?.let { Spacer(Modifier.height(14.dp)); DataRow(null, it.place, trail = it.ago) }
        }
        val shown = page
        if (shown == null) block(top = 24, key = "wait") {
            loading.no?.let { Notice(wordsFor(it)); Spacer(Modifier.height(12.dp)); SecondaryButton(stringResource(Res.string.person_again)) { loading.start { crew.page(id).also { if (it is Reply.Yes) page = it.value } } } }
                ?: Quiet(stringResource(Res.string.crew_busy))
            return@block
        }
        shown?.figures?.let { figures ->
            block(top = 32, key = "likes") {
                SectionTitle(stringResource(Res.string.person_likes))
                val likes = Activity.entries.filter { it.name in shown.likes.orEmpty() }.map { stringResource(it.label) }
                if (likes.isEmpty()) Quiet(stringResource(Res.string.person_no_likes), Modifier.padding(top = 12.dp))
                else Text(likes.joinToString(", "), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge)
            }
            block(top = 32, key = "figures") {
                SectionTitle(stringResource(Res.string.person_logbook))
                Spacer(Modifier.height(12.dp))
                if (figures.adventures == 0) Quiet(stringResource(Res.string.person_no_adventures))
                else {
                    LogFigureRow(
                        listOf(
                            "${figures.adventures}" to pluralStringResource(Res.plurals.log_adventures, figures.adventures),
                            "${figures.places}" to pluralStringResource(Res.plurals.log_places, figures.places),
                            "${figures.km} km" to stringResource(Res.string.log_travelled),
                        ),
                    )
                    MostOften(figures.activities.mapNotNull { (name, count) -> Activity.entries.firstOrNull { it.name == name }?.let { it to count } }, Res.string.person_most)
                }
            }
        }
        if (shown?.trips != null) block(top = 32, key = "saved") {
            SectionTitle(stringResource(Res.string.person_saved))
            val trips = catalogue?.trips.orEmpty().filter { it.id in shown.trips.orEmpty() }
            val ideas = catalogue?.ideas.orEmpty().filter { it.id in shown.ideas.orEmpty() }
            if (trips.isEmpty() && ideas.isEmpty()) Quiet(stringResource(Res.string.person_no_saved), Modifier.padding(top = 12.dp))
            trips.forEach { trip -> DataRow(null, trip.name, trip.summary, end = { ActivityStar(Stop.Kind.Trip, trip.id, trip.name, members.saved, null) }) { onTrip(trip.id) } }
            ideas.forEach { idea -> DataRow(null, idea.name, idea.area, end = { ActivityStar(Stop.Kind.Idea, idea.id, idea.name, members.saved, null) }) }
        }
        if (shown != null && shown.figures == null && shown.trips == null) block(top = 28, key = "private") { Quiet(stringResource(Res.string.person_private, person.name)) }
    }
}

/** What the others see on one's own page. */
@Composable
internal fun PageDialog(members: Members, account: Account, onDismiss: () -> Unit) {
    var choice by remember { mutableStateOf(account.page) }
    val saving = rememberAsking(onDismiss)
    PaperDialog(stringResource(Res.string.page_title), onDismiss) {
        Text(stringResource(Res.string.page_body), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
        Spacer(Modifier.height(10.dp))
        TickRow(stringResource(Res.string.page_figures), choice.figures) { choice = choice.copy(figures = !choice.figures) }
        TickRow(stringResource(Res.string.page_saved), choice.saved) { choice = choice.copy(saved = !choice.saved) }
        saving.no?.let { Notice(wordsFor(it), Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(if (saving.busy) Res.string.crew_busy else Res.string.crew_save), Modifier.fillMaxWidth()) { saving.start { members.crew.choosePage(choice) } }
        TextAction(stringResource(Res.string.back), CozyIcons.Back, onDismiss)
    }
}
