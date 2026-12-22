package tech.idct.clipra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Play store listing and release notes in `src/main/play` (#78): every language has every
 * text, within Play's limits, in the repository's style. The release workflow sends the notes of
 * the version it builds to every user's update screen, so they are checked here first.
 */
class StoreListingTest {
    private val play = File("src/main/play")
    private val languages = listOf("en-US", "pl-PL")

    @Test
    fun everyLanguageHasTheListingWithinPlayLimits() {
        for (language in languages) {
            for ((name, limit) in LISTING_LIMITS) {
                val text = read("listings/$language/$name.txt")
                assertTrue("$language $name is empty", text.isNotBlank())
                assertTrue("$language $name has ${text.length} of $limit", text.length <= limit)
            }
        }
    }

    @Test
    fun everyLanguageHasReleaseNotesWithinPlayLimits() {
        for (language in languages) {
            val files = notesOf(language)
            assertTrue("$language has no notes", files.isNotEmpty())
            for (file in files) {
                val notes = file.readText().trimEnd('\n')
                assertTrue("$file is empty", notes.isNotBlank())
                assertTrue("$file has ${notes.length} of $NOTES_LIMIT", notes.length <= NOTES_LIMIT)
            }
        }
    }

    /** The release workflow looks the notes up by version, so another name is never sent. */
    @Test
    fun releaseNotesAreNamedAfterTheirVersion() {
        for (file in languages.flatMap(::notesOf)) {
            assertTrue("$file isn't <version>.txt", VERSION.matches(file.nameWithoutExtension))
        }
    }

    /** A net for the obvious leaks from a developer's changelog, not a review of the text. */
    @Test
    fun releaseNotesHaveNothingOnlyADeveloperKnows() {
        for (file in languages.flatMap(::notesOf)) {
            val notes = file.readText()
            for ((what, pattern) in INTERNAL) {
                val hit = pattern.find(notes)?.value
                assertTrue("$file has $what: $hit", hit == null)
            }
        }
    }

    /** Every language has the same text files; the graphics are checked by StoreGraphicsTest. */
    @Test
    fun theLanguagesHaveTheSameTexts() {
        val en = filesOf("en-US")
        for (language in languages) assertEquals(language, en, filesOf(language))
    }

    @Test
    fun noTextHasAnEmDashOrAFixedPrice() {
        play.walkTopDown().filter { it.extension == "txt" }.forEach { file ->
            val text = file.readText()
            assertTrue("$file has an em dash", '\u2014' !in text)
            // The price always comes from Play Billing (CLAUDE.md, placeholders).
            assertTrue("$file names a price", !PRICE.containsMatchIn(text))
        }
    }

    private fun read(path: String): String = File(play, path).readText().trimEnd('\n')

    private fun notesOf(language: String): List<File> =
        File(play, "release-notes/$language").listFiles().orEmpty().sorted()

    private fun filesOf(language: String): Set<String> = listOf("listings", "release-notes")
        .flatMap { folder ->
            val root = File(play, "$folder/$language")
            root.walkTopDown().filter { it.extension == "txt" }
                .map { "$folder/" + it.relativeTo(root).invariantSeparatorsPath }
                .toList()
        }
        .toSet()

    private companion object {
        val LISTING_LIMITS = listOf(
            "title" to 30,
            "short-description" to 80,
            "full-description" to 4000,
        )
        const val NOTES_LIMIT = 500
        val PRICE = Regex("""\d+([.,]\d+)? ?(PLN|zł)""")
        val VERSION = Regex("""\d{1,3}\.\d{1,2}\.\d{1,2}""")

        // (?U) makes word boundaries follow Polish letters too.
        val INTERNAL = listOf(
            "an issue number" to Regex("""#\d+"""),
            "a link" to Regex("""https?://|www\."""),
            "a file name" to Regex("""(?U)\b[\w./-]+\.(kts?|py|ya?ml|gradle|json|md|xml|txt)\b"""),
            "GitHub" to Regex("(?i)github"),
            "CI" to Regex("""(?U)\bCI\b"""),
            "a build tool" to Regex("""(?U)\b(Kotlin|Gradle)\b"""),
            "Play Console" to Regex("(?i)play console"),
            "a version code" to Regex("""(?i)version ?code"""),
            "a development step" to Regex("""(?iU)\b(commit|pull request|refactor\w*)\b"""),
        )
    }
}
