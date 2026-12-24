package tech.hookin.vancsplora

import java.io.File
import kotlin.test.*
import kotlinx.serialization.builtins.ListSerializer
import tech.hookin.vancsplora.data.searchStreaming
import tech.hookin.vancsplora.model.*

/** Checks the JSON that ships in the app. It runs on the host because it reads the files from disk. */
class StreamingContentTest {
    private val folder: File = run {
        val path = "src/commonMain/composeResources/files/content/en"
        // Gradle starts tests in the module folder, an IDE may start them in the project folder.
        generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, path), File(it, "shared/$path")) }
            .firstOrNull { it.isDirectory } ?: error("No $path above ${File("").absolutePath}")
    }
    private val streaming = Api.json.decodeFromString(ListSerializer(StreamingService.serializer()), File(folder, "streaming.json").readText())

    @Test
    fun linksAreSecure() {
        val urls = streaming.map { it.url }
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

    @Test
    fun servicesAreNamedAsInTheSearch() {
        // The server's names for them, see services() in Titles.kt. With another name, the price would not be shown.
        val names = streaming.map { it.name }
        assertEquals(emptyList(), listOf("Crave", "Netflix", "Prime Video", "Disney+", "Apple TV", "Paramount+", "CBC Gem", "Global TV", "Knowledge Network") - names.toSet())
    }
}
