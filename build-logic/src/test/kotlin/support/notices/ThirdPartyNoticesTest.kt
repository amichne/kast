package support.notices

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThirdPartyNoticesTest {
    private val jq = LibraryModule("example:jq")
    private val jackson = LibraryModule("example:jackson")
    private val logging = LibraryModule("ch.example:logging")
    private val texts = LicenseTexts(
        licenses = mapOf("Apache-2.0.txt" to "Apache terms\n", "LGPL-2.1.txt" to "LGPL terms\n"),
        components = mapOf("jq.txt" to "jq is copyright (C) Example\n"),
    )
    private val jqTerms = TermsDocument.Shared(SharedLicense.APACHE_2_0, listOf("Copyright Example"), listOf("jq.txt"))
    private val document = ThirdPartyNoticesDocument(
        product = "The example",
        components = listOf(
            component(jq, jqTerms),
            component(jackson, TermsDocument.InJar("MIT", listOf("META-INF/LICENSE"))),
            component(logging, TermsDocument.Shared(SharedLicense.LGPL_2_1, emptyList(), emptyList())),
        ),
    )
    private val libraries = listOf(
        LibraryFacts(jq, "1.0", emptySet()),
        LibraryFacts(jackson, "2.0", setOf("META-INF/LICENSE")),
        LibraryFacts(jackson, "3.0", setOf("META-INF/LICENSE")),
        LibraryFacts(logging, "4.0", emptySet()),
    )

    @Test
    fun `each shipped version has its terms, and a shared license appears once`() {
        val result = renderNotices(document, libraries, texts)
        val text = assertInstanceOf(NoticesResult.Rendered::class.java, result).text

        val modules = listOf("  example:jq:1.0", "  example:jackson:2.0", "  example:jackson:3.0")
        assertTrue(text.lines().containsAll(modules + "Copyright Example"), text)
        assertTrue("jq is copyright (C) Example" in text)
        assertEquals(1, Regex("^Apache terms$", RegexOption.MULTILINE).findAll(text).count())
        val source = "https://repo1.maven.org/maven2/ch/example/logging/4.0/logging-4.0-sources.jar"
        assertTrue("Source code: $source" in text.lines(), text)
    }

    @Test
    fun `a library without terms, stale terms and a lost license file are all rejected`() {
        val added = LibraryModule("example:added")
        val changed = listOf(
            LibraryFacts(added, "1.0", emptySet()),
            LibraryFacts(jackson, "2.0", emptySet()),
            LibraryFacts(logging, "4.0", emptySet()),
        )
        val withoutTexts = texts.copy(components = emptyMap())

        assertEquals(
            setOf(
                NoticeProblem.Undeclared(added),
                NoticeProblem.NotShipped(jq),
                NoticeProblem.MissingEntry(jackson, "META-INF/LICENSE"),
                NoticeProblem.MissingText("jq.txt"),
            ),
            problems(renderNotices(document, changed, withoutTexts)).toSet(),
        )
    }

    @Test
    fun `two components cannot claim one module`() {
        val twice = document.copy(components = document.components + document.components.first())

        assertEquals(
            listOf(NoticeProblem.DeclaredTwice(jq)),
            problems(renderNotices(twice, libraries, texts)),
        )
    }

    private fun problems(result: NoticesResult): List<NoticeProblem> =
        assertInstanceOf(NoticesResult.Rejected::class.java, result).problems

    private fun component(module: LibraryModule, terms: TermsDocument) =
        ComponentDocument(
            name = module.value,
            homepage = "https://example.org",
            modules = listOf(module),
            terms = terms,
        )
}
