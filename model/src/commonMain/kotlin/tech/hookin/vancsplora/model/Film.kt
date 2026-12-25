package tech.hookin.vancsplora.model

import kotlin.random.Random
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** The shelves of the video store, in the order they stand there. [Title.genres] holds their names, so an older app only misses those it does not know. */
enum class Genre { Comedy, Romance, Drama, Action, Fantasy, Crime, Thriller, Horror, Animation, Documentary, Music, History, Other }

/** A movie or series on someone's own shelf. It is kept whole, so the store works without the internet. */
@Serializable
data class Film(
    /** That of the [Title]. */
    val id: String,
    val kind: TitleKind,
    val name: String,
    val year: Int? = null,
    /** Names of [Genre], the most fitting first. */
    val genres: List<String> = emptyList(),
    val poster: String? = null,
    val link: String,
    val added: LocalDate,
    val state: State = State.ToWatch,
    /** 1 to [MOST_STARS], or null when nobody has said yet. */
    val rating: Int? = null,
    /** The episode of a series to go on with. Null before the first. */
    val season: Int? = null,
    val episode: Int? = null,
    /** What it is about, from [TitleStory]. Kept, so that it is there without the internet. */
    val about: String? = null,
) {
    @Serializable enum class State { ToWatch, Watching, Seen }

    companion object {
        const val MOST_STARS = 5
        /** No series has more, and a slipped finger should not count up forever. */
        const val MOST_EPISODES = 9_999
        const val LONGEST_ABOUT = 1_200
    }
}

/** A title as it goes on the shelf. */
fun Title.asFilm(today: LocalDate) = Film(id, kind, name, year, genres, poster, link, today)

/**
 * The one shelf a movie stands on. Nearly everything is also a drama, so that counts only when there is nothing else,
 * and a cartoon is a cartoon whatever it is about.
 */
val Film.shelf: Genre
    get() {
        val known = genres.mapNotNull { name -> Genre.entries.find { it.name == name } }
        return Genre.Animation.takeIf { it in known } ?: known.firstOrNull { it != Genre.Drama && it != Genre.Other } ?: known.firstOrNull() ?: Genre.Other
    }

private val ARTICLES = Regex("^(the|a|an|der|die|das|le|la|les) (?=.)")

/** What it is sorted by: "The Matrix" stands under M, as in any store. */
private val Film.sortName: String get() = name.lowercase().replace(ARTICLES, "")

/** The order of the spines on a shelf: by name and then year. */
fun inStoreOrder(films: List<Film>): List<Film> = films.sortedWith(compareBy<Film>({ it.sortName }, { it.year ?: Int.MAX_VALUE }).thenBy { it.id })

/** What stands where when sorted by genre, without empty shelves. */
fun shelves(films: List<Film>): List<Pair<Genre, List<Film>>> =
    films.groupBy { it.shelf }.toList().sortedBy { it.first }.map { (shelf, all) -> shelf to inStoreOrder(all) }

/** Something to watch tonight out of [films], what is still unseen first, and not [last] again when there is a choice. */
fun surprise(films: List<Film>, last: String? = null, random: Random = Random): Film? {
    val open = films.filter { it.state != Film.State.Seen }.ifEmpty { films }
    return open.filter { it.id != last }.ifEmpty { open }.randomOrNull(random)
}

/** Seen up to here: the next one to watch. The first time that is the first of all. */
fun Film.nextEpisode(): Film = at(season ?: 1, (episode ?: 0) + 1)
fun Film.nextSeason(): Film = at((season ?: 0) + 1, 1)

/** Goes on with this episode. Whoever sets one is watching. */
fun Film.at(season: Int, episode: Int): Film =
    copy(season = season.coerceIn(1, Film.MOST_EPISODES), episode = episode.coerceIn(1, Film.MOST_EPISODES), state = Film.State.Watching)

/** A tap on the star that is lit already takes the rating back. What someone rates, they have usually seen; a series they may still be watching. */
fun Film.rated(stars: Int): Film {
    if (stars == rating) return copy(rating = null)
    val seen = if (kind == TitleKind.Movie && state == Film.State.ToWatch) Film.State.Seen else state
    return copy(rating = stars.coerceIn(1, Film.MOST_STARS), state = seen)
}

/** Whether every phone can show it. */
val Film.isSound: Boolean get() = name.isNotBlank() && (rating == null || rating in 1..Film.MOST_STARS) && listOfNotNull(season, episode).all { it in 1..Film.MOST_EPISODES } &&
    (about?.length ?: 0) <= Film.LONGEST_ABOUT
