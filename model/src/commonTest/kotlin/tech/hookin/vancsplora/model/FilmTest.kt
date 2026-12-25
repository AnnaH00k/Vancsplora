package tech.hookin.vancsplora.model

import kotlin.random.Random
import kotlin.test.*
import kotlinx.datetime.LocalDate

class FilmTest {
    private val day = LocalDate(2026, 12, 24)
    private fun film(id: String, vararg genres: Genre, name: String = id, year: Int? = null, kind: TitleKind = TitleKind.Movie, state: Film.State = Film.State.ToWatch) =
        Film(id, kind, name, year, genres.map { it.name }, null, "https://example.com", day, state)

    @Test
    fun everyFilmHasOneShelf() {
        assertEquals(Genre.Crime, film("a", Genre.Drama, Genre.Crime).shelf)
        assertEquals(Genre.Drama, film("a", Genre.Drama).shelf)
        assertEquals(Genre.Animation, film("a", Genre.Comedy, Genre.Animation).shelf)
        assertEquals(Genre.Other, film("a").shelf)
        assertEquals(Genre.Drama, film("a", Genre.Other, Genre.Drama).copy(genres = listOf("Opera", "Drama")).shelf)
    }

    @Test
    fun mixedTheyStandByNameWhateverTheirGenre() {
        val films = listOf(film("1", Genre.Crime, name = "Zodiac"), film("2", Genre.Comedy, name = "The Mask"), film("3", Genre.Horror, name = "Alien"))
        assertEquals(listOf("Alien", "The Mask", "Zodiac"), inStoreOrder(films).map { it.name })
    }

    @Test
    fun shelvesAreSortedLikeInAStore() {
        val found = shelves(listOf(
            film("1", Genre.Crime, name = "Zodiac"), film("2", Genre.Comedy, name = "The Mask"), film("3", Genre.Comedy, name = "Amelie"),
            film("4", Genre.Comedy, name = "Cinderella", year = 2015), film("5", Genre.Comedy, name = "Cinderella", year = 1950), film("6", Genre.Comedy, name = "The"),
        ))
        assertEquals(listOf(Genre.Comedy, Genre.Crime), found.map { it.first })
        assertEquals(listOf("3", "5", "4", "2", "6"), found.first().second.map { it.id })
    }

    @Test
    fun theSurpriseIsSomethingUnseenAndNotTheSameAgain() {
        val films = listOf(film("a"), film("b"), film("c", state = Film.State.Seen))
        repeat(30) { assertEquals("b", surprise(films, last = "a", Random(it))?.id) }
        assertEquals("c", surprise(films.drop(2), last = "c")?.id)
        assertNull(surprise(emptyList()))
    }

    @Test
    fun aSeriesGoesOnWhereItStopped() {
        val series = film("a", kind = TitleKind.Series)
        val first = series.nextEpisode()
        assertEquals(Triple(1, 1, Film.State.Watching), Triple(first.season, first.episode, first.state))
        assertEquals(1 to 2, first.nextEpisode().let { it.season to it.episode })
        assertEquals(2 to 1, first.nextEpisode().nextSeason().let { it.season to it.episode })
        assertEquals(1 to 1, series.at(0, -3).let { it.season to it.episode })
    }

    @Test
    fun ratingAMovieMeansItWasSeen() {
        assertEquals(Film.State.Seen, film("a").rated(4).state)
        assertEquals(Film.State.ToWatch, film("a", kind = TitleKind.Series).rated(4).state)
        assertNull(film("a").rated(4).rated(4).rating)
        assertFalse(film("a").copy(rating = 6).isSound)
        assertFalse(film("a").copy(episode = 0).isSound)
        assertFalse(film("a").copy(about = "x".repeat(Film.LONGEST_ABOUT + 1)).isSound)
    }

    @Test
    fun anOlderServerStillGivesTitles() {
        val old = Api.json.decodeFromString<Title>("""{"id":"movie-1","kind":"Movie","name":"A","link":"https://x"}""")
        assertEquals(emptyList(), old.genres)
        assertNull(old.asFilm(day).poster)
    }
}
