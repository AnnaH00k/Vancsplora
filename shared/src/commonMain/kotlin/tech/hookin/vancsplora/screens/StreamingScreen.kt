package tech.hookin.vancsplora.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import tech.hookin.vancsplora.VancouverTime
import tech.hookin.vancsplora.data.Bundled
import tech.hookin.vancsplora.data.Live
import tech.hookin.vancsplora.data.Saved
import tech.hookin.vancsplora.data.isKnownFor
import tech.hookin.vancsplora.data.servicesFor
import tech.hookin.vancsplora.data.wantsTitles
import tech.hookin.vancsplora.model.*
import tech.hookin.vancsplora.resources.*
import tech.hookin.vancsplora.theme.Cozy
import tech.hookin.vancsplora.ui.*

/** How long someone stops typing before we ask. Longer than for places, because each search looks up forty titles. */
private const val TYPING_PAUSE = 600L

private enum class TitleProgress { Idle, Loading, Away }

/** Movies and series for one search. New words get a new one, so answers never mix. */
@Stable
private class TitleSearch(val text: String) {
    val wanted = wantsTitles(text)
    var items by mutableStateOf(emptyList<Title>()); private set
    var asking by mutableStateOf(if (wanted) TitleProgress.Loading else TitleProgress.Idle); private set
    var total by mutableStateOf(0); private set
    /** Goes up when the reader asks for more or tries again. */
    var step by mutableStateOf(0); private set
    private var page by mutableStateOf(0)
    private var pages by mutableStateOf(0)
    val hasMore get() = page < pages

    fun next() { asking = TitleProgress.Loading; step++ }

    suspend fun load(live: Live) {
        if (!wanted) return
        val answer = live.titles(text, page + 1)
        if (answer == null) { asking = TitleProgress.Away; return }
        // The source may move a title to the next page between two questions.
        items = (items + answer.items).distinctBy { it.id }
        total = answer.total
        page = answer.page
        pages = answer.pages
        asking = TitleProgress.Idle
    }
}

