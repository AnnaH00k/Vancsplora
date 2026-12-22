package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.data.searchStreaming
import tech.hookin.vancsplora.model.*

/** Checks the JSON that ships in the app. It runs on the host because it reads the files from disk. */
class NewHereContentTest {
    private val folder: File = run {
        val path = "src/commonMain/composeResources/files/content/en"
        // Gradle starts tests in the module folder, an IDE may start them in the project folder.
        generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }
            .firstOrNull { it.isDirectory } ?: error("No $path above ${File("").absolutePath}")
    }
    private val steps = Api.json.decodeFromString(ListSerializer(Step.serializer()), File(folder, "steps.json").readText())
    private val streaming = Api.json.decodeFromString(ListSerializer(StreamingService.serializer()), File(folder, "streaming.json").readText())

    @Test
    fun stepIdsAreUniqueAndCanBeSaved() {
        val ids = steps.map { it.id }
        assertEquals(ids.distinct(), ids)
        // Saved joins ids with commas.
        assertEquals(emptyList(), ids.filter { it.isBlank() || ',' in it })
        assertTrue("sin" in ids)
    }

    @Test
    fun everyStepSaysWhatToDoAndWhereItComesFrom() = steps.forEach {
        assertTrue(it.summary.isNotBlank(), it.id)
        assertTrue(it.how.size in 2..5, it.id)
        assertTrue(it.links.size in 1..3, it.id)
    }

    @Test
    fun everyTrackHasStepsFromTheStart() = Track.entries.forEach { track ->
        assertTrue(steps.any { it.track == track && it.phase == Phase.BeforeYouFly }, track.name)
    }

    @Test
    fun linksAreSecure() {
        val urls = steps.flatMap { step -> step.links.map { it.url } } + streaming.map { it.url }
        assertEquals(emptyList(), urls.filterNot { it.startsWith("https://") })
    }

    @Test
    fun streamingServicesAreComplete() {
        val ids = streaming.map { it.id }
        assertEquals(ids.distinct(), ids)
        streaming.forEach { assertTrue(it.bestFor.isNotBlank() && it.cost.isNotBlank() && it.howToGet.isNotBlank(), it.id) }
    }

    @Test
    fun commonQuestionsHaveAnAnswer() {
        assertEquals("crave", searchStreaming(streaming, "hbo").first().id)
        assertEquals("sportsnet", searchStreaming(streaming, "canucks").first().id)
        assertTrue(searchStreaming(streaming, "no such show").isEmpty())
    }
}