/** "Streaming in Canada": where to watch a movie or series, and what each service costs and how to sign up. */
@Composable
fun StreamingScreen(live: Live, saved: Saved, onStore: () -> Unit) {
    val streaming = Bundled.streaming.current()
    val field = rememberTextFieldState()
    val text = field.text.trim().toString()
    val search = remember(text) { TitleSearch(text) }
    LaunchedEffect(search, search.step) {
        if (search.step == 0) delay(TYPING_PAUSE)
        search.load(live)
    }
    val services = remember(streaming, search, search.items) { servicesFor(streaming.orEmpty(), text, search.items) }
    val nothing = streaming != null && search.asking == TitleProgress.Idle && search.items.isEmpty() && services.isEmpty()
    Page {
        block(key = "top") {
            Spacer(Modifier.windowInsetsPadding(WindowInsets.statusBars))
            Spacer(Modifier.height(if (LocalWide.current) 24.dp else 8.dp))
            Eyebrow(stringResource(Res.string.stream_eyebrow).uppercase())
            Spacer(Modifier.height(6.dp))
            Text(stringResource(Res.string.stream_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(Res.string.stream_intro), style = MaterialTheme.typography.bodyLarge, color = Cozy.colors.inkSoft)
            Spacer(Modifier.height(18.dp))
            SearchField(field, stringResource(Res.string.stream_search))
            if (saved.films.isNotEmpty()) TextAction(stringResource(Res.string.store_open), onClick = onStore)
            if (nothing) Text(
                stringResource(Res.string.stream_none),
                Modifier.padding(top = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        // Whoever types "HBO" wants to know that it is on Crave, not which forty titles have it in their name.
        val (known, others) = services.partition { !search.wanted || it.isKnownFor(text) }
        guide(Res.string.stream_guide, known)
        if (search.wanted && !nothing) titles(search, saved)
        guide(if (known.isEmpty()) Res.string.stream_guide else Res.string.stream_guide_more, others)
    }
}

private fun LazyListScope.guide(title: StringResource, services: List<StreamingService>) {
    if (services.isEmpty()) return
    block(top = 24, key = title.key) {
        SectionTitle(stringResource(title))
        Text(stringResource(Res.string.stream_note), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Cozy.colors.inkSoft)
    }
    services.forEach { service -> block(key = "service ${service.id}") { ServiceRow(service) } }
}

private fun LazyListScope.titles(search: TitleSearch, saved: Saved) {
    block(top = 24, key = "titles") {
        SectionTitle(stringResource(Res.string.stream_titles))
        val message = when {
            search.items.isNotEmpty() -> pluralStringResource(Res.plurals.stream_count, search.total, search.total)
            search.asking == TitleProgress.Loading -> stringResource(Res.string.stream_searching)
            search.asking == TitleProgress.Away -> stringResource(Res.string.stream_away)
            else -> stringResource(Res.string.stream_no_titles)
        }
        Text(message, Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
        if (search.items.isEmpty() && search.asking == TitleProgress.Away) Away(search)
    }
    search.items.forEach { title -> block(key = title.id) { TitleRow(title, saved) } }
    if (search.items.isEmpty()) return
    block(top = 6, key = "titles end") {
        when {
            search.asking == TitleProgress.Loading -> Text(stringResource(Res.string.stream_searching), Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
            search.asking == TitleProgress.Away -> {
                Text(stringResource(Res.string.stream_away), Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
                Away(search)
            }
            search.hasMore -> TextAction(stringResource(Res.string.stream_more), CozyIcons.Down, search::next)
        }
        if (search.items.any { it.kind == TitleKind.Series }) Quiet(stringResource(Res.string.stream_seasons), Modifier.padding(top = 6.dp))
        Credits()
    }
}

@Composable
private fun Away(search: TitleSearch) {
    TextAction(stringResource(Res.string.stream_retry), onClick = search::next)
    LinkAction(stringResource(Res.string.stream_justwatch), "https://www.justwatch.com/ca/search?q=${search.text.encodeURLParameter()}")
}

/** TMDB asks for its logo, unchanged, and for these words. JustWatch asks to be named. */
@Composable
internal fun Credits() = Column(Modifier.padding(top = 14.dp)) {
    Image(TmdbLogo, stringResource(Res.string.stream_tmdb), Modifier.width(92.dp).height(12.dp))
    Quiet(stringResource(Res.string.stream_credit), Modifier.padding(top = 6.dp))
    LinkAction(stringResource(Res.string.stream_credit_justwatch), "https://www.justwatch.com/ca")
}

/** One movie or series and where it is in Canada. A tap opens its page at TMDB, and Save puts it into the reader's video store. */
@Composable
private fun TitleRow(title: Title, saved: Saved) {
    val c = Cozy.colors
    val open = rememberBrowser()
    val kind = stringResource(title.kind.label)
    val film = saved.films.find { it.id == title.id }
    val drop = rememberTakeOff(saved)
    val name: @Composable () -> Unit = {
        Text(title.name, style = MaterialTheme.typography.titleMedium)
        Text(listOfNotNull(kind, title.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
    }
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(Res.string.stream_details), role = Role.Button) { open(title.link) }) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (LocalWide.current) {
                Column(Modifier.weight(1f)) { name() }
                Column(Modifier.weight(1.6f)) { Where(title.offers) }
            } else Column(Modifier.weight(1f)) {
                name()
                Spacer(Modifier.height(4.dp))
                Where(title.offers)
            }
            SaveToggle(title.name, film != null, Modifier.width(52.dp)) { if (film == null) saved.keepFilm(title.asFilm(VancouverTime.now().date)) else drop(film) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
internal fun Where(offers: Offers?) {
    if (offers == null || offers.none) {
        Text(stringResource(if (offers == null) Res.string.stream_unchecked else Res.string.stream_nowhere), style = MaterialTheme.typography.bodyMedium, color = Cozy.colors.inkSoft)
        return
    }
    val same = offers.rent == offers.buy
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        OfferLine(Res.string.stream_offer_stream, offers.stream)
        OfferLine(Res.string.stream_offer_free, offers.free)
        OfferLine(Res.string.stream_offer_ads, offers.ads)
        OfferLine(if (same) Res.string.stream_offer_rent_buy else Res.string.stream_offer_rent, offers.rent)
        if (!same) OfferLine(Res.string.stream_offer_buy, offers.buy)
    }
}

@Composable
private fun OfferLine(label: StringResource, offers: List<Offer>) {
    if (offers.isEmpty()) return
    val names = offers.map { offer ->
        val (first, second) = offer.through.getOrNull(0) to offer.through.getOrNull(1)
        if (first == null) offer.name
        else stringResource(Res.string.stream_through, offer.name, if (second == null) first else stringResource(Res.string.stream_through_or, first, second))
    }
    Text(stringResource(Res.string.stream_offer_line, stringResource(label), names.joinToString(stringResource(Res.string.stream_list_separator))), style = MaterialTheme.typography.bodyMedium)
}

/** One service as a compact row: what it is, what to look for there, what it costs, and the way in. */
@Composable
private fun ServiceRow(service: StreamingService) {
    val c = Cozy.colors
    val carries = service.carries.joinToString(stringResource(Res.string.stream_list_separator))
    val name: @Composable () -> Unit = {
        Text(service.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text(service.bestFor, style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
    }
    val what: @Composable () -> Unit = {
        if (carries.isNotEmpty()) Text(stringResource(Res.string.stream_carries_line, carries), style = MaterialTheme.typography.bodyMedium)
        if (service.howToGet.isNotEmpty()) Text(service.howToGet, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.inkSoft)
    }
    val cost: @Composable () -> Unit = {
        if (service.cost.isNotEmpty()) Text(service.cost, Modifier.padding(bottom = 4.dp), style = Cozy.data, color = c.ink)
        CheckedOn(service.checked)
    }
    val link: @Composable () -> Unit = { LinkAction(stringResource(Res.string.stream_open, service.name), service.url) }
    Column(Modifier.fillMaxWidth()) {
        if (LocalWide.current) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f)) { name() }
                Column(Modifier.weight(1.4f)) { what() }
                Column(Modifier.weight(1f)) { cost(); link() }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                name()
                what()
                cost()
                link()
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
private fun CheckedOn(date: LocalDate) {
    val month = stringArrayResource(Res.array.months).getOrNull(date.month.number - 1).orEmpty()
    Text(
        stringResource(Res.string.stream_checked, month, date.day, date.year),
        style = MaterialTheme.typography.labelMedium,
        color = Cozy.colors.inkSoft,
    )
}
